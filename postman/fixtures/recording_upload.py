"""Run recording admission against the verified jar and a disposable localhost catalog."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
import wave
import zipfile

FIXTURES = Path(__file__).resolve().parent
sys.path.insert(0, str(FIXTURES.parents[1] / 'tools'))
import local_api_fixtures as local

if len(sys.argv) != 3 or sys.argv[1] not in ('prepare', 'check', 'cleanup'):
    raise SystemExit('Usage: recording_upload.py prepare|check|cleanup /private/tmp/quizmaker-317-...')
ROOT = Path(sys.argv[2]).resolve()
if (ROOT.parent != Path('/private/tmp') or not ROOT.name.startswith('quizmaker-317-')
        or not ROOT.is_dir() or ROOT.stat().st_mode & 0o077):
    raise SystemExit('Use a private scratch directory created by mktemp for #317.')
STATE = ROOT / 'runtime.json'
OVERLAY = ROOT / 'overlay.json'
COMPOSE = ['env', '-u', 'DB_PASSWORD', '-u', 'MYSQL_ROOT_PASSWORD', '-u', 'JWT_SECRET',
           '-u', 'TOKEN_PEPPER_SECRET', '-u', 'RESET_TOKEN_PEPPER', '-u', 'VERIFICATION_TOKEN_PEPPER',
           'docker', 'compose', '--env-file', str(local.ROOT / 'server/local/.env'),
           '-f', str(local.ROOT / 'server/local/compose.yaml')]


def execute(args, log):
    with (ROOT / log).open('w') as stream:
        subprocess.run(args, check=True, stdout=stream, stderr=subprocess.STDOUT, timeout=240)


def database(sql, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(re.fullmatch(r'quizmaker_317_[a-f0-9]{12}', catalog), 'Unexpected catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=sql).splitlines()


def switch_app(temporary):
    overlay = ['-f', str(OVERLAY)] if temporary else []
    execute(COMPOSE + overlay + ['up', '-d', '--no-deps', '--no-build', '--wait',
                                '--wait-timeout', '180', 'app'], 'start.log' if temporary else 'restore.log')
    execute(COMPOSE + ['restart', 'gateway'], 'gateway.log')
    for _ in range(30):
        try:
            local.check_target()
            return
        except (RuntimeError, OSError):
            time.sleep(1)
    local.check_target()


def current_run():
    return local.docker('inspect', '--format', '{{index .Config.Labels "quizmaker.recording-fixture"}}', local.APP)


def prepare():
    local.check_target()
    local.require(not STATE.exists() and not current_run(), 'Finish the existing recording fixture first.')
    local.require(local.docker('inspect', '--format',
                  '{{index .Config.Labels "com.docker.compose.project.config_files"}}', local.APP)
                  == str(local.ROOT / 'server/local/compose.yaml'), 'Another fixture owns the app.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Verify one jar before preparing the scenario.')
    jar = jars[0]
    classes = ROOT / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, ROOT)
    home = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(home) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{ROOT}/BOOT-INF/classes:{ROOT}/BOOT-INF/lib/*', str(FIXTURES / 'RecordingUploadLocal.java')], 'compile.log')
    catalog = 'quizmaker_317_' + uuid.uuid4().hex[:12]
    local.save_private(STATE, {'catalog': catalog})
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    local.save_private(OVERLAY, {'services': {'app': {
        'labels': {'quizmaker.recording-fixture': catalog},
        'entrypoint': ['java', '-Dloader.path=/q317/', '-Dloader.main=RecordingUploadLocal',
                       '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                       '--spring.config.additional-location=file:/app/config/application-local.properties'],
        'environment': {
            'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC',
            'QUIZMAKER_RECORDINGS_UPLOAD_ENABLED': 'true'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q317:ro']}}})
    switch_app(True)
    with jar.open('rb') as stream:
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
    local.require(current_run() == catalog and
                  local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == sha,
                  'The temporary app does not match the verified jar.')
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = ROOT / 'users.private.json'
    personas, _ = local.load_definitions()
    state = local.load_state(personas)
    local.seed_user(next(p for p in personas if p['key'] == 'reader'), state)
    owner = state['users']['reader']
    for name, sample in [('lecture.wav', 1), ('changed.wav', 2)]:
        with wave.open(str(ROOT / name), 'wb') as output:
            output.setparams((1, 2, 16000, 0, 'NONE', 'not compressed'))
            output.writeframes(sample.to_bytes(2, 'little') * 16000)
    (ROOT / 'unsupported.txt').write_text('Synthetic unsupported declaration')
    values = {'baseUrl': local.BASE_URL, 'recordingUsername': owner['username'],
              'recordingPassword': owner['password']}
    local.save_private(ROOT / 'runner.private.json', {'name': 'Private recording fixture',
                       'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()],
                       '_postman_variable_scope': 'environment'})
    print('Verified jar mounted, disposable reader and synthetic recordings ready.')


def check():
    local.check_target()
    catalog = json.loads(STATE.read_text())['catalog']
    local.require(current_run() == catalog, 'Unexpected localhost app.')
    owner = local.identifier(json.loads((ROOT / 'users.private.json').read_text())['users']['reader']['id'])
    rows = database(f"""
        SELECT COUNT(*), SUM(s.owner_id={owner} AND s.phase='PENDING' AND i.state='INSPECTING'
            AND s.byte_count=32044 AND i.media_format='WAV' AND i.mime='audio/wav'),
            (SELECT COUNT(*) FROM transcription_reservations),
            (SELECT COUNT(*) FROM quiz_generation_jobs)
        FROM recording_sources s LEFT JOIN recording_inspections i USING (revision_id);
    """, catalog)
    local.require(rows == ['1\t1\t0\t0'], 'Expected one pending private recording without reservation or generation.')
    print('Observed one source, one pending inspection and no reservation or generation.')


def cleanup():
    if not STATE.exists():
        return
    catalog = json.loads(STATE.read_text())['catalog']
    local.require(re.fullmatch(r'quizmaker_317_[a-f0-9]{12}', catalog), 'Unexpected temporary catalog.')
    owner = current_run()
    if owner:
        local.require(owner == catalog, 'Another run owns the app.')
        switch_app(False)
    local.check_target()
    local.require(not current_run(), 'The temporary app is still running.')
    database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%'; DROP DATABASE `{catalog}`;")
    local.require(not database(f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"),
                  'The disposable catalog still exists.')
    for name in ('users.private.json', 'runner.private.json', 'overlay.json', 'runtime.json'):
        (ROOT / name).unlink(missing_ok=True)
    print('Restored the localhost app and verified removal of the recording catalog.')


if __name__ == '__main__':
    {'prepare': prepare, 'check': check, 'cleanup': cleanup}[sys.argv[1]]()
