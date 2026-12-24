"""Run assigned scenario coverage against the verified backend on localhost."""
import copy
from datetime import datetime, timedelta, timezone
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
from urllib.error import HTTPError
from urllib.request import Request

from formal_assignment import CONFIG, FIXTURES, example, execute, local, switch_app
from scenario_authoring import PUBLICATIONS, SCENARIOS


LABEL = 'quizmaker.assigned-scenario-fixture'
PREFIX = 'quizmaker-1075-postman-'
CATALOG = re.compile(r'quizmaker_1075_[a-f0-9]{12}')
FOLDER = '55 Assigned scenario start'
REPORT_UUID = re.compile(r'(?i)\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b')


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected assigned scenario catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def label(name):
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + name + '"}}', local.APP)


def prepare(root, attempt_flags=('ASSIGNED_SCENARIO_START_ENABLED', 'BRANCH_PARTICIPANT_ENABLED',
                                 'SCENARIO_INSPECTION_ENABLED')):
    local.check_target()
    local.require(label('com.docker.compose.project.config_files') == str(CONFIG) and not label(LABEL),
                  'Another fixture owns the localhost app.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_1075_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})
    classes = root / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(FIXTURES / 'AssignedScenarioLocal.java')],
            root / 'compile.log')
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    flags = ['QUIZMAKER_ASSIGNMENTS_DRAFTS_ENABLED', 'QUIZMAKER_ASSIGNMENTS_PUBLICATION_ENABLED']
    flags.extend('QUIZMAKER_ATTEMPTS_' + flag for flag in (*attempt_flags, 'PARTICIPANT_VIEW_ENABLED',
                                                        'RESPONSE_ACCEPTANCE_ENABLED', 'SUBMISSION_ENABLED'))
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'entrypoint': ['java', '-Dloader.path=/q1075/', '-Dloader.main=AssignedScenarioLocal',
                       '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                       '--spring.config.additional-location=file:/app/config/application-local.properties'],
        'environment': {**dict.fromkeys(flags, 'true'),
                        'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                        '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q1075:ro'],
    }}})
    switch_app(root, overlay)
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The localhost application JAR differs from the verified build.')
    (root / 'jar.sha256').write_text(digest + '\n')
    return catalog


def contract(root):
    specs = {}
    endpoints = {'discovery': '/api/v1/api-summary', 'auth': '/v3/api-docs/auth', 'assignments': '/v3/api-docs/assignments',
                 'attempts-v2': '/v3/api-docs/attempts-v2', 'quizzes': '/v3/api-docs/quizzes'}
    for name, route in endpoints.items():
        specs[name] = local.api('GET', route)
        local.save_private(root / (name + '.json'), specs[name])
    return specs


def seed(root, catalog, spec):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] in ('author_a', 'author_b', 'reader'):
            local.seed_user(persona, state)
    author, learner, outsider = (state['users'][name] for name in ('author_a', 'reader', 'author_b'))
    for name, account, grants in [('scenario-author', author, ('ASSIGNMENT_CREATE', 'ASSIGNMENT_PUBLISH')),
                                  ('scenario-learner', learner, ('ATTEMPT_CREATE', 'ATTEMPT_READ')),
                                  ('scenario-outsider', outsider, ('ATTEMPT_CREATE', 'ATTEMPT_READ'))]:
        quoted_grants = ','.join(map(local.text_literal, grants))
        role_name = local.text_literal(name)
        database(f"""
            INSERT INTO roles(role_name,is_default) VALUES ({role_name},FALSE);
            SET @role=LAST_INSERT_ID();
            INSERT INTO role_permissions(role_id,permission_id)
                SELECT @role,permission_id FROM permissions WHERE permission_name IN ({quoted_grants});
            INSERT INTO user_roles(user_id,role_id) VALUES ({local.identifier(account['id'])},@role);
            """, catalog)

    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    template = next(question for question in group['questions'] if question['request']['type'] == 'TRUE_FALSE')
    group['quiz']['title'] = 'Assigned network diagnostics ' + catalog.removeprefix('quizmaker_1075_')
    group['questions'] = []
    for index, prompt in enumerate(('DNS resolves names', 'Check the DNS cache', 'Check the router settings')):
        question = copy.deepcopy(template)
        question['key'] = f'assigned-scenario-{index}'
        question['request'].update(questionText=prompt, content={'answer': True})
        group['questions'].append(question)
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
        saved = state['sets'][group['key']]
        quiz = saved['id']
        flat = example(spec['paths'][PUBLICATIONS]['post'])
        flat.update(commandId=str(uuid.uuid4()), questionOrder=list(saved['questions'].values()))
        base = local.api('POST', PUBLICATIONS.format(quizId=quiz), flat, token)
        scenario = example(spec['paths'][SCENARIOS]['post'])
        scenario.update(commandId=str(uuid.uuid4()), baseRevisionId=base['quizRevisionId'],
                        expectedPublicationVersion=base['publicationVersion'])
        for node, revision in zip(scenario['nodes'], base['questionRevisionIds'], strict=True):
            node.update(id=str(uuid.uuid4()), type='ITEM', questionRevisionId=revision)
        first, dns, router = [node['id'] for node in scenario['nodes']]
        scenario['entryNodeId'] = first
        for edge, destination in zip(scenario['edges'], (dns, router), strict=True):
            edge.update(id=str(uuid.uuid4()), **{'from': first}, to=destination)
        terminal = str(uuid.uuid4())
        scenario['nodes'].append({'id': terminal, 'type': 'TERMINAL'})
        scenario['edges'].extend({'id': str(uuid.uuid4()), 'from': origin, 'to': terminal} for origin in (dns, router))
        revision = local.api('POST', SCENARIOS.format(quizId=quiz), scenario, token)['revisionId']
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    assignment, roster = str(uuid.uuid4()), str(uuid.uuid4())
    keys = ','.join(map(local.identifier, (assignment, author['id'], revision, learner['id'], roster)))
    database(f"""
        CREATE TABLE IF NOT EXISTS fixture_scenario_scope (assignment_id BINARY(16) PRIMARY KEY, author_id BINARY(16) NOT NULL,
            revision_id BINARY(16) NOT NULL, member_id BINARY(16) NOT NULL, roster_id BINARY(16) NOT NULL);
        INSERT INTO fixture_scenario_scope VALUES ({keys});
        CREATE TABLE IF NOT EXISTS fixture_scenario_history_grant (assignment_id BINARY(16) PRIMARY KEY, actor_id BINARY(16) NOT NULL);
        INSERT INTO fixture_scenario_history_grant VALUES ({local.identifier(assignment)}, {local.identifier(author['id'])});
        """, catalog)
    deadline = (datetime.now(timezone.utc).replace(microsecond=0) + timedelta(hours=1)).isoformat().replace('+00:00', 'Z')
    start_key = str(uuid.uuid4())
    values = {'baseUrl': local.BASE_URL, 'q1075Assignment': assignment, 'q1075Revision': revision, 'q1075Quiz': quiz,
              'q1075EntryNode': first, 'q1075DnsNode': dns, 'q1075RouterNode': router,
              'q1075StartKey': start_key,
              'q1075Roster': roster, 'q1075Member': learner['id'], 'q1075Deadline': deadline}
    for prefix, account in [('q1075Teacher', author), ('q1075Learner', learner), ('q1075Outsider', outsider)]:
        values.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable assigned scenario fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()]})
    return assignment, author, learner, start_key, deadline, revision


def post_command(path, body, token, key=None):
    request = Request(local.BASE_URL + path, method='POST',
                      headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json',
                               'Idempotency-Key': key or str(uuid.uuid4())}, data=json.dumps(body).encode())
    with local.HTTP.open(request, timeout=30) as response:
        local.require(response.status == 200, 'Expected an acknowledged fixture command.')
        return json.load(response)


def prepare_answered_attempt(catalog, specs, teacher, learner, revision, deadline):
    assignment, roster = str(uuid.uuid4()), str(uuid.uuid4())
    keys = ','.join(map(local.identifier, (assignment, teacher['id'], revision, learner['id'], roster)))
    database(f'INSERT INTO fixture_scenario_scope VALUES ({keys});', catalog)
    assignments = specs['assignments']['paths']
    attempts = specs['attempts-v2']['paths']
    draft = example(assignments['/api/v1/assignments/drafts']['post'], 'Assigned scenario')
    draft.update(assignmentId=assignment, commandId=str(uuid.uuid4()))
    draft['configuration'].update(quizRevisionId=revision)
    draft['configuration']['audience'].update(sourceVersionId=roster, memberIds=[learner['id']])
    draft['configuration']['availability'] = {'closesAt': deadline}
    teacher_token = local.login(teacher)
    try:
        saved = local.api('POST', '/api/v1/assignments/drafts', draft, teacher_token, 201)
        publish = example(assignments['/api/v1/assignments/{assignmentId}/publish']['post'])
        publication = post_command(f'/api/v1/assignments/{assignment}/publish',
                                   {**publish, 'expectedVersion': saved['version']}, teacher_token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=teacher_token, expected=204)

    learner_token = local.login(learner)
    try:
        reference = example(attempts['/api/v2/attempts/assignments/{assignmentId}']['post'])
        reference.update(publicationId=publication['publicationId'], publicationNumber=publication['publicationNumber'])
        attempt = post_command(f'/api/v2/attempts/assignments/{assignment}', reference, learner_token)
        path = '/api/v2/attempts/' + attempt['attemptId']
        view = local.api('GET', path, token=learner_token)
        answer = example(attempts['/api/v2/attempts/{attemptId}/responses']['post'])
        answer.update(formItemId=view['branchProgress']['currentFormItemId'], expectedStateVersion=attempt['stateVersion'],
                      response={'type': 'TRUE_FALSE', 'answer': True})
        receipt = post_command(path + '/responses', answer, learner_token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=learner_token, expected=204)

    command = example(attempts['/api/v2/attempts/{attemptId}/branch-progress/next']['post'])
    command.update(expectedFormVersion=view['branchProgress']['formVersion'], expectedStateVersion=receipt['stateVersion'])
    return assignment, attempt['attemptId'], command


def prepare_retained_media(root, catalog, specs, teacher, learner, source, deadline):
    revision = str(uuid.uuid4())
    overlay = root / 'overlay.json'
    configuration = json.loads(overlay.read_text())
    environment = configuration['services']['app']['environment']
    local.require(label(LABEL) == catalog, 'The disposable fixture must own the localhost app.')
    settings = {'QUIZMAKER_FIXTURE_RETAINED_SCENARIO_ENABLED': 'true',
                'QUIZMAKER_FIXTURE_RETAINED_SCENARIO_SOURCE': source,
                'QUIZMAKER_FIXTURE_RETAINED_SCENARIO_REVISION': revision}
    environment.update(settings)
    local.save_private(overlay, configuration)
    switch_app(root, overlay)
    for key in settings:
        del environment[key]
    local.save_private(overlay, configuration)

    _, attempt, command = prepare_answered_attempt(catalog, specs, teacher, learner, revision, deadline)
    runner = root / 'runner.private.json'
    data = json.loads(runner.read_text())
    values = {'q670RetainedAttempt': attempt, 'q670RetainedKey': str(uuid.uuid4()),
              'q670RetainedAdvance': json.dumps(command)}
    data['values'].extend({'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items())
    local.save_private(runner, data)
    return attempt


def check_retained_media(catalog, attempt):
    attempt_id = local.identifier(attempt)
    rows = database(f"""
        SELECT p.form_version,
               (SELECT COUNT(*) FROM attempt_form_item i WHERE i.form_id=p.form_id),
               (SELECT COUNT(*) FROM attempt_branch_decision d WHERE d.form_id=p.form_id),
               (SELECT COUNT(*) FROM attempt_accepted_response r WHERE r.attempt_id=p.attempt_id)
        FROM attempt_branch_path p WHERE p.attempt_id={attempt_id};
        """, catalog)
    local.require(rows == ['1\t1\t1\t1'], 'The unsupported transition must retain just the entry decision, item and answer.')
    print('The unsupported-media retry left the original form version, delivery, decision and accepted answer intact.')


def check(catalog, assignment):
    assignment_id = local.identifier(assignment)
    rows = database(f"""
        SELECT COUNT(*), COUNT(scenario_participant_id), COUNT(path.form_id), COUNT(sub.id),
               (SELECT COUNT(*) FROM attempt_command_receipt WHERE context_id={assignment_id} AND operation='START'),
               (SELECT COUNT(*) FROM attempt_form_item window_item WHERE window_item.form_id=path.form_id),
               (SELECT COUNT(*) FROM attempt_branch_decision decision WHERE decision.form_id=path.form_id)
        FROM attempt_assignment_start_binding b
        JOIN attempt_branch_path path ON path.attempt_id=b.attempt_id
        LEFT JOIN attempt_submission sub ON sub.attempt_id=b.attempt_id
        WHERE b.assignment_id={assignment_id}
        GROUP BY path.form_id;
        """, catalog)
    local.require(rows == ['1\t1\t1\t1\t1\t2\t3'],
                  'Expected one start and submission, two delivered items and three branch decisions.')
    print('Observed one durable start and submission, two delivered items and three branch decisions.')


def read_inspection(teacher, attempt):
    token = local.login(teacher)
    try:
        return local.api('GET', f'/api/v2/attempts/{attempt}/branch-history', token=token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)


def verify_active_restart(root, catalog, specs, teacher, learner, revision, deadline):
    assignment, attempt, original = prepare_answered_attempt(catalog, specs, teacher, learner, revision, deadline)
    path = '/api/v2/attempts/' + attempt
    advance_path = path + '/branch-progress/next'
    key = str(uuid.uuid4())
    token = local.login(learner)
    try:
        appended = post_command(advance_path, original, token, key)
        local.require(appended['outcome'] == 'APPENDED' and appended['formVersion'] == 2,
                      'Expected a committed append before restarting.')
        before = local.api('GET', path, token=token)
        local.require(before['execution'] == 'IN_PROGRESS' and before['branchProgress']['currentFormItemId'] == appended['formItemId'],
                      'Expected the appended item on the active attempt.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    local.require(label(LABEL) == catalog, 'The disposable fixture must own the localhost app.')
    previous_container = local.docker('inspect', '--format', '{{.Id}}', local.APP)
    switch_app(root, root / 'overlay.json', force_recreate=True)
    local.require(label(LABEL) == catalog and local.docker('inspect', '--format', '{{.Id}}', local.APP) != previous_container,
                  'Expected a new application container on the same disposable catalog.')

    token = local.login(learner)
    try:
        replay = post_command(advance_path, original, token, key)
        local.require(replay == appended, 'The exact advance replay must recover the original acknowledgement.')
        resumed = local.api('GET', path, token=token)
        local.require(resumed['branchProgress'] == before['branchProgress'] and resumed['items'] == before['items']
                      and resumed['stateVersion'] == before['stateVersion'] and resumed['execution'] == 'IN_PROGRESS',
                      'Expected the same active form and delivered order after restart.')
        answer = {'formItemId': replay['formItemId'], 'expectedStateVersion': resumed['stateVersion'],
                  'response': {'type': 'TRUE_FALSE', 'answer': True}}
        accepted = post_command(path + '/responses', answer, token)
        next_step = {'expectedFormVersion': replay['formVersion'], 'expectedStateVersion': accepted['stateVersion']}
        terminal = post_command(advance_path, next_step, token)
        local.require(terminal['outcome'] == 'TERMINAL_READY', 'The recovered attempt must reach its terminal.')
        submitted = post_command(path + '/submit', {'expectedStateVersion': accepted['stateVersion'],
                                                     'completionConfirmed': True}, token)
        local.require(submitted['execution'] == 'SUBMITTED', 'Expected the recovered attempt to complete.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    check(catalog, assignment)
    print('Recreated the application after APPENDED; the original advance replayed and the same attempt continued to submission.')


def run_collection(root):
    command = ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
               str(local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'), '--folder', FOLDER,
               '--environment', str(root / 'runner.private.json'), '--ignore-redirects', '--reporter-cli-no-console']
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=240)
    (root / 'postman.log').write_text(REPORT_UUID.sub('[redacted-id]', result.stdout))
    result.check_returncode()


def verify_restart(root, catalog, assignment, teacher, learner, key, deadline):
    rows = database(f"""
        SELECT BIN_TO_UUID(b.attempt_id), BIN_TO_UUID(v.id), v.version
        FROM attempt_assignment_start_binding b
        JOIN assignment_versions v ON v.id=b.assignment_version_id AND v.assignment_id=b.assignment_id
        WHERE b.assignment_id={local.identifier(assignment)};
        """, catalog)
    local.require(len(rows) == 1, 'Expected the original attempt and publication before restart.')
    attempt, publication, number = rows[0].split('\t')
    before = read_inspection(teacher, attempt)
    local.require(label(LABEL) == catalog, 'The disposable fixture must own the localhost app.')
    overlay = root / 'overlay.json'
    configuration = json.loads(overlay.read_text())
    configuration['services']['app']['environment']['QUIZMAKER_ATTEMPTS_BRANCH_PARTICIPANT_ENABLED'] = 'false'
    local.save_private(overlay, configuration)
    switch_app(root, overlay)
    token = local.login(learner)
    try:
        request = Request(local.BASE_URL + f'/api/v2/attempts/assignments/{assignment}', method='POST',
                          headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json',
                                   'Idempotency-Key': key},
                          data=json.dumps({'publicationId': publication, 'publicationNumber': int(number)}).encode())
        with local.HTTP.open(request, timeout=30) as response:
            local.require(response.status == 200, 'The original start did not replay after restart.')
            result = json.load(response)
        local.require(result['replayed'] and result['attemptId'] == attempt and result['deadline'] == deadline,
                      'Restart did not recover the original attempt and deadline.')
        request.add_header('Idempotency-Key', str(uuid.uuid4()))
        try:
            with local.HTTP.open(request, timeout=30) as response:
                raise RuntimeError(f'Expected a start pause, got HTTP {response.status}.')
        except HTTPError as rejected:
            with rejected:
                local.require(rejected.code == 503 and rejected.headers.get('Retry-After') == '900'
                              and rejected.headers.get_content_type() == 'application/problem+json',
                              'Expected the documented start pause with Retry-After.')
                local.require(json.load(rejected)['code'] == 'TARGET_EXECUTION_TEMPORARILY_PAUSED',
                              'Expected the documented pause code for the fresh start.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    check(catalog, assignment)
    after = read_inspection(teacher, attempt)
    local.require(before == after and after['progress'] == 'SUBMITTED',
                  'The protected inspection did not recover the committed route after restart.')
    audit = database(f"""
        SELECT SUM(f.resource_type='MATERIAL'), SUM(f.resource_type='ATTEMPT')
        FROM execution_audit_fact f JOIN execution_audit_delivery d ON d.fact_id=f.fact_id
        JOIN attempt_assignment_start_binding b ON b.assignment_id={local.identifier(assignment)}
        JOIN assignment_versions v ON v.id=b.assignment_version_id AND v.assignment_id=b.assignment_id
        WHERE f.operation='PROTECTED_INVESTIGATION'
          AND ((f.resource_type='MATERIAL' AND f.resource_id=v.quiz_revision_id)
               OR (f.resource_type='ATTEMPT' AND f.resource_id=b.attempt_id));
        """, catalog)
    local.require(audit == ['1\t5'], 'Expected one durable audit fact per authorized graph and history read.')
    print('Protected inspection recovered the identical submitted route after restart. Observed six durable audit facts and deliveries.')
    print('After restart with branch progress disabled, exact replay recovered the attempt and deadline, '
          'and the new key received the documented pause.')


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    catalog = json.loads(state.read_text())['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected assigned scenario catalog.')
    owner = label(LABEL)
    local.require(owner == catalog or not owner and label('com.docker.compose.project.config_files') == str(CONFIG),
                  'Another fixture owns the localhost app. Keep this run for recovery.')
    if owner == catalog:
        switch_app(root)
        local.require(not label(LABEL), 'The previous localhost app was not restored.')
    schema = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
    grant = f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE TABLE_SCHEMA='{catalog}' LIMIT 1;"
    if database(grant):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(schema):
        database(f"DROP DATABASE `{catalog}`;")
    local.require(not database(schema) and not database(grant), 'The owned catalog or grant still exists.')
    for name in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        if (root / name).is_dir():
            shutil.rmtree(root / name)
    print('Restored the localhost app and removed the disposable catalog, grant and private fixture files.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit('Usage: assigned_scenario.py contract|run|cleanup /private/tmp/quizmaker-1075-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #1075 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying it.')
        try:
            catalog = prepare(root)
            specs = contract(root)
            if sys.argv[1] == 'run':
                assignment, teacher, learner, key, deadline, revision = seed(root, catalog, specs['quizzes'])
                retained = prepare_retained_media(root, catalog, specs, teacher, learner, revision, deadline)
                run_collection(root)
                check(catalog, assignment)
                check_retained_media(catalog, retained)
                verify_active_restart(root, catalog, specs, teacher, learner, revision, deadline)
                verify_restart(root, catalog, assignment, teacher, learner, key, deadline)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
