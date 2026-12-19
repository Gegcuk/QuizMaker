"""Run recording admission against the verified jar and a disposable localhost catalog."""
import fcntl
import hashlib
import json
import os
from contextlib import suppress
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys
import time
import uuid
import wave
import zipfile

FIXTURES = Path(__file__).resolve().parent
sys.path.insert(0, str(FIXTURES.parents[1] / 'tools'))
import local_api_fixtures as local

CONFIG = local.ROOT / 'server/local/compose.yaml'
LOCK = CONFIG.with_name('fixtures.lock')
CATALOG = re.compile(r'quizmaker_317_[a-f0-9]{12}')
FOLDER = '46 Recording upload'
REQUEST_COUNT = 13
WORKSPACE = '.recording-upload'
COMPOSE = ['env', '-u', 'DB_PASSWORD', '-u', 'MYSQL_ROOT_PASSWORD', '-u', 'JWT_SECRET',
           '-u', 'TOKEN_PEPPER_SECRET', '-u', 'RESET_TOKEN_PEPPER', '-u', 'VERIFICATION_TOKEN_PEPPER',
           'docker', 'compose', '--env-file', str(CONFIG.with_name('.env')), '-f', str(CONFIG)]



class FixtureError(RuntimeError):
    """A diagnostic that is safe to report outside the private workspace."""


def require(condition, message):
    if not condition:
        raise FixtureError(message)


def execute(args, log=None, *, cwd=None, timeout=240):
    if log is None:
        subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT, timeout=timeout)
        return
    with log.open('x') as stream:
        subprocess.run(args, check=True, stdout=stream, stderr=subprocess.STDOUT, cwd=cwd, timeout=timeout)


def database(sql, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        require(re.fullmatch(r'quizmaker_317_[a-f0-9]{12}', catalog), 'Unexpected catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=sql).splitlines()


def app_identity():
    present = local.docker('ps', '--all', '--filter', f'name=^/{local.APP}$', '--format', '{{.Names}}')
    if not present:
        return None
    require(present == local.APP, 'Ambiguous localhost application.')
    return json.loads(local.docker('inspect', '--format',
                                  '[{{json (index .Config.Labels "com.docker.compose.project.config_files")}},'
                                  '{{json (index .Config.Labels "quizmaker.recording-fixture")}},'
                                  '{{json .Image}},{{json (index .Config.Labels "com.docker.compose.config-hash")}},'
                                  '{{json .Config.Image}},{{json (index .Config.Labels "com.docker.compose.project")}}]',
                                  local.APP))


def mysql_identity():
    target = local.docker('inspect', '--format',
                          '{{index .Config.Labels "com.docker.compose.project"}} '
                          '{{index .Config.Labels "com.docker.compose.service"}} '
                          '{{.State.Health.Status}}', local.MYSQL)
    require(target == 'quizmaker-postman mysql healthy', 'Unexpected localhost MySQL service.')
    server = database('SELECT @@server_uuid;')
    require(len(server) == 1, 'Could not identify localhost MySQL.')
    return str(uuid.UUID(server[0]))


def catalog_evidence(catalog):
    schema = f"SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{catalog}'"
    grant = (f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE TABLE_SCHEMA='{catalog}' "
             "AND GRANTEE=CONCAT(QUOTE('quizmaker'), '@', QUOTE('%')) LIMIT 1")
    return bool(database(schema)), bool(database(grant))


def wait_for_target():
    for _ in range(30):
        try:
            local.check_target()
            return
        except (RuntimeError, OSError):
            time.sleep(1)
    local.check_target()


def switch_app(overlay=None):
    options = ['-f', str(overlay)] if overlay else []
    execute(COMPOSE + options + ['up', '-d', '--no-deps', '--no-build', '--pull', 'never',
                                 '--wait', '--wait-timeout', '180', 'app'])
    execute(COMPOSE + ['restart', 'gateway'])
    wait_for_target()


def private_directory(path):
    info = path.lstat()
    require(stat.S_ISDIR(info.st_mode) and info.st_uid == os.getuid() and not info.st_mode & 0o077,
                  'Expected an owned private directory without symlinks.')
    return [info.st_dev, info.st_ino]


def discard_scratch(scratch):
    if not os.path.lexists(scratch):
        return
    private_directory(scratch)
    for directory, children, files in os.walk(scratch, followlinks=False):
        require(not any((Path(directory) / name).is_symlink() for name in children + files),
                      'Unexpected symlink in the workspace. Leave it in place and inspect the run.')
    shutil.rmtree(scratch)


class RecordingRun:
    def __init__(self, root):
        self.root = root
        self.workspace = root / WORKSPACE
        self.state_path = self.workspace / 'runtime.json'
        self.scratch = self.workspace / 'scratch'
        self.classes = self.workspace / 'classes'
        self.overlay = self.workspace / 'overlay.json'

    def read_state(self):
        identity = private_directory(self.workspace)
        info = self.state_path.lstat()
        require(stat.S_ISREG(info.st_mode) and info.st_uid == os.getuid() and not info.st_mode & 0o077,
                      'Unexpected recovery state. Leave the workspace in place.')
        state = json.loads(self.state_path.read_text())
        require(isinstance(state, dict) and state.get('workspace') == identity
                and isinstance(state.get('catalog'), str) and CATALOG.fullmatch(state['catalog'])
                and state.get('phase') in ('files', 'catalog', 'app', 'restored'),
                'Unrecognized recovery state. Leave the workspace in place.')
        if state['phase'] in ('catalog', 'app'):
            baseline = state.get('baseline')
            require(isinstance(baseline, list) and len(baseline) == 6 and baseline[0] == str(CONFIG)
                    and not baseline[1] and all(isinstance(field, str) and field for field in baseline[2:])
                    and baseline[5] == 'quizmaker-postman' and isinstance(state.get('mysql'), str),
                    'Incomplete recovery state. Leave the workspace in place.')
        return state

    def initialize(self):
        require(not os.path.lexists(self.root / 'runtime.json'),
                      'This is an older recording run. Use a fresh directory.')
        self.workspace.mkdir(mode=0o700)
        state = {'workspace': private_directory(self.workspace),
                 'catalog': 'quizmaker_317_' + uuid.uuid4().hex[:12], 'phase': 'files'}
        local.save_private(self.state_path, state)
        self.scratch.mkdir(mode=0o700)
        return state

    def prepare(self):
        local.check_target()
        baseline = app_identity()
        require(baseline is not None, 'The localhost application is absent.')
        config, owner, image, config_hash, image_ref, project = baseline
        require(config == str(CONFIG) and not owner and image and config_hash and image_ref
                      and project == 'quizmaker-postman', 'Another fixture owns the app.')
        jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
        require(len(jars) == 1, 'Verify one jar before preparing the scenario.')
        jar = jars[0]
        state = self.initialize()
        self.compile_fixture(jar)
        catalog = state['catalog']
        mysql = mysql_identity()
        require(catalog_evidence(catalog) == (False, False), 'The proposed recording catalog is already in use.')
        state.update(phase='catalog', mysql=mysql, baseline=baseline)
        local.save_private(self.state_path, state)
        database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;")
        database(f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
        local.save_private(self.overlay, {'services': {'app': {
            'labels': {'quizmaker.recording-fixture': catalog},
            'entrypoint': ['java', '-Dloader.path=/q317/', '-Dloader.main=RecordingUploadLocal',
                           '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                           '--spring.config.additional-location=file:/app/config/application-local.properties'],
            'environment': {
                'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
                'QUIZMAKER_RECORDINGS_UPLOAD_ENABLED': 'true'},
            'volumes': [f'{jar}:/app/app.jar:ro', f'{self.classes}:/q317:ro']}}})

        state['phase'] = 'app'
        local.save_private(self.state_path, state)
        switch_app(self.overlay)
        with jar.open('rb') as stream:
            sha = hashlib.file_digest(stream, 'sha256').hexdigest()
        require(self.owns_app(app_identity(), catalog) and
                      local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == sha,
                      'The temporary app does not match the verified jar.')
        self.seed(catalog)
        print('Verified jar mounted, disposable reader and synthetic recordings ready.')

    def compile_fixture(self, jar):
        self.classes.mkdir(mode=0o700)
        with zipfile.ZipFile(jar) as archive:
            for member in archive.namelist():
                if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                    archive.extract(member, self.scratch)
        home = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True,
                                       stderr=subprocess.DEVNULL).strip()
        execute([str(Path(home) / 'bin/javac'), '--release', '17', '-d', str(self.classes), '-cp',
                 f'{self.scratch}/BOOT-INF/classes:{self.scratch}/BOOT-INF/lib/*',
                 str(FIXTURES / 'RecordingUploadLocal.java')], self.scratch / 'compile.log')

    def seed(self, catalog):
        original_sql, original_state_path = local.sql, local.STATE_PATH
        try:
            local.sql = lambda statement: database(statement, catalog)
            local.STATE_PATH = self.scratch / 'users.private.json'
            personas, _ = local.load_definitions()
            state = local.load_state(personas)
            local.seed_user(next(p for p in personas if p['key'] == 'reader'), state)
            owner = state['users']['reader']
        finally:
            local.sql, local.STATE_PATH = original_sql, original_state_path
        for name, sample in [('lecture.wav', 1), ('changed.wav', 2)]:
            with wave.open(str(self.scratch / name), 'wb') as output:
                output.setparams((1, 2, 16000, 0, 'NONE', 'not compressed'))
                output.writeframes(sample.to_bytes(2, 'little') * 16000)
        (self.scratch / 'unsupported.txt').write_text('Synthetic unsupported declaration')
        values = {'baseUrl': local.BASE_URL, 'recordingUsername': owner['username'],
                  'recordingPassword': owner['password']}
        local.save_private(self.scratch / 'runner.private.json', {'name': 'Private recording fixture',
                           'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'}
                                      for key, value in values.items()],
                           '_postman_variable_scope': 'environment'})

    def owns_app(self, identity, catalog):
        if identity is None:
            return False
        config, owner, _, _, _, project = identity
        return project == 'quizmaker-postman' and config == f'{CONFIG},{self.overlay}' and owner == catalog

    def check(self):
        local.check_target()
        catalog = self.read_state()['catalog']
        require(self.owns_app(app_identity(), catalog), 'Unexpected localhost app.')
        owner = local.identifier(json.loads((self.scratch / 'users.private.json').read_text())['users']['reader']['id'])
        rows = database(f"""
            SELECT COUNT(*), SUM(s.owner_id={owner} AND s.phase='PENDING' AND i.state='INSPECTING'
                AND s.byte_count=32044 AND i.media_format='WAV' AND i.mime='audio/wav'),
                (SELECT COUNT(*) FROM transcription_reservations),
                (SELECT COUNT(*) FROM quiz_generation_jobs)
            FROM recording_sources s LEFT JOIN recording_inspections i USING (revision_id);
        """, catalog)
        require(rows == ['1\t1\t0\t0'], 'Expected one pending private recording without reservation or generation.')
        print('Observed one source, one pending inspection and no reservation or generation.')

    def run_collection(self):
        log = self.scratch / 'postman.log'
        counts = {}
        try:
            execute(['postman', 'collection', 'run', str(local.ROOT / 'postman/QuizMaker.postman_collection.json'),
                     '-e', str(self.scratch / 'runner.private.json'), '-i', FOLDER,
                     '--working-dir', str(self.scratch), '--no-insecure-file-read', '--ignore-redirects',
                     '--disable-unicode', '--no-report-events', '--no-upload-request-bodies', '--no-upload-response-bodies',
                     '--no-upload-headers'], log, cwd=self.scratch, timeout=300)
        finally:
            with suppress(OSError):
                for line in log.read_text(errors='replace').splitlines():
                    line = re.sub(r'\x1b\[[0-9;]*m', '', line)
                    match = re.fullmatch(r'[|│]\s*(requests|assertions)\s*[|│]\s*(\d+)\s*[|│]\s*(\d+)\s*[|│]', line)
                    if match:
                        label, executed, failed = match.groups()
                        counts[label] = (int(executed), int(failed))
                        print(f'Postman {label}: {executed} executed, {failed} failed.')
        require(counts.get('requests') == (REQUEST_COUNT, 0)
                and 'assertions' in counts and counts['assertions'][0] > 0 and counts['assertions'][1] == 0,
                'Postman did not report a complete passing recording scenario.')

    def restore_external(self, state):
        catalog = state['catalog']
        require(mysql_identity() == state['mysql'], 'Local MySQL changed. Keep the recovery state.')
        identity = app_identity()
        baseline = state['baseline']
        if state['phase'] == 'app' and identity != baseline:
            require(identity is None or self.owns_app(identity, catalog),
                          'Another fixture owns the app. Keep the recovery state.')
            _, _, image, _, image_ref, _ = baseline
            require(local.docker('image', 'inspect', '--format', '{{.Id}}', image_ref) == image,
                          'The original localhost image is unavailable. Keep the recovery state.')
            switch_app()
        elif identity == baseline and state['phase'] == 'app':
            try:
                local.check_target()
            except (RuntimeError, OSError):
                execute(COMPOSE + ['restart', 'gateway'])
                wait_for_target()
        require(app_identity() == baseline, 'The original localhost application was not restored.')
        local.check_target()
        schema, grant = catalog_evidence(catalog)
        if grant:
            database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
        if schema:
            database(f"DROP DATABASE `{catalog}`;")
        require(catalog_evidence(catalog) == (False, False),
                      'The disposable catalog or its grant still exists.')
        state['phase'] = 'restored'
        local.save_private(self.state_path, state)
        print('Restored the original localhost application and verified removal of the catalog and grant.')

    def cleanup(self):
        if not os.path.lexists(self.workspace):
            require(not os.path.lexists(self.root / 'runtime.json'),
                          'Older workspace has no verified ownership. Follow the recovery instructions.')
            return
        state = self.read_state()
        try:
            discard_scratch(self.scratch)
        finally:
            if state['phase'] in ('catalog', 'app'):
                self.restore_external(state)
        discard_scratch(self.classes)
        require(not self.overlay.is_symlink(), 'Unexpected overlay symlink. Leave it in place.')
        self.overlay.unlink(missing_ok=True)
        require(list(self.workspace.iterdir()) == [self.state_path],
                      'Unexpected workspace files. Leave them in place.')
        self.state_path.unlink()
        self.workspace.rmdir()
        print('Removed this run’s private files.')


class RunInterrupted(Exception):
    def __init__(self, number):
        self.status = 128 + number


def interrupted(number, _frame):
    raise RunInterrupted(number)


def report(step, action):
    try:
        action()
        return 0
    except RunInterrupted as error:
        status = error.status
        reason = 'interrupted'
    except subprocess.CalledProcessError as error:
        status = error.returncode if error.returncode > 0 else 128 - error.returncode
        reason = f'local command exited {status}'
    except FixtureError as error:
        status = 1
        reason = str(error).rstrip('.')
    except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired):
        status = 1
        reason = 'local operation failed'
    print(f'{step}: {reason}.', file=sys.stderr)
    return status


def dispatch(operation, run):
    if operation == 'cleanup':
        return report('Cleanup', run.cleanup)
    if operation == 'check':
        return report('Database checks', run.check)

    # A failed second invocation must never clean a workspace it did not create.
    require(not os.path.lexists(run.workspace), 'Clean up this run before retrying it.')
    status, cleanup_status = 1, 0
    try:
        status = report('Preparation', run.prepare)
        if status == 0 and operation == 'run':
            status = report('Postman checks', run.run_collection)
            if status == 0:
                status = report('Database checks', run.check)
    finally:
        if operation == 'run' or status:
            cleanup_status = report('Cleanup', run.cleanup)
            if cleanup_status:
                print('Keep the run directory and retry explicit cleanup.', file=sys.stderr)
    return status or cleanup_status


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('run', 'prepare', 'check', 'cleanup'):
        raise SystemExit('Usage: recording_upload.py run|prepare|check|cleanup /private/tmp/quizmaker-317-...')
    root = Path(os.path.abspath(sys.argv[2]))
    try:
        require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-317-'),
                      'Use a private scratch directory created by mktemp for #317.')
        private_directory(root)
        descriptor = os.open(LOCK, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
        with os.fdopen(descriptor, 'r+') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return dispatch(sys.argv[1], RecordingRun(root))
    except FixtureError as error:
        print(error, file=sys.stderr)
        return 1
    except BlockingIOError:
        print('Another fixture is using the dedicated localhost stack.', file=sys.stderr)
        return 1
    except OSError:
        print('Could not open the private run directory or the localhost fixture lock.', file=sys.stderr)
        return 1
    except RunInterrupted as error:
        return error.status


if __name__ == '__main__':
    signal.signal(signal.SIGINT, interrupted)
    signal.signal(signal.SIGTERM, interrupted)
    sys.exit(main())
