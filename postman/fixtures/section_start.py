"""Read and exercise the prepared section start and result contract on the dedicated localhost stack."""
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid
import zipfile

from formal_assignment import CONFIG, database, example, execute, local, switch_app

PREFIX = 'quizmaker-1079-postman-'
LABEL = 'quizmaker.section-start-fixture'
CATALOG = re.compile(r'quizmaker_1079_[a-f0-9]{12}')
FOLDER = '54 Sectioned attempt start and result'
PROMPTS = ('Complete the Grammar sentence.', 'A verb can describe an action.', 'Rapid and quick are synonyms.')
GRAMMAR_CASE = 'Read the shared Grammar passage before answering its two questions.'
GAP_ANSWER = 'thing'
PUBLICATIONS = '/api/v1/quizzes/{quizId}/publications'
START = '/api/v2/attempts/quizzes/{quizId}'
NEXT = '/api/v2/attempts/{attemptId}/navigation/next'
ATTEMPT = '/api/v2/attempts/{attemptId}'


def query(catalog, statement):
    local.require(CATALOG.fullmatch(catalog), 'Unexpected section start catalog.')
    return database(f'USE `{catalog}`; {statement}')


def runtime():
    return (
        local.docker('inspect', '--format', '{{index .Config.Labels "com.docker.compose.project.config_files"}}', local.APP),
        local.docker('inspect', '--format', '{{index .Config.Labels "' + LABEL + '"}}', local.APP),
    )


def configure(root, jar, catalog, properties=None, mounts=()):
    local.require(CATALOG.fullmatch(catalog), 'Unexpected section start catalog.')
    environment = {
        'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                                '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
        'QUIZMAKER_ATTEMPTS_PRACTICE_FLOW_ENABLED': 'true',
        'QUIZMAKER_ATTEMPTS_PRACTICE_START_ENABLED': 'true',
        'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_BATCH_SIZE': '4',
        'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_POLL_DELAY': 'PT5S',
        'QUIZMAKER_ATTEMPT_EXPIRY_ENABLED': 'true',
        'QUIZMAKER_ATTEMPT_EXPIRY_BATCH_SIZE': '4',
        'QUIZMAKER_ATTEMPT_EXPIRY_POLL_DELAY': 'PT5S',
    }
    for adapter in ('SECTION_COMMANDS', 'NAVIGATION_COMMANDS', 'FLAT_DELIVERY', 'PARTICIPANT_VIEW',
                    'RESPONSE_ACCEPTANCE', 'RESPONSE_BATCH', 'PRACTICE_FEEDBACK', 'SUBMISSION'):
        environment[f'QUIZMAKER_ATTEMPTS_{adapter}_ENABLED'] = 'true'
    if properties is not None:
        environment['SPRING_APPLICATION_JSON'] = json.dumps(properties)
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog}, 'environment': environment,
        'volumes': [f'{jar}:/app/app.jar:ro', *mounts],
    }}})
    switch_app(root, overlay)
    with jar.open('rb') as binary:
        expected = hashlib.file_digest(binary, 'sha256').hexdigest()
    local.require(runtime()[1] == catalog
                  and local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == expected,
                  'The localhost application differs from the verified JAR or catalog.')
    local.save_private(root / 'verified-jar.json', {'sha256': expected})


def compile_policy_fixture(root, jar):
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    classes = root / 'classes'
    classes.mkdir()
    java = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip())
    execute([str(java / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(Path(__file__).with_name('SectionStartLocal.java'))],
            root / 'compile.log')
    return f'{classes}:/q1079:ro'


def prepare(root, with_policy_fixture=False):
    local.check_target()
    local.require(runtime() == (str(CONFIG), ''), 'Another fixture owns the localhost app.')
    local.require(not (root / 'runtime.json').exists(), 'Clean up the previous section start run.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_1079_' + uuid.uuid4().hex[:12]
    original_image = local.docker('inspect', '--format', '{{.Image}}', local.APP)
    local.save_private(root / 'runtime.json', {'catalog': catalog, 'originalImage': original_image})
    mounts = (compile_policy_fixture(root, jar),) if with_policy_fixture else ()
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    configure(root, jar, catalog, mounts=mounts)
    return jar, catalog


def read_contract(root):
    discovery = local.api('GET', '/api/v1/api-summary')
    specs = {}
    for group in ('attempts-v2', 'quizzes'):
        path = '/v3/api-docs/' + group
        local.require(any(row['specUrl'] == path for row in discovery['groups']), f'Missing {group} discovery.')
        specs[group] = local.api('GET', path)
        local.save_private(root / f'live-{group}.json', specs[group])
    local.save_private(root / 'live-discovery.json', discovery)
    return specs


def seed_draft(root, catalog):
    local.sql = lambda statement: query(catalog, statement)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    local.seed_user(next(persona for persona in personas if persona['key'] == 'author_a'), state)
    author = state['users']['author_a']
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Local section start ' + catalog.rsplit('_', 1)[1]
    templates = {question['request']['type']: question for question in group['questions']
                 if question['request']['type'] in ('TRUE_FALSE', 'FILL_GAP')}
    local.require(templates.keys() == {'TRUE_FALSE', 'FILL_GAP'}, 'Expected the section question fixtures.')
    group['questions'] = []
    for index, prompt in enumerate(PROMPTS):
        family = 'FILL_GAP' if index == 0 else 'TRUE_FALSE'
        question = copy.deepcopy(templates[family])
        question['key'] = f'section-start-{index}'
        question['request']['questionText'] = prompt
        question['request']['content'] = (
            {'text': 'A noun names a {1}.', 'gaps': [{'id': 1, 'answer': GAP_ANSWER}]}
            if index == 0 else {'answer': True}
        )
        group['questions'].append(question)
    return author, group, state


def publish_fixture(root, catalog, spec):
    author, group, state = seed_draft(root, catalog)
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
        draft = state['sets'][group['key']]
        quiz = draft['id']
        path = PUBLICATIONS.format(quizId=quiz)
        flat = example(spec['paths'][PUBLICATIONS]['post'])
        flat.update(commandId=str(uuid.uuid4()), questionOrder=list(draft['questions'].values()))
        base = local.api('POST', path, flat, token)
        grammar_a, grammar_b, vocabulary = base['questionRevisionIds']
        structured = example(spec['paths'][PUBLICATIONS + '/structured']['post'], 'Direct text')
        grammar = structured['sections'][0]
        grammar.update(title='Grammar', questionRevisionIds=[grammar_a, grammar_b])
        grammar['cases'][0]['questionRevisionIds'] = [grammar_a, grammar_b]
        grammar['cases'][0]['source']['text'] = GRAMMAR_CASE
        structured.update(revisionId=str(uuid.uuid4()), baseRevisionId=base['quizRevisionId'])
        structured['sections'].append({'title': 'Vocabulary', 'questionRevisionIds': [vocabulary], 'cases': []})
        saved = local.api('POST', path + '/structured', structured, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    return author, quiz, base, saved['revisionId']


def launch_policy(quiz, author, revision):
    output = local.docker('exec', local.APP, 'java', '-Dloader.path=/q1079/', '-Dloader.main=SectionStartLocal',
                          '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                          quiz, author['id'], author['username'], revision)
    prefix = 'SECTION_START_POLICY '
    reference = local.single([line.removeprefix(prefix) for line in output.splitlines() if line.startswith(prefix)],
                             'section start policy')
    local.require(reference is not None, 'The local policy publisher did not return a committed policy.')
    return str(uuid.UUID(reference))


def run(root, jar, catalog, specs, *, apply_configuration=configure, runner=None):
    author, quiz, base, revision = publish_fixture(root, catalog, specs['quizzes'])
    policy = launch_policy(quiz, author, revision)
    prefix = 'quizmaker.attempts.sectioned-start.'
    apply_configuration(root, jar, catalog, {
        prefix + 'enabled': True,
        prefix + 'quiz-id': quiz,
        prefix + 'flat-revision-id': base['quizRevisionId'],
        prefix + 'publication-version': base['publicationVersion'],
        prefix + 'structured-revision-id': revision,
        prefix + 'section-policy-id': policy,
    })
    spec = read_contract(root)['attempts-v2']
    operation = spec['paths'][START]['post']
    local.require(operation['operationId'] == 'startPublicPracticeAttempt'
                  and 'sectionProgressUrl' in spec['components']['schemas']['PublicPracticeStartAcknowledgement']['properties'],
                  'The running contract must expose the section start link.')
    start = example(operation)
    start.update(quizRevisionId=revision, publicationVersion=base['publicationVersion'])
    next_item = example(spec['paths'][NEXT]['post'], 'firstSectionItem')
    operations = (
        ('Answer', '/responses', 'acceptAttemptResponse', None),
        ('Close', '/sections/{sectionId}/submit', 'submitAttemptSection', None),
        ('Continue', '/sections/continue', 'continueAttemptSection', None),
        ('Finish', '/submit', 'submitAttempt', 'Last section'),
    )
    examples = {}
    for name, suffix, operation_id, variant in operations:
        command = spec['paths'][ATTEMPT + suffix]['post']
        local.require(command['operationId'] == operation_id, f'Unexpected {name} operation in live OpenAPI.')
        body = example(command, variant) if variant else example(command)
        if name == 'Answer':
            schemas = spec['components']['schemas']
            gap_schema = schemas['ConfirmedResponse']['discriminator']['mapping'].get('FILL_GAP')
            problem = command['responses']['422']['content']['application/problem+json']['schema']
            local.require(gap_schema == '#/components/schemas/ConfirmedGapAnswers'
                          and problem['$ref'] == '#/components/schemas/ResponseAcceptanceProblem'
                          and 'ANSWERS' in schemas['InvalidParticipantResponseField']['properties']['field']['enum'],
                          'Expected the live gap answer and field diagnostic schemas.')
            body['response'] = {'type': 'FILL_GAP', 'answers': [{'gapId': 1, 'answer': GAP_ANSWER}]}
        examples[f'q1079{name}Example'] = json.dumps(body)
    response = spec['paths'][ATTEMPT]['get']
    schema = spec['components']['schemas']['ParticipantResultView']['properties']
    local.require(response['operationId'] == 'readParticipantAttempt' and 'totalScore' in schema
                  and 'Prepared sectioned practice exposes the authorized total' in response['description'],
                  'Expected the prepared section result contract of the verified JAR.')
    (runner or run_collection)(root, {
        'baseUrl': local.BASE_URL, 'q1079Quiz': quiz, 'q1079Revision': revision,
        'q1079Username': author['username'], 'q1079Password': author['password'],
        'q1079Start': json.dumps(start), 'q1079Changed': json.dumps({**start, 'publicationVersion': start['publicationVersion'] + 1}),
        'q1079NextExample': json.dumps(next_item),
        'q1079StartKey': str(uuid.uuid4()), 'q1079DeliveryKey': str(uuid.uuid4()),
        'q1079FirstPrompt': PROMPTS[0], 'q1079FuturePrompt': PROMPTS[2], 'q1079Case': GRAMMAR_CASE,
        **examples,
        **{f'q1079{name}Key': str(uuid.uuid4())
           for name in ('Answer', 'Close', 'Continue', 'Vocabulary', 'Cancel', 'Finish')},
    })
    check_committed_journey(catalog, revision)


def run_collection(root, values):
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable section start fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()],
    })
    execute(['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
             str(local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'), '--folder', FOLDER,
             '--environment', str(root / 'runner.private.json'), '--ignore-redirects', '--delay-request', '500',
             '--reporter-cli-no-console'], root / 'postman.log')


def check_committed_journey(catalog, revision):
    key = local.identifier(revision)
    rows = query(catalog, f"""
        SELECT f.section_count, f.case_count,
               TIMESTAMPDIFF(SECOND, st.starts_at, st.deadline),
               (SELECT COUNT(*) FROM attempt_command_receipt r
                WHERE r.attempt_id=b.attempt_id AND r.operation='START' AND r.status='COMMITTED'),
               (SELECT COUNT(*) FROM attempt_trace_event e
                WHERE e.attempt_id=b.attempt_id AND e.event_type='QUESTION_DELIVERED'),
               (SELECT COUNT(*) FROM attempt_accepted_response a WHERE a.attempt_id=b.attempt_id),
               g.earned_points, g.possible_points,
               (SELECT COUNT(*) FROM attempt_result_notification_event e WHERE e.target_id=g.id)
        FROM attempt_section_start_binding b
        JOIN attempt_trace_stream t ON t.attempt_id=b.attempt_id
        JOIN attempt_form_structure f ON f.form_id=t.form_id AND f.revision_id=b.revision_id
        JOIN attempt_form_section first_section ON first_section.form_id=f.form_id AND first_section.ordinal_slot=0
        JOIN attempt_section_timing st ON st.attempt_id=b.attempt_id AND st.section_id=first_section.section_id
        JOIN attempt_submission s ON s.attempt_id=b.attempt_id
        JOIN attempt_finalization_intent i ON i.submission_id=s.id AND i.attempt_id=b.attempt_id
        JOIN attempt_automatic_result g ON g.submission_id=s.id AND g.attempt_id=b.attempt_id
        JOIN attempt_result_release p ON p.result_id=g.id
        WHERE b.revision_id={key};
    """)
    local.require(rows == ['2\t1\t600\t1\t2\t1\t1\t3\t1'],
                  'Unexpected committed section start, delivery, answer, result or release evidence.')
    print('Observed one start, one accepted answer, one submission and one released 1/3 result.')


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    original = json.loads(state.read_text())
    catalog = original['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected section start catalog.')
    configured, owner = runtime()
    local.require(owner == catalog or (not owner and configured == str(CONFIG)),
                  'Another fixture owns the stack. Keep this run for recovery.')
    if owner:
        switch_app(root)
    local.require(runtime() == (str(CONFIG), '')
                  and local.docker('inspect', '--format', '{{.Image}}', local.APP) == original['originalImage'],
                  'The original localhost app was not restored.')
    schema = f"SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{catalog}'"
    grant = (f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE TABLE_SCHEMA='{catalog}' "
             "AND GRANTEE=CONCAT(QUOTE('quizmaker'), '@', QUOTE('%')) LIMIT 1")
    if database(grant):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(schema):
        database(f"DROP DATABASE `{catalog}`;")
    local.require(not database(schema) and not database(grant), 'The disposable catalog or grant still exists.')
    for name in ('runtime.json', 'overlay.json', 'runner.private.json', 'users.private.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        shutil.rmtree(root / name, ignore_errors=True)
    print('Restored the original localhost app and removed this run’s catalog and private settings.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit(f'Usage: section_start.py contract|run|cleanup /private/tmp/{PREFIX}...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #1079 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        try:
            scenario = sys.argv[1] == 'run'
            jar, catalog = prepare(root, with_policy_fixture=scenario)
            specs = read_contract(root)
            if scenario:
                run(root, jar, catalog, specs)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
