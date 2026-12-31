"""Generate the Desktop Runner view of the existing regression folders. No private data."""
from copy import deepcopy
import hashlib

from suite_runtime import FIXTURES, local, read, require

OUTPUT = FIXTURES.parent / 'data' / 'QuizMaker.Desktop.postman_collection.json'
FILES = 'quizmaker-desktop'
ORIGIN = 'http://127.0.0.1:17843'
HOOKS = {'41': {'07': 'Stream'}, '67': {'Q67 17': 'Answers', 'Q67 23': 'Submissions'},
         '68': {'Q68 21': 'Edits', 'Q68 32': 'Finalization'}}


def script(phase, source):
    return {'listen': phase, 'script': {'type': 'text/javascript', 'exec': source.strip().splitlines()}}


# The only reusable file in the workspace is this generated collection. A fresh, local-only
# ticket is read by the first request from Postman's working directory on each run.
GUARD = r"""
const desktopName = pm.info.requestName;
const desktopControl = /^QM (Start|Check) (\d\d)$/.exec(desktopName);
const desktopNumber = desktopControl ? desktopControl[2] : pm.variables.get('_qmFolder');
const desktopOrigin = 'http://127.0.0.1:8080';
pm.variables.set('baseUrl', desktopOrigin);
const desktopUrl = pm.variables.replaceIn(pm.request.url.toString());
const desktopOpen = desktopName === 'QM Start 00';
const desktopAllowed = desktopControl
    ? desktopUrl === '@origin/' + desktopNumber + '/' + desktopControl[1].toLowerCase()
    : desktopUrl.startsWith(desktopOrigin + '/');
if (!desktopAllowed || (!desktopOpen && !pm.variables.get('_qmSession')) ||
    (!desktopControl && !desktopNumber)) {
    pm.execution.setNextRequest(null);
    pm.execution.skipRequest();
    throw new Error('Run the complete local Desktop collection with a prepared CLI session.');
}
if (desktopControl && !desktopOpen) {
    pm.request.headers.upsert({key: 'X-QM-Session', value: pm.variables.get('_qmSession')});
}
"""

START = r"""
if (pm.response.code !== 200) {
    pm.execution.setNextRequest(null);
    throw new Error('Fixture preparation failed. Check the local prepare process.');
}
const prepared = pm.response.json();
if (prepared.session) pm.variables.set('_qmSession', prepared.session);
pm.variables.set('_qmFolder', '@number');
pm.variables.set('_qmKeys', JSON.stringify(Object.keys(prepared.values)));
pm.variables.set('_qmVisited', '');
pm.variables.set('_qmTotal', 0);
pm.variables.set('_qmFailed', 0);
Object.entries(prepared.values).forEach(([key, value]) => pm.variables.set(key, value));
pm.test('Local fixture @number is ready', () => pm.expect(prepared.number).to.equal('@number'));
"""

CHECK_BODY = r"""
pm.variables.set('_qmResult', JSON.stringify({
    visited: pm.variables.get('_qmVisited'),
    assertions: Number(pm.variables.get('_qmTotal')),
    failed: Number(pm.variables.get('_qmFailed')),
    winner: pm.variables.get('_qmWinner') || null
}));
"""

CHECK = r"""
JSON.parse(pm.variables.get('_qmKeys')).forEach(key => pm.variables.unset(key));
['_qmKeys','_qmFolder','_qmTotal','_qmFailed','_qmWinner','_qmVisited','_qmResult']
    .forEach(key => pm.variables.unset(key));
if ('@number' === '68') pm.variables.unset('_qmSession');
pm.test('All @number steps and local integrity checks completed', () => {
    pm.response.to.have.status(200);
    pm.expect(pm.response.json().verified).to.equal(true);
});
"""

# Preserve the actual Postman assertion (including exceptions) and send only aggregate
# figures to finish. No response data, URLs, passwords or bearer tokens enter the report.
TEST = r"""
function qmDesktopTest(name, check) {
    return pm.test(name, function () {
        pm.variables.set('_qmTotal', Number(pm.variables.get('_qmTotal')) + 1);
        try {
            const winner = /^Q(?:67 persisted|68 final) answer (true|false)$/.exec(name);
            if (winner) pm.variables.set('_qmWinner', winner[1]);
            return check.call(this);
        } catch (error) {
            pm.variables.set('_qmFailed', Number(pm.variables.get('_qmFailed')) + 1);
            throw error;
        }
    });
}
"""
HOOK = r"""
pm.sendRequest({
    url: '@origin/@number/@hook',
    method: 'POST',
    header: {'X-QM-Session': pm.variables.get('_qmSession')}
}, (error, response) => {
    if (error || response.code !== 200) {
        pm.execution.setNextRequest(null);
        pm.execution.skipRequest();
        throw new Error('Local @hook synchronization failed.');
    }
});
"""


def control(number, action, version):
    url = f'{ORIGIN}/{number}/{action.lower()}'
    request = dict(method='POST', url=url, auth=dict(type='noauth'),
                   header=[dict(key='X-QM-Collection', value=version)])
    events = []
    if action == 'Check':
        request['body'] = dict(mode='raw', raw='{{_qmResult}}')
        events.append(script('prerequest', CHECK_BODY))
    elif number == '00':
        # Desktop v3 retains relative multipart paths when importing a v2.1 collection.
        request['body'] = dict(mode='formdata', formdata=[
            dict(type='file', key='ticket', src=FILES + '/session.bin')])
    events.append(script('test', (START if action == 'Start' else CHECK).replace('@number', number)))
    return dict(name=f'QM {action} {number}', request=request, event=events,
                protocolProfileBehavior=dict(disableCookies=True, followRedirects=False))


def adapt(node, number, seen):
    leaf = 'request' in node
    events = node.setdefault('event', [])
    for event in events:
        source = '\n'.join(event['script']['exec'])
        source = source.replace('pm.environment.get(', 'pm.variables.get(')
        source = source.replace('pm.iterationData.get(', 'pm.variables.get(')
        source = source.replace('pm.execution.setNextRequest(null)', f"pm.execution.setNextRequest('QM Check {number}')")
        if 'pm.test(' in source:
            source = TEST + source.replace('pm.test(', 'qmDesktopTest(')
        if not leaf:
            source = "if (!/^QM (Start|Check) /.test(pm.info.requestName)) {\n" + source + "\n}"
        event['script']['exec'] = source.splitlines()
    if not leaf:
        for child in node['item']:
            adapt(child, number, seen)
        return
    node.setdefault('protocolProfileBehavior', {}).update(disableCookies=True, followRedirects=False)
    for part in node['request'].get('body', {}).get('formdata', []):
        if part['type'] == 'file':
            name = part['src'].split('/')[-1]
            require(name in ('lecture.wav', 'changed.wav', 'unsupported.txt', 'generation-notes.txt'), 'Unknown upload.')
            part['src'] = FILES + '/' + name
    seen.append(node['name'])
    def prepend(phase, source):
        event = next((e for e in events if e['listen'] == phase), None)
        if not event:
            events.append(script(phase, source))
        else:
            event['script']['exec'][:0] = source.splitlines()

    # After successful bulk deletion these two guarded fallback DELETEs are intentionally
    # skipped. Count their guards, and still require both surrounding 404 checks.
    conditional_delete = number == '37' and node['name'] in (
        'Remove remaining first run question', 'Remove remaining second run question')
    prepend('prerequest' if conditional_delete else 'test',
            "pm.variables.set('_qmVisited', pm.variables.get('_qmVisited') + '%s,');" % len(seen))
    # The Desktop runner defaults to zero delay. Preserve the bounded polls in the
    # source folders while giving the actual worker time to release its result.
    for prefix, counter in {'05 Read': 'liveScoringPolls', 'Q609 16': 'q609PollCount',
                            'Q67 25': 'q67Polls'}.items():
        if number in ('40', '52', '67') and node['name'].startswith(prefix + ' '):
            prepend('prerequest', f"if (Number(pm.variables.get('{counter}')) > 0) setTimeout(() => {{}}, 300);")
    for prefix, hook in HOOKS.get(number, {}).items():
        if node['name'].startswith(prefix + ' '):
            prepend('prerequest', HOOK.replace('@origin', ORIGIN).replace('@number', number).replace('@hook', hook))


def build(numbers, folders):
    collection = read(folders['00'][1])
    collection['info'].update(name='QuizMaker — Desktop Regression',
                              _postman_id='f67d20cf-4e59-49ea-b26f-29883ec823bc',
                              description=f'Local only. Run suite.py prepare, start all {len(numbers)} folders once, then suite.py finish.')
    collection['event'] = [script('prerequest', GUARD.replace('@origin', ORIGIN))]
    collection['item'] = []
    version = hashlib.sha256(folders['00'][1].read_bytes() + FIXTURES.joinpath('desktop_collection.py').read_bytes()
                             + ''.join(numbers).encode()).hexdigest()[:16]
    for n in numbers:
        phase, _, source = folders[n]
        require(phase == 'regression', 'The Desktop runner cannot change the server profile.')
        folder = deepcopy(source)
        seen = []
        adapt(folder, n, seen)
        require(seen and len(set(seen)) == len(seen), 'Request names must be unique within each folder.')
        # Desktop orders nested folders before sibling requests. Bookend the leaves
        # instead, so both the JSON and imported YAML have identical execution order.
        first = last = folder
        while 'item' in first['item'][0]:
            first = first['item'][0]
        while 'item' in last['item'][-1]:
            last = last['item'][-1]
        first['item'].insert(0, control(n, 'Start', version))
        last['item'].append(control(n, 'Check', version))
        collection['item'].append(folder)
    return collection, version


def generate(numbers, folders):
    collection, version = build(numbers, folders)
    local.save_private(OUTPUT, collection)
    return version
