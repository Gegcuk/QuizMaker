#!/usr/bin/env python3
"""Isolated, offline context benchmarks and complete Maven verification (stdlib only)."""
import argparse
import base64
from collections import Counter
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = ROOT / 'tools/testing/context-test-manifest.json'
LABEL = 'quizmaker.context-run'
MYSQL_STORAGE = ('disk', 'hybrid')
# (InnoDB commit flush, binlog sync). Only for the disposable containers created here.
MYSQL_WRITES = {'durable': (1, 1), 'disposable': (2, 0)}
TMPFS_BYTES = 1024 ** 3  # Per disposable worker, allocated on demand.
# Limit retained glibc arenas in the disposable MySQL processes equally for both storage profiles.
MYSQL_MALLOC_ARENAS = 2
MYSQL_IMAGE = 'mysql:8.4.13@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea'


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + '\n')


def command(args, **kwargs):
    result = subprocess.run(args, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, **kwargs)
    if result.returncode:
        # Never echo command arguments, environment values, or provider diagnostics.
        raise RuntimeError(f'{Path(args[0]).name} failed (exit {result.returncode})')
    return result.stdout.strip()


def inventory():
    data = json.loads(MANIFEST.read_text())
    names = [name for key in ('contexts', 'database_companions', 'excluded', 'not_discovered') for name in data[key]]
    if len(names) != len(set(names)) or not data['contexts']:
        raise ValueError('Manifest has duplicate or missing suites')
    for name in names:
        if not re.fullmatch(r'uk\.gegc\.quizmaker\.[A-Za-z0-9_.]+', name):
            raise ValueError('Invalid manifest class name')
        if not (ROOT / 'src/test/java' / (name.replace('.', '/') + '.java')).is_file():
            raise ValueError(f'Manifest source is missing: {name}')
    grouped = data['grouped_contexts']
    if not grouped or len(grouped) != len(set(grouped)) or any(
            name.count('$') != 1 or name.split('$')[0] not in data['contexts'] for name in grouped):
        raise ValueError('Invalid nested context selection')
    selected = sorted(data['contexts'] + data['database_companions'])
    actual = [line for line in (MANIFEST.parent / 'context-suites.txt').read_text().splitlines()
              if line and not line.startswith('#')]
    if actual != [name.replace('.', '/') + '.java' for name in selected]:
        raise ValueError('context-suites.txt does not match the manifest')
    excludes = [line for line in (MANIFEST.parent / 'context-excludes.txt').read_text().splitlines()
                if line and not line.startswith('#')]
    if excludes != [name.replace('.', '/') + suffix for name in selected for suffix in ('.java', '$*.java')]:
        raise ValueError('context-excludes.txt must exclude enclosing and nested discovery roots')
    exclusive = data['exclusive_contexts']
    if not exclusive or len(exclusive) != len(set(exclusive)) or not set(exclusive).issubset(selected):
        raise ValueError('Exclusive suites must be a nonempty, unique subset of the selected suites')
    for filename, suffixes in (('context-exclusive-suites.txt', ('.java',)),
                               ('context-exclusive-excludes.txt', ('.java', '$*.java'))):
        actual = [line for line in (MANIFEST.parent / filename).read_text().splitlines()
                  if line and not line.startswith('#')]
        if actual != [name.replace('.', '/') + suffix for name in sorted(exclusive) for suffix in suffixes]:
            raise ValueError(f'{filename} does not match exclusive suites')
    return data


def fingerprint(directory=None):
    if directory:
        paths = sorted(directory.rglob('*.class'))
    else:
        paths = sorted(set(ROOT / name for name in command(
            ['git', 'ls-files', '--cached', '--others', '--exclude-standard'], cwd=ROOT).splitlines()
            if name.startswith(('src/', '.github/', 'tools/', '.mvn/')) or name in ('pom.xml', 'mvnw')))
    digest = hashlib.sha256()
    for path in paths:
        digest.update(str(path.relative_to(ROOT)).encode())
        digest.update(path.read_bytes())
    return digest.hexdigest()


def safe_environment():
    # Read only checked-in defaults, never the caller's provider credentials or .env.
    workflow = (ROOT / '.github/workflows/ci.yml').read_text()
    block = workflow.split('    env:\n', 1)[1].split('    services:\n', 1)[0]
    env = {key: os.environ[key] for key in ('HOME', 'USER', 'LOGNAME', 'TMPDIR', 'LANG', 'PATH', 'JAVA_HOME')
           if key in os.environ}
    if not env.get('JAVA_HOME'):
        raise ValueError('Set JAVA_HOME to JDK 17 before running verification')
    for line in block.splitlines():
        match = re.match(r'^      ([A-Z0-9_]+):\s*(.*?)\s*$', line)
        if not match:
            continue
        key, value = match.groups()
        fallback = re.search(r"\|\|\s*'([^']*)'", value)
        if fallback:
            value = fallback[1]
        elif '${{' in value:
            raise ValueError(f'Unsupported test-environment expression: {key}')
        else:
            value = value.strip("'\"")
        env[key] = value
    env.update(TEST_MYSQL_PORT='33901', TEST_MYSQL_ADMIN_USERNAME='root', TEST_MYSQL_ADMIN_PASSWORD='root',
               SPRING_DATASOURCE_USERNAME='bestuser', SPRING_DATASOURCE_PASSWORD='bestuser',
               JWT_SECRET=base64.b64encode(b'local-test-only-' * 5).decode(),
               TOKEN_PEPPER_SECRET='local-test-only-pepper-not-for-production',
               AWS_EC2_METADATA_DISABLED='true',
               JAVA_TOOL_OPTIONS=env['JAVA_TOOL_OPTIONS'] + ' -Djava.net.preferIPv4Stack=true')
    return env


def cleanup(state_path):
    state = json.loads(state_path.read_text())
    run_id = state['run_id']
    if not re.fullmatch(r'[a-f0-9]{32}', run_id):
        raise ValueError('Invalid cleanup run identity')
    failures = []
    for name in state['containers']:
        if not re.fullmatch(r'qm-context-' + run_id + r'-[1-4]', name):
            raise ValueError('Cleanup target does not belong to this run')
        result = subprocess.run(['docker', 'container', 'inspect', name], capture_output=True, text=True)
        if result.returncode:
            # Distinguish an absent container from a dead Docker daemon.
            command(['docker', 'info', '--format', '{{.ServerVersion}}'])
            continue
        actual = json.loads(result.stdout)[0]
        if actual.get('Config', {}).get('Labels', {}).get(LABEL) != run_id:
            raise ValueError('Refusing to delete a container with another owner label')
        try:
            command(['docker', 'rm', '-f', '-v', name])
        except RuntimeError:
            failures.append(name)
    if failures:
        raise RuntimeError('Cleanup incomplete; owned containers: ' + ', '.join(failures))
    write_json(state_path.with_name('cleanup.json'), {'run_id': run_id, 'complete': True})


def prepare(workers, output, image, port_base=33900, mysql_storage='disk', mysql_writes='durable'):
    if mysql_writes not in MYSQL_WRITES:
        raise ValueError('Invalid MySQL write profile')
    flush, sync = MYSQL_WRITES[mysql_writes]
    options = [] if mysql_writes == 'durable' else [
        f'--innodb-flush-log-at-trx-commit={flush}', f'--sync-binlog={sync}']
    if mysql_storage not in MYSQL_STORAGE:
        raise ValueError('Invalid MySQL storage mode')
    if mysql_storage == 'hybrid' and workers < 2:
        raise ValueError('Hybrid storage requires at least two isolated MySQL workers')
    # The exclusive lane reuses worker 1. Its 2,048-answer case needs several GiB on disk.
    tmpfs_workers = list(range(2, workers + 1)) if mysql_storage == 'hybrid' else []
    output.mkdir(parents=True, exist_ok=False)
    state_path = output / 'resources.json'
    run_id = uuid.uuid4().hex
    state = {'run_id': run_id, 'containers': [], 'workers': workers, 'mysql_storage': mysql_storage,
             'mysql_writes': mysql_writes, 'malloc_arena_max': MYSQL_MALLOC_ARENAS}
    if tmpfs_workers:
        state.update(tmpfs_workers=tmpfs_workers, tmpfs_bytes_per_worker=TMPFS_BYTES)
    write_json(state_path, state)
    started = time.monotonic()
    # Use one resolved local image for every worker; pulling is a separate explicit prerequisite.
    image_id = command(['docker', 'image', 'inspect', image, '--format', '{{.Id}}'])
    for index in range(1, workers + 1):
        with socket.socket() as probe:
            probe.bind(('127.0.0.1', port_base + index))
        name = f'qm-context-{run_id}-{index}'
        state['containers'].append(name)
        write_json(state_path, state)  # Record ownership before a possibly interrupted create.
        mount = []
        if index in tmpfs_workers:
            mount = ['--tmpfs', f'/var/lib/mysql:rw,noexec,nosuid,nodev,size={TMPFS_BYTES},mode=0750']
        command(['docker', 'run', '-d', '--name', name, '--label', f'{LABEL}={run_id}',
                 '-p', f'127.0.0.1:{port_base + index}:3306', *mount,
                 '-e', f'MALLOC_ARENA_MAX={MYSQL_MALLOC_ARENAS}',
                 '-e', 'MYSQL_ROOT_PASSWORD=root', '-e', 'MYSQL_DATABASE=quizmaker_test',
                 '-e', 'MYSQL_USER=bestuser', '-e', 'MYSQL_PASSWORD=bestuser', image_id, *options])
    servers, settings = [], []
    for index, name in enumerate(state['containers'], start=1):
        if index in tmpfs_workers:
            # Check the actual filesystem before accepting a benchmark with a different storage profile.
            kind, block_size, blocks = command(
                ['docker', 'exec', name, 'stat', '-f', '-c', '%T %S %b', '/var/lib/mysql']).split()
            if kind != 'tmpfs' or int(block_size) * int(blocks) != TMPFS_BYTES:
                raise RuntimeError('MySQL tmpfs mount or capacity does not match the requested profile')
        sql = ['docker', 'exec', name, 'mysql', '-h127.0.0.1', '-uroot', '-proot', '-Nse']
        deadline = time.monotonic() + 120
        while True:
            try:
                command(sql + ['SELECT 1'])
                break
            except RuntimeError:
                if time.monotonic() >= deadline:
                    raise RuntimeError('Test MySQL readiness timed out') from None
                time.sleep(0.25)
        command(sql + ["CREATE DATABASE quizmaker_test_mysql; GRANT ALL ON quizmaker_test_mysql.* TO 'bestuser'@'%';"])
        observed = command(sql + ['SELECT @@global.innodb_flush_log_at_trx_commit, @@global.sync_binlog, '
                                  '@@global.log_bin, @@global.log_bin_trust_function_creators'])
        if observed.split() != [str(flush), str(sync), '1', '0']:
            raise RuntimeError(f'Unexpected MySQL write or binary logging settings on worker {index}')
        settings.append(dict(innodb_flush_log_at_trx_commit=flush, sync_binlog=sync, log_bin=True,
                             log_bin_trust_function_creators=False))
        servers.append(command(sql + ['SELECT @@server_uuid, VERSION(), @@transaction_isolation, @@innodb_buffer_pool_size']))
    state.update(image=image_id, servers=servers, write_settings=settings, setup_seconds=time.monotonic() - started)
    write_json(state_path, state)
    return state


@contextmanager
def databases(workers, output, image, port_base=33900, mysql_storage='disk', mysql_writes='durable'):
    if output.exists():
        raise ValueError('Database state directory already exists')
    try:
        yield prepare(workers, output, image, port_base, mysql_storage=mysql_storage, mysql_writes=mysql_writes)
    finally:
        state = output / 'resources.json'
        if state.exists():
            original = sys.exc_info()[1]
            try:
                cleanup(state)
            except Exception as error:
                if original is None:
                    raise
                print(f'Cleanup also failed; inspect {state}: {error}', file=sys.stderr)


def offline_prefix(output):
    if sys.platform == 'darwin':
        policy = output / 'offline.sb'
        policy.write_text('(version 1)\n(allow default)\n(deny network*)\n'
                          '(allow network-outbound (remote ip "localhost:*"))\n'
                          '(allow network-inbound (local ip "localhost:*"))\n'
                          '(allow network-bind (local ip "localhost:*"))\n'
                          '(allow network* (local unix-socket) (remote unix-socket))\n')
        return ['sandbox-exec', '-f', str(policy)]
    # Linux callers run the Maven child through the existing CI namespace boundary.
    raise RuntimeError('Local launcher currently requires macOS; on Linux use CI namespace + prepare/check/cleanup')


def maven(arguments, log, env):
    log.parent.mkdir(parents=True, exist_ok=True)
    with log.open('w') as stream:
        process = subprocess.Popen(offline_prefix(log.parent) + ['./mvnw', '-o', '-B'] + arguments,
                                   cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = process.wait()
        finally:
            if process.poll() is None:
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait()
    if code:
        raise RuntimeError(f'Maven failed (exit {code}); inspect {log}')


def reports(directory):
    cases = Counter()
    suites = set()
    reported = set()
    totals = dict(tests=0, failures=0, errors=0, skipped=0)
    files = sorted(directory.rglob('TEST-*.xml'))
    if not files:
        raise ValueError('Surefire XML reports are missing')
    for file in files:
        suite = ET.parse(file).getroot()
        if suite.attrib['name'] in reported:
            raise ValueError('Duplicate suite report')
        reported.add(suite.attrib['name'])
        suites.add(suite.attrib['name'].split('$')[0])
        for key in totals:
            totals[key] += int(suite.attrib.get(key, '0'))
        for test in suite.findall('testcase'):
            cases[(test.attrib['classname'], test.attrib['name'])] += 1
    if not totals['tests'] or totals['failures'] or totals['errors'] or totals['skipped']:
        raise ValueError(f'Incomplete or failed test result: {totals}')
    if sum(cases.values()) != totals['tests']:
        raise ValueError('Inconsistent report totals')
    return {'totals': totals, 'cases': sorted([list(k) for k in cases.elements()]), 'suites': sorted(suites)}


def check_evidence(workers, scope, accelerated=True, target=None):
    target = target or ROOT / 'target'
    result = reports(target / 'surefire-reports')
    data = inventory()
    expected = set(data['contexts'] + (data['database_companions'] if scope == 'full' else []))
    actual = set(result['suites'])
    if not expected <= actual or actual & set(data['excluded'] + data['not_discovered']):
        raise ValueError('Missing required suites or unexpected excluded suites')
    # A parent container can have a valid, empty XML report even if a child went missing.
    if data.get('grouped_contexts'):
        completed = {name for name, _ in result['cases']}
        if not set(data['grouped_contexts']) <= completed:
            raise ValueError('Missing test cases for a grouped context')
    if scope == 'contexts' and actual != expected:
        raise ValueError('Context comparison executed unexpected suites')
    if accelerated:
        server_ids = set()
        first_server = None
        assigned = set()
        for index in range(1, workers + 1):
            evidence = json.loads((target / f'context-workers/worker-{index}.json').read_text())
            server_ids.add(evidence['server_uuid'])
            if index == 1:
                first_server = evidence['server_uuid']
            if evidence['isolation'] != 'REPEATABLE-READ':
                raise ValueError('Unexpected MySQL server isolation')
            classes = {s.split('$')[0] for s in (target / f'context-workers/worker-{index}.classes').read_text().splitlines()}
            if not classes or classes & assigned:
                raise ValueError('Duplicate or empty worker assignment')
            assigned |= classes
            if (target / f'jacoco-context/{index}.exec').stat().st_size < 10:
                raise ValueError('Worker coverage is missing/empty')
        exclusive = expected.intersection(data['exclusive_contexts'])
        if len(server_ids) != workers or assigned != expected - exclusive:
            raise ValueError('Workers share a database or do not cover the expected inventory')
        if exclusive:
            directory = target / 'context-exclusive-worker'
            evidence = json.loads((directory / 'worker-1.json').read_text())
            classes = {s.split('$')[0] for s in (directory / 'worker-1.classes').read_text().splitlines()}
            if evidence['server_uuid'] != first_server or evidence['isolation'] != 'REPEATABLE-READ':
                raise ValueError('Exclusive suites did not reuse the first isolated server after the worker pool')
            if classes != exclusive or classes & assigned:
                raise ValueError('Missing, duplicate or unexpected exclusive suite assignment')
            if (target / 'jacoco-context/exclusive.exec').stat().st_size < 10:
                raise ValueError('Exclusive coverage is missing/empty')
    xml = ET.parse(target / 'site/jacoco/jacoco.xml').getroot()
    result['coverage'] = {c.attrib['type']: dict(covered=int(c.attrib['covered']), missed=int(c.attrib['missed']))
                          for c in xml.findall('counter')}
    result['covered_lines'] = {p.attrib['name'] + '/' + f.attrib['name'] + ':' + line.attrib['nr']:
                               [int(line.attrib['ci']), int(line.attrib['cb'])]
                               for p in xml.findall('package') for f in p.findall('sourcefile') for line in f.findall('line')
                               if int(line.attrib['ci']) > 0}
    return result


def reset_test_outputs():
    for name in ('surefire-reports', 'context-workers', 'context-exclusive-worker', 'jacoco-context', 'site/jacoco'):
        shutil.rmtree(ROOT / 'target' / name, ignore_errors=True)
    for name in ('jacoco.exec', 'jacoco-merged.exec'):
        (ROOT / 'target' / name).unlink(missing_ok=True)


def check_coverage_log(log):
    if re.search(r'(?:Execution data for class .* does not match|Classes in bundle .* do not match)', log.read_text()):
        raise ValueError('JaCoCo class/bytecode mismatch')


def context_only_maven_arguments(output):
    data = inventory()
    contexts = data['contexts']
    includes = output / 'contexts.txt'
    includes.write_text('\n'.join(name.replace('.', '/') + '.java' for name in contexts) + '\n')
    args = [f'-Dcontext.includesFile={includes}', 'jacoco:prepare-agent@prepare-context-agent',
            'surefire:test@tests-context']
    exclusive = sorted(set(contexts).intersection(data['exclusive_contexts']))
    if exclusive:
        exclusive_includes = output / 'exclusive-contexts.txt'
        exclusive_includes.write_text('\n'.join(name.replace('.', '/') + '.java' for name in exclusive) + '\n')
        args += [f'-Dcontext.exclusiveIncludesFile={exclusive_includes}',
                 'jacoco:prepare-agent@prepare-exclusive-context-agent', 'surefire:test@tests-context-exclusive']
    return args + ['jacoco:merge@merge-context-coverage', 'jacoco:report@report-context-coverage']


def run(workers, output, image, scope, serial=False, resource_diagnostics=False, mysql_storage='disk',
        mysql_writes='durable'):
    env = safe_environment()
    before = fingerprint()
    started = time.monotonic()
    with databases(workers, output, image, mysql_storage=mysql_storage, mysql_writes=mysql_writes) as state:
        args = ['-DskipTests=false', '-Dorg.slf4j.simpleLogger.showDateTime=true']
        if resource_diagnostics:
            args += ['-Dquizmaker.tests.resources.enabled=true',
                     f'-Dquizmaker.tests.resources.directory={output / "test-resource-evidence"}']
        if not serial:
            args += ['-Pcontext-forks', f'-Dcontext.workers={workers}']
        if scope == 'full':
            args += ['clean', 'verify']
        else:
            reset_test_outputs()
            args += context_only_maven_arguments(output)
        test_start = time.monotonic()
        maven(args, output / 'maven.log', env)
        elapsed = time.monotonic() - test_start
        check_coverage_log(output / 'maven.log')
        result = check_evidence(workers, scope, not serial)
        if before != fingerprint():
            raise ValueError('Source/configuration changed during verification')
        result.update(commit=command(['git', 'rev-parse', 'HEAD'], cwd=ROOT), source=before, mysql_storage=mysql_storage,
                      mysql_writes=mysql_writes,
                      bytecode=fingerprint(ROOT / 'target/classes'), workers=workers, scope=scope, serial=serial,
                      setup_seconds=state['setup_seconds'], test_seconds=elapsed, total_seconds=time.monotonic()-started)
        for name in ('surefire-reports', 'context-workers', 'context-exclusive-worker', 'jacoco-context', 'site/jacoco'):
            source = ROOT / 'target' / name
            if source.exists():
                shutil.copytree(source, output / name)
        for name in ('jacoco.exec', 'jacoco-merged.exec'):
            if (ROOT / 'target' / name).exists():
                shutil.copy2(ROOT / 'target' / name, output / name)
        write_json(output / 'result.json', result)
        print(json.dumps({k: result[k] for k in ('workers', 'scope', 'totals', 'test_seconds', 'total_seconds')}), flush=True)
        return result


def compare_results(baseline, current):
    for key in ('source', 'bytecode', 'cases'):
        if baseline[key] != current[key]:
            raise ValueError(f'Comparison mismatch: {key}')
    missing = sorted(set(baseline['covered_lines']) - set(current['covered_lines']))
    changes = {key: [baseline['covered_lines'][key], current['covered_lines'].get(key)]
               for key in baseline['covered_lines'] if baseline['covered_lines'][key] != current['covered_lines'].get(key)}
    return {'same_cases': True, 'missing_covered_lines': missing, 'coverage_changes': changes,
            'speedup': baseline['test_seconds'] / current['test_seconds']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['inventory', 'prepare', 'cleanup', 'check', 'compare', 'verify'])
    parser.add_argument('--workers', default='1')
    parser.add_argument('--scope', choices=['contexts', 'full'], default='contexts')
    parser.add_argument('--output', type=Path, default=Path('target/context-benchmark'))
    parser.add_argument('--image', default=MYSQL_IMAGE)
    parser.add_argument('--mysql-writes', choices=MYSQL_WRITES, default='durable',
                        help='Disposable defers log sync in throwaway workers only. Use durable for recovery tests.')
    parser.add_argument('--mysql-storage', choices=MYSQL_STORAGE, default='disk',
                        help='Hybrid keeps MySQL worker 1 on disk and uses up to 1 GiB of tmpfs per other worker')
    parser.add_argument('--serial', action='store_true')
    parser.add_argument('--resource-diagnostics', action='store_true',
                        help='collect test JVM resource data during verify or compare')
    parser.add_argument('--check', action='store_true')
    parser.add_argument('--repeat-selected', type=int, default=2)
    parser.add_argument('--verification-log', type=Path)
    args = parser.parse_args()
    workers = [int(x) for x in args.workers.split(',')]
    if not workers or any(x not in (1, 2, 4) for x in workers):
        parser.error('workers must be 1, 2 or 4')
    if args.serial and workers != [1]:
        parser.error('serial baseline requires one worker')
    if args.action != 'compare' and len(workers) != 1:
        parser.error('only compare accepts multiple worker counts')
    if args.repeat_selected < 0:
        parser.error('repeat-selected must be nonnegative')
    output = args.output.resolve()
    inventory()
    if args.action == 'cleanup':
        cleanup(output / 'resources.json')
    elif args.action == 'prepare':
        if output.exists():
            raise ValueError('Database state directory already exists')
        try:
            prepare(workers[0], output, args.image, mysql_storage=args.mysql_storage, mysql_writes=args.mysql_writes)
        except BaseException:
            if (output / 'resources.json').exists():
                cleanup(output / 'resources.json')
            raise
    elif args.action == 'check':
        if args.verification_log is None:
            parser.error('check requires --verification-log to reject incompatible coverage')
        check_coverage_log(args.verification_log)
        result = check_evidence(workers[0], args.scope, not args.serial)
        write_json(output / 'evidence.json', result)
    elif args.action == 'inventory':
        if args.check:
            with tempfile.TemporaryDirectory(prefix='quizmaker-inventory-') as directory:
                maven(['-Dtest=ContextTestManifestTest', 'test'], Path(directory) / 'inventory.log', safe_environment())
        print('Manifest checked: ' + str(len(inventory()['contexts'])) + ' context suites')
    else:
        if output.exists():
            raise ValueError('Output already exists; choose a fresh path to prevent stale evidence')
        # Keep live logs/state outside target: a full clean verify deletes target.
        with tempfile.TemporaryDirectory(prefix='quizmaker-context-') as directory:
            staging = Path(directory)
            try:
                if args.action == 'verify':
                    run(workers[0], staging / 'verify', args.image, 'full', args.serial,
                        resource_diagnostics=args.resource_diagnostics, mysql_storage=args.mysql_storage,
                        mysql_writes=args.mysql_writes)
                else:
                    maven(['-DskipTests', 'process-test-classes'], staging / 'compile.log', safe_environment())
                    baseline = None
                    for index, count in enumerate(workers + [workers[-1]] * args.repeat_selected):
                        result = run(count, staging / f'run-{index+1}-{count}', args.image, args.scope,
                                     resource_diagnostics=args.resource_diagnostics, mysql_storage=args.mysql_storage,
                                     mysql_writes=args.mysql_writes)
                        if baseline is None:
                            baseline = result
                        else:
                            write_json(staging / f'comparison-{index+1}.json', compare_results(baseline, result))
            finally:
                shutil.copytree(staging, output, dirs_exist_ok=True)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    try:
        main()
    except (RuntimeError, ValueError, OSError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
