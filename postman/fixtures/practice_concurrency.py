"""Exercise two independent Postman sessions against one disposable localhost MySQL catalog."""
import argparse
import copy
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import uuid
import zipfile

from formal_assignment import CONFIG, FIXTURES, execute, local, switch_app
from learning_history import PRACTICE_ENVIRONMENT
from nested_learning import image, label

LABEL = 'quizmaker.practice-concurrency-fixture'
CATALOG = re.compile(r'quizmaker_938_[a-f0-9]{12}')
FOLDERS = {'67': '67 Practice concurrent submissions', '68': '68 Drafts and editable responses'}
MYSQL = ['exec', '-i', local.MYSQL, 'sh', '-c',
         'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --unbuffered --skip-column-names "$@"', 'mysql']
require = local.require


def database(query, catalog=None):
    require(not catalog or CATALOG.fullmatch(catalog), 'Unexpected catalog.')
    args = MYSQL + (['--database', catalog] if catalog else [])
    return local.docker(*args, stdin=query).splitlines()


def original_files(profile):
    return str(CONFIG) + (',' + str(profile) if profile else '')


def prepare(root, profile):
    local.check_target()
    require(not (root / 'runtime.json').exists(), 'Use a fresh private run directory.')
    require(not label(LABEL) and label('com.docker.compose.project.config_files') == original_files(profile),
            'The selected profile must match the running localhost app. Check for another fixture.')
    previous = image()
    require(previous == local.docker('image', 'inspect', '--format', '{{.Id}}', 'quizmaker-backend:postman-local'),
            'Restore the previous local image tag first.')
    jar, = (local.ROOT / 'target').glob('QuizMaker-*.jar')
    classes = root / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(FIXTURES / 'PracticeFeedbackFixture.java'),
             str(FIXTURES / 'PracticeConcurrencyLocal.java')], root / 'compile.log')
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    catalog = 'quizmaker_938_' + uuid.uuid4().hex[:12]
    require(not database(f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}'"),
            'Refusing to use an existing catalog.')
    local.save_private(root / 'runtime.json', dict(catalog=catalog, previous=previous, files=original_files(profile),
                                                  jar=digest))
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'environment': {**PRACTICE_ENVIRONMENT,
                        'QUIZMAKER_ATTEMPTS_DRAFT_COMMANDS_ENABLED': 'true',
                        'QUIZMAKER_ATTEMPTS_EDITABLE_RESPONSES_ENABLED': 'true',
                        'QUIZMAKER_ATTEMPTS_NAVIGATION_COMMANDS_ENABLED': 'true',
                        'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
                                                 '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q938:ro'],
    }}})
    switch_app(root, overlay)
    check_runtime(root)
    summary = local.api('GET', '/api/v1/api-summary')
    local.save_private(root / 'discovery.json', summary)
    for group in ('attempts-v2', 'quizzes', 'questions', 'auth'):
        route = '/v3/api-docs/' + group
        require(any(row['specUrl'] == route for row in summary['groups']), 'Missing local contract ' + group)
        local.save_private(root / (group + '.json'), local.api('GET', route))
    print('Loaded local contracts and verified the mounted JAR:', digest, flush=True)


def check_runtime(root):
    state = json.loads((root / 'runtime.json').read_text())
    catalog = state['catalog']
    local.check_target()
    require(CATALOG.fullmatch(catalog) and label(LABEL) == catalog, 'Another app owns the localhost stack.')
    require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == state['jar'],
            'Mounted JAR has changed.')
    return catalog


def publish(template, binary, owner, state, token):
    group = copy.deepcopy(template)
    group.update(key=str(uuid.uuid4()), ownerPersona=owner, questions=[])
    group['quiz']['title'] = 'Concurrent practice ' + group['key']
    for index in range(1, 4):
        question = copy.deepcopy(binary)
        question['key'] = str(index)
        question['request'].update(questionText=f'{index} plus one equals {index + 1}.', content={'answer': True})
        group['questions'].append(question)
    local.seed_set(group, state, token)
    saved = state['sets'][group['key']]
    publication = local.api('POST', f"/api/v1/quizzes/{saved['id']}/publications",
                            {'commandId': str(uuid.uuid4()), 'expectedPublicationVersion': 0,
                             'questionOrder': list(saved['questions'].values())}, token)
    return saved['id'], publication['quizRevisionId'], str(publication['publicationVersion'])


def seed(root, catalog, folders, reverse=False):
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    people, templates = local.load_definitions()
    state = local.load_state(people)
    values = {'baseUrl': local.BASE_URL, 'raceReverse': str(reverse).lower()}
    for prefix, key in [('Owner', 'author_a'), ('Peer', 'author_b')]:
        local.seed_user(next(p for p in people if p['key'] == key), state)
        for field in ('username', 'password', 'id'):
            values['race' + prefix + field.capitalize()] = state['users'][key][field]
    template = next(g for g in templates if g['ownerPersona'] == 'author_a')
    binary = next(q for q in template['questions'] if q['request']['type'] == 'TRUE_FALSE')
    setups = {'author_a': [], 'author_b': []}
    if '67' in folders:
        setups['author_a'].append(('Owner', 'public'))
        setups['author_b'].append(('Peer', 'public'))
    if '68' in folders:
        setups['author_a'].extend([('Draft', 'draft'), ('Editable', 'editable')])
    args = []
    # Use one setup login per author. Both folders still issue independent device sessions.
    for owner, publications in setups.items():
        if not publications:
            continue
        account = state['users'][owner]
        token = local.login(account)
        try:
            for suffix, mode in publications:
                quiz, revision, version = publish(template, binary, owner, state, token)
                prefix = 'race' + suffix
                values.update({prefix + 'Quiz': quiz, prefix + 'Revision': revision, prefix + 'Version': version})
                args.extend([mode, account['username'], quiz, revision, version])
        finally:
            local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    output = local.docker('exec', local.APP, 'java', '-Dloader.path=/q938/', '-Dloader.main=PracticeConcurrencyLocal',
                          '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                          catalog, *args)
    if '68' in folders:
        for mode in ['draft', 'editable']:
            attempt, = re.findall('^Q938 ' + mode + r' ([a-f0-9-]+)$', output, re.M)
            values['race' + mode.capitalize() + 'Attempt'] = str(uuid.UUID(attempt))
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable local practice sessions', '_postman_variable_scope': 'environment',
        'values': [{'key': k, 'value': v, 'enabled': True, 'type': 'secret'} for k, v in values.items()]})
    print('Prepared private owner and peer publications for', ', '.join(folders), flush=True)
    return values


def cleanup(root, profile):
    state = root / 'runtime.json'
    if not state.exists():
        return
    saved = json.loads(state.read_text())
    catalog = saved['catalog']
    require(CATALOG.fullmatch(catalog) and saved['files'] == original_files(profile),
            'Check the original catalog and profile before cleanup.')
    if label(LABEL) == catalog:
        switch_app(root, profile)
    require(not label(LABEL) and image() == saved['previous']
            and label('com.docker.compose.project.config_files') == saved['files'],
            'The original localhost app was not restored. Preserve the run for recovery.')
    scope = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}'"
    grant = f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE table_schema='{catalog}' LIMIT 1"
    if database(grant):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(scope):
        database(f"DROP DATABASE `{catalog}`;")
    require(not database(scope) and not database(grant), 'Disposable schema or grant still exists.')
    for name in ('runner.private.json', 'users.private.json', 'overlay.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        if (root / name).is_dir():
            shutil.rmtree(root / name)
    state.unlink()
    print('Restored the original app and removed only the owned catalog, grant and local credentials.', flush=True)


def metrics():
    rows = database("SELECT name, count FROM information_schema.innodb_metrics "
                    "WHERE name IN ('lock_deadlocks','lock_timeouts') AND status='enabled' ORDER BY name")
    require(len(rows) == 2, 'InnoDB counters must be available for this run.')
    return tuple(int(row.split('\t')[1]) for row in rows)


class Contention:
    """Hold a row without changing it. Observe actual waiters before releasing it."""
    def __init__(self, catalog):
        self.catalog = catalog
        self.process = subprocess.Popen(['docker', *MYSQL, '--database', catalog],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.query("SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED; SET SESSION innodb_lock_wait_timeout=5")

    def query(self, sql):
        self.process.stdin.write(sql + ";\nSELECT 'END938';\n")
        self.process.stdin.flush()
        rows = []
        for line in self.process.stdout:
            if line.strip() == 'END938':
                return rows
            rows.append(line.strip())
        raise RuntimeError('The MySQL observer disconnected.')

    def observe(self, values, tag, ready=None):
        revision = local.identifier(values['raceOwnerRevision' if tag in ('Answers','Submissions') else 'raceEditableRevision'])
        attempt, = self.query(f"SELECT BIN_TO_UUID(attempt_id) FROM attempt_start_binding WHERE revision_id={revision}")
        peer = '1'
        if tag == 'Answers':
            other = local.identifier(values['racePeerRevision'])
            peer = f"""(SELECT COUNT(*) FROM attempt_accepted_response r JOIN attempt_start_binding b
                        ON b.attempt_id=r.attempt_id WHERE b.revision_id={other})"""
        try:
            held = self.query(f"START TRANSACTION; SELECT 1 FROM attempt_lifecycle_state "
                              f"WHERE attempt_id={local.identifier(attempt)} FOR UPDATE")
            require(held == ['1'], 'Could not lock the expected attempt.')
            if ready:
                ready()
            until = time.monotonic() + 7
            peak = 0
            while time.monotonic() < until:
                row, = self.query(f"""
                    WITH RECURSIVE waiting(thread_id) AS (
                        SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID=CONNECTION_ID()
                        UNION DISTINCT
                        SELECT w.REQUESTING_THREAD_ID FROM performance_schema.data_lock_waits w
                        JOIN waiting ON waiting.thread_id=w.BLOCKING_THREAD_ID
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA='{self.catalog}'
                    )
                    SELECT COUNT(*)-1, {peer} FROM waiting""")
                count, committed = map(int, row.split('\t'))
                peak = max(peak, count)
                if count >= 2 and committed == 1:
                    print(tag, 'simultaneous MySQL waiters:', count,
                          'peer already committed' if tag == 'Answers' else '', flush=True)
                    return True
                time.sleep(.04)
            print(tag, 'overlap not proven, peak waiters:', peak, flush=True)
            return False
        finally:
            self.query('ROLLBACK')

    def close(self):
        self.process.stdin.close()
        self.process.wait(timeout=10)


def run_folder(root, catalog, values, number, report=None, on_line=None):
    executable = shutil.which('newman')
    cli = [executable] if executable else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
    args = cli + ['run', str(local.ROOT / 'postman/QuizMaker.postman_collection.json'),
                  '--folder', FOLDERS[number], '--environment', str(root / 'runner.private.json'),
                  '--working-dir', str(root), '--ignore-redirects', '--no-insecure-file-read',
                  '--disable-unicode', '--color', 'off', '--reporter-cli-no-console',
                  '--timeout', '160000', '--timeout-request', '18000', '--delay-request', '200']
    before = metrics()
    observer = Contention(catalog)
    observed = set()
    answer = None
    try:
        with subprocess.Popen(args, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as process:
            try:
                with (root / f'newman-{number}.log').open('w') as log:
                    for line in process.stdout:
                        if on_line:
                            on_line(line)
                        marker = re.search(r'Pass\s+Q(?:67|68) barrier (Answers|Submissions|Edits|Finalization)', line)
                        if marker and marker[1] not in observed:
                            observed.add(marker[1])
                            if not observer.observe(values, marker[1]):
                                observed.add('unproven')
                        won = re.search(r'Pass\s+Q(?:67 persisted|68 final) answer (true|false)', line)
                        if won:
                            answer = won[1]
                        # Never persist raw CLI output, arbitrary error details, headers or bodies.
                        if re.search(r'^Sub-folder Q(?:67|68) \d\d |^\s+(?:Pass|\d+\.)\s+(?!AssertionError).*HTTP \d{3}'
                                     r'|^\|\s+(?:assertions|requests|test-scripts)\s+\|', line):
                            log.write(line.rstrip() + '\n')
                        status = re.search(r'\[(\d{3}) [A-Za-z ]+,', line)
                        if status and int(status[1]) >= 400:
                            log.write('Response status ' + status[1] + '\n')
                        if 'expected' in line and 'application/problem+json' in line:
                            if report is not None:
                                report['problemMediaMismatches'] = report.get('problemMediaMismatches', 0) + 1
                            log.write(' '.join(re.findall(r'application/[a-z+.-]+', line)) + '\n')
                        failure = re.search(r'^\s*(\d+\.\s+\w*Error)\b', line)
                        if failure:
                            log.write(failure[1] + '\n')
                        if re.search(r'\b(?:requests|assertions)\s+\|', line):
                            print(line.strip())
                result = process.wait()
            except BaseException:
                process.terminate()
                raise
    finally:
        observer.close()
        after = metrics()
        print('InnoDB deadlocks / lock timeouts, before and after:', before, after, flush=True)
    expected = {'Answers', 'Submissions'} if number == '67' else {'Edits', 'Finalization'}
    if report is not None:
        report.update(exit=result, observed=sorted(observed), metricsBefore=before, metricsAfter=after)
    print('Newman exit', result, 'observations', sorted(observed), flush=True)
    return result == 0 and observed == expected and before == after and answer is not None, answer



def verify(catalog, values, number, winner):
    """Compare HTTP winners to committed evidence on fresh MySQL connections, including failed runs."""
    require(winner in ('true', 'false'), 'No winning response captured.')
    people = ','.join(local.identifier(values[key]) for key in ('raceOwnerId', 'racePeerId'))
    require(database(f'SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL AND user_id IN ({people})', catalog) == ['0'],
            'A fixture session was left open.')
    for suffix in (['Owner', 'Peer'] if number == '67' else ['Draft', 'Editable']):
        rev = local.identifier(values['race' + suffix + 'Revision'])
        user = local.identifier(values['racePeerId' if suffix == 'Peer' else 'raceOwnerId'])
        identity, = database(f"SELECT BIN_TO_UUID(attempt_id) FROM attempt_start_binding "
                             f"WHERE revision_id={rev} AND user_id={user}", catalog)
        attempt = local.identifier(identity)
        require(database(f"SELECT COUNT(*) FROM attempt_command_receipt WHERE attempt_id={attempt} "
                         "AND status <> 'COMMITTED'", catalog) == ['0'], 'An unfinished receipt remains.')
        terminal = suffix in ('Owner', 'Editable')
        lifecycle = database(f"""SELECT l.execution_state,l.answer_collection_state,s.accepted_count,s.unanswered_count,
                (s.state_version=l.row_version) FROM attempt_lifecycle_state l
                LEFT JOIN attempt_submission s ON s.attempt_id=l.attempt_id WHERE l.attempt_id={attempt}""", catalog)
        expected = {'Owner': 'SUBMITTED\tCOMPLETE\t1\t2\t1', 'Editable': 'SUBMITTED\tCOMPLETE\t2\t1\t1',
                    'Peer': 'IN_PROGRESS\tIN_PROGRESS\tNULL\tNULL\tNULL', 'Draft': 'IN_PROGRESS\tNOT_STARTED\tNULL\tNULL\tNULL'}
        require(lifecycle == [expected[suffix]], suffix + ' submission counts or lifecycle do not match.')
        rows = database(f"""SELECT JSON_UNQUOTE(JSON_EXTRACT(r.normalized_response,'$.answer'))
                FROM attempt_form_item i JOIN attempt_trace_stream t ON t.form_id=i.form_id
                LEFT JOIN attempt_accepted_response r ON r.form_item_id=i.id AND r.attempt_id=t.attempt_id
                WHERE t.attempt_id={attempt} ORDER BY i.position""", catalog)
        expected_values = {'Owner': [winner, 'NULL', 'NULL'], 'Peer': ['true', 'NULL', 'NULL'],
                           'Draft': ['NULL'] * 3, 'Editable': [winner, 'true', 'NULL']}
        require(rows == expected_values[suffix], suffix + ' accepted values differ from HTTP or include a pending item.')
        receipts = database(f"SELECT operation, COUNT(*) FROM attempt_command_receipt WHERE attempt_id={attempt} "
                            "GROUP BY operation", catalog)
        counts = {op: int(count) for op, count in (row.split('\t') for row in receipts)}
        expected_counts = {'START': 1}
        if terminal:
            expected_counts['SUBMIT_ATTEMPT'] = 1
        if suffix in ('Owner', 'Peer'):
            expected_counts['SUBMIT_ANSWER'] = 1
        if suffix == 'Owner':
            expected_counts['NAVIGATE_TO_ITEM'] = 1
            released = database(f"""SELECT a.earned_points,a.possible_points,a.basis_points
                FROM attempt_automatic_result a JOIN attempt_result_release r ON r.result_id=a.id
                WHERE a.attempt_id={attempt}""", catalog)
            require(released == [('1\t3\t3333' if winner == 'true' else '0\t3\t0')],
                    'The released grade must match the winning response exactly once.')
        if suffix == 'Draft':
            expected_counts.update(SAVE_DRAFT=1, DELETE_DRAFT=1)
            require(database(f"SELECT row_version,deleted,normalized_response IS NULL FROM attempt_answer_draft "
                             f"WHERE attempt_id={attempt}", catalog) == ['2\t1\t1'], 'A delayed save revived a deleted draft.')
        if suffix == 'Editable':
            drafts = database(f"""SELECT d.response_intent,d.row_version,JSON_EXTRACT(d.normalized_response,'$.answer')
                FROM attempt_answer_draft d JOIN attempt_form_item i ON d.form_id=i.form_id AND d.form_item_id=i.id
                WHERE d.attempt_id={attempt} ORDER BY i.position""", catalog)
            require(len(drafts) == 3 and drafts[0] in [f'EDITABLE\t1\t{winner}', f'EDITABLE\t2\t{winner}']
                    and drafts[1:] == ['EDITABLE\t3\ttrue', 'PENDING_CONFIRMATION\t1\ttrue'],
                    'The confirmed and pending responses must remain distinct.')
            expected_counts['SAVE_DRAFT'] = int(drafts[0].split('\t')[1]) + 4
            print('Finalization winner:', 'edit' if expected_counts['SAVE_DRAFT'] == 6 else 'submit')
        require(counts == expected_counts, suffix + ' has unexpected committed command receipts.')
        print(suffix, 'verified lifecycle, ordered answers and receipts:', counts, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['run', 'cleanup'])
    parser.add_argument('directory', type=Path)
    parser.add_argument('--folder', choices=FOLDERS)
    parser.add_argument('--reverse', action='store_true', help='Dispatch competing devices in reverse order.')
    parser.add_argument('--profile', type=Path, help='Existing local app-only environment overlay to restore.')
    args = parser.parse_args()
    root = args.directory.resolve()
    require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-938-postman-')
            and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private /private/tmp/quizmaker-938-postman- directory.')
    profile = args.profile.resolve() if args.profile else None
    if profile:
        data = json.loads(profile.read_text())
        require(list(data) == ['services'] and list(data['services']) == ['app']
                and list(data['services']['app']) == ['environment'], 'Only an app environment overlay can be restored.')
    with (CONFIG.parent / 'fixtures.lock').open('a+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if args.action == 'cleanup':
            cleanup(root, profile)
            return
        require(not any(root.iterdir()), 'Use a new, empty private directory for every run.')
        folders = [args.folder] if args.folder else list(FOLDERS)
        failed = []
        try:
            prepare(root, profile)
            catalog = check_runtime(root)
            values = seed(root, catalog, folders, args.reverse)
            for number in folders:
                check_runtime(root)
                passed, answer = run_folder(root, catalog, values, number)
                try:
                    verify(catalog, values, number, answer)
                except RuntimeError as error:
                    print('Integrity check failed:', error, flush=True)
                    passed = False
                if not passed:
                    failed.append(number)
        finally:
            cleanup(root, profile)
        if failed:
            raise SystemExit('Failed checks in folders ' + ', '.join(failed) + '. See the filtered Newman reports.')


if __name__ == '__main__':
    main()
