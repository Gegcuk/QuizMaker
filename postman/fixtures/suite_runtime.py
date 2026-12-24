"""One owned MySQL catalog and one verified local app for the Postman suites."""
import base64
import hashlib
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import uuid
import zipfile

from formal_assignment import CONFIG, FIXTURES, execute, local, switch_app
from nested_learning import label, image
from practice_concurrency import MYSQL

CATALOG = re.compile('quizmaker_suite_[0-9a-f]{12}')
LABEL = 'quizmaker.postman-suite'
FILES = 'com.docker.compose.project.config_files'
require = local.require


def read(path):
    return json.loads(path.read_text())


def mysql(sql, catalog=None):
    require(catalog is None or CATALOG.fullmatch(catalog), 'Expected the disposable suite catalog.')
    return local.docker(*MYSQL, *(['--database', catalog] if catalog else []), stdin=sql).splitlines()


def sha(jar):
    with jar.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def profile(files):
    paths = files.split(',')
    require(paths[0] == str(CONFIG) and len(paths) in (1, 2), 'Unexpected Compose files.')
    if len(paths) == 1:
        return None
    path = Path(paths[1])
    settings = read(path)
    require(list(settings) == ['services'] and list(settings['services']) == ['app']
            and list(settings['services']['app']) == ['environment']
            and all(k == 'APP_MEDIA_ENDPOINT' or k.startswith('QUIZMAKER_')
                    for k in settings['services']['app']['environment']),
            'The existing override must only supply local feature flags.')
    return path


def current(root):
    state = read(root / 'runtime.json')
    require(CATALOG.fullmatch(state['catalog']) and state['root'] == str(root), 'Unexpected run directory.')
    return state


def verify(root):
    state = current(root)
    local.check_target()
    require(label(LABEL) == state['catalog'] and image() == state['image'], 'Wrong active suite.')
    require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == state['sha'],
            'The running application differs from the selected JAR.')
    url = local.docker('exec', local.APP, 'printenv', 'SPRING_DATASOURCE_URL')
    require(url.startswith('jdbc:mysql://mysql:3306/' + state['catalog'] + '?'), 'Wrong application catalog.')
    return state


def personas(index):
    people, sets = local.load_definitions()
    if index:
        for person in people:
            person['username'] += '_' + str(index)
    return people, sets


def seed_accounts(root):
    """Four disjoint copies of the approved role matrix. Each owns two reusable private quizzes."""
    state = verify(root)
    original_sql, previous = local.sql, local.STATE_PATH
    try:
        local.sql = lambda sql: mysql(sql, state['catalog'])
        for index in reversed(range(4)):
            local.STATE_PATH = root / 'accounts' / f'{index}.private.json'
            people, sets = personas(index)
            users = local.load_state(people)
            for person in people:
                local.seed_user(person, users)
            for template in sets:
                token = local.login(users['users'][template['ownerPersona']])
                try:
                    local.seed_set(template, users, token)
                finally:
                    local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
            print('Shared pool', index, 'verified 6 accounts and 2 quizzes', flush=True)
    finally:
        local.sql, local.STATE_PATH = original_sql, previous



def base_overlay(root, state):
    catalog = state['catalog']
    flags = ('FLAT_DELIVERY PARTICIPANT_VIEW UNGRADED_PARTICIPANT HOTSPOT_PRESENTATION NAVIGATION_COMMANDS '
             'SECTION_COMMANDS BRANCH_PARTICIPANT RESPONSE_ACCEPTANCE RESPONSE_BATCH SUBMISSION DRAFT_COMMANDS '
             'EDITABLE_RESPONSES PRACTICE_FEEDBACK PRACTICE_FLOW PRACTICE_START COMPLETION_ACTIVITY_START '
             'ASSIGNED_SCENARIO_START SCENARIO_INSPECTION ASSIGNED_COMPLETION_ACTIVITY_START '
             'FORMAL_EXAM_FLOW FORMAL_EXAM_START FORMAL_EXAM_RESULTS')
    enabled = ['ATTEMPTS_' + flag for flag in flags.split()]
    enabled.extend('ASSIGNMENTS_' + flag for flag in
                   ['DRAFTS', 'PUBLICATION', 'STOP', 'DEADLINE_EXTENSIONS', 'ATTEMPT_ADJUSTMENTS'])
    enabled += ['RESULTS_RELEASE_CONFIGURATION', 'ATTEMPT_EXPIRY', 'RECORDINGS_UPLOAD',
                'LEARNING_HISTORY_SESSIONS', 'LEARNING_NESTED_SESSIONS',
                'LIVE_SCORING', 'LIVE_OUTBOX', 'LIVE_SSE']
    env = {'QUIZMAKER_' + flag + '_ENABLED': 'true' for flag in enabled}
    env.update({
        'QUIZMAKER_SUITE_CATALOG': catalog, 'QUIZMAKER_798_FIXTURE_SCOPE': state['scope'],
        'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_BATCH_SIZE': '4',
        'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_POLL_DELAY': 'PT1S',
        'QUIZMAKER_ATTEMPTS_FORMAL_EXAM_RESULT_BATCH_SIZE': '20',
        'QUIZMAKER_ATTEMPTS_FORMAL_EXAM_RESULT_POLL_DELAY': 'PT0.5S',
        'QUIZMAKER_ATTEMPT_EXPIRY_BATCH_SIZE': '20', 'QUIZMAKER_ATTEMPT_EXPIRY_POLL_DELAY': 'PT0.5S',
        'QUIZMAKER_ATTEMPT_SELECTION_SEED_KEY_VERSION': '7',
        'QUIZMAKER_ATTEMPT_SELECTION_SEED_KEY_BASE64': base64.b64encode(secrets.token_bytes(32)).decode(),
        'APP_MEDIA_ENDPOINT': 'http://gateway:8082',
        'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
    })
    return {'services': {'app': {
        'labels': {LABEL: catalog},
        'entrypoint': ['java', '-Dloader.path=/suite/', '-Dloader.main=SuiteLocal', '-cp', '/app/app.jar',
                       'org.springframework.boot.loader.launch.PropertiesLauncher',
                       '--spring.config.additional-location=file:/app/config/application-local.properties'],
        'environment': env,
        'volumes': [f"{state['jar']}:/app/app.jar:ro", f'{root}/classes:/suite:ro',
                    {'type': 'tmpfs', 'target': '/app/uploads'}],
    }}}


def compile_fixtures(root, jar):
    classes = root / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    java = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip())
    execute([str(java / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', *map(str, sorted(FIXTURES.glob('*.java')))],
            root / 'compile.log')


def start(root):
    local.check_target()
    require(not any(root.iterdir()) and not label(LABEL), 'Another run owns this directory or app.')
    files = label(FILES)
    original = profile(files)
    require(local.docker('network', 'inspect', 'quizmaker-postman_local', '--format', '{{.Internal}}') == 'true',
            'The application network must be isolated.')
    require(image() == local.docker('image', 'inspect', '--format', '{{.Id}}', 'quizmaker-backend:postman-local'),
            'The running image must match the local tag.')
    jar, = (local.ROOT / 'target').glob('QuizMaker-*.jar')
    compile_fixtures(root, jar)
    catalog = 'quizmaker_suite_' + uuid.uuid4().hex[:12]
    state = dict(catalog=catalog, root=str(root), image=image(), files=files, scope=str(uuid.uuid4()),
                 jar=str(jar), sha=sha(jar), original=sha(original) if original else None)
    require(not mysql(f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}'"), 'Catalog collision.')
    local.save_private(root / 'runtime.json', state)
    mysql(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
          f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    config = base_overlay(root, state)
    local.save_private(root / 'base.private.json', config)
    local.save_private(root / 'overlay.json', config)
    switch_app(root, root / 'overlay.json')
    verify(root)
    print('Verified mounted JAR', state['sha'], flush=True)
    contracts(root)


def contracts(root):
    summary = local.api('GET', '/api/v1/api-summary')
    local.save_private(root / 'discovery.json', summary)
    # Use registered groups. The incomplete index is tracked separately in D-028 and D-029.
    groups = local.api('GET', '/v3/api-docs/swagger-config')['urls']
    for group in groups:
        url = group['url']
        require(re.fullmatch('/v3/api-docs/[a-z0-9-]+', url), 'Invalid local OpenAPI URL.')
        local.save_private(root / (url.split('/')[-1] + '.json'), local.api('GET', url))
    print('Read', len(groups), 'registered groups', flush=True)


def restore(root):
    if not (root / 'runtime.json').exists():
        return
    state = current(root)
    catalog = state['catalog']
    original = profile(state['files'])
    require(not original or sha(original) == state['original'], 'The original overlay changed.')
    if label(LABEL) == catalog:
        switch_app(root, original)
    require(not label(LABEL) and image() == state['image'] and label(FILES) == state['files'],
            'The original app must be restored before cleanup.')
    local.check_target()
    schema = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}'"
    grant = f"SELECT 1 FROM information_schema.schema_privileges WHERE table_schema='{catalog}' LIMIT 1"
    if mysql(grant):
        mysql(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if mysql(schema):
        mysql(f"DROP DATABASE `{catalog}`;")
    require(not mysql(grant) and not mysql(schema), 'Catalog cleanup failed.')
    for child in ['classes', 'BOOT-INF', 'cases', 'accounts']:
        if (root / child).is_dir():
            shutil.rmtree(root / child)
    for name in ('overlay.json', 'base.private.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    print('Original app healthy. Disposable database, grants and private fixtures removed.', flush=True)


def expected_totals(baseline, increments):
    """Compare the exact delta for each counter, including counters that must stay unchanged."""
    before, = baseline
    expected, = increments
    return ['\t'.join(str(int(a) + int(b)) for a, b in zip(before.split('\t'), expected.split('\t'), strict=True))]
