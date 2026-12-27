"""Adapt the existing standalone seeders to a single, strictly owned suite catalog."""
from contextlib import contextmanager, ExitStack
import json
import re
import subprocess
from types import SimpleNamespace

from suite_runtime import LABEL, current, local, mysql, read, require, switch_app, verify, expected_totals
import assigned_completion_activity as reflection
import assigned_scenario as branch
import assignment_availability as availability
import author_learning as author
import completion_activity as activity
import formal_assignment as publication
import formal_exam as exam
import generation_start_allowance as generation
import hotspot_presentation as hotspot
import learning_history as history
import nested_learning as nested
import practice_concurrency as races
import practice_feedback as practice
import question_difficulty as difficulty
import recording_upload as recording
import scenario_authoring as scenario
import section_completion as completion
import section_start as section


@contextmanager
def bind(obj, **values):
    """Legacy helpers use module attributes. Restore every binding before running another folder."""
    missing = object()
    previous = {name: getattr(obj, name, missing) for name in values}
    try:
        for name, value in values.items():
            setattr(obj, name, value)
        yield
    finally:
        for name, value in previous.items():
            if value is missing:
                delattr(obj, name)
            else:
                setattr(obj, name, value)


def suite_java(args):
    """Run only the fixture writer on a random internal port. The HTTP application stays up."""
    loader = next(a for a in args if a.startswith('-Dloader.main='))
    require(loader.split('=')[1] in ('SectionStartLocal', 'SectionCompletionLocal', 'HotspotPresentationFixture',
                                    'PracticeFeedbackFixture', 'PracticeConcurrencyLocal'), 'Unknown writer.')
    command = ['docker', 'exec']
    # Do not start a second scheduler, or require the main app's assignment and recording ports.
    for key in ('RECORDINGS_UPLOAD', 'ASSIGNMENTS_DRAFTS', 'ASSIGNMENTS_PUBLICATION', 'ASSIGNMENTS_STOP',
                'ASSIGNMENTS_ATTEMPT_ADJUSTMENTS', 'ASSIGNMENTS_DEADLINE_EXTENSIONS',
                'ATTEMPTS_FORMAL_EXAM_FLOW', 'ATTEMPTS_FORMAL_EXAM_RESULTS', 'ATTEMPTS_FORMAL_EXAM_START',
                'ATTEMPTS_ASSIGNED_SCENARIO_START', 'ATTEMPTS_ASSIGNED_COMPLETION_ACTIVITY_START',
                'ATTEMPTS_SCENARIO_INSPECTION', 'ATTEMPTS_BRANCH_PARTICIPANT', 'ATTEMPT_EXPIRY',
                'LIVE_SCORING', 'LIVE_OUTBOX', 'LIVE_SSE', 'LIVE_RECOVERY'):
        command.extend(['-e', f'QUIZMAKER_{key}_ENABLED=false'])
    command += [local.APP, 'java', '-Dloader.path=/suite/', *args[4:]]
    result = subprocess.run(command, text=True, capture_output=True, timeout=120)
    if result.returncode:
        causes = re.findall(r'(?:Caused by: |Exception in thread "main" )([\w.]+)', result.stdout + result.stderr)
        raise RuntimeError('Local fixture writer failed ' + loader + ' ' + ', '.join(causes[-4:]))
    return result.stdout


@contextmanager
def shared(root, case, users):
    state = current(root)
    catalog = state['catalog']
    local.save_private(case / 'runtime.json', state)
    local.save_private(case / 'users.private.json', {**users, 'sets': {}})
    local.save_private(case / 'overlay.json', read(root / 'base.private.json'))
    (case / 'jar.sha256').write_text(state['sha'])
    original_definitions = local.load_definitions
    original_docker = local.docker

    def definitions():
        people, templates = original_definitions()
        for person in people:
            person['username'] = users['users'][person['key']]['username']
        for template in templates:
            template['quiz']['title'] += ' ' + case.name
        return people, templates

    def db(statement, selected=None):
        if selected is None and statement.startswith('SELECT name, count FROM information_schema.innodb_metrics'):
            selected = catalog
        require(selected == catalog, 'Refusing a query outside the active suite.')
        return mysql(statement, selected)

    def docker(*args, **kwargs):
        if args[:3] == ('exec', local.APP, 'java'):
            return suite_java(args)
        return original_docker(*args, **kwargs)

    with ExitStack() as stack:
        stack.enter_context(bind(local, sql=lambda query: db(query, catalog), STATE_PATH=case / 'users.private.json',
                                 load_definitions=definitions, docker=docker))
        for helper in (availability, publication, exam, scenario, branch, activity, generation, difficulty,
                       nested, practice, races):
            stack.enter_context(bind(helper, database=db))
        for helper in (section, completion):
            stack.enter_context(bind(helper, query=lambda selected, query: db(query, selected)))
        stack.enter_context(bind(branch, LABEL=LABEL))
        yield catalog


def hotspot_seed(quiz, owner, asset):
    result = suite_java(('exec', local.APP, 'java', '-Dloader.path=/suite/',
                         '-Dloader.main=HotspotPresentationFixture', '-cp', '/app/app.jar',
                         'org.springframework.boot.loader.launch.PropertiesLauncher',
                         quiz, owner['id'], owner['username'], asset))
    value, = [s.removeprefix('Q818_FIXTURE ') for s in result.splitlines() if s.startswith('Q818_FIXTURE ')]
    return json.loads(value)


def regression(root, case, number, users, run, report):
    with shared(root, case, users) as catalog:
        if number == '43':
            data = case / 'hotspot.private.json'
            with bind(hotspot, STATE=case / 'asset.private.json', DATA=data, seed=hotspot_seed):
                hotspot.prepare()
            local.save_private(case / 'runner.private.json', {'values': [{'key': 'baseUrl', 'value': local.BASE_URL}]})
            return run(data=data)
        if number == '44':
            with bind(availability, ROOT=case, STATE=case / 'runtime.json'):
                availability.seed()
                ok = run()
                availability.check()
        elif number == '46':
            inputs = SimpleNamespace(scratch=case, new_file=lambda path: path.open('xb'), write_json=local.save_private)
            recording.RecordingRun.prepare_inputs(inputs, users['users']['reader'])
            before = recording_totals(catalog)
            ok = run()
            owner = local.identifier(users['users']['reader']['id'])
            require(recording_totals(catalog) == expected_totals(before, ['1\t0\t0']) and
                    mysql(f"""SELECT COUNT(*) FROM recording_sources s JOIN recording_inspections i USING (revision_id)
                        WHERE s.owner_id={owner} AND s.phase='PENDING' AND i.state='INSPECTING'
                        AND s.byte_count=32044 AND i.media_format='WAV' AND i.mime='audio/wav'""", catalog) == ['1'],
                    'Expected one pending source and no new reservation or generation.')
        elif number in ('48', '52'):
            with bind(practice, ROOT=case, STATE=case / 'runtime.json', PUBLIC_PRACTICE=number == '52',
                      ISSUE='609' if number == '52' else '605'):
                practice.seed()
                baseline = practice.counts(catalog)
                ok = run()
                practice.check(baseline)
        elif number == '50':
            assignment = publication.seed(case, catalog, shared=True)
            ok = run()
            publication.check(catalog, assignment)
        elif number == '51':
            completion.contract(case)
            attempt = completion.seed(case, catalog)
            ok = run()
            completion.check(catalog, attempt)
        elif number in ('53', '58'):
            _, spec = scenario.read_contract(case)
            quiz = scenario.seed(case, catalog, spec, number == '58')
            ok = run()
            scenario.check(catalog, quiz, number == '58')
        elif number == '56':
            quiz = activity.seed(case, catalog, activity.contract(case))
            ok = run()
            activity.check(catalog, quiz)
        elif number == '59':
            generation.contract(case)
            authors = generation.seed(case, catalog)
            ok = run()
            generation.check(catalog, authors)
        elif number in ('65', '66'):
            args = exam.seed(case, catalog, exam.contract(case), deadlines=number == '65', adjustments=number == '66')
            ok = run()
            if number == '65':
                exam.verify_deadlines(catalog, args[0], args[-1])
            else:
                exam.verify_adjustments(catalog, args[0])
        elif number in ('67', '68'):
            values = races.seed(case, catalog, [number], report.get('reverse', False))
            ok, answer = run(race=values)
            races.verify(catalog, values, number, answer)
        else:
            raise RuntimeError('Unmapped regression fixture.')
        report['integrity'] = 'passed'
        return ok


def recording_totals(catalog):
    return mysql("""SELECT (SELECT COUNT(*) FROM recording_sources),
                      (SELECT COUNT(*) FROM transcription_reservations),
                      (SELECT COUNT(*) FROM quiz_generation_jobs)""", catalog)


def configure(case, **settings):
    overlay = case / 'overlay.json'
    config = read(overlay)
    config['services']['app']['environment'].update(settings)
    local.save_private(overlay, config)
    switch_app(case, overlay)


def recovery(root, case, number, users, run, report, classic):
    """Recreate only the application. Each phase keeps the same JAR, database and participant IDs."""
    with shared(root, case, users) as catalog:
        if number == '42':
            configure(case, QUIZMAKER_LIVE_SCORING_ENABLED='false', QUIZMAKER_LIVE_OUTBOX_ENABLED='false',
                      QUIZMAKER_LIVE_SSE_ENABLED='false')
            def resume_scoring():
                configure(case, QUIZMAKER_LIVE_SCORING_ENABLED='true')
                verify(root)
            ok = classic(resume_scoring)
        elif number == '54':
            def settings(directory, jar, selected, properties):
                require(catalog == selected and directory == case, 'Unexpected section startup scope.')
                configure(case, SPRING_APPLICATION_JSON=json.dumps(properties))
                verify(root)

            def section_run(directory, values):
                nonlocal ok
                local.save_private(directory / 'runner.private.json', {
                    'name': 'Sectioned practice', '_postman_variable_scope': 'environment',
                    'values': [dict(key=k, value=v, type='secret', enabled=True) for k, v in values.items()]})
                ok = run()
            ok = False
            section.run(case, current(root)['jar'], catalog, section.read_contract(case),
                        apply_configuration=settings, runner=section_run)
        elif number == '55':
            specs = branch.contract(case)
            assignment, teacher, learner, key, deadline, revision = branch.seed(case, catalog, specs['quizzes'])
            retained = branch.prepare_retained_media(case, catalog, specs, teacher, learner, revision, deadline)
            ok = run()
            branch.check(catalog, assignment)
            branch.check_retained_media(catalog, retained)
            branch.verify_active_restart(case, catalog, specs, teacher, learner, revision, deadline)
            branch.verify_restart(case, catalog, assignment, teacher, learner, key, deadline)
        elif number == '57':
            context = reflection.seed(case, catalog, branch.contract(case))
            ok = run()
            reflection.verify_restart(case, catalog, *context)
        elif number == '60':
            args = exam.seed(case, catalog, exam.contract(case))
            ok = run()
            exam.verify_restart(case, catalog, *args)
        elif number == '69':
            def switch(**settings):
                configure(case, **settings)
                verify(root)

            switch(QUIZMAKER_ATTEMPTS_ACCOMMODATION_API_ENABLED='true',
                   QUIZMAKER_ASSIGNMENTS_ACCOMMODATION_GRANTS_ENABLED='true')
            specs = exam.contract(case)
            require(any(group['group'] == 'accommodations' for group in specs['discovery']['groups']),
                    'Expected the enabled accommodations group in discovery.')
            specs['accommodations'] = local.api('GET', '/v3/api-docs/accommodations')
            peer = users['users']['author_b']
            assignment, learner, *_ = exam.seed(case, catalog, specs, accommodation_peer=peer)
            ok = run()
            require(ok, 'The extra-time requests must pass before restart.')
            exam.verify_accommodation_restart(case, catalog, assignment, learner, peer, switch)
        elif number == '61':
            difficulty.read_contract(case)
            difficulty.seed(case, catalog)
            ok = run()
            difficulty.check(case, catalog)
        elif number in ('62', '63'):
            module = nested if number == '62' else history
            nested.read_contract(case)
            if number == '63':
                local.save_private(case / 'attempts-v2.json', local.api('GET', '/v3/api-docs/attempts-v2'))
            issue = '1083' if number == '62' else '1084'
            account, command, revisions = nested.seed(case, catalog, issue=issue)
            baseline = mysql(module.count_query(revisions), catalog)
            ok = run()
            module.verify_restart(case, catalog, account, command, baseline, revisions=revisions)
        elif number == '64':
            nested.read_contract(case)
            baseline = author.counters(catalog)
            args = author.seed_unpublished_draft(case, catalog, baseline)
            ok = run()
            overlay = read(case / 'overlay.json')
            overlay['services']['app']['environment'].update(author.ENVIRONMENT)
            local.save_private(case / 'overlay.json', overlay)
            author.verify_recovery(case, catalog, *args, baseline=baseline)
        else:
            raise RuntimeError('Unmapped recovery fixture.')
        verify(root)
        report['recovery'] = 'passed'
        return ok
