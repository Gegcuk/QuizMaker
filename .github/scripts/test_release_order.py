"""Exercise the live-image probe and release order with isolated Docker and Git fixtures."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPTS = Path(__file__).resolve().parent
CONTAINER = "c" * 64
IMAGE = "sha256:" + "d" * 64
REVISION = "a" * 40
OTHER_REVISION = "b" * 40
ROLLBACK = "quizmaker-backend:rollback-" + OTHER_REVISION[:12]
CANONICAL = f"quizmaker-backend:{REVISION}"


class ActiveBackendReleaseTest(unittest.TestCase):
    def probe(self, active_route=None, **overrides):
        with tempfile.TemporaryDirectory(prefix="quizmaker-running-release-") as directory:
            root = Path(directory)
            responses = {"service": CONTAINER, "port": f"{CONTAINER} 127.0.0.1:8080->8080/tcp",
                         "container": f"true {IMAGE} {CANONICAL}", "revision": REVISION, "tags": CANONICAL}
            (root / "responses.json").write_text(json.dumps(responses | overrides), encoding="utf-8")
            docker = root / "docker"
            docker.write_text(f"#!{sys.executable}\n" + r'''
import json
from pathlib import Path
import sys

args = sys.argv[1:]
with Path("calls").open("a") as calls:
    calls.write(json.dumps(args) + "\n")
if args[:3] == ["ps", "--quiet", "--no-trunc"]:
    assert args[3:] == ["--filter", "label=com.docker.compose.service=quizmaker-backend",
                        "--filter", "label=com.docker.compose.oneoff=False"], args
    key = "service"
elif args == ["ps", "--no-trunc", "--format", "{{.ID}} {{.Ports}}"]:
    key = "port"
elif args[:2] == ["container", "inspect"]:
    assert args[-1] == "c" * 64, args
    key = "container"
elif args[:2] == ["image", "inspect"]:
    assert args[-1] == "sha256:" + "d" * 64, args
    key = "revision" if "org.opencontainers.image.revision" in args[3] else "tags"
else:
    raise AssertionError(args)
value = json.loads(Path("responses.json").read_text())[key]
if value is None:
    print("private-diagnostic-marker", file=sys.stderr)
    sys.exit(1)
if value:
    print(value)
''', encoding="utf-8")
            docker.chmod(0o700)
            probe = root / "read_active_backend_release.sh"
            probe.write_text((SCRIPTS / probe.name).read_text().replace(
                "/etc/nginx/quizmaker/backend-active.conf", str(root / "route.conf")))
            if active_route is not None:
                (root / "route.conf").write_text(active_route)
            result = subprocess.run(["bash", str(probe)], cwd=root,
                                    env={"PATH": str(root) + os.pathsep + os.defpath},
                                    capture_output=True, text=True, timeout=10)
            calls = [json.loads(call) for call in (root / "calls").read_text().splitlines()]
            return result, calls

    def assert_revision(self, expected, **overrides):
        result, calls = self.probe(**overrides)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(f"QUIZMAKER_ACTIVE_RELEASE={expected}\n", result.stdout)
        return calls

    def test_confirmed_absence_allows_recovery_without_inspecting_an_image(self):
        calls = self.assert_revision("none", service="", port="")
        self.assertEqual(["ps", "ps"], [call[0] for call in calls])
        self.assert_revision("none", service="", port=f"{'e' * 64} 127.0.0.1:18080->8080/tcp")

    def test_uses_immutable_image_label_even_for_a_rollback_without_original_tags(self):
        for tag in (ROLLBACK, f"quizmaker-backend:rollback-{OTHER_REVISION}"):
            with self.subTest(tag=tag):
                calls = self.assert_revision(REVISION, container=f"true {IMAGE} {tag}", tags=None)
                self.assertEqual(1, sum(call[:2] == ["container", "inspect"] for call in calls))
                self.assertEqual(1, sum(call[:2] == ["image", "inspect"] for call in calls))

    def test_managed_build_requires_the_revision_encoded_in_its_reference(self):
        build = f"quizmaker-backend:build-{REVISION}-123-2"
        self.assert_revision(REVISION, container=f"true {IMAGE} {build}")
        for revision in ("", OTHER_REVISION):
            with self.subTest(revision=revision):
                result, _ = self.probe(container=f"true {IMAGE} {build}", revision=revision)
                self.assertEqual(1, result.returncode)
                self.assertEqual("", result.stdout)

    def test_managed_route_selects_the_serving_slot_while_both_backends_are_running(self):
        ports = f"{'e' * 64} 127.0.0.1:8080->8080/tcp\n{CONTAINER} 127.0.0.1:18080->8080/tcp"
        calls = self.assert_revision(REVISION, active_route="server 127.0.0.1:18080;\n", port=ports)
        self.assertEqual(["ps", "container", "image"], [call[0] for call in calls])
        result, calls = self.probe(active_route="server 127.0.0.1:18080;\n", port=ports.splitlines()[0])
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("", result.stdout)
        self.assertEqual(["ps"], [call[0] for call in calls])

    def test_legacy_current_and_rollback_tags_are_resolved_on_the_running_image(self):
        self.assert_revision(REVISION, revision="", tags=f"{CANONICAL}\n{ROLLBACK}")
        self.assert_revision(REVISION, service="", container=f"true {IMAGE} {ROLLBACK}", revision="",
                             tags=f"{ROLLBACK}\n{CANONICAL}")

    def test_running_backend_with_ambiguous_or_unavailable_metadata_fails_closed(self):
        for changes in ({"service": None}, {"port": None}, {"container": None}, {"revision": None},
                        {"service": f"{CONTAINER}\n{'e' * 64}"}, {"revision": OTHER_REVISION},
                        {"container": f"false {IMAGE} {CANONICAL}"},
                        {"service": "", "container": f"true {IMAGE} manually-restored:unknown"},
                        {"revision": "", "tags": ROLLBACK},
                        {"container": f"true {IMAGE} {ROLLBACK}", "revision": "",
                         "tags": f"{CANONICAL}\nquizmaker-backend:{OTHER_REVISION}"}):
            with self.subTest(changes=changes):
                result, _ = self.probe(**changes)
                self.assertEqual(1, result.returncode)
                self.assertEqual("", result.stdout)
                self.assertIn("Could not verify the active backend release", result.stderr)
                self.assertNotIn("private-diagnostic-marker", result.stderr)


class ReleaseOrderTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="quizmaker-release-history-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.env = dict(os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)
        self.git("-c", "init.templateDir=", "init", "--quiet", "--initial-branch=master")
        self.previous = self.commit("backend.txt", "previous")
        self.a = self.commit("backend.txt", "release A")
        self.b = self.commit("backend.txt", "release B")
        self.docs = self.commit("README.md", "documentation after B")

    def git(self, *arguments):
        return subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                               "-c", "commit.gpgsign=false", *arguments], cwd=self.root, env=self.env,
                              capture_output=True, text=True, check=True, timeout=10).stdout.strip()

    def commit(self, name, contents):
        (self.root / name).write_text(contents + "\n", encoding="utf-8")
        self.git("add", "--", name)
        self.git("commit", "--quiet", "--message", contents)
        return self.git("rev-parse", "HEAD")

    def check_order(self, candidate, observation, decision):
        event = self.root / "event.json"
        output = self.root / "outputs"
        output.unlink(missing_ok=True)
        event.write_text(json.dumps({
            "repository": {"id": 44, "full_name": "example/backend"},
            "workflow_run": {"id": 71, "run_attempt": 1, "repository": {"id": 44}, "head_repository": {"id": 44},
                             "event": "push", "head_branch": "master", "status": "completed", "conclusion": "success",
                             "head_sha": candidate},
        }), encoding="utf-8")
        env = dict(self.env, GITHUB_REPOSITORY="example/backend", GITHUB_EVENT_PATH=str(event), GITHUB_OUTPUT=str(output),
                   ACTIVE_RELEASE_OBSERVATION=observation)
        result = subprocess.run([sys.executable, "-B", str(SCRIPTS / "deploy_artifact.py"), "order"],
                                cwd=self.root, env=env, text=True, capture_output=True, timeout=10)
        if decision:
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            expected = f"decision={decision}\n"
            if decision == "deploy":
                expected += f"active_sha={observation.splitlines()[0].split('=', 1)[1]}\n"
            self.assertEqual(expected, output.read_text())
        else:
            self.assertEqual(1, result.returncode)
            self.assertIn("::error::", result.stdout)
            self.assertFalse(output.exists())

    def test_guard_uses_the_backend_at_each_serial_rollout_and_ignores_undeployed_docs_tip(self):
        self.assertEqual(self.docs, self.git("rev-parse", "master"))
        self.check_order(self.b, f"QUIZMAKER_ACTIVE_RELEASE={self.previous}", "deploy")
        self.check_order(self.a, f"QUIZMAKER_ACTIVE_RELEASE={self.b}\nSSH success banner", "superseded")
        self.check_order(self.a, f"QUIZMAKER_ACTIVE_RELEASE={self.previous}", "deploy")
        self.check_order(self.a, f"QUIZMAKER_ACTIVE_RELEASE={self.a}", "deploy")
        self.check_order(self.a, "QUIZMAKER_ACTIVE_RELEASE=none", "deploy")

    def test_unknown_missing_or_diverged_active_release_cannot_authorize_rollout(self):
        self.git("switch", "--quiet", "--create", "diverged", self.previous)
        diverged = self.commit("backend.txt", "diverged release")
        for observation in ("", "QUIZMAKER_ACTIVE_RELEASE=unverified", f"QUIZMAKER_ACTIVE_RELEASE={REVISION}",
                            f"QUIZMAKER_ACTIVE_RELEASE={diverged}",
                            f"QUIZMAKER_ACTIVE_RELEASE={self.a}\nQUIZMAKER_ACTIVE_RELEASE=none"):
            with self.subTest(observation=observation):
                self.check_order(self.a, observation, None)


if __name__ == "__main__":
    unittest.main()
