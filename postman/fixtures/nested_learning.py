"""Run the nested Learning scenario against the verified build in a disposable localhost catalog."""
import copy
from datetime import datetime
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
import uuid

from formal_assignment import COMPOSE, CONFIG, example, execute, local, switch_app


PREFIX = 'quizmaker-1083-postman-'
CATALOG = re.compile(r'quizmaker_(1082|1083|1084)_[a-f0-9]{12}')
LABEL = 'quizmaker.nested-learning-fixture'
FOLDER = '62 Nested Learning review'


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected nested Learning catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def label(name):
    return local.docker('inspect', '--format', '{{index .Config.Labels "' + name + '"}}', local.APP)


def base_application():
    return label('com.docker.compose.project.config_files') == str(CONFIG) and not label(LABEL)


def image():
    return local.docker('inspect', '--format', '{{.Image}}', local.APP)


def prepare(root, *, issue='1083', extra_environment=None):
    local.check_target()
    local.require(base_application(), 'Another fixture owns the localhost app.')
    previous = image()
    configured = local.docker('inspect', '--format', '{{.Config.Image}}', local.APP)
    local.require(local.docker('image', 'inspect', '--format', '{{.Id}}', configured) == previous,
                  'Restore the original app image tag before switching fixtures.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    opt_in = {'1082': 'QUIZMAKER_LEARNING_SESSIONS_ENABLED',
              '1083': 'QUIZMAKER_LEARNING_NESTED_SESSIONS_ENABLED',
              '1084': 'QUIZMAKER_LEARNING_HISTORY_SESSIONS_ENABLED'}[issue]
    catalog = f'quizmaker_{issue}_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog, 'previousImage': previous})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'environment': {
            'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                                    '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
            opt_in: 'true',
            **(extra_environment or {}),
        },
        'volumes': [f'{jar}:/app/app.jar:ro'],
    }}})
    switch_app(root, overlay)
    with jar.open('rb') as archive:
        digest = hashlib.file_digest(archive, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The localhost app differs from the verified JAR.')
    (root / 'jar.sha256').write_text(digest + '\n')
    return catalog


def read_contract(root):
    for name, path in {'discovery': '/api/v1/api-summary', 'learning': '/v3/api-docs/learning',
                       'quizzes': '/v3/api-docs/quizzes', 'auth': '/v3/api-docs/auth'}.items():
        local.save_private(root / f'{name}.json', local.api('GET', path))


def seed(root, catalog, *, issue='1083'):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    namespace = f'q{issue}'
    run_marker = catalog.rsplit('_', 1)[-1]
    answer_command = str(uuid.uuid4())
    values = {'baseUrl': local.BASE_URL, namespace + 'Run': run_marker,
              namespace + 'AnswerCommand': answer_command}
    for prefix, key in [(namespace + 'Author', 'author_a'), (namespace + 'Peer', 'author_b')]:
        local.seed_user(next(persona for persona in personas if persona['key'] == key), state)
        account = state['users'][key]
        values.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})

    spec = json.loads((root / 'quizzes.json').read_text())
    route, = (path for path, operations in spec['paths'].items()
              if operations.get('post', {}).get('operationId') == 'publishQuizRevision')
    template = next(group for group in groups if group['ownerPersona'] == 'author_a')
    question = next(question for question in template['questions'] if question['request']['type'] == 'TRUE_FALSE')
    token = local.login(state['users']['author_a'])
    try:
        for suffix in ('Primary', 'Copy'):
            group = copy.deepcopy(template)
            group['key'] = 'nested-' + suffix
            group['quiz']['title'] = 'Biology ' + suffix + ' ' + run_marker
            item = copy.deepcopy(question)
            item['request'].update(questionText='Mitochondria have DNA', content={'answer': True})
            group['questions'] = [item]
            local.seed_set(group, state, token)
            saved = state['sets'][group['key']]
            publish = example(spec['paths'][route]['post'])
            publish.update(commandId=str(uuid.uuid4()), questionOrder=list(saved['questions'].values()))
            publication = local.api('POST', route.format(quizId=saved['id']), publish, token)
            prefix = namespace + suffix
            values.update({prefix + 'Quiz': saved['id'], prefix + 'Revision': publication['quizRevisionId'],
                           prefix + 'Question': publication['questionRevisionIds'][0]})
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    local.save_private(root / 'runner.private.json', {
        'name': f'Disposable Learning fixture #{issue}', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()],
    })
    revisions = (values[namespace + 'PrimaryRevision'], values[namespace + 'CopyRevision'])
    return state['users']['author_a'], answer_command, revisions


def result_scope(revisions):
    # Expired exams from other folders can be graded while Learning is restarting.
    if revisions is None:
        return ''
    primary, copy_id = revisions
    return f'WHERE a.quiz_revision_id IN ({local.identifier(primary)}, {local.identifier(copy_id)})'


def count_query(revisions=None):
    return f"""
        SELECT (SELECT COUNT(*) FROM learning_session WHERE source_kind='NESTED_SET'),
               (SELECT COUNT(*) FROM learning_session_response),
               (SELECT COUNT(*) FROM learning_review_event),
               (SELECT COUNT(*) FROM learning_fsrs_state WHERE sequence=0),
               (SELECT COUNT(*) FROM learning_session_start st
                JOIN learning_session se ON se.id=st.session_id
                JOIN learning_set s ON s.id=se.set_id AND s.learner_id=se.learner_id
                JOIN learning_cycle_session capture ON capture.session_id=st.session_id
                WHERE s.deleted=TRUE AND st.review_mode='PRACTICE' AND st.superseded=TRUE AND capture.released=TRUE),
               (SELECT COUNT(*) FROM attempts),
               (SELECT COUNT(*) FROM attempt_automatic_result a {result_scope(revisions)});
        """


def verify_restart(root, catalog, account, command, baseline=None, *, revisions=None):
    counters = count_query(revisions)
    expected = ['2\t1\t1\t2\t1\t0\t0']
    if baseline is not None:
        from suite_runtime import expected_totals
        expected = expected_totals(baseline, expected)
    local.require(database(counters, catalog) == expected,
                  'Expected one review, one released practice capture, the initial replacement cycle and an independent copy.')
    row, = database(f"""
        SELECT BIN_TO_UUID(r.session_id),BIN_TO_UUID(i.session_item_id),
               DATE_FORMAT(r.next_due_at,'%Y-%m-%dT%H:%i:%s.%fZ')
        FROM learning_session_response r JOIN learning_form_item i
          ON i.form_id=r.form_id AND i.position=r.item_position
        WHERE r.command_id={local.identifier(command)};
        """, catalog)
    session, item, next_due = row.split('\t')

    before = local.docker('inspect', '--format', '{{.State.StartedAt}}', local.APP)
    overlay = root / 'overlay.json'
    execute(COMPOSE + ['-f', str(overlay), 'restart', 'app'], root / 'restart.log')
    switch_app(root, overlay)
    local.require(local.docker('inspect', '--format', '{{.State.StartedAt}}', local.APP) != before,
                  'The nested Learning fixture app did not restart.')
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0]
                  == (root / 'jar.sha256').read_text().strip(), 'The restarted app differs from the verified JAR.')
    token = local.login(account)
    try:
        path = '/api/v1/learning/sessions/' + session
        view = local.api('GET', path, token=token)
        local.require(view['status'] == 'COMPLETED' and view['items'][0]['sourceItemId'] == item,
                      'Restart did not preserve the completed form.')
        replay = local.api('POST', path + '/responses', {'commandId': command, 'expectedSessionVersion': 1,
                           'sourceItemId': item, 'rating': 'GOOD', 'response': {'type': 'TRUE_FALSE', 'answer': True}}, token)
        local.require(replay['completed'] and replay['sourceItemId'] == item
                      and replay['commandId'] == command
                      and datetime.fromisoformat(replay['nextDueAt']) == datetime.fromisoformat(next_due),
                      'Restart did not replay the original response receipt.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    local.require(database(counters, catalog) == expected, 'Restart replay changed the durable outcome.')
    print('Observed one review, a released practice capture, and the original review receipt after restart.')


def cleanup(root, *, issue='1083'):
    state = root / 'runtime.json'
    if not state.exists():
        return
    saved = json.loads(state.read_text())
    catalog = saved['catalog']
    local.require(CATALOG.fullmatch(catalog) and catalog.startswith(f'quizmaker_{issue}_'),
                  'Unexpected Learning fixture catalog.')
    if label(LABEL) == catalog:
        switch_app(root)
    local.require(base_application() and image() == saved['previousImage'],
                  'The original localhost app was not restored. Preserve the run state for recovery.')
    scope = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
    grants = ("SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES "
              f"WHERE TABLE_SCHEMA='{catalog}' AND GRANTEE=CONCAT(QUOTE('quizmaker'),'@',QUOTE('%')) LIMIT 1;")
    if database(grants):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(scope):
        database(f'DROP DATABASE `{catalog}`;')
    local.require(not database(scope) and not database(grants), 'The disposable catalog or grant still exists.')
    for file in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json'):
        (root / file).unlink(missing_ok=True)
    print('Restored the original app and removed the owned catalog, grant, and private settings.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit(f'Usage: nested_learning.py contract|run|cleanup /private/tmp/{PREFIX}...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private nested Learning run directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up the previous run first.')
        try:
            catalog = prepare(root)
            read_contract(root)
            if sys.argv[1] == 'run':
                account, command, _ = seed(root, catalog)
                executable = shutil.which('newman')
                runner = [executable] if executable else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
                execute(runner + ['run', str(local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'), '--folder', FOLDER,
                                  '--environment', str(root / 'runner.private.json'), '--working-dir', str(root),
                                  '--no-insecure-file-read', '--ignore-redirects', '--reporter-cli-no-console'], root / 'postman.log')
                verify_restart(root, catalog, account, command)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
