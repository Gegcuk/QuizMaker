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
        self.previous_tagged = False
        self.restart_enabled = False
        self.events = []
        self.failure = None
        self.install = Mock(side_effect=lambda: self.events.append("installed"))
        self.remove = Mock()
        self.drain = Mock(side_effect=lambda container, *_: self.events.append(("drained", container)))
        mocks = patch.multiple(rollout, run=self.command, proxy=Mock(), routed_port=lambda: self.port,
                               port_container=self.container, verify_capacity=Mock(), wait_for_ready=Mock(),
                               ready=self.ready, container_state=self.state, probe=self.probe,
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
        if arguments[:2] == ["docker", "update"]:
            self.assertEqual(["docker", "update", "--restart", "unless-stopped", NEW_ID], arguments)
            self.restart_enabled = True
            self.events.append(("restart-enabled", NEW_ID))
            return ""
        if arguments[:3] == ["docker", "container", "inspect"]:
            self.assertEqual(["--format", "{{.HostConfig.RestartPolicy.Name}}", NEW_ID], arguments[3:])
            return "unless-stopped" if self.restart_enabled and self.failure != "restart" else "no"
        if arguments[:2] == ["docker", "tag"]:
            self.assertEqual(OLD_IMAGE, arguments[2])
            self.previous_tagged = True
            return ""
        self.fail("Unexpected rollout operation")

    def container(self, port):
        if port == 8080:
            return OLD_ID
        if not self.started or (self.previous_tagged and self.failure == "candidate-missing"):
            return None
        return NEW_ID

    def ready(self, container):
        return container == OLD_ID or not (self.previous_tagged and self.failure == "candidate-unhealthy")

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
        self.assertEqual([("external", 8080), ("api", 8080), ("private", 18080), ("restart-enabled", NEW_ID),
                          ("external", 8080), ("api", 8080), ("switch", 18080), ("external", 18080), ("api", 18080),
                          "installed", ("drained", OLD_ID)], self.events)
        self.drain.assert_called_once_with(OLD_ID, {"1:1": "active"}, 18080, NEW_ID)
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

    def test_unverified_restart_policy_refuses_switch(self):
        self.failure = "restart"
        with self.assertRaisesRegex(rollout.RolloutError, "does not have the backend restart policy"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.remove.assert_called_once_with(NEW_ID)
        self.install.assert_not_called()

    def test_candidate_lost_after_previous_backend_checks_never_receives_traffic(self):
        for failure in ("candidate-missing", "candidate-unhealthy"):
            with self.subTest(failure=failure):
                self.failure = failure
                self.events.clear()
                self.started = False
                self.previous_tagged = False
                self.restart_enabled = False
                with self.assertRaisesRegex(rollout.RolloutError, "Candidate identity or readiness changed before switching"):
                    self.deploy()
                self.assertTrue(self.previous_tagged)
                self.assertNotIn(("switch", 18080), self.events)
                self.install.assert_not_called()

    def test_failed_external_https_restores_previous_route_before_retirement(self):
        self.failure = "external"
        with self.assertRaisesRegex(rollout.RolloutError, "new external route refused"):
            self.deploy()
        self.assertEqual([("switch", 8080), ("external", 8080), ("api", 8080), ("drained", NEW_ID)], self.events[-4:])
        self.drain.assert_called_once_with(NEW_ID, {"1:1": "active"}, 8080, OLD_ID)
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
        active = {"10:456": "active"}
        with patch.object(rollout, "current_workers", side_effect=[{"10:123": "draining"}, active, active, active]), \
                patch.object(rollout, "verify_route") as verify, patch.object(rollout, "remove") as remove, \
                patch.object(rollout.time, "sleep") as pause:
            rollout.retire_after_drain(OLD_ID, original, 18080, NEW_ID)
        self.assertEqual([call(rollout.POLL_SECONDS)] * 2, pause.call_args_list)
        verify.assert_called_once_with(18080, NEW_ID)
        remove.assert_called_once_with(OLD_ID)

    def test_intervening_reload_generations_are_protected_during_switch_and_rollback(self):
        for retired, live_port, live in ((OLD_ID, 18080, NEW_ID), (NEW_ID, 8080, OLD_ID)):
            with self.subTest(live_port=live_port):
                active = {"12:345": "active"}
                observed = [active | {"11:234": "draining"}, active, active, active]
                with patch.object(rollout, "current_workers", side_effect=observed), \
                        patch.object(rollout, "verify_route") as verify, patch.object(rollout, "remove") as remove, \
                        patch.object(rollout.time, "sleep") as pause:
                    rollout.retire_after_drain(retired, {"10:123": "active"}, live_port, live)
                self.assertEqual([call(rollout.POLL_SECONDS)] * 2, pause.call_args_list)
                verify.assert_called_once_with(live_port, live)
                remove.assert_called_once_with(retired)

    def test_worker_change_during_live_probe_prevents_removal(self):
        initially_active = {"12:345": "active"}
        changed = {"12:345": "draining", "13:456": "active"}
        with patch.object(rollout, "HEALTH_ATTEMPTS", 2), \
                patch.object(rollout, "current_workers", side_effect=[initially_active, initially_active, changed]), \
                patch.object(rollout, "verify_route") as verify, patch.object(rollout, "remove") as remove, \
                patch.object(rollout.time, "sleep"):
            rollout.retire_after_drain(OLD_ID, {"10:123": "active"}, 18080, NEW_ID)
        verify.assert_called_once_with(18080, NEW_ID)
        remove.assert_not_called()

    def test_unverified_worker_state_never_stops_backend(self):
        with patch.object(rollout, "current_workers", side_effect=rollout.RolloutError("unavailable")), \
                patch.object(rollout, "remove") as remove:
            rollout.retire_after_drain(OLD_ID, {"10:123": "active"}, 18080, NEW_ID)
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
