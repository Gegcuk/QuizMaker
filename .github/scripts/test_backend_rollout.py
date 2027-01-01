"""Check failure decisions and the publication boundary of the backend rollout."""

import importlib.util
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, call, patch


PATH = Path(__file__).resolve().parents[2] / "server/backend/rollout_backend.py"
sys.path.insert(0, str(PATH.parent))
SPEC = importlib.util.spec_from_file_location("rollout_backend", PATH)
rollout = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rollout)
PREVIOUS = "a" * 40
RELEASE = "b" * 40
OLD_ID = "c" * 64
NEW_ID = "d" * 64
OLD_IMAGE = "sha256:" + "1" * 64
NEW_IMAGE = "sha256:" + "2" * 64
BUILD_REF = rollout.storage.build_tag(RELEASE, "1-1")


class RolloutTest(unittest.TestCase):
    def setUp(self):
        self.port = 8080
        self.started = False
        self.schema_check = Mock()
        self.previous_tagged = False
        self.alias_updates = []
        self.restart_enabled = False
        self.events = []
        self.failure = None
        self.generation = 1
        self.drain_polled = False
        self.observation_failed = False
        self.elapsed = 0
        self.fallback_probes = 0
        self.database_unavailable = None
        self.readiness_checks = []
        self.previous_revision = PREVIOUS
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.staged = self.root / "staged"
        self.staged.mkdir()
        for name in (".env", "docker-compose.yml"):
            (self.root / name).write_text("previous " + name)
            (self.staged / name).write_text("candidate " + name)
        self.install = Mock(side_effect=self.publish_configuration)
        self.remove = Mock(side_effect=self.remove_container)
        self.record_storage = Mock()
        mocks = patch.multiple(rollout, run=self.command, proxy=self.proxy, routed_port=lambda: self.port,
                               port_container=self.container, verify_capacity=Mock(), wait_for_ready=Mock(),
                               ready=self.ready, container_state=self.state, probe=self.probe,
                               current_workers=self.workers, remove=self.remove, record_storage=self.record_storage)
        self.addCleanup(mocks.stop)
        mocks.start()
        clock = patch.multiple(rollout.time, sleep=self.poll, monotonic=lambda: self.elapsed)
        self.addCleanup(clock.stop)
        clock.start()

    def command(self, arguments, operation, **_options):
        if arguments[0] == "bash":
            return f"QUIZMAKER_ACTIVE_RELEASE={self.previous_revision}"
        if arguments[:3] == ["docker", "image", "inspect"]:
            self.assertEqual(BUILD_REF, arguments[-1])
            return f"{NEW_IMAGE} {RELEASE}"
        if arguments[:3] == ["docker", "image", "ls"]:
            self.assertEqual(f"quizmaker-backend:{RELEASE}", arguments[-1])
            return OLD_IMAGE if self.previous_revision == RELEASE else ""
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
        if arguments[:2] == ["docker", "exec"]:
            container, command = arguments[2:4]
            self.assertIn(container, (OLD_ID, NEW_ID))
            self.assertEqual("curl", command)
            self.assertEqual("http://127.0.0.1:8081/actuator/health/readiness", arguments[-1])
            self.readiness_checks.append((container, self.events[-1]))
            if container == self.database_unavailable:
                raise rollout.RolloutError(operation)
            if container == NEW_ID and self.drain_polled and self.failure == "private-readiness":
                raise rollout.RolloutError(operation)
            if container == OLD_ID and self.port == 18080 and self.failure == "rollback-private-readiness":
                raise rollout.RolloutError(operation)
            if container == OLD_ID and self.port == 8080 and self.failure == "workers-after-switch-private-readiness":
                raise rollout.RolloutError(operation)
            return "200"
        if arguments[:2] == ["docker", "tag"]:
            if arguments[-1] == f"quizmaker-backend:rollback-{RELEASE}":
                self.assertEqual(OLD_IMAGE, arguments[2])
                self.previous_tagged = True
                if self.failure == "pre-switch-database":
                    self.database_unavailable = NEW_ID
                return ""
            self.assertEqual((NEW_ID, ("api", 18080)), self.readiness_checks[-1])
            self.assertTrue(self.install.called)
            self.alias_updates.append(arguments[2:])
            if self.failure == "alias-promotion":
                raise rollout.RolloutError(operation)
            return ""
        self.fail("Unexpected rollout operation")

    def container(self, port):
        if port == 8080:
            return OLD_ID
        if not self.started or (self.previous_tagged and self.failure == "candidate-missing"):
            return None
        if self.drain_polled and self.failure == "changed-binding":
            return "e" * 64
        return NEW_ID

    def ready(self, container):
        if container == OLD_ID:
            return True
        return not ((self.previous_tagged and self.failure == "candidate-unhealthy")
                    or (self.drain_polled and self.failure == "late-readiness"))

    def state(self, container):
        image, ref = (OLD_IMAGE, f"quizmaker-backend:{self.previous_revision}") if container == OLD_ID else (
            NEW_IMAGE, BUILD_REF)
        return [image, ref, "true", "healthy"]

    def probe(self, port, *, private=False, api=False):
        self.events.append(("private" if private else "api" if api else "external", port))
        if private and self.failure == "candidate":
            raise rollout.RolloutError("candidate HTTPS refused")
        if not private and port == 18080 and self.failure in {
                "external", "rollback", "rollback-final", "rollback-private-readiness",
                "workers-after-switch", "workers-after-switch-private-readiness"}:
            raise rollout.RolloutError("new external route refused")
        if api and port == 18080 and self.failure == "split-route":
            raise rollout.RolloutError("API still reaches the old upstream")
        if api and port == 18080 and self.drain_polled and self.failure in {
                "late-https", "rollback-settings", "restored-final-database"}:
            self.assert_restart_settings("candidate")
            raise rollout.RolloutError("candidate final HTTPS failed")
        if api and port == 18080 and self.observation_failed and self.failure in {
                "workers-and-https", "persistent-workers", "persistent-workers-bad-route"}:
            raise rollout.RolloutError("candidate final HTTPS failed")
        if api and port == 8080 and self.drain_polled and self.failure == "rollback-final":
            raise rollout.RolloutError("restored route final HTTPS failed")
        if api and self.drain_polled:
            if port == 18080 and self.failure == "candidate-final-database":
                self.database_unavailable = NEW_ID
            if port == 8080 and self.failure == "restored-final-database":
                self.database_unavailable = OLD_ID
        if not api and port == 8080 and self.generation == 3 and self.failure in {
                "persistent-workers", "persistent-workers-bad-route"}:
            self.fallback_probes += 1
            if self.fallback_probes == 1 or self.failure == "persistent-workers-bad-route":
                raise rollout.RolloutError("marked probe has not reached the restored route")

    def workers(self):
        persistent = self.failure in {"persistent-workers", "persistent-workers-bad-route"}
        first_failure = self.failure in {"workers", "workers-and-https"} and not self.observation_failed
        if self.port == 18080 and self.install.called and (persistent or first_failure):
            self.observation_failed = True
            raise rollout.RolloutError("worker observation unavailable")
        if self.port == 18080 and self.failure == "workers-forward-accept":
            raise rollout.RolloutError("forward worker generation unavailable")
        if self.port == 8080 and self.generation == 3 and self.failure in {
                "workers-after-switch", "workers-after-switch-private-readiness"}:
            raise rollout.RolloutError("worker observation unavailable after rollback reload")
        if self.port == 18080 and self.failure in {"late-readiness", "private-readiness", "changed-binding"}:
            return {"1:1": "draining", "2:2": "active"}
        return {f"{self.generation}:{self.generation}": "active"}

    def poll(self, seconds):
        self.elapsed += seconds
        if seconds == rollout.POLL_SECONDS:
            self.drain_polled = True
            self.events.append(("drain", self.port))

    def publish_configuration(self):
        self.events.append("installed")
        with patch.object(rollout, "Path", side_effect=lambda name: self.root / name):
            restore = rollout.install(self.staged / "docker-compose.yml", self.staged / ".env")
        if self.failure == "rollback-settings":
            (self.staged / "previous-env").unlink()
        return restore

    def assert_restart_settings(self, version):
        for name in (".env", "docker-compose.yml"):
            self.assertEqual(f"{version} {name}", (self.root / name).read_text())

    def remove_container(self, container):
        self.events.append(("removed", container))
        if self.failure == "remove":
            raise rollout.RolloutError("could not remove inactive container")

    def proxy(self, action, *args):
        if action == "check":
            return ""
        self.assertEqual("switch", action)
        port, = args
        self.events.append(("switch", port))
        if port == 8080 and self.failure == "rollback":
            raise rollout.RolloutError("restore signal was not confirmed")
        self.port = port
        self.generation += 1
        self.drain_polled = False

    def deploy(self):
        rollout.rollout(RELEASE, self.previous_revision, "1-1", ["docker", "compose"], self.install,
                        self.schema_check)

    def test_unverified_starting_schema_stops_before_application_start(self):
        self.schema_check.side_effect = rollout.RolloutError("Stale serving schema")
        with self.assertRaisesRegex(rollout.RolloutError, "Stale serving schema"):
            self.deploy()
        self.assertFalse(self.started)
        self.install.assert_not_called()
        self.assertEqual(8080, self.port)

    def test_wrong_final_schema_removes_candidate_before_switch(self):
        self.schema_check.side_effect = [None, rollout.RolloutError("Unexpected migrated schema")]
        with self.assertRaisesRegex(rollout.RolloutError, "Unexpected migrated schema"):
            self.deploy()
        self.assertTrue(self.started)
        self.install.assert_not_called()
        self.assertEqual(8080, self.port)
        self.remove.assert_called_once_with(NEW_ID)

    def test_validates_before_switch_then_checks_live_route_after_drain(self):
        self.deploy()
        self.assertEqual([call(NEW_IMAGE, after=False), call(NEW_IMAGE, after=True)],
                         self.schema_check.call_args_list)
        self.assertEqual([("external", 8080), ("api", 8080), ("private", 18080), ("restart-enabled", NEW_ID),
                          ("external", 8080), ("api", 8080), ("switch", 18080), ("external", 18080), ("api", 18080),
                          "installed", ("drain", 18080), ("external", 18080), ("api", 18080), ("removed", OLD_ID)], self.events)
        self.assert_restart_settings("candidate")
        self.remove.assert_called_once_with(OLD_ID)
        self.assertEqual((NEW_ID, ("api", 8080)), self.readiness_checks[0])
        self.assertEqual((NEW_ID, ("api", 18080)), self.readiness_checks[-1])
        self.record_storage.assert_called_once_with(rollout.storage.Release(PREVIOUS, OLD_IMAGE),
                                                   rollout.storage.Release(RELEASE, NEW_IMAGE),
                                                   18080, NEW_ID, True)
        self.assertEqual([[NEW_IMAGE, f"quizmaker-backend:{RELEASE}"]], self.alias_updates)

    def test_same_release_does_not_repoint_an_existing_rollback_tag(self):
        self.previous_revision = RELEASE
        self.deploy()
        self.assertFalse(self.previous_tagged)
        self.assertEqual([[OLD_IMAGE, rollout.storage.retained_tag(RELEASE, OLD_IMAGE)],
                          [NEW_IMAGE, f"quizmaker-backend:{RELEASE}"]], self.alias_updates)
        self.record_storage.assert_called_once_with(rollout.storage.Release(RELEASE, OLD_IMAGE),
                                                   rollout.storage.Release(RELEASE, NEW_IMAGE),
                                                   18080, NEW_ID, True)

    def test_failed_same_release_after_switch_never_repoints_the_restart_alias(self):
        self.previous_revision = RELEASE
        self.failure = "candidate-final-database"
        with self.assertRaisesRegex(rollout.RolloutError, "final private readiness"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assert_restart_settings("previous")
        self.assertIn(("switch", 18080), self.events)
        self.assertEqual([], self.alias_updates)
        self.record_storage.assert_not_called()

    def test_failed_alias_publication_keeps_the_verified_build_serving(self):
        self.failure = "alias-promotion"
        output = StringIO()
        with redirect_stdout(output):
            self.deploy()
        self.assertEqual(18080, self.port)
        self.assert_restart_settings("candidate")
        self.assertIn("Backend release alias update warning", output.getvalue())
        self.remove.assert_called_once_with(OLD_ID)
        self.record_storage.assert_called_once()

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
        self.assertEqual([("switch", 8080), ("external", 8080), ("api", 8080), ("drain", 8080),
                          ("external", 8080), ("api", 8080), ("removed", NEW_ID)], self.events[-7:])
        self.install.assert_not_called()
        self.remove.assert_called_once_with(NEW_ID)
        self.record_storage.assert_not_called()

    def test_fresh_private_readiness_refuses_switch_after_docker_reports_healthy(self):
        self.failure = "pre-switch-database"
        with self.assertRaisesRegex(rollout.RolloutError, "candidate did not pass private readiness before switching"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertTrue(self.ready(NEW_ID))
        self.assertNotIn(("switch", 18080), self.events)
        self.assert_restart_settings("previous")
        self.install.assert_not_called()
        self.remove.assert_called_once_with(NEW_ID)

    def assert_final_candidate_failure_rolls_back(self, failure, message):
        self.failure = failure
        output = StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(rollout.RolloutError, message):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertIn("installed", self.events)
        self.assertIn(("switch", 8080), self.events)
        self.assert_restart_settings("previous")
        self.remove.assert_called_once_with(NEW_ID)
        self.assertIn("Rollback verified", output.getvalue())

    def test_candidate_readiness_lost_during_drain_rolls_back_route_and_saved_settings(self):
        self.assert_final_candidate_failure_rolls_back("late-readiness", "Live backend identity or readiness changed")
        self.assertEqual(1, self.events.count(("drain", 18080)))

    def test_private_readiness_failure_while_docker_reports_healthy_rolls_back_without_waiting_for_drain(self):
        self.assert_final_candidate_failure_rolls_back("private-readiness", "Live backend readiness probe failed")
        self.assertEqual(1, self.events.count(("drain", 18080)))

    def test_candidate_binding_changed_during_drain_rolls_back_without_waiting_for_drain(self):
        self.assert_final_candidate_failure_rolls_back("changed-binding", "Live backend identity or readiness changed")
        self.assertEqual(1, self.events.count(("drain", 18080)))

    def test_candidate_https_failure_after_drain_rolls_back_route_and_saved_settings(self):
        self.assert_final_candidate_failure_rolls_back("late-https", "candidate final HTTPS failed")
        self.assertIn(("drain", 18080), self.events)

    def test_candidate_loses_database_during_final_https_probe_and_rolls_back(self):
        self.assert_final_candidate_failure_rolls_back("candidate-final-database",
                                                       "candidate did not pass final private readiness")
        self.assertTrue(self.ready(NEW_ID))
        self.assertIn((NEW_ID, ("api", 18080)), self.readiness_checks)
        self.assertEqual((OLD_ID, ("api", 8080)), self.readiness_checks[-1])

    def test_candidate_verification_is_mandatory_even_when_worker_observation_fails(self):
        self.assert_final_candidate_failure_rolls_back("workers-and-https", "candidate final HTTPS failed")
        self.assertTrue(self.observation_failed)

    def test_persistent_worker_observation_failure_allows_verified_rollback_without_retirement(self):
        self.failure = "persistent-workers"
        output = StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(rollout.RolloutError, "candidate final HTTPS failed"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assert_restart_settings("previous")
        self.assertEqual(3, self.fallback_probes)
        self.assertEqual(1, self.events.count(("switch", 8080)))
        self.remove.assert_not_called()
        self.assertIn("Nginx worker drain could not be confirmed", output.getvalue())
        self.assertIn("Rollback verified", output.getvalue())

    def test_worker_observation_failure_after_rollback_reload_still_checks_https_and_retains_both(self):
        self.failure = "workers-after-switch"
        with self.assertRaisesRegex(rollout.RolloutError, "new external route refused"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertEqual(1, self.events.count(("switch", 8080)))
        self.assertEqual([("external", 8080), ("api", 8080)] * 2, self.events[-4:])
        self.remove.assert_not_called()

    def test_rollback_requires_private_readiness_even_when_previous_container_reports_healthy(self):
        self.failure = "rollback-private-readiness"
        with self.assertRaisesRegex(rollout.RolloutError,
                "Rollback could not be verified: The previous backend did not pass private readiness for rollback"):
            self.deploy()
        self.assertEqual(18080, self.port)
        self.assertNotIn(("switch", 8080), self.events)
        self.remove.assert_not_called()

    def test_worker_observation_failure_requires_final_private_readiness_before_confirming_rollback(self):
        self.failure = "workers-after-switch-private-readiness"
        output = StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(rollout.RolloutError,
                "Rollback could not be verified: The restored backend did not pass final private readiness"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertEqual([("external", 8080), ("api", 8080)] * 2, self.events[-4:])
        self.assertNotIn("Rollback verified", output.getvalue())
        self.remove.assert_not_called()

    def test_forward_switch_still_requires_a_confirmed_worker_generation(self):
        self.failure = "workers-forward-accept"
        with self.assertRaisesRegex(rollout.RolloutError, "forward worker generation unavailable"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.install.assert_not_called()
        self.assertNotIn(("api", 18080), self.events)
        self.remove.assert_not_called()

    def test_worker_observation_failure_cannot_mask_an_unverified_restored_route(self):
        self.failure = "persistent-workers-bad-route"
        output = StringIO()
        with patch.object(rollout, "PROBE_SECONDS", 1), redirect_stdout(output), self.assertRaisesRegex(
                rollout.RolloutError, "Rollback could not be verified: marked probe has not reached the restored route"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assert_restart_settings("previous")
        self.assertNotIn("Rollback verified", output.getvalue())
        self.remove.assert_not_called()

    def test_failed_final_restored_route_probe_reports_unverified_rollback_and_retains_both(self):
        self.failure = "rollback-final"
        output = StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(rollout.RolloutError,
                "Rollback could not be verified: restored route final HTTPS failed"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertIn(("drain", 8080), self.events)
        self.assert_restart_settings("previous")
        self.assertNotIn("Rollback verified", output.getvalue())
        self.remove.assert_not_called()

    def test_restored_backend_loses_database_during_final_https_probe_with_confirmed_worker_generation(self):
        self.failure = "restored-final-database"
        output = StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(rollout.RolloutError,
                "Rollback could not be verified: The restored backend did not pass final private readiness"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertTrue(self.ready(OLD_ID))
        self.assertIn(("drain", 8080), self.events)
        self.assertEqual((OLD_ID, ("api", 8080)), self.readiness_checks[-1])
        self.assert_restart_settings("previous")
        self.assertNotIn("Rollback verified", output.getvalue())
        self.remove.assert_not_called()

    def test_failed_restore_of_saved_settings_reports_unverified_rollback_and_retains_both(self):
        self.failure = "rollback-settings"
        output = StringIO()
        with redirect_stdout(output), self.assertRaisesRegex(rollout.RolloutError,
                "Rollback could not be verified: Previous restart settings could not be restored"):
            self.deploy()
        self.assertEqual(8080, self.port)
        self.assertIn(("switch", 8080), self.events)
        self.assertNotIn("Rollback verified", output.getvalue())
        self.remove.assert_not_called()

    def test_worker_observation_failure_warns_after_healthy_candidate_and_skips_removal(self):
        self.failure = "workers"
        output = StringIO()
        with redirect_stdout(output):
            self.deploy()
        self.assertEqual(18080, self.port)
        self.assertEqual(2, self.events.count(("api", 18080)))
        self.assert_restart_settings("candidate")
        self.assertIn("Nginx worker drain could not be confirmed", output.getvalue())
        self.remove.assert_not_called()
        self.record_storage.assert_called_once_with(rollout.storage.Release(PREVIOUS, OLD_IMAGE),
                                                   rollout.storage.Release(RELEASE, NEW_IMAGE),
                                                   18080, NEW_ID, False)

    def test_inactive_container_remove_failure_warns_and_keeps_verified_candidate_live(self):
        self.failure = "remove"
        output = StringIO()
        with redirect_stdout(output):
            self.deploy()
        self.assertEqual(18080, self.port)
        self.assertEqual(2, self.events.count(("api", 18080)))
        self.assert_restart_settings("candidate")
        self.assertIn("Backend retirement could not be confirmed", output.getvalue())
        self.remove.assert_called_once_with(OLD_ID)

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
        self.remove.assert_not_called()


class BoundaryTest(unittest.TestCase):
    def test_retirement_waits_for_captured_worker_even_if_the_pid_is_reused(self):
        original = {"10:123": "active"}
        active = {"10:456": "active"}
        with patch.object(rollout, "current_workers", side_effect=[{"10:123": "draining"}, active, active, active]), \
                patch.object(rollout, "verify_drain_backend"), \
                patch.object(rollout, "remove") as remove, \
                patch.object(rollout.time, "sleep") as pause:
            drained = rollout.wait_for_drain(original, 18080, NEW_ID)
            rollout.remove_if_drained(OLD_ID, drained)
        self.assertEqual([call(rollout.POLL_SECONDS)] * 2, pause.call_args_list)
        remove.assert_called_once_with(OLD_ID)

    def test_intervening_reload_generations_are_protected_during_switch_and_rollback(self):
        for retired, live_port, live in ((OLD_ID, 18080, NEW_ID), (NEW_ID, 8080, OLD_ID)):
            with self.subTest(retired=retired):
                active = {"12:345": "active"}
                observed = [active | {"11:234": "draining"}, active, active, active]
                with patch.object(rollout, "current_workers", side_effect=observed), \
                        patch.object(rollout, "verify_drain_backend") as verify, \
                        patch.object(rollout, "remove") as remove, \
                        patch.object(rollout.time, "sleep") as pause:
                    drained = rollout.wait_for_drain({"10:123": "active"}, live_port, live)
                    rollout.remove_if_drained(retired, drained)
                self.assertEqual([call(rollout.POLL_SECONDS)] * 2, pause.call_args_list)
                self.assertEqual([call(live_port, live)] * 3, verify.call_args_list)
                remove.assert_called_once_with(retired)

    def test_worker_change_during_live_probe_prevents_removal(self):
        initially_active = {"12:345": "active"}
        changed = {"12:345": "draining", "13:456": "active"}
        with patch.object(rollout, "current_workers", return_value=changed), patch.object(rollout, "remove") as remove:
            rollout.remove_if_drained(OLD_ID, initially_active)
        remove.assert_not_called()

    def test_unverified_worker_state_never_stops_backend(self):
        with patch.object(rollout, "current_workers", side_effect=rollout.RolloutError("unavailable")), \
                patch.object(rollout, "verify_drain_backend"), \
                patch.object(rollout, "remove") as remove:
            drained = rollout.wait_for_drain({"10:123": "active"}, 18080, NEW_ID)
            self.assertIsNone(drained)
            rollout.remove_if_drained(OLD_ID, drained)
        remove.assert_not_called()

    def test_readiness_probe_duration_does_not_extend_worker_drain_budget(self):
        now = 0
        def advance(seconds):
            nonlocal now
            now += seconds

        with patch.object(rollout, "HEALTH_ATTEMPTS", 3), \
                patch.object(rollout.time, "monotonic", side_effect=lambda: now), \
                patch.object(rollout.time, "sleep", side_effect=advance), \
                patch.object(rollout, "verify_drain_backend", side_effect=lambda *_: advance(3)) as verify, \
                patch.object(rollout, "current_workers", return_value={"10:123": "draining", "11:456": "active"}):
            self.assertIsNone(rollout.wait_for_drain({"10:123": "active"}, 18080, NEW_ID))
        self.assertEqual(3 * rollout.POLL_SECONDS, now)
        self.assertEqual(2, verify.call_count)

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
