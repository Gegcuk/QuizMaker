import contextlib
import io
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
        recording.local.save_private(self.run.state_path, state)
        self.run.classes.mkdir(mode=0o700)
        self.run.overlay.write_text('{}')
        (self.run.scratch / 'runner.private.json').touch()
        return state['catalog']

    def owned_app(self, catalog):
        return [f'{recording.CONFIG},{self.run.overlay}', catalog, *BASELINE[2:]]

    def dispatch(self, operation='run'):
        with contextlib.redirect_stdout(io.StringIO()) as stdout, contextlib.redirect_stderr(io.StringIO()) as stderr:
            status = recording.dispatch(operation, self.run)
        return status, stdout.getvalue(), stderr.getvalue()

    def assert_workspace_removed(self):
        self.assertFalse(self.run.workspace.exists())

    def test_success_removes_only_the_owned_workspace(self):
        sibling = self.root / 'separate-run'
        sibling.mkdir()
        unrelated = self.root / 'compile.log'
        unrelated.touch()
        link = self.root / 'BOOT-INF'
        link.symlink_to(sibling)

        def prepare():
            self.run.initialize()
            (self.run.scratch / 'lecture.wav').touch()
            (self.run.scratch / 'postman.log').touch()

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
            extract = zipfile.ZipFile.extract

            def extract_then_fail(archive, member, path):
                installed = Path(extract(archive, member, path))
                self.assertTrue(installed.is_file())
                raise OSError('simulated extraction failure')

            with patch.object(zipfile.ZipFile, 'extract', new=extract_then_fail):
                self.run.compile_fixture(self.root / 'fixture.jar')

        with (patch.object(self.run, 'prepare', side_effect=fail_preparing),
              patch.object(recording, 'app_identity') as app,
              patch.object(recording, 'switch_app') as switch,
              patch.object(recording, 'database') as database):
            self.assertEqual(self.dispatch()[0], 1)
        for call in (app, switch, database):
            call.assert_not_called()
        self.assert_workspace_removed()

    def test_compile_failure_preserves_exit_code_and_removes_extracted_files(self):
        def fail_preparing():
            self.run.initialize()
            with zipfile.ZipFile(self.root / 'fixture.jar', 'w') as jar:
                jar.writestr('BOOT-INF/lib/first.jar', 'library')

            def fail_compile(*_args, **_kwargs):
                self.assertTrue((self.run.scratch / 'BOOT-INF/lib/first.jar').is_file())
                (self.run.scratch / 'compile.log').touch()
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
            log.write_text('private script output\n| requests | 12 | 0 |\n| assertions | 12 | 0 |\n')

        with (patch.object(recording, 'execute', side_effect=write_log),
              contextlib.redirect_stdout(io.StringIO()) as stdout):
            with self.assertRaisesRegex(recording.FixtureError, 'complete passing recording scenario'):
                self.run.run_collection()
        self.assertIn('Postman requests: 12 executed, 0 failed.', stdout.getvalue())
        self.assertNotIn('private script output', stdout.getvalue())

    def test_restore_failure_keeps_recovery_inputs_and_retry_completes(self):
        catalog = self.external_run()
        with (patch.object(recording, 'mysql_identity', return_value=MYSQL),
              patch.object(recording, 'app_identity', return_value=self.owned_app(catalog)),
              patch.object(recording.local, 'docker', return_value=BASELINE[2]),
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
              patch.object(recording, 'app_identity', side_effect=[self.owned_app(catalog), BASELINE]),
              patch.object(recording.local, 'check_target'),
              patch.object(recording.local, 'docker', return_value=BASELINE[2]),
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
