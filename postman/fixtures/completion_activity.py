"""Run the completion-only activity scenario on the dedicated localhost stack."""
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
import uuid

from formal_assignment import CONFIG, example, execute, local, switch_app
from scenario_authoring import PUBLICATIONS


LABEL = 'quizmaker.completion-activity-fixture'
PREFIX = 'quizmaker-1063-postman-'
CATALOG = re.compile(r'quizmaker_1063_[a-f0-9]{12}')
FOLDER = '56 Completion-only activity'


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog is not None:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected completion activity catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def label(key):
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + key + '"}}', local.APP)


def base_configuration():
    return label('com.docker.compose.project.config_files') == str(CONFIG)


def prepare(root):
    local.check_target()
    local.require(base_configuration() and not label(LABEL), 'Another fixture owns the localhost app.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_1063_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    flags = ('COMPLETION_ACTIVITY_START_ENABLED', 'UNGRADED_PARTICIPANT_ENABLED', 'PARTICIPANT_VIEW_ENABLED',
             'RESPONSE_ACCEPTANCE_ENABLED', 'SUBMISSION_ENABLED')
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'environment': {**{'QUIZMAKER_ATTEMPTS_' + flag: 'true' for flag in flags},
                        'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                        '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'},
        'volumes': [f'{jar}:/app/app.jar:ro'],
    }}})
    switch_app(root, overlay)
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The localhost application differs from the verified build.')
    (root / 'jar.sha256').write_text(digest + '\n')
    return catalog


def contract(root):
    endpoints = {'discovery': '/api/v1/api-summary', 'auth': '/v3/api-docs/auth', 'quizzes': '/v3/api-docs/quizzes',
                 'attempts-v2': '/v3/api-docs/attempts-v2'}
    documents = {name: local.api('GET', url) for name, url in endpoints.items()}
    for name, doc in documents.items():
        local.save_private(root / (name + '.json'), doc)
    return documents


def seed(root, catalog, documents):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    local.seed_user(next(persona for persona in personas if persona['key'] == 'author_a'), state)
    author = state['users']['author_a']
    database(f"""
        INSERT INTO roles(role_name,is_default) VALUES ('activity-participant',FALSE);
        SET @role=LAST_INSERT_ID();
        INSERT INTO role_permissions(role_id,permission_id)
            SELECT @role, permission_id FROM permissions WHERE permission_name IN ('ATTEMPT_CREATE','ATTEMPT_READ');
        INSERT INTO user_roles(user_id,role_id) VALUES ({local.identifier(author['id'])},@role);
        """, catalog)
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Reflection ' + catalog.removeprefix('quizmaker_1063_')
    template = next(question for question in group['questions'] if question['request']['type'] == 'TRUE_FALSE')
    group['questions'] = []
    for key, prompt in [('required', 'I tried the exercise'), ('optional', 'I discussed the exercise')]:
        question = copy.deepcopy(template)
        question['key'] = key
        question['request'].update(questionText=prompt, content={'answer': True})
        group['questions'].append(question)

    paths = documents['quizzes']['paths']
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
        saved = state['sets'][group['key']]
        quiz = saved['id']
        flat = example(paths[PUBLICATIONS]['post'])
        flat.update(commandId=str(uuid.uuid4()), questionOrder=list(saved['questions'].values()))
        revision = local.api('POST', PUBLICATIONS.format(quizId=quiz), flat, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    publication = example(paths[PUBLICATIONS + '/activities']['post'])
    publication.update(commandId=str(uuid.uuid4()), quizRevisionId=revision['quizRevisionId'],
                       quizPublicationVersion=revision['publicationVersion'], expectedActivityVersion=0,
                       requiredQuestionRevisionIds=revision['questionRevisionIds'][:1])
    attempts = documents['attempts-v2']['paths']
    launch = '/api/v2/attempts/quizzes/{quizId}/activities/{publicationId}'
    participant = '/api/v2/attempts/{attemptId}'
    data = {'baseUrl': local.BASE_URL, 'q1063Quiz': quiz, 'q1063Publication': json.dumps(publication),
            'q1063StartExample': json.dumps(example(attempts[launch]['post'])),
            'q1063ResponseExample': json.dumps(example(attempts[participant + '/responses']['post'])),
            'q1063SubmitExample': json.dumps(example(attempts[participant + '/submit']['post'], 'Flat attempt')),
            'q1063Username': author['username'], 'q1063Password': author['password']}
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable completion activity fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in data.items()]})
    return quiz


def check(catalog, quiz):
    key = local.identifier(quiz)
    rows = database(f"""
        SELECT COUNT(DISTINCT a.id), COUNT(DISTINCT n.id), COUNT(DISTINCT b.attempt_id),
               SUM(u.normalized_response IS NULL AND u.id IS NOT NULL),
               (SELECT COUNT(*) FROM attempt_command_receipt
                     WHERE context_id={key} AND operation='START' AND status='COMMITTED'),
               (SELECT COUNT(*) FROM attempt_allowance_scope x JOIN quiz_revisions r ON r.id=x.revision_id
                     WHERE r.quiz_id={key}),
               (SELECT COUNT(*) FROM attempt_submission s JOIN attempt_form f ON f.id=s.form_id
                     JOIN quiz_revisions r ON r.id=f.quiz_revision_id WHERE r.quiz_id={key})
        FROM quiz_activity_publications a
        JOIN attempt_activity_notice n ON n.publication_id=a.id
        JOIN attempt_activity_publication_binding b ON b.notice_id=n.id
        LEFT JOIN attempt_ungraded_participation u ON u.attempt_id=b.attempt_id WHERE a.quiz_id={key};
        """, catalog)
    local.require(rows == ['1\t1\t1\t1\t1\t0\t0'], 'Unexpected durable publication, notice, attempt or participation.')
    print('One publication, one notice, one attempt and one participation without a retained answer, assessment allowance or scored submission.')


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    catalog = json.loads(state.read_text())['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected completion activity catalog.')
    owner = label(LABEL)
    local.require(owner == catalog or not owner and base_configuration(), 'Another fixture owns the localhost app.')
    if owner == catalog:
        switch_app(root)
        local.require(not label(LABEL) and base_configuration(), 'The previous application was not restored.')
    schemas = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
    grants = f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE TABLE_SCHEMA='{catalog}' LIMIT 1;"
    if database(grants):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(schemas):
        database(f"DROP DATABASE `{catalog}`;")
    local.require(not database(schemas) and not database(grants), 'The disposable catalog or its grant still exists.')
    for filename in ('runtime.json', 'users.private.json', 'runner.private.json', 'overlay.json'):
        (root / filename).unlink(missing_ok=True)
    print('Restored the previous local application and removed the owned catalog, grant and private settings.')


def main():
    modes = ('contract', 'run', 'cleanup')
    if len(sys.argv) != 3 or sys.argv[1] not in modes:
        raise SystemExit('Usage: completion_activity.py contract|run|cleanup /private/tmp/quizmaker-1063-postman-...')
    mode, root = sys.argv[1], Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #1063 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if mode == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying.')
        try:
            catalog = prepare(root)
            documents = contract(root)
            if mode == 'run':
                quiz = seed(root, catalog, documents)
                installed = shutil.which('newman')
                runner = [installed] if installed else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
                execute(runner + ['run',
                         str(local.ROOT / 'postman/QuizMaker.postman_collection.json'), '--folder', FOLDER,
                         '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
                         '--reporter-cli-no-console'], root / 'postman.log')
                check(catalog, quiz)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
