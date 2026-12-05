import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import ci_worker_progress as progress


class WorkerProgressTest(unittest.TestCase):
    def test_progress_and_one_snapshot_per_stalled_identity(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            state = root / "context-2.state"
            state.write_text("140\t7\t1\tuk.gegc.quizmaker.ExampleTest\twaits\ttest\n")
            now = state.stat().st_mtime
            monitor = progress.WorkerMonitor(root, root / "resources.json", stall_seconds=60)
            with (patch.object(progress, "live_process", return_value=True),
                  patch.object(progress, "read_command", return_value=None) as jcmd,
                  patch.object(progress, "capture_mysql", return_value={"available": True}) as mysql,
                  redirect_stdout(io.StringIO()) as output):
                monitor.sample(now + 59)
                jcmd.assert_not_called()
                monitor.sample(now + 60)
                monitor.sample(now + 61)
                jcmd.assert_called_once()
                mysql.assert_called_once_with(root / "resources.json", 2)
                snapshot = json.loads(next(root.glob("stall-*.json")).read_text())
                self.assertEqual(1, snapshot["completed_classes"])
                self.assertEqual("test", snapshot["phase"])
                self.assertEqual("waits", snapshot["method"])
                for line in output.getvalue().splitlines():
                    record = json.loads(line.removeprefix("[ci-progress] "))[0]
                    self.assertEqual(2, record["worker"])
                    self.assertNotIn("pid", record)
                state.write_text("140\t8\t2\tuk.gegc.quizmaker.PeerTest\tcleanup\ttest_cleanup\n")
                monitor.sample(state.stat().st_mtime + 60)
                self.assertEqual(2, len(list(root.glob("stall-*.json"))))

    def test_parsers_keep_states_and_frames_without_thread_names_or_sql(self):
        thread = progress.thread_snapshot('''"arbitrary-user-data" #1 tid=0xABC nid=0xDEF waiting
   java.lang.Thread.State: WAITING (parking)
        at uk.gegc.quizmaker.Example.wait(Example.java:5)
        - parking to wait for <arbitrary-lock-text>
''')
        self.assertEqual([{"state": "WAITING", "frames": ["uk.gegc.quizmaker.Example.wait"]}], thread["threads"])
        self.assertNotIn("arbitrary", json.dumps(thread))
        database = progress.mysql_snapshot("row_wait\t1\t2\nmetadata_pending\t1\n"
                                           "transaction\t1\tLOCK WAIT\t9\nprivate\tSELECT 47\n")
        self.assertEqual([[1, 2]], database["row_waits"])
        self.assertEqual([[1, "LOCK WAIT", 9]], database["transactions"])
        self.assertNotIn("SELECT", json.dumps(database))

    def test_never_queries_container_with_mismatched_ownership(self):
        with tempfile.TemporaryDirectory() as directory:
            resources = Path(directory) / "resources.json"
            run = "a" * 32
            resources.write_text(json.dumps({"run_id": run, "containers": [f"qm-context-{run}-2"]}))
            with patch.object(progress, "read_command", return_value="b" * 32) as command:
                self.assertEqual({"available": False}, progress.capture_mysql(resources, 2))
                command.assert_called_once()
                self.assertIn("inspect", command.call_args.args[0])

    def test_malformed_worker_state_is_ignored(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory) / "context-1.state"
            state.write_text("140\t7\t1\tuk.gegc.ExampleTest\tarbitrary text!\ttest\n")
            self.assertIsNone(progress.worker_state(state))


if __name__ == "__main__":
    unittest.main()
