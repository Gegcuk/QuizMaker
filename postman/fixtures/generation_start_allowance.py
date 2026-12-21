"""Verify the shared generation start allowance on the dedicated localhost stack."""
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

from formal_assignment import CONFIG, FIXTURES, execute, local, switch_app


LABEL = 'quizmaker.generation-start-fixture'
CATALOG = re.compile(r'quizmaker_269_[a-f0-9]{12}')
FOLDER = '59 Shared quiz generation start allowance'
BASE = '/api/v1/quizzes'


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected generation fixture catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def label(name):
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + name + '"}}', local.APP)


def prepare(root):
    local.check_target()
    local.require(label('com.docker.compose.project.config_files') == str(CONFIG) and not label(LABEL),
                  'Another fixture owns the localhost application.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_269_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})
    classes = root / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(FIXTURES / 'GenerationStartAllowanceLocal.java')],
            root / 'compile.log')
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'entrypoint': ['java', '-Dloader.path=/q269/', '-Dloader.main=GenerationStartAllowanceLocal',
                       '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                       '--spring.config.additional-location=file:/app/config/application-local.properties'],
        'environment': {'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                        '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q269:ro',
                    {'type': 'tmpfs', 'target': '/app/uploads'}],
    }}})
    switch_app(root, overlay)
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The localhost application JAR differs from the verified build.')
    (root / 'jar.sha256').write_text(digest + '\n')
    return catalog


def contract(root):
    for name, route in [('discovery', '/api/v1/api-summary'), ('auth', '/v3/api-docs/auth'),
                        ('quizzes', '/v3/api-docs/quizzes'), ('documents', '/v3/api-docs/documents')]:
        local.save_private(root / (name + '.json'), local.api('GET', route))
    spec = json.loads((root / 'quizzes.json').read_text())
    for source in ('document', 'text', 'upload'):
        operation = spec['paths'][f'{BASE}/generate-from-{source}']['post']
        local.require('Retry-After' in operation['responses']['429']['headers']
                      and '503' in operation['responses'],
                      f'The live {source} start contract must document allowance failures.')
    documents = json.loads((root / 'documents.json').read_text())
    page = documents['paths']['/api/documents']['get']['responses']['200']['content']['application/json']
    local.require(page['schema']['$ref'] == '#/components/schemas/DocumentPageResponse',
                  'The live document listing contract must return a typed page.')


def seed(root, catalog):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, _ = local.load_definitions()
    authors = [next(persona for persona in personas if persona['key'] == key) for key in ('author_a', 'author_b')]
    state = local.load_state(authors)
    data = {'baseUrl': local.BASE_URL}
    note = (FIXTURES / 'generation-notes.txt').read_text().strip()
    ids = []
    for index, persona in enumerate(authors):
        local.seed_user(persona, state)
        account = state['users'][persona['key']]
        ids.append(account['id'])
        user = local.identifier(account['id'])
        document_id = str(uuid.uuid4())
        doc = local.identifier(document_id)
        chunk = local.identifier(str(uuid.uuid4()))
        # DocumentStatus.PROCESSED is ordinal 2 in the Flyway-built schema.
        statement = f"""
            INSERT INTO balances(user_id,available_tokens,reserved_tokens,version) VALUES({user},1000,0,0)
                ON DUPLICATE KEY UPDATE available_tokens=1000;
            INSERT INTO documents(id,original_filename,content_type,file_size,file_path,status,uploaded_at,processed_at,
                 user_id,total_chunks,content_revision)
                VALUES({doc},'generation-notes.txt','text/plain',{len(note.encode())},
                       '/fixture/processed-notes.txt',2,UTC_TIMESTAMP(),UTC_TIMESTAMP(),{user},1,1);
            INSERT INTO document_chunks(id,document_id,chunk_index,title,content,start_page,end_page,word_count,
                                        character_count,created_at)
                VALUES({chunk},{doc},0,'Synthetic generation notes',{local.text_literal(note)},1,1,
                      {len(note.split())},{len(note)},UTC_TIMESTAMP());
            """
        database(statement, catalog)
        prefix = 'q269Author' if index == 0 else 'q269Peer'
        data.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
        data[prefix + 'DocumentId'] = document_id
    data['q269Text'] = note
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable generation allowance fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in data.items()]})
    return ids


def check(catalog, authors):
    for author, expected in zip(authors, (3, 1), strict=True):
        user = local.identifier(author)
        results = database(f"""
            SELECT accepted_count,
              (SELECT COUNT(*) FROM quiz_generation_jobs j JOIN users u ON u.username=j.username WHERE u.user_id={user}),
              (SELECT COUNT(*) FROM quiz_generation_operations o WHERE o.user_id={user} AND o.job_id IS NOT NULL),
              (SELECT COUNT(*) FROM token_transactions t WHERE t.user_id={user} AND t.type='RESERVE'),
              (SELECT COUNT(*) FROM token_transactions t WHERE t.user_id={user} AND t.type='COMMIT'),
              (SELECT reserved_tokens FROM balances b WHERE b.user_id={user}),
              (SELECT COUNT(*) FROM documents WHERE user_id={user}),
              (SELECT COUNT(*) FROM document_chunks c JOIN documents d ON d.id=c.document_id WHERE d.user_id={user})
            FROM quiz_generation_start_windows WHERE user_id={user};
            """, catalog)
        local.require(results == ['\t'.join(map(str, (expected, expected, expected, expected, 0, 0, expected, expected)))],
                      'Jobs, allowance, billing or prepared sources differ from the expected durable outcome.')
    print('Three shared starts and one independent start persisted. No extra sources, duplicate jobs or charges remained.')


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    catalog = json.loads(state.read_text())['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected generation fixture catalog.')
    owner = label(LABEL)
    local.require(owner == catalog or not owner and label('com.docker.compose.project.config_files') == str(CONFIG),
                  'Another fixture owns localhost. Keep the run directory for recovery.')
    if owner == catalog:
        switch_app(root)
        local.require(not label(LABEL), 'The original localhost app was not restored.')
    schema = f"SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{catalog}';"
    grant = f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE TABLE_SCHEMA='{catalog}' LIMIT 1;"
    if database(grant):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(schema):
        database(f"DROP DATABASE `{catalog}`;")
    local.require(not database(schema) and not database(grant), 'The fixture catalog or grant still exists.')
    for name in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        if (root / name).is_dir():
            shutil.rmtree(root / name)
    print('Restored the localhost app and removed the disposable catalog, grants, and private fixture files.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit('Usage: generation_start_allowance.py contract|run|cleanup /private/tmp/quizmaker-269-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-269-postman-')
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #269 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying it.')
        try:
            catalog = prepare(root)
            contract(root)
            if sys.argv[1] == 'run':
                authors = seed(root, catalog)
                execute(['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
                         str(local.ROOT / 'postman/QuizMaker.postman_collection.json'), '--folder', FOLDER,
                         '--environment', str(root / 'runner.private.json'), '--working-dir', str(FIXTURES.parent),
                         '--ignore-redirects', '--reporter-cli-no-console'], root / 'postman.log')
                check(catalog, authors)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
