"""Newman CLI execution and sanitized, per-folder results."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import tempfile
import time
import traceback
import uuid

from suite_runtime import (CONFIG, FIXTURES, current, local, mysql, read, require, restore, seed_accounts,
                           start, switch_app, verify)
import flashcards
import live_responses as live
import practice_concurrency as concurrency
import suite_cases as cases

COLLECTIONS = {'regression': 'QuizMaker.postman_collection.json',
               'recovery': 'QuizMaker.Recovery.postman_collection.json'}
LIVE = {'30': ('STATE', 'liveResponseFixtureData', {}),
        '31': ('STATE', 'liveResponseFixtureData', dict(resume=True)),
        '32': ('STATE', 'liveResponseFixtureData', dict(standings=True)),
        '38': ('LATE_ADMISSION_STATE', 'liveLateAdmissionFixture', dict(late_admission=True)),
        '39': ('CURRENT_QUESTION_STATE', 'liveCurrentQuestionFixture', dict(current_question=True)),
        '40': ('SCORING_STATE', 'liveScoringFixtureData', dict(scoring=True)),
        '41': ('STREAM_STATE', 'liveStreamFixtureData', dict(resume=True, stream=True)),
        '42': ('CONFORMANCE_STATE', 'liveConformanceFixtureData', dict(resume=True, scoring=True, conformance=True))}
ADMISSION = {'28', '29', '34'}
BASIC = '00 10 11 20 21 22 23 24 25 26 27 33 35 36 37 45 47 49 70'.split()
# Keep the exact usernames checked by legacy folders. Other scenarios use disjoint copies of the same roles.
POOLS = {
    **dict.fromkeys('28 31 38 41 44 48 54 56 58 61 64 65 69'.split(), 1),
    **dict.fromkeys('29 32 39 42 45 50 52 55 59 62 66 70'.split(), 2),
    **dict.fromkeys('30 34 40 43 46 51 53 57 60 63 67 68'.split(), 3),
}


def items(folder):
    if 'request' in folder:
        yield folder
    for child in folder.get('item', []):
        yield from items(child)


def local_url(request):
    url = request['request']['url']
    raw = url['raw'] if isinstance(url, dict) else url
    return raw.startswith(('{{baseUrl}}/', '{{baseUrl}}{{q1079Progress}}'))


def inventory():
    folders = {}
    for suite, name in COLLECTIONS.items():
        path = FIXTURES.parent / name
        collection = read(path)
        for folder in collection['item']:
            number = folder['name'][:2]
            require(number.isdigit() and number not in folders, 'Repeated or missing folder number.')
            require(all(local_url(r) for r in items(folder)),
                    'Expected guarded local requests in ' + number)
            folders[number] = suite, path, folder
    return folders


def environment(case, values):
    require(values['baseUrl'] == local.BASE_URL, 'Only the loopback environment is supported.')
    local.save_private(case / 'runner.private.json', {
        'name': 'Local disposable run', '_postman_variable_scope': 'environment',
        'values': [dict(key=k, value=v, type='secret', enabled=True) for k, v in values.items()]})


class NewmanProgress:
    """Only retain trusted names and numeric counters, never bodies, URLs or headers."""
    def __init__(self, folder, report):
        self.names = {request['name'] for request in items(folder)}
        self.visited = set()
        self.report = report
        self.last = self.status = None
        report.update(errors=[], failedRequests=[], steps=0, visited=0)

    def record(self, raw):
        line = raw.strip()
        name = line.removeprefix('Sub-folder ').removeprefix('→ ')
        if name in self.names:
            self.last = name
            self.status = None
            self.visited.add(name)
            self.report['steps'] += 1
            self.report['visited'] = len(self.visited)
            return name
        status = re.search(r'\[(\d{3}) [^,]*,', line)
        if status:
            self.status = int(status[1])
        if self.last and re.match(r'^\d+\.\s+', line) and 'requests' not in self.report:
            # A parallel request can have a different status from the outer request.
            check = re.search(r'\bHTTP (\d{3}) returns application/json\b', line)
            self.report['failedRequests'].append([self.last, int(check[1]) if check else self.status])
        error = re.match(r'^\d+\.\s+(\w*Error)\b', line)
        if error:
            self.report['errors'].append(error[1])
        summary = re.match(r'^\|\s*([\w-]+)\s*\|\s*(\d+)\s*\|\s*(\d+)\s*\|', line)
        if summary:
            self.report[summary[1]] = [int(summary[2]), int(summary[3])]

    def verify_complete(self):
        require(self.visited == self.names and len(self.names) == self.report.get('planned', len(self.names)),
                'Newman stopped before visiting every distinct request in the folder.')


def newman(case, selection, number, report, *, data=None, hook=None):
    _, collection, folder = selection
    binary = shutil.which('newman')
    cli = [binary] if binary else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
    working = FIXTURES.parent if number in ('49', '59') else case
    args = cli + ['run', str(collection), '--folder', folder['name'], '--environment', str(case / 'runner.private.json'),
                  '--working-dir', str(working), '--no-insecure-file-read', '--ignore-redirects',
                  '--timeout', '300000', '--timeout-request', '45000', '--timeout-script', '60000',
                  '--delay-request', '500' if number in ('40', '41', '42', '54') else '60',
                  '--disable-unicode', '--color', 'off', '--reporter-cli-no-console']
    if data:
        args.extend(['--iteration-data', str(data)])
    progress = NewmanProgress(folder, report)
    fired = False
    with subprocess.Popen(args, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as proc:
        try:
            for raw in proc.stdout:
                name = progress.record(raw)
                if hook and name == hook[0] and not fired:
                    hook[1]()
                    fired = True
            report['exit'] = proc.wait()
        except BaseException:
            proc.terminate()
            raise
    progress.verify_complete()
    require(not hook or fired, 'Live host transition was not observed.')
    require(report.get('requests', [0])[0] and report.get('assertions', [0])[0], 'Missing Newman totals.')
    return report['exit'] == 0 and not report['errors'] and all(report[k][1] == 0 for k in ('requests', 'assertions'))


def adaptive_drafts(users, codes):
    """One fresh, empty, private quiz per child. Postman owns every question and publication."""
    # Reserve one of A's four scenario logins for the negative control on B's private quiz.
    # Only the last owner can retire their own personal topic with the existing TAG_ADMIN grant.
    cases_by_owner = {'author_a': ('A01', 'A02', 'A03'), 'author_b': ('A04', 'A05', 'A06', 'A07'),
                      'admin': ('A08',)}
    require(codes and codes <= set().union(*cases_by_owner.values()), 'Unknown Adaptive child.')
    needed = {key for key, children in cases_by_owner.items() if codes.intersection(children)}
    if 'A07' in codes:
        needed.add('author_a')
    actors = {key: {field: users['users'][key][field] for field in ('id', 'username', 'password')}
              for key in needed}
    require(len({actor['id'] for actor in actors.values()}) == len(needed), 'Expected distinct Adaptive authors.')
    drafts = {}
    _, templates = local.load_definitions()
    for key, children in cases_by_owner.items():
        if not codes.intersection(children):
            continue
        token = local.login(users['users'][key])
        try:
            for code in sorted(codes.intersection(children)):
                title = f'Adaptive {code} {uuid.uuid4()}'
                draft = dict(key=code, ownerPersona=key, questions=[], quiz=dict(templates[0]['quiz'], title=title))
                local.seed_set(draft, users, token)
                drafts[code] = dict(id=users['sets'][code]['id'], owner=key, title=title)
        finally:
            local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    return dict(actors=actors, drafts=drafts)


def check_adaptive_publications(drafts):
    # Exact retries and rejected commands must not leave extra configurations or receipts.
    ids = ','.join(local.identifier(draft['id']) for draft in drafts.values())
    expected = {draft['id']: 2 if code == 'A08' else 1 for code, draft in drafts.items()}
    for table in ('quiz_adaptive_configurations', 'quiz_adaptive_receipts'):
        rows = local.sql(f'SELECT BIN_TO_UUID(quiz_id), COUNT(*) FROM {table} '
                         f'WHERE quiz_id IN ({ids}) GROUP BY quiz_id')
        actual = {key: int(n) for key, n in (row.split('\t') for row in rows)}
        require(actual == expected, f'Unexpected per-quiz count in {table}.')


def classic(case, number, users, run, resume=None, *, companion=None):
    access, = local.access_data(users)
    values = dict(baseUrl=local.BASE_URL, accessFixtureData=json.dumps([access]),
                  bulkQuestionAuthorQuizId=users['sets']['java-basics']['id'])
    hook = None
    if number == '11':
        reader = companion['users']['reader']
        values['teacherRoleFixture'] = json.dumps({k: reader[k] for k in ('id', 'username', 'password')})
    if number in ADMISSION or number in LIVE:
        _, groups = local.load_definitions()
        owner = users['users']['author_a']
        path = case / 'room.private.json'
        token = local.login(owner)
        try:
            if number in ADMISSION:
                local.LIVE_DATA_PATH = path
                local.prepare_live_admission(groups, users, owner, token)
                key = 'liveAdmissionFixture'
            else:
                attr, key, options = LIVE[number]
                setattr(live, attr, path)
                live.prepare(groups, users, owner, token, **options)
        finally:
            local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
        values[key] = json.dumps(read(path))
        if number == '41':
            hook = ('07 Open the authorized event stream', lambda: live.release_stream(owner))
        if number == '42':
            resume()
            hook = ('Q671 07 Wait for the released table after local host close',
                    lambda: live.finish_scoring_fixture(read(path), conformance=True))
    if number == '35':
        flashcards.STATE = case / 'cards.private.json'
        flashcards.ENVIRONMENT = case / 'runner.private.json'
        flashcards.prepare(access)
    else:
        environment(case, values)
    try:
        return run(hook=hook)
    finally:
        if number == '35':
            flashcards.cleanup(access)



# Interleave identical legacy usernames with independent Live and publication owners.
ORDER = ('00 10 11 20 28 29 30 21 31 32 34 22 35 38 39 40 41 23 24 45 43 25 44 46 26 '
         '53 27 50 33 48 36 51 37 52 47 56 49 58 59 65 66 70 67 68 '
         '64 61 62 63 54 55 57 60 42 69').split()


def login_budget(catalog, users, number):
    """Account/network login window. Reserve enough capacity for setup and device sessions."""
    slots = 1
    if number in ('22', '31', '32', '35', '38', '39', '40', '41', '43', '44', '48', '50', '51',
                  '52', '53', '56', '58', '59', '65', '66'):
        slots = 2
    if number in ('11', '67', '68'):
        slots = 3
    if number in ('42', '54', '55', '57', '60', '61', '62', '63', '64', '69', '70'):
        slots = 5
    keys = ','.join(local.identifier(account['id']) for account in users['users'].values())
    # Include revoked sessions: logout does not reset admission quotas.
    rows = mysql(f"""SELECT BIN_TO_UUID(user_id), TIMESTAMPDIFF(SECOND,created_at,UTC_TIMESTAMP())
        FROM auth_sessions WHERE user_id IN ({keys}) AND created_at > UTC_TIMESTAMP() - INTERVAL 61 SECOND
        ORDER BY created_at DESC""", catalog)
    counts = {}
    wait = 0
    for row in rows:
        user, age = row.split('\t')
        counts[user] = counts.get(user, 0) + 1
        if counts[user] + slots > 5:
            wait = max(wait, 62 - int(age))
    if wait:
        print('Waiting for the existing login window:', wait, 's', flush=True)
        time.sleep(wait)


def execute_folder(root, number, selection, reverse=False, desktop=None):
    suite, path, folder = selection
    case = root / 'cases' / (number + '-' + uuid.uuid4().hex[:8])
    case.mkdir(mode=0o700, parents=True)
    report = dict(number=number, folder=folder['name'], suite=suite, planned=len(list(items(folder))),
                  passed=False, reverse=reverse)
    if desktop:
        desktop.begin(number)
    print('Running', folder['name'], flush=True)
    try:
        state = verify(root)
        catalog = state['catalog']
        users = read(root / 'accounts' / f'{POOLS.get(number, 0)}.private.json')
        login_budget(catalog, users, number)
        companion = None
        if number == '11':
            # Keep role mutations off the original reader.
            companion = read(root / 'accounts' / '1.private.json')
            login_budget(catalog, companion, number)

        def run(*, race=None, **kwargs):
            if desktop:
                return desktop.run(case, catalog, report, race=race, **kwargs)
            if race is not None:
                progress = NewmanProgress(folder, report)
                result = concurrency.run_folder(case, catalog, race, number, report=report, on_line=progress.record)
                progress.verify_complete()
                return result
            return newman(case, selection, number, report, **kwargs)

        def basic(resume=None):
            with cases.bind(local, sql=lambda sql: mysql(sql, catalog)):
                if number == '70':
                    codes = {item['name'].split()[0] for item in items(folder)}
                    with cases.bind(local, STATE_PATH=case / 'adaptive.private.json'):
                        adaptive = adaptive_drafts(users, codes)
                    environment(case, dict(baseUrl=local.BASE_URL, adaptiveFixture=json.dumps(adaptive)))
                    ok = run()
                    check_adaptive_publications(adaptive['drafts'])
                    report['integrity'] = 'passed'
                    return ok
                return classic(case, number, users, run, resume, companion=companion)

        if suite == 'recovery':
            report['passed'] = cases.recovery(root, case, number, users, run, report, basic)
        elif number in BASIC or number in ADMISSION or number in LIVE:
            report['passed'] = basic()
        else:
            report['passed'] = cases.regression(root, case, number, users, run, report)
        if not desktop:
            require(report.get('requests', [0])[0] and report.get('assertions', [0])[0], 'Empty CLI result.')
    except Exception as failure:
        report['passed'] = False
        report['failure'] = type(failure).__name__
        report['location'] = [f'{Path(t.filename).name}:{t.lineno}' for t in traceback.extract_tb(failure.__traceback__)[-4:]]
        if isinstance(failure, RuntimeError):
            # Only our fixture checks produce these messages. Never reproduce bodies or command lines.
            report['reason'] = re.sub(r'[0-9a-f-]{32,}', '<id>', str(failure).splitlines()[0])[:180]
    finally:
        if desktop:
            desktop.complete(report)
        print(number, 'PASS' if report['passed'] else 'FAIL', 'steps' if desktop else 'requests',
              report.get('steps') if desktop else report.get('requests'),
              'assertions', report.get('assertions'), report.get('reason', report.get('location', '')), flush=True)
        local.save_private(root / (number + '.report.json'), report)
    return report


def run_suite(root, numbers, folders, reverse=False, desktop=None):
    results = []
    initial = current(root)
    catalog = initial['catalog']
    before = concurrency.metrics()
    app_id = local.docker('inspect', '--format', '{{.Id}} {{.State.StartedAt}}', local.APP)
    restore_baseline = False
    for number in numbers:
        if restore_baseline:
            # Never pass a paused feature or a per-quiz policy to the next scenario.
            verify(root)
            switch_to_base(root)
        result = execute_folder(root, number, folders[number], reverse, desktop)
        if folders[number][0] == 'regression':
            require(local.docker('inspect', '--format', '{{.Id}} {{.State.StartedAt}}', local.APP) == app_id,
                    'Unexpected app restart during regression.')
        results.append(result)
        restore_baseline = folders[number][0] == 'recovery' and number not in ('61', '62', '63')
        if not result['passed'] and 'failure' in result:
            restore_baseline = folders[number][0] == 'recovery'
    verify(root)
    after = concurrency.metrics()
    active, = mysql('SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL', catalog)
    totals = dict(folders=len(results), cliFolders=sum('requests' in r for r in results),
                  failures=[r['number'] for r in results if not r['passed']],
                  planned=sum(r['planned'] for r in results), visited=sum(r.get('visited', 0) for r in results),
                  requests=sum(r.get('requests', [0])[0] for r in results),
                  assertions=sum(r.get('assertions', [0])[0] for r in results),
                  failedAssertions=sum(r.get('assertions', [0, 0])[1] for r in results),
                  activeSessions=int(active), deadlocks=after[0]-before[0], lockTimeouts=after[1]-before[1])
    if desktop:
        totals.pop('cliFolders')
        totals.pop('requests')
        totals['desktopFolders'] = sum('visited' in r for r in results)
    print(json.dumps(totals), flush=True)
    local.save_private(root / 'summary.json', dict(revisionJar=initial['sha'], totals=totals, results=results))
    return (totals['visited'] == totals['planned'] and len(results) == len(numbers)
            and not totals['failures'] and active == '0' and before == after)


def switch_to_base(root):
    local.save_private(root / 'overlay.json', read(root / 'base.private.json'))
    switch_app(root, root / 'overlay.json')
    verify(root)


def plan(group, selected):
    folders = inventory()
    require(len(ORDER) == len(set(ORDER)) and set(ORDER) == set(folders),
            'Every current folder must belong to exactly one collection and one run phase.')
    allowed = [n for n in ORDER if group == 'all' or folders[n][0] == group]
    picks = {}
    for choice in selected or []:
        number = choice.partition('.')[0]
        require(number in allowed, 'Unknown folder or wrong collection.')
        require(number not in picks or picks[number] == choice, 'Select only one child per folder or the full folder.')
        picks[number] = choice
    for number, choice in picks.items():
        _, separator, child = choice.partition('.')
        if not separator:
            continue
        group_name, path, folder = folders[number]
        matches = [node for node in folder['item'] if 'item' in node and node['name'].split()[0] == child]
        require(number in ('11', '70') and len(matches) == 1, 'Unknown access or Adaptive scenario.')
        folders[number] = group_name, path, matches[0]
    return [n for n in allowed if not selected or n in picks], folders


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('suite', choices=['all', 'regression', 'recovery', 'cleanup', 'prepare', 'finish', 'desktop'],
                        nargs='?', default='all')
    parser.add_argument('--folder', action='append',
                        help='Run a folder or one child in 11 or 70 (e.g. 70.03). Repeat for different folders.')
    parser.add_argument('--reverse', action='store_true', help='Reverse device dispatch for folders 67 and 68.')
    parser.add_argument('--directory', type=Path, help='Private execution directory for emergency cleanup.')
    parser.add_argument('--list', action='store_true', help='Inspect both collections without starting Docker.')
    args = parser.parse_args()
    os.umask(0o077)
    import desktop_runner
    from desktop_collection import generate, OUTPUT
    if args.suite in ('prepare', 'finish', 'desktop'):
        if args.folder or args.reverse or args.directory or args.list:
            parser.error('The Desktop workflow uses the complete regression collection.')
        if args.suite == 'finish':
            desktop_runner.finish()
            return
        if args.suite == 'desktop':
            generate(*plan('regression', None))
            print(OUTPUT)
            return
    desktop = args.suite == 'prepare'
    cleanup = args.suite == 'cleanup'
    if cleanup != bool(args.directory):
        parser.error('Only cleanup requires --directory.')
    if not cleanup:
        numbers, folders = plan('regression' if desktop else args.suite, args.folder)
        if args.list:
            for n in numbers:
                print(folders[n][0], folders[n][2]['name'], len(list(items(folders[n][2]))))
            return
    with (CONFIG.parent / 'fixtures.lock').open('a+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if cleanup:
            root = args.directory.resolve()
            desktop_runner.valid_root(root)
            restore(root)
            desktop_runner.remove_files(root)
            return
        root = Path(tempfile.mkdtemp(dir='/private/tmp', prefix='quizmaker-suite-'))
        print('Suite directory', root, flush=True)
        signal.signal(signal.SIGTERM, lambda *_: signal.default_int_handler(None, None))
        ok = False
        try:
            start(root)
            seed_accounts(root)
            if desktop:
                ok = desktop_runner.prepare(root, numbers, folders, run_suite)
            else:
                ok = run_suite(root, numbers, folders, args.reverse)
        finally:
            restore(root)
            if desktop:
                desktop_runner.remove_files(root)
                local.save_private(root / 'closed.json', dict(restored=True, passed=ok))
        if not ok:
            raise SystemExit('Checks failed. See the sanitized summary.json in the suite directory.')


if __name__ == '__main__':
    main()
