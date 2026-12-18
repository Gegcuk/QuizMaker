"""Run the section completion contract against a verified JAR and a disposable localhost catalog."""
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

from formal_assignment import CONFIG, database, execute, local, switch_app

LABEL = 'quizmaker.section-completion-fixture'
FOLDER = '51 Sectioned attempt completion'


def owner():
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + LABEL + '"}}', local.APP)


def catalog_name(value):
    local.require(re.fullmatch(r'quizmaker_1080_[a-f0-9]{12}', value), 'Unexpected fixture catalog.')
    return value


def query(catalog, statement):
    return database(f'USE `{catalog_name(catalog)}`; ' + statement)


def start(root, jar):
    local.check_target()
    configured = local.docker('inspect', '--format',
                              '{{index .Config.Labels "com.docker.compose.project.config_files"}}', local.APP)
    local.require(configured == str(CONFIG) and not owner(), 'Another fixture owns the localhost app.')
    local.require(not (root / 'runtime.json').exists(), 'Finish cleanup of the previous run first.')
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    classes = root / 'classes'
    classes.mkdir()
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(Path(__file__).with_name('SectionCompletionLocal.java'))],
            root / 'compile.log')
    catalog = 'quizmaker_1080_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'environment': {
            'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
            'QUIZMAKER_ATTEMPTS_SECTION_COMMANDS_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_SUBMISSION_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_PARTICIPANT_VIEW_ENABLED': 'true'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q1080:ro']}}})
    switch_app(root, overlay)
    with jar.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    local.require(owner() == catalog and local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The temporary app does not match the verified JAR.')
    local.save_private(root / 'verified-jar.json', {'sha256': digest})
    return catalog


def contract(root):
    discovery = local.api('GET', '/api/v1/api-summary')
    local.require(any(group.get('specUrl') == '/v3/api-docs/attempts-v2' for group in discovery['groups']),
                  'The attempts-v2 group was not discovered.')
    spec = local.api('GET', '/v3/api-docs/attempts-v2')
    local.save_private(root / 'live-discovery.json', discovery)
    local.save_private(root / 'live-attempts-v2.json', spec)


def seed(root, catalog):
    local.sql = lambda statement: query(catalog, statement)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    local.seed_user(next(persona for persona in personas if persona['key'] == 'author_a'), state)
    author = state['users']['author_a']
    template = copy.deepcopy(next(group['quiz'] for group in groups if group['ownerPersona'] == 'author_a'))
    template['title'] = 'Local section completion ' + catalog.rsplit('_', 1)[1]
    token = local.login(author)
    try:
        quiz = local.api('POST', '/api/v1/quizzes', template, token, expected=201)['quizId']
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    output = local.docker('exec', local.APP, 'java', '-Dloader.path=/q1080/', '-Dloader.main=SectionCompletionLocal',
                          '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                          quiz, author['id'], author['username'])
    prefix = 'SECTION_COMPLETION_FIXTURE '
    result = local.single([line.removeprefix(prefix) for line in output.splitlines() if line.startswith(prefix)], 'seed result')
    local.require(result is not None, 'The section fixture did not report a committed attempt.')
    attempt = json.loads(result)['attemptId']
    values = dict(baseUrl=local.BASE_URL, sectionFixtureAttempt=attempt, sectionFixtureUsername=author['username'],
                  sectionFixturePassword=author['password'])
    local.save_private(root / 'runner.private.json', {
        'name': 'Private section completion fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()]})
    return attempt


def check(catalog, attempt):
    aid = local.identifier(attempt)
    rows = query(catalog, f"""
        SELECT s.completion_cause, l.execution_state, j.phase,
               (SELECT COUNT(*) FROM attempt_finalization_intent WHERE attempt_id={aid})
        FROM attempt_submission s JOIN attempt_lifecycle_state l ON l.attempt_id=s.attempt_id
        JOIN attempt_section_step j ON j.command_id=s.command_id AND j.attempt_id=s.attempt_id
        WHERE s.attempt_id={aid};
    """)
    local.require(rows == ['VOLUNTARY\tSUBMITTED\tCOMPLETE\t1'], 'Unexpected submission, section step, or grading intent.')
    print('Observed one voluntary submission, its final section step, and one grading intent.')


def run(root, catalog):
    attempt = seed(root, catalog)
    execute(['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
             str(local.ROOT / 'postman/QuizMaker.postman_collection.json'), '--folder', FOLDER,
             '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
             '--reporter-cli-no-console'], root / 'postman.log')
    check(catalog, attempt)


def cleanup(root):
    state = root / 'runtime.json'
    if state.exists():
        catalog = catalog_name(json.loads(state.read_text())['catalog'])
        current = owner()
        local.require(current in ('', catalog), 'Another fixture owns the stack. Preserve this run for recovery.')
        if current:
            switch_app(root)
        existence = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
        if database(existence):
            database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%'; DROP DATABASE `{catalog}`;")
        local.require(not database(existence), 'The disposable catalog still exists.')
        state.unlink()
    for name in ('users.private.json', 'runner.private.json', 'overlay.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        shutil.rmtree(root / name, ignore_errors=True)
    print('Restored the localhost app and removed only this run’s catalog and private fixture files.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit('Usage: section_completion.py contract|run|cleanup /private/tmp/quizmaker-1080-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-1080-postman-')
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying it.')
        try:
            jar, = (local.ROOT / 'target').glob('QuizMaker-*.jar')
            catalog = start(root, jar)
            contract(root)
            if sys.argv[1] == 'run':
                run(root, catalog)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
