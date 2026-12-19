import contextlib
import io
import os
from pathlib import Path
import signal
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import recording_upload as recording


BASELINE = [str(recording.CONFIG), '', 'image-id', 'config-hash', 'fixture:local', 'quizmaker-postman']
MYSQL = '6b5a1653-3387-4e87-aac3-a1a79feeb5d9'


class RecordingUploadCleanupTest(unittest.TestCase):
    def setUp(self):
        parent = self.enterContext(tempfile.TemporaryDirectory())
        self.root = Path(parent)
        self.run = recording.RecordingRun(self.root)

    def external_run(self, phase='app'):
        state = self.run.initialize()
        state.update(phase=phase, baseline=BASELINE, mysql=MYSQL)
        self.run.save_state()
        self.run.make_directory(self.run.classes)
        self.run.write_json(self.run.overlay, {})
        self.run.write_json(self.run.scratch / 'runner.private.json', {})
        return state['catalog']

    def owned_app(self, catalog):
        return [f'{recording.CONFIG},{self.run.overlay}', catalog, *BASELINE[2:]]

    def dispatch(self, operation='run'):
        with contextlib.redirect_stdout(io.StringIO()) as stdout, contextlib.redirect_stderr(io.StringIO()) as stderr:
            status = recording.dispatch(operation, self.run)
        return status, stdout.getvalue(), stderr.getvalue()

    def assert_workspace_removed(self):
        self.assertFalse(self.run.workspace.exists())

    def fixture_jar_root(self):
        repository = self.root / 'repo'
        target = repository / 'target'
        target.mkdir(parents=True)
        (target / 'QuizMaker-fixture.jar').touch()
        return patch.object(recording.local, 'ROOT', repository)

    def test_success_removes_only_the_owned_workspace(self):
        sibling = self.root / 'separate-run'
        sibling.mkdir()
        unrelated = self.root / 'compile.log'
        unrelated.touch()
        link = self.root / 'BOOT-INF'
        link.symlink_to(sibling)

        def prepare():
            self.run.initialize()
            for name in ('lecture.wav', 'postman.log'):
                with self.run.new_file(self.run.scratch / name):
                    pass

        with (patch.object(self.run, 'prepare', side_effect=prepare),
              patch.object(self.run, 'run_collection') as runner,
              patch.object(self.run, 'check') as check):
            self.assertEqual(self.dispatch()[0], 0)
        runner.assert_called_once()
        check.assert_called_once()
        self.assert_workspace_removed()
        self.assertTrue(unrelated.is_file())
        self.assertTrue(link.is_symlink())
        self.assertTrue(sibling.is_dir())
        self.assertEqual(self.dispatch('cleanup')[0], 0)

    def test_extraction_failure_cleans_files_before_any_external_mutation(self):
        def fail_preparing():
            self.run.initialize()
            with zipfile.ZipFile(self.root / 'fixture.jar', 'w') as jar:
                jar.writestr('BOOT-INF/lib/first.jar', 'partial')
            def extract_then_fail(source, target):
                target.write(source.read(2))
                self.assertTrue((self.run.scratch / 'lib/first.jar').is_file())
                raise OSError('simulated extraction failure')

            with patch.object(recording.shutil, 'copyfileobj', side_effect=extract_then_fail):
                self.run.compile_fixture(self.root / 'fixture.jar')

        with (patch.object(self.run, 'prepare', side_effect=fail_preparing),
              patch.object(recording, 'app_identity') as app,
              patch.object(recording, 'switch_app') as switch,
              patch.object(recording, 'database') as database):
            self.assertEqual(self.dispatch()[0], 1)
        for call in (app, switch, database):
            call.assert_not_called()
        self.assert_workspace_removed()

    def test_damaged_jar_reports_preparation_failure_without_local_paths(self):
        payload = b'fixture payload for the damaged archive checks'
        for damage in ('truncated archive', 'corrupt library', 'invalid deflate stream'):
            with self.subTest(damage=damage), tempfile.TemporaryDirectory() as root:
                self.run = recording.RecordingRun(Path(root))
                target = Path(root) / 'target'
                target.mkdir()
                jar = target / 'QuizMaker-fixture.jar'
                compressed = damage == 'invalid deflate stream'
                member = 'BOOT-INF/classes/Fixture.class' if compressed else 'BOOT-INF/lib/first.jar'
                compression = zipfile.ZIP_DEFLATED if compressed else zipfile.ZIP_STORED
                with zipfile.ZipFile(jar, 'w') as archive:
                    archive.writestr(member, payload, compress_type=compression)
                contents = jar.read_bytes()
                if damage == 'truncated archive':
                    contents = contents[:-22]
                elif compressed:
                    # With no extra field, the local filename is followed by the raw Deflate block.
                    offset = contents.index(member.encode('ascii')) + len(member)
                    contents = bytearray(contents)
                    contents[offset] |= 0b110  # Reserved Deflate block type.
                else:
                    contents = contents.replace(payload, b'x' + payload[1:], 1)
                jar.write_bytes(contents)

                with (patch.object(recording.local, 'ROOT', Path(root)),
                      patch.object(recording.local, 'check_target'),
                      patch.object(recording, 'app_identity', return_value=BASELINE),
                      patch.object(recording, 'verify_compose_baseline'),
                      patch.object(recording, 'database') as database,
                      patch.object(recording, 'switch_app') as switch):
                    status, _, error = self.dispatch()
                self.assertEqual(status, 1)
                self.assertIn('Preparation: the local application JAR is invalid or damaged.', error)
                self.assertNotIn(root, error)
                self.assertNotIn('Traceback', error)
                self.assert_workspace_removed()
                database.assert_not_called()
                switch.assert_not_called()

    def test_compile_failure_preserves_exit_code_and_removes_extracted_files(self):
        def fail_preparing():
            self.run.initialize()
            with zipfile.ZipFile(self.root / 'fixture.jar', 'w') as jar:
                jar.writestr('BOOT-INF/lib/first.jar', 'library')

            def fail_compile(*_args, **_kwargs):
                self.assertTrue((self.run.scratch / 'lib/first.jar').is_file())
                self.assertTrue((self.run.scratch / 'compile.log').is_file())
                raise subprocess.CalledProcessError(7, ['private compile arguments'])

            with (patch.object(subprocess, 'check_output', return_value='/jdk17'),
                  patch.object(recording, 'execute', side_effect=fail_compile)):
                self.run.compile_fixture(self.root / 'fixture.jar')

        with (patch.object(self.run, 'prepare', side_effect=fail_preparing),
              patch.object(recording, 'switch_app') as switch,
              patch.object(recording, 'database') as database):
            status, _, error = self.dispatch()
        self.assertEqual(status, 7)
        self.assertIn('Preparation: local command exited 7', error)
        self.assertNotIn('private compile arguments', error)
        switch.assert_not_called()
        database.assert_not_called()
        self.assert_workspace_removed()

    def test_assertion_failure_and_interruption_still_cleanup(self):
        for error, expected in ((subprocess.CalledProcessError(3, ['private']), 3),
                                (recording.RunInterrupted(signal.SIGTERM), 143)):
            with (self.subTest(error=error), patch.object(self.run, 'prepare', side_effect=self.run.initialize),
                  patch.object(self.run, 'run_collection', side_effect=error),
                  patch.object(self.run, 'check') as check):
                self.assertEqual(self.dispatch()[0], expected)
                check.assert_not_called()
                self.assert_workspace_removed()

    def test_primary_failure_wins_when_cleanup_also_fails(self):
        with (patch.object(self.run, 'prepare', side_effect=self.run.initialize),
              patch.object(self.run, 'run_collection', side_effect=subprocess.CalledProcessError(3, ['private'])),
              patch.object(self.run, 'cleanup', side_effect=recording.FixtureError('Restore blocked'))):
            status, _, error = self.dispatch()
        self.assertEqual(status, 3)
        self.assertIn('Postman checks: local command exited 3', error)
        self.assertIn('Cleanup: Restore blocked', error)
        self.assertTrue(self.run.state_path.is_file())

    def test_cleanup_failure_fails_a_successful_postman_run(self):
        with (patch.object(self.run, 'prepare', side_effect=self.run.initialize),
              patch.object(self.run, 'run_collection'),
              patch.object(self.run, 'check'),
              patch.object(self.run, 'cleanup', side_effect=recording.FixtureError('Restore blocked'))):
            status, _, error = self.dispatch()
        self.assertEqual(status, 1)
        self.assertIn('Cleanup: Restore blocked', error)

    def test_postman_requires_a_complete_run_and_reports_only_counts(self):
        self.run.initialize()

        def write_log(_command, log, **_kwargs):
            log.write(b'private script output\n| requests | 13 | 0 |\n| assertions | 1 | 0 |\n')

        with (patch.object(recording, 'execute', side_effect=write_log),
              contextlib.redirect_stdout(io.StringIO()) as stdout):
            with self.assertRaisesRegex(recording.FixtureError, 'complete passing recording scenario'):
                self.run.run_collection()
        self.assertIn('Postman requests: 13 executed, 0 failed.', stdout.getvalue())
        self.assertIn('Postman assertions: 1 executed, 0 failed.', stdout.getvalue())
        self.assertNotIn('private script output', stdout.getvalue())

    def test_restore_failure_keeps_recovery_inputs_and_retry_completes(self):
        catalog = self.external_run()
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', return_value=self.owned_app(catalog)),
              patch.object(recording, 'verify_compose_baseline'),
              patch.object(recording, 'switch_app', side_effect=OSError('restore stopped')) as switch,
              patch.object(recording, 'database') as database):
            self.assertEqual(self.dispatch('cleanup')[0], 1)
            switch.assert_called_once_with()
            database.assert_not_called()
        self.assertEqual(self.run.read_state()['phase'], 'app')
        self.assertTrue(self.run.overlay.is_file())
        self.assertTrue(self.run.classes.is_dir())
        self.assertFalse(self.run.scratch.exists())

        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', side_effect=[self.owned_app(catalog), self.owned_app(catalog), BASELINE]),
              patch.object(recording.local, 'check_target'),
              patch.object(recording, 'verify_compose_baseline'),
              patch.object(recording, 'switch_app') as switch,
              patch.object(recording, 'catalog_evidence', side_effect=[(True, True), (False, False)]),
              patch.object(recording, 'database') as database):
            self.assertEqual(self.dispatch('cleanup')[0], 0)
            switch.assert_called_once_with()
            self.assertEqual(database.call_args_list[0].args[0], f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
            self.assertEqual(database.call_args_list[1].args[0], f'DROP DATABASE `{catalog}`;')
        self.assert_workspace_removed()

    def test_lost_catalog_cleanup_acknowledgement_converges_when_already_absent(self):
        catalog = self.external_run(phase='catalog')
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', return_value=BASELINE),
              patch.object(recording.local, 'check_target'),
              patch.object(recording, 'switch_app') as switch,
              patch.object(recording, 'catalog_evidence', side_effect=[(True, False), (False, False), (False, False)]),
              patch.object(recording, 'database', side_effect=recording.RunInterrupted(signal.SIGINT)) as database):
            self.assertEqual(self.dispatch('cleanup')[0], 130)
            self.assertTrue(self.run.state_path.is_file())
            self.assertEqual(self.dispatch('cleanup')[0], 0)
            switch.assert_not_called()
            database.assert_called_once_with(f'DROP DATABASE `{catalog}`;')
        self.assert_workspace_removed()

    def test_failed_create_never_claims_a_catalog_that_appeared_after_the_probe(self):
        def fail_create(_sql):
            self.assertEqual(self.run.read_state()['phase'], 'creating')
            raise RuntimeError('The catalog already exists')

        with (self.fixture_jar_root(), patch.object(recording.local, 'check_target'),
              patch.object(recording, 'app_identity', return_value=BASELINE),
              patch.object(recording, 'verify_compose_baseline'),
              patch.object(self.run, 'compile_fixture'),
              patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'catalog_evidence', side_effect=[(False, False), (True, True)]),
              patch.object(recording, 'database', side_effect=fail_create) as database,
              patch.object(recording, 'switch_app') as switch):
            status, _, error = self.dispatch()
        self.assertEqual(status, 1)
        self.assertIn('Catalog creation was not confirmed', error)
        state = self.run.read_state()
        database.assert_called_once_with(
            f"CREATE DATABASE `{state['catalog']}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;")
        switch.assert_not_called()
        self.assertEqual(state['phase'], 'creating')
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'catalog_evidence', return_value=(False, False)),
              patch.object(recording, 'database') as database):
            self.assertEqual(self.dispatch('cleanup')[0], 0)
            database.assert_not_called()
        self.assert_workspace_removed()

    def test_create_acknowledgement_precedes_grant_and_app_switch(self):
        seen_phases = []

        def observe_sql(_sql):
            seen_phases.append(self.run.read_state()['phase'])

        foreign = [f'{recording.CONFIG},other', 'other', *BASELINE[2:]]
        with (self.fixture_jar_root(), patch.object(recording.local, 'check_target'),
              patch.object(recording, 'app_identity', side_effect=[BASELINE, foreign, foreign, foreign]),
              patch.object(recording, 'verify_compose_baseline') as preflight,
              patch.object(self.run, 'compile_fixture'),
              patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'catalog_evidence', return_value=(False, False)) as evidence,
              patch.object(recording, 'database', side_effect=observe_sql) as database,
              patch.object(recording, 'switch_app') as switch):
            status, _, error = self.dispatch()
        self.assertEqual(seen_phases, ['creating', 'catalog'])
        self.assertEqual(database.call_count, 2)
        self.assertEqual(evidence.call_count, 1)
        self.assertEqual(preflight.call_count, 2)
        self.assertEqual(status, 1)
        self.assertIn('changed before the switch', error)
        switch.assert_not_called()
        self.assertEqual(self.run.read_state()['phase'], 'catalog')

    def test_compose_mismatch_fails_before_any_workspace_or_database_mutation(self):
        with (patch.object(recording.local, 'check_target'),
              patch.object(recording, 'app_identity', return_value=BASELINE),
              patch.object(recording.subprocess, 'check_output', return_value='app different-config\n'),
              patch.object(recording.local, 'docker') as docker,
              patch.object(recording, 'database') as database,
              patch.object(recording, 'switch_app') as switch):
            status, _, error = self.dispatch()
        self.assertEqual(status, 1)
        self.assertIn('Current Compose settings differ', error)
        for call in (docker, database, switch):
            call.assert_not_called()
        self.assert_workspace_removed()

    def test_cleanup_refuses_changed_compose_before_restoring_or_dropping(self):
        catalog = self.external_run()
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', return_value=self.owned_app(catalog)),
              patch.object(recording.subprocess, 'check_output', return_value='app different-config\n'),
              patch.object(recording, 'catalog_evidence') as evidence,
              patch.object(recording, 'switch_app') as switch):
            status, _, error = self.dispatch('cleanup')
        self.assertEqual(status, 1)
        self.assertIn('Current Compose settings differ', error)
        self.assertEqual(self.run.read_state()['phase'], 'app')
        self.assertTrue(self.run.overlay.is_file())
        evidence.assert_not_called()
        switch.assert_not_called()

    def test_filesystem_ambiguity_does_not_prevent_owned_external_cleanup(self):
        self.external_run(phase='catalog')
        target = self.root / 'private.txt'
        target.touch()
        link = self.run.scratch / 'unrelated'
        link.symlink_to(target)
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', return_value=BASELINE),
              patch.object(recording.local, 'check_target'),
              patch.object(recording, 'catalog_evidence', side_effect=[(False, False), (False, False)]) as evidence):
            self.assertEqual(self.dispatch('cleanup')[0], 1)
            self.assertEqual(evidence.call_count, 2)
        self.assertEqual(self.run.read_state()['phase'], 'restored')
        self.assertTrue(link.is_symlink())
        self.assertTrue(target.is_file())

    def test_another_runs_app_and_catalog_are_preserved(self):
        self.external_run()
        foreign = [f'{recording.CONFIG},foreign-overlay', 'foreign-run', *BASELINE[2:]]
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', return_value=foreign),
              patch.object(recording, 'switch_app') as switch,
              patch.object(recording, 'catalog_evidence') as catalog):
            status, _, error = self.dispatch('cleanup')
        self.assertEqual(status, 1)
        self.assertIn('Another fixture owns the app', error)
        switch.assert_not_called()
        catalog.assert_not_called()
        self.assertTrue(self.run.state_path.is_file())
        with self.assertRaisesRegex(recording.FixtureError, 'before retrying'):
            self.dispatch()

    def test_unknown_workspace_or_replaced_scratch_is_never_recursively_deleted(self):
        self.run.workspace.mkdir(mode=0o700)
        unknown = self.run.workspace / 'unrelated.txt'
        unknown.touch()
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertTrue(unknown.is_file())
        unknown.unlink()
        self.run.workspace.rmdir()

        self.run.initialize()
        self.run.scratch.rmdir()
        self.run.scratch.symlink_to(self.root)
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertTrue(self.run.scratch.is_symlink())
        self.assertTrue(self.run.state_path.is_file())

    def test_nested_symlink_and_its_target_are_preserved(self):
        self.run.initialize()
        target = self.root / 'unrelated.txt'
        target.write_text('keep me')
        link = self.run.scratch / 'external'
        link.symlink_to(target)
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertTrue(link.is_symlink())
        self.assertEqual(target.read_text(), 'keep me')

    def test_unregistered_files_are_preserved_even_inside_an_owned_directory(self):
        self.run.initialize()
        owned = self.run.scratch / 'original.wav'
        with self.run.new_file(owned) as output:
            output.write(b'known')
        unregistered = self.run.scratch / 'other.wav'
        unregistered.write_bytes(b'foreign')
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertEqual(unregistered.read_bytes(), b'foreign')
        self.assertEqual(owned.read_bytes(), b'known')
        self.assertTrue(self.run.state_path.is_file())
        unregistered.unlink()
        self.assertEqual(self.dispatch('cleanup')[0], 0)
        self.assert_workspace_removed()

    def test_replacement_private_scratch_is_preserved(self):
        self.run.initialize()
        moved = self.root / 'original-scratch'
        self.run.scratch.rename(moved)
        self.run.scratch.mkdir(mode=0o700)
        unregistered = self.run.scratch / 'unrelated.txt'
        unregistered.write_bytes(b'foreign')
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertEqual(unregistered.read_bytes(), b'foreign')
        self.assertTrue(moved.is_dir())
        self.assertTrue(self.run.state_path.is_file())

    def test_unowned_classes_and_overlay_each_block_cleanup(self):
        self.run.initialize()
        self.run.classes.mkdir(mode=0o700)
        unregistered = self.run.classes / 'unrelated.txt'
        unregistered.write_bytes(b'foreign')
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertEqual(unregistered.read_bytes(), b'foreign')
        unregistered.unlink()
        self.run.classes.rmdir()

        self.run.overlay.write_bytes(b'foreign overlay')
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertEqual(self.run.overlay.read_bytes(), b'foreign overlay')
        self.assertTrue(self.run.state_path.is_file())

    def test_replacement_file_with_the_same_name_is_preserved(self):
        self.run.initialize()
        original = self.run.scratch / 'runner.private.json'
        self.run.write_json(original, {})
        original.rename(self.root / 'original')
        original.write_bytes(b'foreign replacement')
        self.assertEqual(self.dispatch('cleanup')[0], 1)
        self.assertEqual(original.read_bytes(), b'foreign replacement')
        self.assertTrue(self.run.state_path.is_file())

    def use_interrupt_handler(self):
        previous = signal.signal(signal.SIGINT, recording.interrupted)
        self.addCleanup(signal.signal, signal.SIGINT, previous)

    def test_sigint_inside_initial_receipt_write_leaves_a_recoverable_workspace(self):
        self.use_interrupt_handler()
        write = recording.save_private_state
        reached = []

        def interrupt_during_write(path, state):
            self.assertTrue(self.run.workspace.is_dir())
            self.assertFalse(path.exists())
            reached.append(True)
            os.kill(os.getpid(), signal.SIGINT)
            write(path, state)

        with (patch.object(self.run, 'prepare', side_effect=self.run.initialize),
              patch.object(recording, 'save_private_state', side_effect=interrupt_during_write),
              patch.object(self.run, 'run_collection') as postman):
            self.assertEqual(self.dispatch()[0], 130)
        self.assertEqual(reached, [True])
        postman.assert_not_called()
        self.assertEqual(self.dispatch('cleanup')[0], 0)
        self.assert_workspace_removed()

    def test_sigint_after_allocating_intermediate_receipt_cleans_owned_files(self):
        self.use_interrupt_handler()
        mkstemp = tempfile.mkstemp
        reached = []

        def compile_fixture(_jar):
            with self.run.new_file(self.run.scratch / 'compiled.jar') as output:
                output.write(b'fixture payload')

        def interrupt_after_allocation(*args, **kwargs):
            descriptor, path = mkstemp(*args, **kwargs)
            if self.run.state['phase'] == 'creating' and not reached:
                self.assertEqual(self.run.read_state()['phase'], 'files')
                self.assertTrue((self.run.scratch / 'compiled.jar').is_file())
                self.assertTrue(Path(path).is_file())
                reached.append(True)
                try:
                    os.kill(os.getpid(), signal.SIGINT)
                except recording.RunInterrupted:
                    os.close(descriptor)
                    raise
            return descriptor, path

        with (self.fixture_jar_root(), patch.object(recording.local, 'check_target'),
              patch.object(recording, 'app_identity', return_value=BASELINE),
              patch.object(recording, 'verify_compose_baseline'),
              patch.object(self.run, 'compile_fixture', side_effect=compile_fixture),
              patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'catalog_evidence', return_value=(False, False)),
              patch.object(recording, 'database') as database, patch.object(recording, 'switch_app') as switch,
              patch.object(tempfile, 'mkstemp', side_effect=interrupt_after_allocation)):
            status, _, error = self.dispatch()
            self.assertEqual(self.dispatch('cleanup')[0], 0)
            self.assertEqual(self.dispatch('cleanup')[0], 0)
        self.assertEqual(reached, [True])
        self.assertEqual(status, 130)
        self.assertIn('Preparation: interrupted.', error)
        database.assert_not_called()
        switch.assert_not_called()
        self.assert_workspace_removed()

    def test_sigint_between_receipt_unlink_and_rmdir_leaves_no_stranded_workspace(self):
        self.use_interrupt_handler()
        self.run.initialize()
        unlink = Path.unlink
        reached = []

        def interrupt_after_unlink(path):
            unlink(path)
            if path == self.run.state_path:
                self.assertTrue(self.run.workspace.is_dir())
                reached.append(True)
                os.kill(os.getpid(), signal.SIGINT)

        with patch.object(Path, 'unlink', new=interrupt_after_unlink):
            self.assertEqual(self.dispatch('cleanup')[0], 130)
        self.assertEqual(reached, [True])
        self.assertEqual(self.dispatch('cleanup')[0], 0)
        self.assert_workspace_removed()

    def test_fixture_lock_prevents_a_second_run_before_preparation(self):
        lock_path = self.root / 'fixtures.lock'
        lock_path.touch()
        run_dir = self.enterContext(tempfile.TemporaryDirectory(prefix='quizmaker-317-test-', dir='/private/tmp'))
        with (lock_path.open('r+') as owner, patch.object(recording, 'LOCK', lock_path),
              patch.object(recording, 'dispatch') as dispatch,
              patch.object(recording.sys, 'argv', ['recording_upload.py', 'run', run_dir]),
              contextlib.redirect_stderr(io.StringIO()) as stderr):
            recording.fcntl.flock(owner, recording.fcntl.LOCK_EX | recording.fcntl.LOCK_NB)
            self.assertEqual(recording.main(), 1)
        dispatch.assert_not_called()
        self.assertIn('Another fixture is using', stderr.getvalue())

    def test_fresh_stack_creates_the_shared_private_lock(self):
        lock_path = self.root / 'fixtures.lock'
        run_dir = self.enterContext(tempfile.TemporaryDirectory(prefix='quizmaker-317-test-', dir='/private/tmp'))
        self.assertFalse(lock_path.exists())
        with (patch.object(recording, 'LOCK', lock_path),
              patch.object(recording, 'dispatch', return_value=0) as dispatch,
              patch.object(recording.sys, 'argv', ['recording_upload.py', 'run', run_dir])):
            self.assertEqual(recording.main(), 0)
        dispatch.assert_called_once()
        self.assertEqual(lock_path.stat().st_mode & 0o777, 0o600)


if __name__ == '__main__':
    unittest.main()
