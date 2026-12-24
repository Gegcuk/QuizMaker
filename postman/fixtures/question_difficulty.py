"""Verify question difficulty against the local verified JAR in one disposable catalog."""
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
from urllib.request import Request
import uuid

from formal_assignment import COMPOSE, CONFIG, execute, local, switch_app


PREFIX = 'quizmaker-1067-postman-'
FOLDER = '61 Versioned question difficulty'
LABEL = 'quizmaker.question-difficulty-fixture'
CATALOG = re.compile(r'quizmaker_1067_[a-f0-9]{12}')
IMPORT_FILES = ('difficulty-repeat.json', 'difficulty-conflict.json', 'difficulty-foreign.json')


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


def seed_import_case(root, catalog, owner, token, peer_quiz):
    spec = json.loads((root / 'quizzes.json').read_text())
    route, = (path for path, methods in spec['paths'].items()
              if methods.get('post', {}).get('operationId') == 'importQuizzes')
    request_schema = spec['components']['schemas']['QuizImportRequest']
    local.require('multipart/form-data' in spec['paths'][route]['post']['requestBody']['content']
                  and request_schema['properties']['file']['format'] == 'binary',
                  'Expected the documented multipart quiz import.')
    example = json.loads((root / 'true-false.json').read_text())['example']
    question = {'type': 'TRUE_FALSE', 'difficulty': 'HARD', 'questionText': example['questionText'],
                'content': example['content']}
    quiz = {'title': 'Exact import ' + catalog.rsplit('_', 1)[-1], 'description': 'Synthetic difficulty import',
            'visibility': 'PRIVATE', 'difficulty': 'MEDIUM', 'estimatedTime': 5, 'questions': [question]}
    repeat = root / IMPORT_FILES[0]
    local.save_private(repeat, [quiz])

    fields = {'format': 'JSON_EDITABLE', 'strategy': 'UPSERT_BY_CONTENT_HASH'}
    boundary = uuid.uuid4().hex
    parts = [
        f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
        for key, value in fields.items()
    ]
    parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{repeat.name}"\r\n'
                 'Content-Type: application/json\r\n\r\n'.encode() + repeat.read_bytes())
    parts.append(f'\r\n--{boundary}--\r\n'.encode())
    request = Request(local.BASE_URL + route, data=b''.join(parts), method='POST', headers={
        'Authorization': 'Bearer ' + token, 'Content-Type': f'multipart/form-data; boundary={boundary}',
        'Accept': 'application/json'})
    with local.HTTP.open(request, timeout=30) as response:
        result = json.load(response)
        local.require(response.status == 200 and result['created'] == 1 and result['failed'] == 0,
                      'The disposable import fixture was not created.')
    row, = database(f"""
        SELECT BIN_TO_UUID(z.quiz_id), BIN_TO_UUID(m.question_id)
        FROM quizzes z JOIN quiz_questions m ON m.quiz_id=z.quiz_id
        WHERE z.creator_id={local.identifier(owner['id'])} AND z.title={local.text_literal(quiz['title'])};
        """, catalog)
    quiz_id, question_id = row.split('\t')
    updated = local.api('PATCH', '/api/v1/questions/' + question_id, {
        'type': question['type'], 'questionText': question['questionText'], 'content': question['content'],
        'difficultyLevel': {'scaleVersion': 'difficulty-scale/v1', 'grade': 5}}, token=token)
    local.require(updated['difficultyLevel']['grade'] == 5, 'The disposable import question did not retain grade 5.')

    conflicting = dict(question, id=question_id, difficulty='MEDIUM')
    local.save_private(root / IMPORT_FILES[1], [dict(quiz, id=quiz_id, questions=[conflicting])])
    local.save_private(root / IMPORT_FILES[2], [dict(quiz, id=peer_quiz, questions=[dict(question, id=question_id)])])
    return question_id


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
    peer = state['users']['author_b']
    peer_group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_b'))
    peer_group['quiz']['title'] = 'Peer import fixture ' + catalog.rsplit('_', 1)[-1]
    peer_group['questions'] = []
    peer_token = local.login(peer)
    try:
        local.seed_set(peer_group, state, peer_token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=peer_token, expected=204)

    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Difficulty fixture ' + catalog.rsplit('_', 1)[-1]
    group['questions'] = []
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
        values['q1067ImportedQuestion'] = seed_import_case(root, catalog, author, token,
                                                          state['sets'][peer_group['key']]['id'])
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    values['q1067Quiz'] = state['sets'][group['key']]['id']
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable question difficulty fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()]})


def check(root, catalog):
    environment = json.loads((root / 'runner.private.json').read_text())
    inputs = {value['key']: value['value'] for value in environment['values']}
    quiz_id = local.identifier(inputs['q1067Quiz'])
    local.require(database(f'SELECT COUNT(*) FROM quiz_publications WHERE quiz_id={quiz_id};', catalog) == ['2'],
                  'Expected exactly two committed publications after replay.')
    rows = database(f"""
        SELECT r.publication_version, q.difficulty_grade, BIN_TO_UUID(r.revision_id)
        FROM quiz_publication_receipts r JOIN quiz_revision_items i ON i.quiz_revision_id=r.revision_id
        JOIN question_revisions q ON q.id=i.question_revision_id
        WHERE r.quiz_id={quiz_id} ORDER BY r.publication_version, i.authored_position;
        """, catalog)
    history = [row.split('\t') for row in rows]
    local.require([row[:2] for row in history] == [['1', '5'], ['1', '1'], ['2', '2'], ['2', '1']],
                  'Unexpected committed question difficulty history.')
    original_import = json.loads((root / IMPORT_FILES[1]).read_text())[0]
    original_question = local.identifier(inputs['q1067ImportedQuestion'])
    imported_quiz = local.identifier(original_import['id'])
    local.require(database(f"""
        SELECT COUNT(*) FROM questions q JOIN quiz_questions m ON m.question_id=q.id
        WHERE q.id={original_question} AND q.difficulty_grade=5 AND m.quiz_id={imported_quiz};
        """, catalog) == ['1'], 'The repeat import did not retain the original question and grade.')
    foreign_quiz = local.identifier(json.loads((root / IMPORT_FILES[2]).read_text())[0]['id'])
    local.require(database(f'SELECT COUNT(*) FROM quiz_questions WHERE quiz_id={foreign_quiz};', catalog) == ['0'],
                  'The denied import changed the other author’s quiz.')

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
    quiz = inputs['q1067Quiz']
    token = local.login(state['users']['author_a'])
    try:
        for revision, grades in [(history[0][2], [5, 1]), (history[2][2], [2, 1])]:
            snapshot = local.api('GET', path.format(quizId=quiz, revisionId=revision), token=token)
            items = snapshot['sections'][0]['items']
            local.require([item['difficultyLevel']['grade'] for item in items] == grades,
                          'The restarted application did not return the committed grades.')
        imported = local.api('GET', '/api/v1/questions/' + inputs['q1067ImportedQuestion'], token=token)
        local.require(imported['difficultyLevel']['grade'] == 5,
                      'The restarted application did not return the imported question’s precise grade.')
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
    for name in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json', *IMPORT_FILES):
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
                execute(runner + ['run', str(local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'),
                                  '--folder', FOLDER, '--environment', str(root / 'runner.private.json'),
                                  '--working-dir', str(root), '--no-insecure-file-read',
                                  '--ignore-redirects', '--reporter-cli-no-console'], root / 'postman.log')
                check(root, catalog)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
