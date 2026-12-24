"""Manage disposable localhost fixtures for practice feedback and public practice."""

import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.error import HTTPError
from urllib.request import Request
import uuid
import zipfile

FIXTURES = Path(__file__).resolve().parent
sys.path.insert(0, str(FIXTURES.parents[1] / 'tools'))
import local_api_fixtures as local

if __name__ == '__main__':
    if len(sys.argv) != 3 or sys.argv[1] not in ('prepare', 'seed', 'check', 'cleanup'):
        raise SystemExit('Usage: practice_feedback.py prepare|seed|check|cleanup /private/tmp/quizmaker-{605,609}-...')
    ROOT = Path(sys.argv[2]).resolve()
    fixture_name = re.fullmatch(r'quizmaker-(605|609)-[A-Za-z0-9_-]+', ROOT.name)
    if ROOT.parent != Path('/private/tmp') or not fixture_name or not ROOT.is_dir():
        raise SystemExit('Select a private scratch directory under /private/tmp with a quizmaker-605- or quizmaker-609- prefix.')
    ISSUE = fixture_name[1]
    PUBLIC_PRACTICE = ISSUE == '609'
    CATALOG_PATTERN = rf'quizmaker{ISSUE}[a-f0-9]{{12}}'
    if ROOT.stat().st_mode & 0o077:
        raise SystemExit('Use a scratch directory with mode 700.')
COMPOSE = ['docker', 'compose', '--env-file', str(local.ROOT / 'server/local/.env'),
           '-f', str(local.ROOT / 'server/local/compose.yaml')]
if __name__ == '__main__':
    STATE = ROOT / 'runtime.json'


def execute(args, log):
    with (ROOT / log).open('w') as stream:
        subprocess.run(args, check=True, stdout=stream, stderr=subprocess.STDOUT, timeout=240)


def database(sql, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        if not re.fullmatch(CATALOG_PATTERN, catalog):
            raise RuntimeError('Unexpected temporary catalog.')
        args += ['--database', catalog]
    output = local.docker(*args, stdin=sql)
    return output.splitlines() if output else []


def wait_for_loopback():
    for _ in range(20):
        try:
            local.check_target()
            return
        except (RuntimeError, OSError):
            time.sleep(1)
    local.check_target()


def prepare():
    local.check_target()
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Build and verify one backend jar first.')
    artifact = jars[0]
    if STATE.exists():
        raise RuntimeError('Clean up and restore the preceding fixture first.')
    mounts = [f'{artifact}:/app/app.jar:ro']
    classes = ROOT / 'classes'
    classes.mkdir(exist_ok=True)
    with zipfile.ZipFile(artifact) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, ROOT)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{ROOT}/BOOT-INF/classes:{ROOT}/BOOT-INF/lib/*', str(FIXTURES / 'PracticeFeedbackFixture.java')], 'compile.log')
    mounts.append(f'{classes}:/q605:ro')
    catalog = f'quizmaker{ISSUE}' + uuid.uuid4().hex[:12]
    local.save_private(STATE, {'catalog': catalog})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = {'services': {'app': {
        'environment': {
            'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
            'QUIZMAKER_ATTEMPTS_PARTICIPANT_VIEW_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_RESPONSE_ACCEPTANCE_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_RESPONSE_BATCH_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_PRACTICE_FEEDBACK_ENABLED': 'true'},
        'volumes': mounts}}}
    if PUBLIC_PRACTICE:
        overlay['services']['app']['environment'].update({
            'QUIZMAKER_ATTEMPTS_FLAT_DELIVERY_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_SUBMISSION_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_PRACTICE_FLOW_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_PRACTICE_START_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_BATCH_SIZE': '4',
            'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_POLL_DELAY': 'PT1S'})
    path = ROOT / 'overlay.json'
    path.write_text(json.dumps(overlay))
    execute(COMPOSE + ['-f', str(path), 'up', '-d', '--no-deps', '--no-build', '--wait', '--wait-timeout', '180', 'app'],
            'start.log')
    execute(COMPOSE + ['restart', 'gateway'], 'gateway.log')
    wait_for_loopback()
    with artifact.open('rb') as content:
        sha = hashlib.file_digest(content, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == sha,
                  'Local application jar differs from the verified build.')
    print('Verified jar loaded by disposable localhost runtime.')


def seed():
    local.check_target()
    catalog = json.loads(STATE.read_text())['catalog']
    summary = local.api('GET', '/api/v1/api-summary')
    paths = local.api('GET', '/v3/api-docs/attempts-v2')['paths']
    local.require(any(group['specUrl'] == '/v3/api-docs/attempts-v2' for group in summary['groups'])
                  and paths['/api/v2/attempts/{attemptId}/hints']['post']['operationId'] == 'requestPracticeHint',
                  'The practice hint contract must be available.')
    if PUBLIC_PRACTICE:
        local.require(paths['/api/v2/attempts/quizzes/{quizId}']['post']['operationId'] == 'startPublicPracticeAttempt',
                      'The public practice start contract must be available.')
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = ROOT / 'users.private.json'
    personas, sets = local.load_definitions()
    state = local.load_state(personas)
    local.seed_user(next(p for p in personas if p['key'] == 'author_a'), state)
    owner = state['users']['author_a']
    group = next(s for s in sets if s['key'] == 'java-basics')
    group['quiz']['title'] = 'Local practice ' + str(uuid.uuid4())
    by_type = {q['request']['type']: q['request'] for q in group['questions']}
    binary = by_type['TRUE_FALSE']
    for kind in ('MCQ_SINGLE', 'MCQ_MULTI'):
        for option in by_type[kind]['content']['options']:
            if option.get('correct') is False:
                del option['correct']
    # Display the steps backwards while preserving the original explicit solution.
    by_type['ORDERING']['content']['items'].reverse()
    group['questions'] = [
        {'key': 'capital', 'request': {**binary, 'questionText': 'Paris is the capital of France.',
            'hint': 'The city is on the Seine.', 'explanation': 'Paris is the capital of France.'}},
        {'key': 'string', 'request': binary},
        {'key': 'number', 'request': {**binary, 'questionText': 'Two is an even number.',
            'explanation': 'Two is divisible by two.'}},
        {'key': 'runtime', 'request': by_type['MCQ_SINGLE']},
        {'key': 'primitives', 'request': by_type['MCQ_MULTI']},
        {'key': 'lifecycle', 'request': by_type['ORDERING']}]
    token = local.login(owner)
    try:
        local.seed_set(group, state, token)
        fixture = state['sets'][group['key']]
        quiz = fixture['id']
        body = {'commandId': str(uuid.uuid4()), 'expectedPublicationVersion': 0,
                'questionOrder': list(fixture['questions'].values())}
        publication = local.api('POST', f'/api/v1/quizzes/{quiz}/publications', body, token)
        if PUBLIC_PRACTICE:
            check_unbound_start(quiz, publication, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    values = {'baseUrl': local.BASE_URL, 'practiceOwner': owner['username'], 'practicePassword': owner['password']}
    output = local.docker('exec', local.APP, 'java', '-Dloader.path=/q605/', '-Dloader.main=PracticeFeedbackFixture',
                          '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                          catalog, quiz, publication['quizRevisionId'], str(publication['publicationVersion']), owner['username'],
                          *(['public'] if PUBLIC_PRACTICE else []))
    if PUBLIC_PRACTICE:
        local.require(output.splitlines().count('Q609_BOUND') == 1, 'Published practice bindings were not prepared.')
        values.update(practiceQuiz=quiz, practiceRevision=publication['quizRevisionId'],
                      practicePublication=publication['publicationVersion'])
    else:
        attempt = local.single([line.split()[1] for line in output.splitlines() if line.startswith('Q605_ATTEMPT ')],
                               'internal attempt start')
        values['practiceAttempt'] = str(uuid.UUID(attempt))
    local.save_private(ROOT / 'runner.private.json', {'name': f'Private #{ISSUE} loopback fixture',
                       'values': [{'key': key, 'value': value, 'enabled': True} for key, value in values.items()],
                       '_postman_variable_scope': 'environment'})
    print('Published a fresh synthetic practice quiz.' if PUBLIC_PRACTICE else 'Prepared a new personal practice attempt.')


def check_unbound_start(quiz, publication, token):
    body = {field: publication[field] for field in ('quizRevisionId', 'publicationVersion')}
    request = Request(f'{local.BASE_URL}/api/v2/attempts/quizzes/{quiz}', method='POST',
                      data=json.dumps(body).encode(), headers={'Content-Type': 'application/json',
                          'Authorization': f'Bearer {token}', 'Idempotency-Key': str(uuid.uuid4())})
    try:
        response = local.HTTP.open(request, timeout=30)
    except HTTPError as error:
        response = error
    with response:
        problem = json.load(response)
        local.require(response.status == 503 and problem.get('code') == 'START_CONTRACT_UNAVAILABLE',
                      'Expected a bounded unavailable contract problem for the unprepared publication.')
    print('The public start requires prepared question contracts (503 START_CONTRACT_UNAVAILABLE).')


def counts(catalog):
    if PUBLIC_PRACTICE:
        return database("""
            SELECT (SELECT COUNT(*) FROM attempt_start_binding WHERE public_practice=TRUE),
                   (SELECT COUNT(*) FROM attempt_trace_event WHERE event_type='HINT_REQUESTED'),
                   (SELECT COUNT(*) FROM attempt_accepted_response),
                   (SELECT COUNT(*) FROM attempt_practice_feedback),
                   (SELECT COUNT(*) FROM attempt_submission),
                   (SELECT COUNT(*) FROM attempt_automatic_result),
                   (SELECT COUNT(*) FROM attempt_result_release),
                   (SELECT COUNT(*) FROM attempt_result_notification_event),
                   (SELECT COUNT(*) FROM attempts);
            """, catalog)
    return database("""
        SELECT (SELECT COUNT(*) FROM attempt_trace_event WHERE event_type='HINT_REQUESTED'),
               (SELECT COUNT(*) FROM attempt_accepted_response),
               (SELECT COUNT(*) FROM attempt_practice_feedback),
               (SELECT COUNT(*) FROM attempt_submission);
        """, catalog)


def check(baseline=None):
    catalog = json.loads(STATE.read_text())['catalog']
    expected = ['1\t1\t2\t2\t1\t1\t1\t1\t0'] if PUBLIC_PRACTICE else ['1\t6\t6\t0']
    if baseline is not None:
        from suite_runtime import expected_totals
        expected = expected_totals(baseline, expected)
    local.require(counts(catalog) == expected, 'Unexpected durable practice outcome.')
    print('Verified practice hints, answers, feedback and submission state.')


def cleanup():
    if not STATE.exists():
        return
    run = json.loads(STATE.read_text())
    catalog = run['catalog']
    local.require(re.fullmatch(CATALOG_PATTERN, catalog), 'Unexpected temporary catalog.')
    execute(COMPOSE + ['up', '-d', '--no-deps', '--no-build', '--wait', '--wait-timeout', '180', 'app'], 'restore.log')
    execute(COMPOSE + ['restart', 'gateway'], 'gateway-restore.log')
    wait_for_loopback()
    database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%'; DROP DATABASE `{catalog}`;")
    local.require(not database(f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"),
                  'The disposable catalog still exists.')
    for name in ('runtime.json', 'users.private.json', 'runner.private.json'):
        (ROOT / name).unlink(missing_ok=True)
    print('Restored the existing localhost app and verified removal of the disposable catalog.')


if __name__ == '__main__':
    {'prepare': prepare, 'seed': seed, 'check': check, 'cleanup': cleanup}[sys.argv[1]]()
