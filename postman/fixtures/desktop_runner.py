"""Loopback-only, single-use coordination between the local Runner and the fixture CLI."""
import contextlib
from email import policy
from email.parser import BytesParser
import json
import os
from pathlib import Path
from http.server import HTTPServer, BaseHTTPRequestHandler
from queue import Empty, Queue
import secrets
import threading
import time

from desktop_collection import FILES, OUTPUT, ORIGIN, generate
from suite_runtime import CONFIG, FIXTURES, current, local, read, require
from practice_concurrency import Contention, metrics

ACTIVE = CONFIG.parent / 'desktop.private.json'
UPLOADS = Path.home() / 'Postman' / 'files' / FILES
ASSETS = ('lecture.wav', 'changed.wav', 'unsupported.txt')


class Cancelled(BaseException):
    """The terminal requested finish while Postman was stopped or incomplete."""


def ticket_matches(content_type, body, expected):
    if not content_type.startswith('multipart/form-data;') or '\n' in content_type or '\r' in content_type:
        return False
    message = BytesParser(policy=policy.default).parsebytes(
        b'Content-Type: ' + content_type.encode() + b'\r\n\r\n' + body)
    parts = list(message.iter_parts())
    return (not message.defects and len(parts) == 1 and parts[0].get_param('name', header='content-disposition') == 'ticket'
            and secrets.compare_digest(parts[0].get_payload(decode=True) or b'', expected))


class Handler(BaseHTTPRequestHandler):
    # Never log HTTP headers, bodies, file contents or client-supplied text.
    def log_message(self, *_):
        pass

    def send_error(self, code, message=None, explain=None):
        print('Rejected Desktop helper request, status', code, flush=True)
        super().send_error(code, message, explain)

    def do_POST(self):
        self.connection.settimeout(5)
        headers = self.headers
        size = headers.get('Content-Length', '0')
        if (headers.get('Host') != ORIGIN.split('//')[1] or 'Origin' in headers or 'Transfer-Encoding' in headers
                or not size.isdecimal() or len(size) > 5 or int(size) > 8192):
            return self.send_error(403)
        body = self.rfile.read(int(size))
        run = self.server.run
        if self.path.endswith(('/start', '/check')) and headers.get('X-QM-Collection') != run.version:
            return self.send_error(409, 'Import the current Desktop collection')
        if self.path == '/00/start':
            authorized = not run.started and ticket_matches(headers.get('Content-Type', ''), body, run.ticket)
        else:
            authorized = run.started and secrets.compare_digest(
                run.session.encode(), headers.get('X-QM-Session', '').encode())
        if not authorized:
            return self.send_error(403)
        reply = Queue(maxsize=1)
        run.inbox.put((self.path, body, reply))
        while not run.stopped.is_set():
            try:
                status, result = reply.get(timeout=.2)
                break
            except Empty:
                continue
        else:
            return self.send_error(503)
        raw = json.dumps(result).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Content-Length', str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)


def valid_root(root):
    require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-suite-')
            and root.is_dir() and root.stat().st_uid == os.getuid() and not root.stat().st_mode & 0o077,
            'Select an owned private suite directory.')


def remove_files(root):
    if not ACTIVE.is_file() or read(ACTIVE)['root'] != str(root):
        return
    if UPLOADS.exists():
        require(not UPLOADS.is_symlink() and (UPLOADS / '.owner').read_text() == str(root),
                'The Postman fixture directory was replaced.')
        for name in ('session.bin', 'generation-notes.txt', *ASSETS, '.owner'):
            (UPLOADS / name).unlink(missing_ok=True)
        UPLOADS.rmdir()
    ACTIVE.unlink()


def finish():
    require(ACTIVE.is_file(), 'No active Desktop fixture. Start prepare first.')
    root = Path(read(ACTIVE)['root']).resolve()
    valid_root(root)
    (root / 'finish').touch(mode=0o600)
    print('Waiting for the fixture process to restore the local application.', flush=True)
    for _ in range(720):
        if (root / 'closed.json').exists():
            result = read(root / 'closed.json')
            print('Desktop result', root, result, flush=True)
            if not result['passed']:
                raise SystemExit(1)
            return
        time.sleep(.5)
    raise SystemExit(f'Check the prepare terminal. For an interrupted process run suite.py cleanup --directory {root}')


def record_steps(report, body):
    info = json.loads(body)
    total, failed = info['assertions'], info['failed']
    require(type(total) is int and type(failed) is int and 0 <= failed <= total and total > 0,
            'Invalid assertion counts.')
    steps = [int(s) for s in info['visited'].split(',') if s]
    report.update(steps=len(steps), visited=len(set(steps)), assertions=[total, failed])
    require(set(steps) == set(range(1, report['planned'] + 1)), 'Incomplete Desktop request coverage.')
    return failed == 0, info.get('winner')


class Desktop:
    def __init__(self, root, version):
        self.root = root
        self.version = version
        self.ticket = secrets.token_hex(32).encode()
        self.session = secrets.token_hex(32)
        self.started = False
        self.stopped = threading.Event()
        self.inbox = Queue()
        self.reply = None

    def wait(self, stage):
        expected = f'/{self.number}/{stage}'
        while not (self.root / 'finish').exists():
            try:
                path, body, reply = self.inbox.get(timeout=.25)
            except Empty:
                continue
            if path == expected:
                self.reply = reply
                return body
            reply.put((409, {'error': 'Unexpected fixture step'}))
        raise Cancelled()

    def send(self, value, status=200):
        self.reply.put((status, value))
        self.reply = None

    def begin(self, number):
        self.number = number
        self.wait('start')
        self.started = True

    def complete(self, report):
        if self.reply is not None:
            self.send({'verified': 'failure' not in report}, 500 if 'failure' in report else 200)

    def run(self, case, catalog, report, *, data=None, hook=None, race=None):
        values = {v['key']: v['value'] for v in read(case / 'runner.private.json')['values'] if v.get('enabled', True)}
        if data:
            row, = read(data)
            values.update(row)
        require(values['baseUrl'] == local.BASE_URL, 'Unexpected application host.')
        if self.number == '46':
            for name in ASSETS:
                with (UPLOADS / name).open('xb') as dest:
                    dest.write((case / name).read_bytes())
        payload = dict(number=self.number, values=values)
        if self.number == '00':
            payload.update(session=self.session)
        self.send(payload)
        if hook:
            require(self.number == '41', 'Unexpected Desktop hook.')
            self.wait('Stream')
            hook[1]()
            self.send({'ready': True})
        if race:
            before = metrics()
            tags = ('Answers', 'Submissions') if self.number == '67' else ('Edits', 'Finalization')
            report.update(observed=[], metricsBefore=before)
            with contextlib.closing(Contention(catalog)) as observer:
                for tag in tags:
                    self.wait(tag)
                    if observer.observe(race, tag, ready=lambda: self.send({'ready': True})):
                        report['observed'].append(tag)
            report['metricsAfter'] = metrics()
        ok, winner = record_steps(report, self.wait('check'))
        if race:
            require(report['observed'] == list(tags) and report['metricsAfter'] == before,
                    'Unproven overlap or unexpected MySQL contention failure.')
            return ok, winner
        return ok


def prepare(root, numbers, folders, run_suite):
    version = generate(numbers, folders)
    desktop = Desktop(root, version)
    with HTTPServer(('127.0.0.1', 17843), Handler) as server:
        server.run = desktop
        require(not ACTIVE.exists() and not UPLOADS.exists(), 'Another Desktop run owns the working files.')
        UPLOADS.mkdir(mode=0o700, parents=True)
        (UPLOADS / '.owner').write_text(str(root))
        local.save_private(ACTIVE, {'root': str(root)})
        (UPLOADS / 'session.bin').write_bytes(desktop.ticket)
        (UPLOADS / 'generation-notes.txt').write_bytes((FIXTURES / 'generation-notes.txt').read_bytes())
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        print('Desktop ready. Import once:', OUTPUT, flush=True)
        print('Run all folders locally. Keep this process open. Run suite.py finish in another terminal.', flush=True)
        try:
            success = run_suite(root, numbers, folders, desktop=desktop)
            print('Desktop checks complete. Run suite.py finish to restore the stand.', flush=True)
            while not (root / 'finish').exists():
                time.sleep(.25)
            return success
        except Cancelled:
            reports = [read(p) for p in sorted(root.glob('*.report.json'))]
            local.save_private(root / 'summary.json', dict(incomplete=True, results=reports))
            print('Incomplete Desktop run. Restoring the stand.', flush=True)
            return False
        finally:
            desktop.stopped.set()
            server.shutdown()
            thread.join()
