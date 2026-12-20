"""Use the verified backend on the dedicated localhost stack with a disposable catalog."""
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


LABEL = 'quizmaker.scenario-authoring-fixture'
PREFIX = 'quizmaker-1074-postman-'
EXTENDED_PREFIX = 'quizmaker-1076-postman-'
FOLDER = '53 Scenario publication and preview'
EXTENDED_FOLDER = '58 Versioned scenario rules'
PUBLICATIONS = '/api/v1/quizzes/{quizId}/publications'
SCENARIOS = PUBLICATIONS + '/scenarios'
PREVIEW = SCENARIOS + '/{revisionId}/preview'
PROMPTS = ('Is the opening sentence grammatical?', 'Advanced grammar practice', 'Review the grammar explanation')
CATALOG = re.compile(r'quizmaker_(1074|1076)_[a-f0-9]{12}')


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


def prepare(root, extended):
    local.check_target()
    local.require(configured_files() == str(CONFIG) and not owner(), 'Another local fixture owns the application.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected a single verified backend JAR.')
    jar = jars[0]
    catalog = f'quizmaker_{1076 if extended else 1074}_' + uuid.uuid4().hex[:12]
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


def seed(root, catalog, spec, extended):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] == 'author_a' or not extended and persona['key'] == 'author_b':
            local.seed_user(persona, state)
    author = state['users']['author_a']
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Scenario fixture ' + catalog.rsplit('_', 1)[-1]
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

    if extended:
        seed_extended(root, spec, quiz, base, author)
        return quiz

    foreign = state['users']['author_b']
    command = example(spec['paths'][SCENARIOS]['post'], 'Score-based v1 scenario')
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


def seed_extended(root, spec, quiz, base, author):
    command = example(spec['paths'][SCENARIOS]['post'], 'Track choice and points')
    command.update(commandId=str(uuid.uuid4()), baseRevisionId=base['quizRevisionId'],
                   expectedPublicationVersion=base['publicationVersion'])
    entry, choice, advanced, fallback = command['nodes']
    ids = {node['id']: str(uuid.uuid4()) for node in command['nodes']}
    for node in command['nodes']:
        node['id'] = ids[node['id']]
    entry['questionRevisionId'] = base['questionRevisionIds'][0]
    command['entryNodeId'] = entry['id']
    programming, design = choice['routingChoice']['options']
    for option in (programming, design):
        option['id'] = str(uuid.uuid4())
    for edge in command['edges']:
        edge.update(id=str(uuid.uuid4()), **{'from': ids[edge['from']], 'to': ids[edge['to']]})
    rule = next(edge['condition']['predicate'] for edge in command['edges'] if 'condition' in edge)
    selection = next(predicate for predicate in rule['predicates'] if predicate['type'] == 'SELECTION')
    selection.update(nodeId=choice['id'], optionIds=[programming['id']])
    preview = example(spec['paths'][PREVIEW]['post'], 'Try a true or false response')
    preview['steps'][0]['nodeId'] = entry['id']
    positive, lower, other_track = (copy.deepcopy(preview) for _ in range(3))
    lower['steps'][0]['response']['answer'] = False
    for sample, option in ((positive, programming), (lower, programming), (other_track, design)):
        sample['steps'].append({'nodeId': choice['id'], 'response': {'type': 'MCQ_SINGLE', 'selectedOptionId': option['id']}})
    data = {'baseUrl': local.BASE_URL, 'q1076Quiz': quiz, 'q1076AuthorUsername': author['username'],
            'q1076AuthorPassword': author['password'], 'q1076Advanced': advanced['id'], 'q1076Fallback': fallback['id'],
            'q1076ChoiceNode': choice['id'], 'q1076Programming': programming['id'], 'q1076Design': design['id'],
            'q1076Command': json.dumps(command), 'q1076Choice': json.dumps(preview), 'q1076Combined': json.dumps(positive),
            'q1076Lower': json.dumps(lower), 'q1076DifferentChoice': json.dumps(other_track)}
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable versioned scenario fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in data.items()]})


def check(catalog, quiz, extended):
    key = local.identifier(quiz)
    rows = database(f"""
        SELECT COUNT(*), MIN(g.node_count), MIN(g.schema_version),
               (SELECT COUNT(*) FROM quiz_publications WHERE quiz_id={key}),
               (SELECT COUNT(*) FROM attempts WHERE quiz_id={key}),
               (SELECT COUNT(*) FROM quiz_revision_items i JOIN quiz_revisions v ON v.id=i.quiz_revision_id
                JOIN question_revisions q ON q.id=i.question_revision_id
                WHERE v.quiz_id={key} AND q.schema_version=2)
        FROM quiz_scenario_author_receipts r JOIN quiz_scenario_graphs g ON g.quiz_revision_id=r.revision_id
        WHERE r.quiz_id={key} AND g.entry_node_id IS NOT NULL;
        """, catalog)
    version, routing_choices = (2, 1) if extended else (1, 0)
    local.require(rows == [f'1\t4\t{version}\t1\t0\t{routing_choices}'],
                  'Unexpected durable scenario, flat publication, attempt or routing choice count.')
    print(f'Observed one sealed v{version} scenario and author receipt, four nodes, one flat publication, '
          f'zero attempts and {routing_choices} routing choices.')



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
        raise SystemExit('Usage: scenario_authoring.py contract|run|cleanup /private/tmp/quizmaker-{1074,1076}-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith((PREFIX, EXTENDED_PREFIX))
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private scenario scratch directory.')
    extended = root.name.startswith(EXTENDED_PREFIX)
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying it.')
        try:
            catalog = prepare(root, extended)
            _, spec = read_contract(root)
            if sys.argv[1] == 'run':
                quiz = seed(root, catalog, spec, extended)
                installed = shutil.which('newman')
                runner = [installed] if installed else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
                execute(runner + ['run',
                         str(local.ROOT / 'postman/QuizMaker.postman_collection.json'), '--folder', EXTENDED_FOLDER if extended else FOLDER,
                         '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
                         '--reporter-cli-no-console'], root / 'postman.log')
                check(catalog, quiz, extended)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
