"""Run the #1066 Postman folder using a verified JAR and a disposable localhost catalog."""
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import uuid
import zipfile

FIXTURES = Path(__file__).resolve().parent
sys.path.insert(0, str(FIXTURES.parents[1] / 'tools'))
import local_api_fixtures as local

CONFIG = local.ROOT / 'server/local/compose.yaml'
COMPOSE = ['env', '-u', 'DB_PASSWORD', '-u', 'MYSQL_ROOT_PASSWORD', '-u', 'JWT_SECRET',
           '-u', 'TOKEN_PEPPER_SECRET', '-u', 'RESET_TOKEN_PEPPER', '-u', 'VERIFICATION_TOKEN_PEPPER',
           'docker', 'compose', '--env-file', str(CONFIG.parent / '.env'), '-f', str(CONFIG)]
FOLDER = '50 Formal exam publication'
LABEL = 'quizmaker.formal-exam-fixture'


def execute(args, log, timeout=240):
    with log.open('w') as stream:
        subprocess.run(args, check=True, stdout=stream, stderr=subprocess.STDOUT, timeout=timeout)


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(re.fullmatch(r'quizmaker_1066_[a-f0-9]{12}', catalog), 'Unexpected fixture catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def ownership():
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + LABEL + '"}}', local.APP)


def switch_app(root, overlay=None, *, force_recreate=False):
    args = COMPOSE + ([] if overlay is None else ['-f', str(overlay)])
    recreate = ['--force-recreate'] if force_recreate else []
    execute(args + ['up', '-d', '--no-deps', '--no-build', '--wait', '--wait-timeout', '180', *recreate, 'app'],
            root / ('start.log' if overlay else 'restore.log'))
    execute(COMPOSE + ['restart', 'gateway'], root / 'gateway.log')
    for _ in range(35):
        try:
            local.check_target()
            return
        except (RuntimeError, OSError):
            time.sleep(1)
    local.check_target()


def prepare(root):
    local.check_target()
    configured = local.docker('inspect', '--format',
                              '{{index .Config.Labels "com.docker.compose.project.config_files"}}', local.APP)
    local.require(configured == str(CONFIG) and not ownership(), 'Another local fixture owns the application.')
    local.require(not (root / 'runtime.json').exists(), 'Clean up the prior fixture first.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Verify one backend JAR before preparing the fixture.')
    jar = jars[0]
    catalog = 'quizmaker_1066_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})

    classes = root / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(FIXTURES / 'FormalAssignmentLocal.java')],
            root / 'compile.log')
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'entrypoint': ['java', '-Dloader.path=/q1066/', '-Dloader.main=FormalAssignmentLocal',
                       '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                       '--spring.config.additional-location=file:/app/config/application-local.properties'],
        'environment': {
            'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
            'QUIZMAKER_ASSIGNMENTS_DRAFTS_ENABLED': 'true',
            'QUIZMAKER_ASSIGNMENTS_PUBLICATION_ENABLED': 'true',
            'QUIZMAKER_RESULTS_RELEASE_CONFIGURATION_ENABLED': 'true'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q1066:ro']}}})
    switch_app(root, overlay)
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The localhost application JAR differs from the verified build.')
    return catalog


def example(operation, name=None):
    content = operation['requestBody']['content']['application/json']
    if name:
        value = content['examples'][name]['value']
    else:
        value = content.get('example')
        if value is None:
            value = next(iter(content['examples'].values()))['value']
    return json.loads(value) if isinstance(value, str) else copy.deepcopy(value)


def scenario_scope_sql(assignment, author, revision, roster, members):
    """Any of the shared assignment folders may be the first to create the local roster."""
    rows = [','.join(map(local.identifier, (assignment, author, revision, member, roster))) for member in members]
    return f"""
        CREATE TABLE IF NOT EXISTS fixture_scenario_scope (
            assignment_id BINARY(16) NOT NULL, author_id BINARY(16) NOT NULL, revision_id BINARY(16) NOT NULL,
            member_id BINARY(16) NOT NULL, roster_id BINARY(16) NOT NULL, PRIMARY KEY (assignment_id, member_id));
        INSERT INTO fixture_scenario_scope VALUES ({'),('.join(rows)});
        """


def seed(root, catalog, *, shared=False):
    # All fixture setup targets the isolated catalog and the same localhost application as Postman.
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] in ('author_a', 'author_b', 'reader'):
            local.seed_user(persona, state)
    author, foreign, learner = [state['users'][key] for key in ('author_a', 'author_b', 'reader')]
    if shared:
        # The shared verifier also requires the same local teacher grants as assigned scenarios.
        name = local.text_literal('publication-' + uuid.uuid4().hex[:8])
        local.sql(f"""
            INSERT INTO roles(role_name,is_default) VALUES ({name},FALSE);
            SET @role=LAST_INSERT_ID();
            INSERT INTO role_permissions(role_id,permission_id)
                SELECT @role,permission_id FROM permissions WHERE permission_name IN ('ASSIGNMENT_CREATE','ASSIGNMENT_PUBLISH');
            INSERT INTO user_roles(user_id,role_id) VALUES ({local.identifier(author['id'])},@role);
        """)
    assignment, roster = str(uuid.uuid4()), str(uuid.uuid4())
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    originals = group['questions']
    group['questions'] = []
    for index, question in enumerate(originals * 8):
        question = copy.deepcopy(question)
        question['key'] += f'-{index}'
        question['request']['questionText'] = f'Exam item {index + 1}. ' + question['request']['questionText']
        group['questions'].append(question)
    group['quiz']['title'] = 'Formal exam fixture ' + assignment[:12]
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
        fixture = state['sets'][group['key']]
        quiz = fixture['id']
        spec = local.api('GET', '/v3/api-docs/quizzes')
        operation = spec['paths']['/api/v1/quizzes/{quizId}/publications']['post']
        body = example(operation)
        body.update(commandId=str(uuid.uuid4()), questionOrder=list(fixture['questions'].values()))
        revision = local.api('POST', f'/api/v1/quizzes/{quiz}/publications', body, token)['quizRevisionId']
        route = f'/api/v1/quizzes/{quiz}/revisions/{revision}/release-configurations'
        publication = spec['paths']['/api/v1/quizzes/{quizId}/revisions/{revisionId}/release-configurations']['post']
        preview = spec['paths']['/api/v1/quizzes/{quizId}/revisions/{revisionId}/release-configurations/preview']['post']
        release_ids = []
        for version, hour in enumerate((17, 18)):
            body = example(publication)
            body.update(commandId=str(uuid.uuid4()), expectedVersion=version, rule=example(preview))
            body['rule']['schedule']['localTime'] = f'2026-12-18T{hour}:00:00'
            release_ids.append(local.api('POST', route, body, token)['id'])
        manual = example(publication)
        manual.update(commandId=str(uuid.uuid4()), expectedVersion=len(release_ids))
        manual_id = local.api('POST', route, manual, token)['id']
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    if shared:
        database(scenario_scope_sql(assignment, author['id'], revision, roster, [learner['id']]), catalog)
    else:
        keys = ','.join(map(local.identifier, (assignment, author['id'], revision, learner['id'], roster)))
        database(f"""
            CREATE TABLE IF NOT EXISTS fixture_formal_scope (assignment_id BINARY(16) PRIMARY KEY, author_id BINARY(16) NOT NULL,
                revision_id BINARY(16) NOT NULL, member_id BINARY(16) NOT NULL, audience_id BINARY(16) NOT NULL);
            INSERT INTO fixture_formal_scope VALUES({keys});
            """, catalog)
    data = {'baseUrl': local.BASE_URL, 'assignmentId': assignment, 'quizRevisionId': revision,
            'sourceVersionId': roster, 'memberId': learner['id'], 'earlyConfig': release_ids[0],
            'exactConfig': release_ids[1], 'manualConfig': manual_id}
    for prefix, account in [('owner', author), ('foreign', foreign)]:
        data.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable formal exam fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in data.items()]})
    return assignment


def check(catalog, assignment):
    key = local.identifier(assignment)
    rows = database(f"""
        SELECT COUNT(*), MIN(preset_id), MIN(JSON_UNQUOTE(JSON_EXTRACT(formal_exam,'$.release.source'))),
               MIN(capacity_limit), MIN(capacity_enforcement),
               (SELECT COUNT(*) FROM assignment_publication_receipts WHERE assignment_id={key} AND operation='PUBLISH'),
               (SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE assignment_id={key})
        FROM assignment_versions WHERE assignment_id={key};
        """, catalog)
    local.require(rows == ['1\tFORMAL_EXAM\tPOLICY\t30\tHARD\t1\t0'],
                  'The durable publication, capacity or receipt differs from the scenario.')
    print('Observed one formal publication with 30 HARD seats, one publication receipt and zero starts.')


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    catalog = json.loads(state.read_text())['catalog']
    local.require(re.fullmatch(r'quizmaker_1066_[a-f0-9]{12}', catalog), 'Unexpected fixture catalog.')
    owner = ownership()
    local.require(owner in ('', catalog), 'Another fixture owns the stack. Keep this run for recovery.')
    if owner:
        switch_app(root)
    if database(f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%'; DROP DATABASE `{catalog}`;")
        local.require(not database(f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"),
                      'The disposable catalog still exists.')
    for name in ('users.private.json', 'runner.private.json', 'overlay.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        shutil.rmtree(root / name, ignore_errors=True)
    print('Restored the localhost application and removed the disposable catalog and fixture files.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit('Usage: formal_assignment.py contract|run|cleanup /private/tmp/quizmaker-1066-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-1066-postman-')
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #1066 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying it.')
        try:
            catalog = prepare(root)
            if sys.argv[1] == 'contract':
                for name, route in {'discovery': '/api/v1/api-summary', 'assignments': '/v3/api-docs/assignments',
                                    'quizzes': '/v3/api-docs/quizzes'}.items():
                    local.save_private(root / (name + '.json'), local.api('GET', route))
                return
            assignment = seed(root, catalog)
            execute(['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
                     str(local.ROOT / 'postman/QuizMaker.postman_collection.json'), '--folder', FOLDER,
                     '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
                     '--reporter-cli-no-console'], root / 'postman.log')
            check(catalog, assignment)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
