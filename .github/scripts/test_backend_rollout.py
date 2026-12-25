"""Check failure decisions and the publication boundary of the backend rollout."""

import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, call, patch


PATH = Path(__file__).resolve().parents[2] / "server/backend/rollout_backend.py"
SPEC = importlib.util.spec_from_file_location("rollout_backend", PATH)
rollout = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rollout)
PREVIOUS = "a" * 40
RELEASE = "b" * 40
OLD_ID = "c" * 64
NEW_ID = "d" * 64
OLD_IMAGE = "sha256:" + "1" * 64
NEW_IMAGE = "sha256:" + "2" * 64


class RolloutTest(unittest.TestCase):
    def setUp(self):
        self.port = 8080
        self.started = False
        self.events = []
        self.failure = None
        self.install = Mock(side_effect=lambda: self.events.append("installed"))
        self.remove = Mock()
        self.drain = Mock(side_effect=lambda container, _: self.events.append(("drained", container)))
        mocks = patch.multiple(rollout, run=self.command, proxy=Mock(), routed_port=lambda: self.port,
                               port_container=self.container, verify_capacity=Mock(), wait_for_ready=Mock(),
                               ready=lambda container: container in {OLD_ID, NEW_ID}, container_state=self.state, probe=self.probe,
                               current_workers=lambda: {"1:1": "active"}, switch=self.switch, remove=self.remove,
                               retire_after_drain=self.drain)
        self.addCleanup(mocks.stop)
        mocks.start()

    def command(self, arguments, _operation, **_options):
        if arguments[0] == "bash":
            return f"QUIZMAKER_ACTIVE_RELEASE={PREVIOUS}"
        if arguments[:3] == ["docker", "image", "inspect"]:
            return RELEASE
        if "--config-preflight" in arguments:
            if self.failure == "config":
                raise rollout.RolloutError("configuration refused")
            return ""
        if "--publish" in arguments:
            self.started = True
            return NEW_ID
        if arguments[:2] == ["docker", "tag"]:
            self.assertEqual(OLD_IMAGE, arguments[2])
            return ""
        self.fail("Unexpected rollout operation")

    def container(self, port):
        return OLD_ID if port == 8080 else NEW_ID if self.started else None

    def state(self, container):
        image, revision = (OLD_IMAGE, PREVIOUS) if container == OLD_ID else (NEW_IMAGE, RELEASE)
        return [image, f"quizmaker-backend:{revision}", "true", "healthy"]

    def probe(self, port, *, private=False, api=False):
        self.events.append(("private" if private else "api" if api else "external", port))
        if private and self.failure == "candidate":
            raise rollout.RolloutError("candidate HTTPS refused")
        if not private and port == 18080 and self.failure in {"external", "rollback"}:
            raise rollout.RolloutError("new external route refused")
        if api and port == 18080 and self.failure == "split-route":
            raise rollout.RolloutError("API still reaches the old upstream")

    def switch(self, port, _workers):
        self.events.append(("switch", port))
        if port == 8080 and self.failure == "rollback":
            raise rollout.RolloutError("restore signal was not confirmed")
        self.port = port

    def deploy(self):
        rollout.rollout(RELEASE, PREVIOUS, "1-1", ["docker", "compose"], self.install)

    def test_switches_only_after_private_probe_then_installs_before_drain(self):
        self.deploy()
        self.assertEqual([("external", 8080), ("api", 8080), ("private", 18080), ("external", 8080), ("api", 8080),
                          ("switch", 18080), ("external", 18080), ("api", 18080), "installed", ("drained", OLD_ID)],
                         self.events)
        self.remove.assert_not_called()

    def test_refused_configuration_never_starts_candidate_or_changes_route(self):
        self.failure = "config"
        with self.assertRaisesRegex(rollout.RolloutError, "configuration refused"):
            self.deploy()
        self.assertFalse(self.started)
        self.assertEqual([("external", 8080), ("api", 8080)], self.events)
        self.install.assert_not_called()

    def test_failed_private_https_removes_only_the_candidate(self):
        self.failure = "candidate"
        with self.assertRaisesRegex(rollout.RolloutError, "candidate HTTPS refused"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.remove.assert_called_once_with(NEW_ID)
        self.install.assert_not_called()

    def test_failed_external_https_restores_previous_route_before_retirement(self):
        self.failure = "external"
        with self.assertRaisesRegex(rollout.RolloutError, "new external route refused"):
            self.deploy()
        self.assertEqual([("switch", 8080), ("external", 8080), ("api", 8080), ("drained", NEW_ID)], self.events[-4:])
        self.install.assert_not_called()
        self.remove.assert_not_called()

    def test_good_liveness_cannot_mask_an_api_route_that_did_not_switch(self):
        self.failure = "split-route"
        with self.assertRaisesRegex(rollout.RolloutError, "API still reaches the old upstream"):
            self.deploy()
        self.assertIn(("external", 18080), self.events)
        self.assertEqual(8080, self.port)
        self.install.assert_not_called()

    def test_uncertain_rollback_preserves_both_instances(self):
        self.failure = "rollback"
        with self.assertRaisesRegex(rollout.RolloutError, "Rollback could not be verified"):
            self.deploy()
        self.assertEqual(18080, self.port)
        self.install.assert_not_called()
        self.drain.assert_not_called()
        self.remove.assert_not_called()


class BoundaryTest(unittest.TestCase):
    def test_retirement_waits_for_captured_worker_even_if_the_pid_is_reused(self):
        original = {"10:123": "active"}
        with patch.object(rollout, "current_workers", side_effect=[{"10:123": "draining"}, {"10:456": "active"}]), \
                patch.object(rollout, "remove") as remove, patch.object(rollout.time, "sleep") as pause:
            rollout.retire_after_drain(OLD_ID, original)
        self.assertEqual([call(rollout.POLL_SECONDS)], pause.call_args_list)
        remove.assert_called_once_with(OLD_ID)

    def test_unverified_worker_state_never_stops_backend(self):
        with patch.object(rollout, "current_workers", side_effect=rollout.RolloutError("unavailable")), \
                patch.object(rollout, "remove") as remove:
            rollout.retire_after_drain(OLD_ID, {"10:123": "active"})
        remove.assert_not_called()

    def test_failed_install_restores_original_restart_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            staged = root / "staged"
            staged.mkdir()
            for filename in ("docker-compose.yml", ".env"):
                (root / filename).write_text("original configuration")
            (staged / "docker-compose.yml").write_text("candidate configuration")
            with patch.object(rollout, "Path", side_effect=lambda filename: root / filename):
                with self.assertRaisesRegex(rollout.RolloutError, "Could not install"):
                    rollout.install(staged / "docker-compose.yml", staged / "missing-env")
            self.assertEqual("original configuration", (root / "docker-compose.yml").read_text())
            self.assertEqual("original configuration", (root / ".env").read_text())


if __name__ == "__main__":
    unittest.main()
