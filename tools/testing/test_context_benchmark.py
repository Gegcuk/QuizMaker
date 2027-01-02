"""Failure/selection/resource contracts for the real benchmark launcher."""
from collections import Counter
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import context_benchmark as bench


class RunnerTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def report(self, name='example.A', cases=('works',), **counts):
        values = dict(tests=len(cases), failures=0, errors=0, skipped=0)
        values.update(counts)
        xml = '<testsuite name="' + name + '" ' + ' '.join(f'{k}="{v}"' for k, v in values.items()) + '>'
        xml += ''.join(f'<testcase classname="{name}" name="{case}"/>' for case in cases) + '</testsuite>'
        (self.root / ('TEST-' + name + '.xml')).write_text(xml)

    def test_reports_preserve_nested_and_parameterized_identifiers(self):
        self.report('example.Outer$Nested', ('scenario[1]', 'scenario[2]'))
        result = bench.reports(self.root)
        self.assertEqual(['example.Outer'], result['suites'])
        self.assertEqual([['example.Outer$Nested', 'scenario[1]'], ['example.Outer$Nested', 'scenario[2]']], result['cases'])

    def test_empty_parent_and_one_successful_child_cannot_hide_a_missing_group(self):
        self.report('example.Outer', cases=())
        self.report('example.Outer$First')
        data = dict(contexts=['example.Outer'], database_companions=[], excluded=[], not_discovered=[],
                    grouped_contexts=['example.Outer$First', 'example.Outer$Second'])
        with patch.object(bench, 'inventory', return_value=data), patch.object(
                bench, 'reports', return_value=bench.reports(self.root)):
            with self.assertRaisesRegex(ValueError, 'grouped context'):
                bench.check_evidence(1, 'full', accelerated=False, target=self.root)

    def test_missing_failed_skipped_and_duplicate_results_never_succeed(self):
        with self.assertRaises(ValueError):
            bench.reports(self.root)
        for changes in ({'failures': 1}, {'errors': 1}, {'skipped': 1}, {'tests': 0}):
            self.report(**changes)
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                bench.reports(self.root)
        self.report(cases=('same', 'same'))
        self.assertEqual(2, len(bench.reports(self.root)['cases']))
        (self.root / 'another-execution').mkdir()
        (self.root / 'another-execution/TEST-duplicate.xml').write_text((self.root / 'TEST-example.A.xml').read_text())
        with self.assertRaises(ValueError):
            bench.reports(self.root)

    def test_exact_comparison_rejects_same_count_different_tests_or_bytecode(self):
        original = dict(source='source', bytecode='bytecode', cases=[['A', 'one']], covered_lines={'A:1': [1, 1]}, test_seconds=2)
        for change in ({'cases': [['A', 'two']]}, {'bytecode': 'changed'}, {'source': 'changed'}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                bench.compare_results(original, dict(original, **change))
        result = bench.compare_results(original, dict(original, covered_lines={}, test_seconds=1))
        self.assertEqual(['A:1'], result['missing_covered_lines'])
        self.assertEqual(2, result['speedup'])

    def test_incompatible_coverage_is_not_a_successful_gate(self):
        log = self.root / 'maven.log'
        for message in ('[WARNING] Execution data for class example/A does not match.',
                        '[WARNING] Classes in bundle QuizMaker do not match with execution data.'):
            log.write_text(message)
            with self.assertRaisesRegex(ValueError, 'bytecode mismatch'):
                bench.check_coverage_log(log)
        log.write_text('Validation test: password does not match')
        bench.check_coverage_log(log)

    def test_context_only_command_excludes_database_companions_from_both_lanes(self):
        data = {'contexts': ['example.Context', 'example.ExclusiveContext'],
                'database_companions': ['example.ExclusiveDatabase'],
                'exclusive_contexts': ['example.ExclusiveContext', 'example.ExclusiveDatabase']}
        with patch.object(bench, 'inventory', return_value=data):
            args = bench.context_only_maven_arguments(self.root)
        self.assertIn('surefire:test@tests-context-exclusive', args)
        self.assertIn(f'-Dcontext.exclusiveIncludesFile={self.root / "exclusive-contexts.txt"}', args)
        self.assertEqual('example/Context.java\nexample/ExclusiveContext.java\n',
                         (self.root / 'contexts.txt').read_text())
        self.assertEqual('example/ExclusiveContext.java\n',
                         (self.root / 'exclusive-contexts.txt').read_text())

    def state(self, identifier='a' * 32):
        state = self.root / 'resources.json'
        name = 'qm-context-' + identifier + '-1'
        bench.write_json(state, {'run_id': identifier, 'containers': [name]})
        return state, name

    @staticmethod
    def docker(args, writes='1 1 1 0'):
        if 'stat' in args:
            return 'tmpfs 4096 262144'
        if '@@global.sync_binlog' in args[-1]:
            return writes
        return 'image-id'

    def test_write_profile_is_bounded_to_owned_containers_and_verified_on_every_server(self):
        with patch.object(bench.socket, 'socket'), patch.object(bench, 'command') as command:
            with self.assertRaises(ValueError):
                bench.prepare(2, self.root / 'bad', 'image', mysql_writes='other')
            command.assert_not_called()
            command.side_effect = lambda args: self.docker(args, '2 0 1 0')
            state = bench.prepare(4, self.root / 'fast', 'image', mysql_writes='disposable')
            launches = [call.args[0] for call in command.call_args_list if call.args[0][1] == 'run']
            self.assertEqual(4, len(launches))
            for args in launches:
                self.assertEqual(['image-id', '--innodb-flush-log-at-trx-commit=2', '--sync-binlog=0'], args[-3:])
            self.assertEqual('disposable', state['mysql_writes'])
            self.assertEqual(4, len(state['write_settings']))
            self.assertEqual(4, sum('@@global.sync_binlog' in call.args[0][-1] for call in command.call_args_list))

    def test_write_profile_mismatch_refuses_the_run_and_cleans_up(self):
        for bad in ('1 0 1 0', '2 1 1 0', '2 0 0 0', '2 0 1 1', 'unknown'):
            output = self.root / bad
            with self.subTest(observed=bad), patch.object(bench.socket, 'socket'), \
                 patch.object(bench, 'command', side_effect=lambda args: self.docker(args, bad)), \
                 patch.object(bench, 'cleanup') as cleanup:
                with self.assertRaisesRegex(RuntimeError, 'write or binary logging'), \
                     bench.databases(2, output, 'image', mysql_writes='disposable'):
                    self.fail('unverified profile accepted')
                cleanup.assert_called_once_with(output / 'resources.json')

    def test_mysql_storage_only_changes_the_disposable_data_mount(self):
        for mode in ('disk', 'hybrid'):
            with self.subTest(storage=mode), patch.object(bench.socket, 'socket'), \
                 patch.object(bench, 'command') as command:
                command.side_effect = self.docker
                output = self.root / mode
                options = {} if mode == 'disk' else {'mysql_storage': mode}
                state = bench.prepare(4, output, 'pinned-image', **options)
                self.assertEqual(mode, state['mysql_storage'])
                self.assertEqual('durable', state['mysql_writes'])
                self.assertEqual(2, state['malloc_arena_max'])
                self.assertEqual(state, json.loads((output / 'resources.json').read_text()))
                launches = [call.args[0] for call in command.call_args_list if call.args[0][1] == 'run']
                self.assertEqual(4, len(launches))
                expected = [2, 3, 4] if mode == 'hybrid' else []
                self.assertEqual(expected, state.get('tmpfs_workers', []))
                checked = [call.args[0][2] for call in command.call_args_list if 'stat' in call.args[0]]
                self.assertEqual([state['containers'][i - 1] for i in expected], checked)
                for index, args in enumerate(launches, start=1):
                    self.assertEqual('image-id', args[-1])
                    self.assertIn(('-e', 'MALLOC_ARENA_MAX=2'), list(zip(args, args[1:])))
                    if index not in expected:
                        self.assertNotIn('--tmpfs', args)
                    else:
                        self.assertEqual(1024 ** 3, state['tmpfs_bytes_per_worker'])
                        self.assertEqual('/var/lib/mysql:rw,noexec,nosuid,nodev,size=1073741824,mode=0750',
                                         args[args.index('--tmpfs') + 1])

    def test_unexpected_mount_or_size_stops_before_maven_and_cleans_owned_workers(self):
        for filesystem in ('ext4 4096 262144', 'tmpfs 4096 524288'):
            output = self.root / filesystem.split()[0]
            with self.subTest(filesystem=filesystem), patch.object(bench.socket, 'socket'), \
                 patch.object(bench, 'command', side_effect=lambda args: filesystem if 'stat' in args else self.docker(args)), \
                 patch.object(bench, 'cleanup') as cleanup:
                with self.assertRaisesRegex(RuntimeError, 'tmpfs mount'), \
                     bench.databases(2, output, 'pinned-image', mysql_storage='hybrid'):
                    self.fail('unverified storage accepted')
                cleanup.assert_called_once_with(output / 'resources.json')
                self.assertEqual(2, len(json.loads((output / 'resources.json').read_text())['containers']))

    def test_invalid_storage_never_creates_containers(self):
        with patch.object(bench, 'command') as command, self.assertRaises(ValueError):
            bench.prepare(1, self.root / 'invalid', 'pinned-image', mysql_storage='other')
        command.assert_not_called()

    def test_hybrid_cannot_silently_benchmark_just_the_disk_worker(self):
        with patch.object(bench, 'command') as command, self.assertRaisesRegex(ValueError, 'at least two'):
            bench.prepare(1, self.root / 'only-one', 'pinned-image', mysql_storage='hybrid')
        command.assert_not_called()

    def test_storage_selection_is_forwarded_to_all_database_launches(self):
        for action in ('prepare', 'verify', 'compare'):
            argv = ['context_benchmark.py', action, '--workers', '4', '--mysql-storage', 'hybrid',
                    '--mysql-writes', 'disposable', '--output', str(self.root / action)]
            with self.subTest(action=action), patch.object(bench.sys, 'argv', argv), \
                 patch.object(bench, 'prepare', side_effect=RuntimeError('at launch')) as prepare, \
                 patch.object(bench, 'maven'), patch.object(bench, 'safe_environment'), patch.object(bench, 'fingerprint'):
                with self.assertRaisesRegex(RuntimeError, 'at launch'):
                    bench.main()
                call = prepare.call_args
                self.assertEqual('hybrid', call.kwargs['mysql_storage'])
                self.assertEqual('disposable', call.kwargs['mysql_writes'])

    def test_cleanup_verifies_owner_label_and_removes_owned_volumes(self):
        state, name = self.state()
        inspection = subprocess.CompletedProcess([], 0, json.dumps([{'Config': {'Labels': {bench.LABEL: 'a' * 32}}}]))
        with patch.object(bench.subprocess, 'run', return_value=inspection), patch.object(bench, 'command') as command:
            bench.cleanup(state)
        command.assert_called_once_with(['docker', 'rm', '-f', '-v', name])
        self.assertTrue(json.loads((self.root / 'cleanup.json').read_text())['complete'])

    def test_cleanup_refuses_foreign_resources_and_daemon_failure(self):
        state, _ = self.state()
        inspection = subprocess.CompletedProcess([], 0, json.dumps([{'Config': {'Labels': {bench.LABEL: 'b' * 32}}}]))
        with patch.object(bench.subprocess, 'run', return_value=inspection), patch.object(bench, 'command') as command:
            with self.assertRaises(ValueError):
                bench.cleanup(state)
            command.assert_not_called()
        with patch.object(bench.subprocess, 'run', return_value=subprocess.CompletedProcess([], 1, '')), \
             patch.object(bench, 'command', side_effect=RuntimeError('Docker unavailable')):
            with self.assertRaises(RuntimeError):
                bench.cleanup(state)

    def test_existing_state_is_never_cleaned_by_a_new_launch(self):
        with patch.object(bench, 'cleanup') as cleanup:
            with self.assertRaises(ValueError), bench.databases(1, self.root, 'mysql:8.4'):
                self.fail('existing output accepted')
            cleanup.assert_not_called()

    def test_partial_startup_is_cleaned_without_masking_original_failure(self):
        output = self.root / 'new'
        def failed(*_, **options):
            self.assertEqual('durable', options['mysql_writes'])
            output.mkdir()
            (output / 'resources.json').write_text('{}')
            raise RuntimeError('startup failed')
        with patch.object(bench, 'prepare', side_effect=failed), patch.object(bench, 'cleanup', side_effect=RuntimeError('cleanup failed')), \
             patch.object(bench.sys, 'stderr'):
            with self.assertRaisesRegex(RuntimeError, 'startup failed'), bench.databases(1, output, 'mysql:8.4'):
                self.fail('startup accepted')

    def test_safe_environment_does_not_forward_caller_provider_credentials(self):
        with patch.dict(os.environ, {'JAVA_HOME': '/test/jdk17', 'OPENAI_API_KEY': 'private-value', 'AWS_SECRET_ACCESS_KEY': 'private-value'}):
            environment = bench.safe_environment()
        self.assertNotIn('private-value', environment.values())
        self.assertEqual('33901', environment['TEST_MYSQL_PORT'])

    def test_safe_environment_uses_ci_heap_budgets_instead_of_caller_overrides(self):
        with patch.dict(os.environ, {'JAVA_HOME': '/test/jdk17',
                                     'MAVEN_OPTS': '-Xmx8g', 'JAVA_TOOL_OPTIONS': '-Xmx8g'}):
            environment = bench.safe_environment()
        self.assertEqual('-Xms128m -Xmx1g -XshowSettings:vm', environment['MAVEN_OPTS'])
        self.assertEqual('-Xms256m -Xmx2g -Djava.net.preferIPv4Stack=true', environment['JAVA_TOOL_OPTIONS'])

    def test_resource_recording_is_opt_in_and_survives_maven_clean(self):
        for enabled in (False, True):
            with self.subTest(enabled=enabled), patch.object(bench, 'databases'), \
                    patch.object(bench, 'safe_environment'), patch.object(bench, 'fingerprint'), \
                    patch.object(bench, 'maven', side_effect=RuntimeError('stop at Maven')) as maven:
                options = {'resource_diagnostics': True} if enabled else {}
                with self.assertRaisesRegex(RuntimeError, 'stop at Maven'):
                    bench.run(4, self.root, 'mysql:8.4', 'full', **options)
                args = maven.call_args.args[0]
                self.assertEqual(enabled, '-Dquizmaker.tests.resources.enabled=true' in args)
                self.assertEqual(enabled, f'-Dquizmaker.tests.resources.directory={self.root / "test-resource-evidence"}' in args)
                self.assertIn('verify', args)

    def test_new_and_duplicate_manifest_classes_fail_validation(self):
        self.assertTrue(bench.inventory()['contexts'])
        original = bench.MANIFEST.read_text()
        manifest = self.root / 'manifest.json'
        data = json.loads(original)
        data['contexts'].append(data['contexts'][0])
        manifest.write_text(json.dumps(data))
        with patch.object(bench, 'MANIFEST', manifest), self.assertRaises(ValueError):
            bench.inventory()
        data['contexts'][-1] = 'uk.gegc.quizmaker.MissingTest'
        manifest.write_text(json.dumps(data))
        with patch.object(bench, 'MANIFEST', manifest), self.assertRaises(ValueError):
            bench.inventory()

    def test_missing_coverage_and_shared_server_identity_fail_the_gate(self):
        target = self.root / 'target'
        workers = target / 'context-workers'
        workers.mkdir(parents=True)
        (target / 'jacoco-context').mkdir()
        (target / 'site/jacoco').mkdir(parents=True)
        (target / 'site/jacoco/jacoco.xml').write_text('<report/>')
        for index, name in enumerate(('example.A', 'example.B'), 1):
            bench.write_json(workers / f'worker-{index}.json', {'server_uuid': 'shared', 'isolation': 'REPEATABLE-READ'})
            (workers / f'worker-{index}.classes').write_text(name + '\n')
            (target / f'jacoco-context/{index}.exec').write_bytes(b'fixture-data')
        data = {'contexts': ['example.A', 'example.B'], 'exclusive_contexts': [],
                'database_companions': [], 'excluded': [], 'not_discovered': []}
        result = {'suites': ['example.A', 'example.B']}
        with patch.object(bench, 'inventory', return_value=data), patch.object(bench, 'reports', return_value=result):
            with self.assertRaisesRegex(ValueError, 'share a database'):
                bench.check_evidence(2, 'contexts', target=target)
            bench.write_json(workers / 'worker-2.json', {'server_uuid': 'independent', 'isolation': 'REPEATABLE-READ'})
            (target / 'jacoco-context/2.exec').unlink()
            with self.assertRaises(OSError):
                bench.check_evidence(2, 'contexts', target=target)

    def test_exclusive_suite_requires_complete_separate_assignment_and_coverage(self):
        target = self.root / 'target'
        for name in ('context-workers', 'context-exclusive-worker', 'jacoco-context', 'site/jacoco'):
            (target / name).mkdir(parents=True)
        (target / 'site/jacoco/jacoco.xml').write_text('<report/>')
        for index, name in enumerate(('example.A', 'example.B'), 1):
            bench.write_json(target / f'context-workers/worker-{index}.json',
                             {'server_uuid': f'server-{index}', 'isolation': 'REPEATABLE-READ'})
            (target / f'context-workers/worker-{index}.classes').write_text(name + '\n')
            (target / f'jacoco-context/{index}.exec').write_bytes(b'fixture-data')
        exclusive = target / 'context-exclusive-worker'
        evidence = {'server_uuid': 'server-1', 'isolation': 'REPEATABLE-READ'}
        bench.write_json(exclusive / 'worker-1.json', evidence)
        (exclusive / 'worker-1.classes').write_text('example.C\n')
        coverage = target / 'jacoco-context/exclusive.exec'
        coverage.write_bytes(b'fixture-data')
        data = {'contexts': ['example.A', 'example.B', 'example.C'],
                'exclusive_contexts': ['example.C', 'example.D'], 'database_companions': ['example.D'],
                'excluded': [], 'not_discovered': []}
        result = {'suites': data['contexts']}
        with patch.object(bench, 'inventory', return_value=data), patch.object(bench, 'reports', return_value=result):
            bench.check_evidence(2, 'contexts', target=target)
            result['suites'] = data['contexts'] + data['database_companions']
            with self.assertRaisesRegex(ValueError, 'exclusive suite assignment'):
                bench.check_evidence(2, 'full', target=target)
            (exclusive / 'worker-1.classes').write_text('example.C\nexample.D\n')
            bench.check_evidence(2, 'full', target=target)
            result['suites'] = data['contexts']
            for classes in ('', 'example.A\n', 'example.C\nexample.A\n'):
                (exclusive / 'worker-1.classes').write_text(classes)
                with self.subTest(classes=classes), self.assertRaisesRegex(ValueError, 'exclusive suite assignment'):
                    bench.check_evidence(2, 'contexts', target=target)
            (exclusive / 'worker-1.classes').write_text('example.C\n')
            for changes in ({'server_uuid': 'server-2'}, {'isolation': 'READ-COMMITTED'}):
                bench.write_json(exclusive / 'worker-1.json', dict(evidence, **changes))
                with self.subTest(changes=changes), self.assertRaisesRegex(ValueError, 'first isolated server'):
                    bench.check_evidence(2, 'contexts', target=target)
            bench.write_json(exclusive / 'worker-1.json', evidence)
            (target / 'context-workers/worker-1.classes').write_text('example.A\nexample.C\n')
            with self.assertRaisesRegex(ValueError, 'expected inventory'):
                bench.check_evidence(2, 'contexts', target=target)
            (target / 'context-workers/worker-1.classes').write_text('example.A\n')
            coverage.write_bytes(b'')
            with self.assertRaisesRegex(ValueError, 'Exclusive coverage'):
                bench.check_evidence(2, 'contexts', target=target)
            coverage.unlink()
            with self.assertRaises(OSError):
                bench.check_evidence(2, 'contexts', target=target)


if __name__ == '__main__':
    unittest.main()
