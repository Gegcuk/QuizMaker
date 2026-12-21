"""Verify question difficulty against the local verified JAR in one disposable catalog."""
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
import uuid

from formal_assignment import COMPOSE, CONFIG, execute, local, switch_app


PREFIX = 'quizmaker-1067-postman-'
FOLDER = '61 Versioned question difficulty'
LABEL = 'quizmaker.question-difficulty-fixture'
CATALOG = re.compile(r'quizmaker_1067_[a-f0-9]{12}')


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected difficulty fixture catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def app_label(label):
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + label + '"}}', local.APP)


def base_application():
    return (app_label('com.docker.compose.project.config_files') == str(CONFIG)
            and not app_label(LABEL))


def app_image():
    return local.docker('inspect', '--format', '{{.Image}}', local.APP)


def prepare(root):
    local.check_target()
    local.require(base_application(), 'Another fixture owns the localhost application.')
    previous_image = app_image()
    configured_image = local.docker('inspect', '--format', '{{.Config.Image}}', local.APP)
    local.require(local.docker('image', 'inspect', '--format', '{{.Id}}', configured_image) == previous_image,
                  'The local image tag moved. Restore the original stack reference before this run.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_1067_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog, 'previousImage': previous_image})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'environment': {'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                        '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'},
        'volumes': [f'{jar}:/app/app.jar:ro'],
    }}})
    switch_app(root, overlay)
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The running application differs from the verified JAR.')
    (root / 'jar.sha256').write_text(digest + '\n')
    return catalog


def read_contract(root):
    for name, path in {'discovery': '/api/v1/api-summary', 'questions': '/v3/api-docs/questions',
                       'quizzes': '/v3/api-docs/quizzes', 'auth': '/v3/api-docs/auth',
                       'true-false': '/api/v1/questions/schemas/TRUE_FALSE'}.items():
        local.save_private(root / f'{name}.json', local.api('GET', path))


def seed(root, catalog):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    values = {'baseUrl': local.BASE_URL}
    for prefix, key in [('q1067Author', 'author_a'), ('q1067Peer', 'author_b')]:
        local.seed_user(next(persona for persona in personas if persona['key'] == key), state)
        account = state['users'][key]
        values.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
    author = state['users']['author_a']
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Difficulty fixture ' + catalog.rsplit('_', 1)[-1]
    group['questions'] = []
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    values['q1067Quiz'] = state['sets'][group['key']]['id']
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable question difficulty fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()]})


def check(root, catalog):
    local.require(database('SELECT COUNT(*) FROM quiz_publications;', catalog) == ['2'],
                  'Expected exactly two committed publications after replay.')
    rows = database("""
        SELECT r.publication_version, q.difficulty_grade, BIN_TO_UUID(r.revision_id)
        FROM quiz_publication_receipts r JOIN quiz_revision_items i ON i.quiz_revision_id=r.revision_id
        JOIN question_revisions q ON q.id=i.question_revision_id
        ORDER BY r.publication_version, i.authored_position;
        """, catalog)
    history = [row.split('\t') for row in rows]
    local.require([row[:2] for row in history] == [['1', '5'], ['1', '1'], ['2', '2'], ['2', '1']],
                  'Unexpected committed question difficulty history.')

    started_at = local.docker('inspect', '--format', '{{.State.StartedAt}}', local.APP)
    overlay = root / 'overlay.json'
    execute(COMPOSE + ['-f', str(overlay), 'restart', 'app'], root / 'restart.log')
    switch_app(root, overlay)
    local.require(local.docker('inspect', '--format', '{{.State.StartedAt}}', local.APP) != started_at,
                  'The disposable application did not restart.')

    spec = json.loads((root / 'quizzes.json').read_text())
    path, = (path for path, operations in spec['paths'].items()
             if operations.get('get', {}).get('operationId') == 'readAuthorQuizRevisionStructure')
    local.require('200' in spec['paths'][path]['get']['responses'], 'Expected a documented revision read.')
    state = json.loads((root / 'users.private.json').read_text())
    quiz = next(iter(state['sets'].values()))['id']
    token = local.login(state['users']['author_a'])
    try:
        for revision, grades in [(history[0][2], [5, 1]), (history[2][2], [2, 1])]:
            snapshot = local.api('GET', path.format(quizId=quiz, revisionId=revision), token=token)
            items = snapshot['sections'][0]['items']
            local.require([item['difficultyLevel']['grade'] for item in items] == grades,
                          'The restarted application did not return the committed grades.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    print('Observed exact grades 5/1 and 2/1 in committed rows and through the restarted application.')


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    saved = json.loads(state.read_text())
    catalog = saved['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected difficulty fixture catalog.')
    if app_label(LABEL) == catalog:
        switch_app(root)
    local.require(base_application(), 'Another fixture owns the application. Keep the run state for recovery.')
    local.require(app_image() == saved['previousImage'], 'The original localhost image was not restored.')
    scope = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
    grants = f"""
        SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES
        WHERE TABLE_SCHEMA='{catalog}' AND GRANTEE=CONCAT(QUOTE('quizmaker'), '@', QUOTE('%')) LIMIT 1;
        """
    if database(grants):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(scope):
        database(f'DROP DATABASE `{catalog}`;')
    local.require(not database(scope) and not database(grants), 'The disposable catalog or grant still exists.')
    for name in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    print('Restored the original localhost application and removed the owned catalog, grant, and private settings.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit(f'Usage: question_difficulty.py contract|run|cleanup /private/tmp/{PREFIX}...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private difficulty scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up the prior fixture first.')
        try:
            catalog = prepare(root)
            read_contract(root)
            if sys.argv[1] == 'run':
                seed(root, catalog)
                installed = shutil.which('newman')
                runner = [installed] if installed else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
                execute(runner + ['run', str(local.ROOT / 'postman/QuizMaker.postman_collection.json'),
                                  '--folder', FOLDER, '--environment', str(root / 'runner.private.json'),
                                  '--ignore-redirects', '--reporter-cli-no-console'], root / 'postman.log')
                check(root, catalog)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
