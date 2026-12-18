"""Use the verified backend on the dedicated localhost stack with a disposable catalog."""
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import sys
import uuid

from formal_assignment import CONFIG, example, execute, local, switch_app


LABEL = 'quizmaker.scenario-authoring-fixture'
PREFIX = 'quizmaker-1074-postman-'
FOLDER = '53 Scenario publication and preview'
PUBLICATIONS = '/api/v1/quizzes/{quizId}/publications'
SCENARIOS = PUBLICATIONS + '/scenarios'
PREVIEW = SCENARIOS + '/{revisionId}/preview'
PROMPTS = ('Is the opening sentence grammatical?', 'Advanced grammar practice', 'Review the grammar explanation')
CATALOG = re.compile(r'quizmaker_1074_[a-f0-9]{12}')


def database(statement, catalog=None):
    if catalog is not None:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected scenario catalog.')
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    args += ['--database', catalog] if catalog else []
    return local.docker(*args, stdin=statement).splitlines()


def owner():
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + LABEL + '"}}', local.APP)


def configured_files():
    return local.docker('inspect', '--format', '{{index .Config.Labels "com.docker.compose.project.config_files"}}', local.APP)


def prepare(root):
    local.check_target()
    local.require(configured_files() == str(CONFIG) and not owner(), 'Another local fixture owns the application.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected a single verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_1074_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})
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
    with jar.open('rb') as binary:
        digest = hashlib.file_digest(binary, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The local application differs from the verified JAR.')
    return catalog


def read_contract(root):
    discovery = local.api('GET', '/api/v1/api-summary')
    spec = local.api('GET', '/v3/api-docs/quizzes')
    local.save_private(root / 'discovery.json', discovery)
    local.save_private(root / 'quizzes.json', spec)
    return discovery, spec


def seed(root, catalog, spec):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] in ('author_a', 'author_b'):
            local.seed_user(persona, state)
    author = state['users']['author_a']
    foreign = state['users']['author_b']
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Scenario fixture ' + catalog.removeprefix('quizmaker_1074_')
    template = next(question for question in group['questions'] if question['request']['type'] == 'TRUE_FALSE')
    group['questions'] = []
    for index, prompt in enumerate(PROMPTS):
        question = copy.deepcopy(template)
        question['key'] = f'scenario-{index}'
        question['request']['questionText'] = prompt
        question['request']['content'] = {'answer': True}
        group['questions'].append(question)

    token = local.login(author)
    try:
        local.seed_set(group, state, token)
        saved = state['sets'][group['key']]
        quiz = saved['id']
        flat = example(spec['paths'][PUBLICATIONS]['post'])
        flat.update(commandId=str(uuid.uuid4()), questionOrder=list(saved['questions'].values()))
        base = local.api('POST', PUBLICATIONS.format(quizId=quiz), flat, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    command = example(spec['paths'][SCENARIOS]['post'])
    command.update(commandId=str(uuid.uuid4()), baseRevisionId=base['quizRevisionId'],
                   expectedPublicationVersion=base['publicationVersion'])
    for node, question_revision in zip(command['nodes'], base['questionRevisionIds'], strict=True):
        node.update(id=str(uuid.uuid4()), type='ITEM', questionRevisionId=question_revision)
    entry, advanced, explanation = [node['id'] for node in command['nodes']]
    command['entryNodeId'] = entry
    for edge, destination in zip(command['edges'], (advanced, explanation), strict=True):
        edge.update(id=str(uuid.uuid4()), **{'from': entry}, to=destination)
    terminal = str(uuid.uuid4())
    command['nodes'].append({'id': terminal, 'type': 'TERMINAL'})
    command['edges'].extend({'id': str(uuid.uuid4()), 'from': source, 'to': terminal}
                            for source in (advanced, explanation))
    first = example(spec['paths'][PREVIEW]['post'], 'Open the first item')
    full = example(spec['paths'][PREVIEW]['post'], 'Try a true or false response')
    full['steps'][0]['nodeId'] = entry
    fallback = copy.deepcopy(full)
    fallback['steps'][0]['response']['answer'] = False
    finish = copy.deepcopy(full)
    finish['steps'].append({'nodeId': advanced})
    wrong_route = copy.deepcopy(full)
    wrong_route['steps'].append({'nodeId': explanation})
    conflict = copy.deepcopy(command)
    conflict['edges'][0]['condition']['score'] = 'NOT_FULL_CREDIT'
    data = {'baseUrl': local.BASE_URL, 'q1074Quiz': quiz,
            'q1074Command': json.dumps(command), 'q1074Conflict': json.dumps(conflict),
            'q1074First': json.dumps(first), 'q1074Full': json.dumps(full), 'q1074Fallback': json.dumps(fallback),
            'q1074Finish': json.dumps(finish), 'q1074WrongRoute': json.dumps(wrong_route)}
    for prefix, account in [('q1074Author', author), ('q1074Foreign', foreign)]:
        data.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable scenario authoring fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in data.items()]})
    return quiz


def check(catalog, quiz):
    key = local.identifier(quiz)
    rows = database(f"""
        SELECT COUNT(*), MIN(g.node_count),
               (SELECT COUNT(*) FROM quiz_publications WHERE quiz_id={key}),
               (SELECT COUNT(*) FROM attempts WHERE quiz_id={key})
        FROM quiz_scenario_author_receipts r JOIN quiz_scenario_graphs g ON g.quiz_revision_id=r.revision_id
        WHERE r.quiz_id={key} AND g.entry_node_id IS NOT NULL;
        """, catalog)
    local.require(rows == ['1\t4\t1\t0'], 'Unexpected durable scenario, flat publication or attempt count.')
    print('Observed one sealed scenario and author receipt, four nodes, one flat publication and zero attempts.')



def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    catalog = json.loads(state.read_text())['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected scenario catalog.')
    current = owner()
    local.require(current == catalog or not current and configured_files() == str(CONFIG),
                  'Another local fixture owns the application. Keep this run for recovery.')
    if current == catalog:
        switch_app(root)
        local.require(not owner() and configured_files() == str(CONFIG), 'The previous application was not restored.')
    query = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
    grants = f"""
        SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES
        WHERE TABLE_SCHEMA='{catalog}' AND GRANTEE=CONCAT(QUOTE('quizmaker'), '@', QUOTE('%')) LIMIT 1;
        """
    if database(grants):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(query):
        database(f"DROP DATABASE `{catalog}`;")
    local.require(not database(query) and not database(grants), 'The disposable catalog or grant still exists.')
    for name in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    print('The previous localhost app is healthy and the owned catalog and private settings are removed.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit('Usage: scenario_authoring.py contract|run|cleanup /private/tmp/quizmaker-1074-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #1074 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying it.')
        try:
            catalog = prepare(root)
            _, spec = read_contract(root)
            if sys.argv[1] == 'run':
                quiz = seed(root, catalog, spec)
                execute(['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
                         str(local.ROOT / 'postman/QuizMaker.postman_collection.json'), '--folder', FOLDER,
                         '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
                         '--reporter-cli-no-console'], root / 'postman.log')
                check(catalog, quiz)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
