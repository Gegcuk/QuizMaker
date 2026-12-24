"""Manage the disposable localhost fixture for the assignment availability scenario."""

import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
import zipfile

FIXTURES = Path(__file__).resolve().parent
sys.path.insert(0, str(FIXTURES.parents[1] / 'tools'))
import local_api_fixtures as local

if __name__ == '__main__':
    if len(sys.argv) != 3 or sys.argv[1] not in ('prepare', 'seed', 'check', 'cleanup'):
        raise SystemExit('Usage: assignment_availability.py prepare|seed|check|cleanup /private/tmp/quizmaker-798-...')
    ROOT = Path(sys.argv[2]).resolve()
    if ROOT.parent != Path('/private/tmp') or not ROOT.name.startswith('quizmaker-798-') or not ROOT.is_dir():
        raise SystemExit('Select an existing private scratch directory under /private/tmp with a quizmaker-798- prefix.')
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
        if not re.fullmatch(r'quizmaker_798_[a-f0-9]{12}', catalog):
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
    classes = ROOT / 'classes'
    classes.mkdir(exist_ok=True)
    with zipfile.ZipFile(artifact) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, ROOT)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{ROOT}/BOOT-INF/classes:{ROOT}/BOOT-INF/lib/*', str(FIXTURES / 'AssignmentStopLocal.java')], 'compile.log')
    catalog = 'quizmaker_798_' + uuid.uuid4().hex[:12]
    scope = str(uuid.uuid4())
    local.save_private(STATE, {'catalog': catalog, 'scope': scope})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = {
        'services': {'app': {
            'entrypoint': ['java', '-Dloader.path=/q798/', '-Dloader.main=AssignmentStopLocal',
                           '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                           '--spring.config.additional-location=file:/app/config/application-local.properties'],
            'environment': {
                'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
                'QUIZMAKER_798_FIXTURE_SCOPE': scope, 'QUIZMAKER_ASSIGNMENTS_DRAFTS_ENABLED': 'true',
                'QUIZMAKER_ASSIGNMENTS_STOP_ENABLED': 'true'},
            'volumes': [f'{artifact}:/app/app.jar:ro', f'{classes}:/q798:ro']}}
    }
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
    run = json.loads(STATE.read_text())
    catalog, scope = run['catalog'], run['scope']
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = ROOT / 'users.private.json'
    personas, sets = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] in ('author_a', 'author_b'):
            local.seed_user(persona, state)
    owner, outsider = (state['users'][key] for key in ('author_a', 'author_b'))
    group = next(group for group in sets if group['ownerPersona'] == 'author_a')
    token = local.login(owner)
    try:
        local.seed_set(group, state, token)
        fixture = state['sets'][group['key']]
        quiz = fixture['id']
        existing = local.sql(f'SELECT BIN_TO_UUID(revision_id) FROM quiz_publication_heads WHERE quiz_id={local.identifier(quiz)};')
        if existing:
            revision = local.single(existing, 'fixture publication')
        else:
            spec = local.api('GET', '/v3/api-docs/quizzes')
            operation = spec['paths']['/api/v1/quizzes/{quizId}/publications']['post']
            content = operation['requestBody']['content']['application/json']
            example = content.get('example') or next(iter(content.get('examples', {}).values()))['value']
            if isinstance(example, str):
                example = json.loads(example)
            body = {key: (str(uuid.uuid4()) if key == 'commandId' else 0 if key == 'expectedPublicationVersion'
                          else list(fixture['questions'].values())) for key in example}
            local.api('POST', f'/api/v1/quizzes/{quiz}/publications', body, token)
            revision = local.single(local.sql(
                f'SELECT BIN_TO_UUID(revision_id) FROM quiz_publication_heads WHERE quiz_id={local.identifier(quiz)};'),
                'fixture publication')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    ids = [str(uuid.uuid4()) for _ in range(5)]
    assignment, draft, publication, audience = map(local.identifier, ids[:4])
    owner_id = local.identifier(owner['id'])
    org = local.identifier(scope)
    version = local.identifier(revision)
    columns = (
        'id,assignment_id,version,schema_version,status,owner_id,scope_kind,organization_id,quiz_revision_id,'
        'content_schema_version,policy_schema_version,preset_id,preset_version,audience_schema_version,'
        'audience_kind,audience_source_version_id,audience_members,guest_access,guest_display_name,'
        'guest_email,recorded_at,participant_designations'
    )
    values = (
        f"{owner_id},'ORGANIZATION',{org},{version},1,1,'FREE_PRACTICE',1,1,'ROSTER',{audience},"
        f"JSON_ARRAY(BIN_TO_UUID({owner_id})),FALSE,'NONE','NONE',UTC_TIMESTAMP(6),"
        f"JSON_OBJECT(BIN_TO_UUID({owner_id}),'Local participant')"
    )
    local.sql(f"""
    START TRANSACTION;
    INSERT INTO assignments(id,created_at) VALUES({assignment},UTC_TIMESTAMP(6));
    INSERT INTO assignment_drafts({columns}) VALUES({draft},{assignment},1,1,'DRAFT',{values});
    INSERT INTO assignment_versions({columns}) VALUES({publication},{assignment},1,1,'PUBLISHED',{values});
    INSERT INTO assignment_publication_heads(assignment_id,owner_id,scope_kind,organization_id,row_version,
      draft_id,publication_id,published_draft_id)
    VALUES({assignment},{owner_id},'ORGANIZATION',{org},2,{draft},{publication},{draft});
    COMMIT;
    """)
    values = {'baseUrl': local.BASE_URL, 'assignmentId': ids[0], 'stopCommandId': ids[4], 'ownerUsername': owner['username'],
              'ownerPassword': owner['password'], 'wrongUsername': outsider['username'], 'wrongPassword': outsider['password']}
    local.save_private(ROOT / 'runner.private.json', {'name': 'Private #798 loopback fixture',
                       'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()],
                       '_postman_variable_scope': 'environment'})
    print('Prepared one scoped assignment in the disposable catalog.')


def check():
    run = json.loads(STATE.read_text())
    data = json.loads((ROOT / 'runner.private.json').read_text())
    assignment = local.identifier(next(v['value'] for v in data['values'] if v['key'] == 'assignmentId'))
    rows = database(f"""
      SELECT row_version,revoked_at IS NOT NULL,
          (SELECT COUNT(*) FROM assignment_stop_commands WHERE assignment_id={assignment}),
          (SELECT COUNT(*) FROM execution_audit_fact WHERE resource_id={assignment} AND operation='REVOKE_ASSIGNMENT')
      FROM assignment_publication_heads WHERE assignment_id={assignment};
      """, run['catalog'])
    local.require(rows == ['3\t1\t1\t1'], 'Unexpected durable revocation outcome.')
    (ROOT / 'runner.private.json').unlink()
    print('Observed one revocation, one receipt, and one mandatory audit fact.')


def cleanup():
    if not STATE.exists():
        return
    run = json.loads(STATE.read_text())
    catalog = run['catalog']
    local.require(re.fullmatch(r'quizmaker_798_[a-f0-9]{12}', catalog), 'Unexpected temporary catalog.')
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
