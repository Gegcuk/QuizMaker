import json
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import tempfile
import time
import unittest


VERIFY = Path(__file__).with_name("verify.py").resolve()
FAKE_WRAPPER = r"""
import json
import os
from pathlib import Path
import shutil
import sys
import time

scenario = Path("scenario").read_text()
if scenario == "before-clean":
    sys.exit(6)
if "clean" in sys.argv:
    shutil.rmtree("target", ignore_errors=True)
reports = Path("target/surefire-reports")
reports.mkdir(parents=True)
Path("target/reached").touch()
print("Raw Maven marker: synthetic fixture", flush=True)
Path("target/observed").write_text(json.dumps({
    "args": sys.argv[1:],
    "offline_environment": (
        os.environ["OPENAI_API_KEY"] != "sentinel-live-key"
        and "MAVEN_ARGS" not in os.environ
        and not Path(os.environ["QUIZMAKER_LOCAL_ENV_FILE"]).exists()
    ),
    "spring_config_location": os.environ.get("SPRING_CONFIG_LOCATION"),
    "spring_config_overrides": sorted(name for name in os.environ if name in (
        "SPRING_CONFIG_ADDITIONAL_LOCATION", "SPRING_APPLICATION_JSON"
    )),
}))
if scenario == "compile":
    print("Compilation failure: synthetic-private-excerpt")
    sys.exit(7)
if scenario == "dependency":
    print("Missing artifact in offline mode")
    sys.exit(3)
if scenario == "mysql":
    print("Connection refused for synthetic-private-excerpt")
    sys.exit(4)
if scenario == "wait":
    time.sleep(30)
if scenario == "race":
    path = Path("src/Tracked.java")
    value = path.read_text()
    path.write_text("transient")
    path.write_text(value)
transient_inputs = {
    "new-file": Path("src/Temporary.java"),
    "new-package": Path("src/temporary/package_/Temporary.java"),
    "new-resource": Path("src/main/resources/empty/transient.properties"),
}
if scenario in transient_inputs:
    path = transient_inputs[scenario]
    new_parents = [parent for parent in path.parents if not parent.exists()]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("transient build input")
    Path("target/input-used").write_text(path.read_text())
    path.unlink()
    for parent in new_parents:
        parent.rmdir()
if scenario == "no-reports":
    sys.exit(0)
if scenario == "nested":
    (reports / "TEST-ExampleTest$Nested$Deeper.xml").write_text(
        '<testsuite name="example.ExampleTest$Nested$Deeper" tests="3" failures="0" errors="0" skipped="0"/>'
    )
    (reports / "TEST-ExampleTest$Skipped.xml").write_text(
        '<testsuite name="example.ExampleTest$Skipped" tests="1" failures="0" errors="0" skipped="1"/>'
    )
    sys.exit(0)
for name in ("ExampleTest", "AttemptStartValidationTest"):
    (reports / f"TEST-{name}.xml").write_text(
        f'<testsuite name="example.{name}" tests="2" failures="0" errors="0" skipped="0"/>'
    )
"""


class VerificationCliTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        folder = Path(self.temp.name)
        self.root = folder / "repo"
        self.root.mkdir()
        self.env = dict(os.environ, JAVA_HOME=str(folder / "jdk"), MAVEN_USER_HOME=str(folder / "maven"),
                        TMPDIR=str(folder), MAVEN_ARGS="-DskipTests", OPENAI_API_KEY="sentinel-live-key")
        self.write_executable(folder / "jdk/bin/java", '#!/bin/sh\nprintf \'openjdk version "17.0.1"\\n\' >&2\n')
        self.cache = folder / "maven/wrapper/dists/apache-maven-3.9.9/3477a4f1/bin/mvn"
        self.write_executable(self.cache, "#!/bin/sh\nexit 0\n")
        self.git("init", "-q")
        self.git("config", "user.name", "Verification Test")
        self.git("config", "user.email", "verification@example.invalid")
        self.write(".gitignore", "/target/\n/uploads/\n/.env\n/src/main/resources/local-secret.properties\n")
        self.write("pom.xml", "<project/>")
        self.write("scenario", "pass")
        self.write(".mvn/wrapper/maven-wrapper.properties", "distributionUrl=https://repo.maven.apache.org/maven2/"
                   "org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip\n")
        self.write("src/Tracked.java", "original")
        self.write_executable(self.root / "mvnw", "#!" + sys.executable + "\n" + FAKE_WRAPPER)
        self.git("add", ".")
        self.git("commit", "-qm", "Initial fixture")

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, text=True).strip()

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def write_executable(self, path, content):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        path.chmod(0o755)

    def cli(self, *args):
        return subprocess.run([sys.executable, "-B", str(VERIFY), *args], cwd=self.root, env=self.env,
                              capture_output=True, text=True, timeout=12)

    def evidence(self, process, expect=0):
        self.assertEqual(expect, process.returncode, process.stdout + process.stderr)
        match = re.search(r"^Report: (.+)$", process.stdout, re.MULTILINE)
        self.assertIsNotNone(match, process.stdout)
        report = Path(match[1])
        return report, json.loads(report.read_text())

    def test_tree_matches_candidate_and_preserves_real_index(self):
        self.write("src/Tracked.java", "staged")
        self.git("add", "src/Tracked.java")
        self.write("src/Tracked.java", "actual working text")
        self.write("src/New.java", "new untracked input")
        self.write("uploads/private.txt", "synthetic upload")
        self.write(".env", "synthetic local settings")
        self.write("src/main/resources/local-secret.properties", "synthetic private file")
        original_index = (self.root / ".git/index").read_bytes()
        original_objects = sorted(path.relative_to(self.root) for path in (self.root / ".git/objects").rglob("*"))
        report, result = self.evidence(self.cli("test", "--include", "src/New.java", "ExampleTest"))

        self.assertEqual("passed", result["status"])
        self.assertEqual(4, result["test_counts"]["tests"])
        self.assertEqual(original_index, (self.root / ".git/index").read_bytes())
        self.assertEqual(original_objects,
                         sorted(path.relative_to(self.root) for path in (self.root / ".git/objects").rglob("*")))
        self.assertIn("Raw Maven marker", Path(result["log"]).read_text())
        self.assertEqual(1, self.cli("check", str(report), "--against", "index").returncode)
        self.git("add", "src/Tracked.java", "src/New.java")
        self.assertEqual(self.git("write-tree"), result["tree"])
        self.assertEqual(0, self.cli("check", str(report), "--against", "index").returncode)
        self.git("commit", "-qm", "Verified tree")
        self.assertEqual(0, self.cli("check", str(report), "--against", "head").returncode)

        self.write("uploads/private.txt", "different uploaded bytes")
        self.assertEqual(0, self.cli("check", str(report)).returncode)
        self.write("pom.xml", "<modified/>")
        stale = self.cli("check", str(report))
        self.assertEqual(1, stale.returncode)
        self.assertIn("stale", stale.stderr)

    def test_disallows_unbound_inputs_and_missing_test_selection(self):
        self.assertEqual(2, self.cli("test").returncode)
        self.assertEqual(2, self.cli("test", "-DskipTests").returncode)
        self.write("src/Unbound.java", "untracked")
        _, data = self.evidence(self.cli("test", "ExampleTest"), 1)
        self.assertEqual("unavailable", data["status"])
        self.assertIn("--include", data["diagnostic"])
        self.assertFalse((self.root / "target/reached").exists())

    def test_ignored_build_input_and_private_include_are_refused(self):
        self.write(".gitignore", "/src/private.properties\n/uploads/\n")
        self.write("src/private.properties", "synthetic private material")
        self.write("uploads/private.txt", "synthetic upload")
        _, data = self.evidence(self.cli("test", "ExampleTest"), 1)
        self.assertIn("Ignored files", data["diagnostic"])
        _, data = self.evidence(self.cli("test", "--include", "uploads/private.txt", "ExampleTest"), 1)
        self.assertIn("outside private paths", data["diagnostic"])

    def test_complete_gate_and_offline_environment(self):
        self.env.update(SPRING_CONFIG_LOCATION="file:./config/",
                        SPRING_CONFIG_ADDITIONAL_LOCATION="file:./external/",
                        SPRING_APPLICATION_JSON='{"spring.config.location":"file:./config/"}')
        _, result = self.evidence(self.cli("verify"))
        observations = json.loads((self.root / "target/observed").read_text())
        self.assertTrue(observations["offline_environment"])
        self.assertEqual("optional:classpath:/;optional:classpath:/config/", observations["spring_config_location"])
        self.assertEqual([], observations["spring_config_overrides"])
        self.assertIn("-o", observations["args"])
        self.assertIn("-Plocal-verification-evidence", observations["args"])
        self.assertEqual(["clean", "verify"], observations["args"][-2:])
        self.assertEqual([], result["selectors"])

    def test_preserves_process_failure_without_exposing_log_lines(self):
        for scenario, expected_code, message in (("compile", 7, "Compilation failed"),
                                                  ("mysql", 4, "database connection failed"),
                                                  ("dependency", 3, "artifact offline")):
            with self.subTest(scenario=scenario):
                self.write("scenario", scenario)
                process = self.cli("test", "ExampleTest")
                _, result = self.evidence(process, expected_code)
                self.assertEqual("failed", result["status"])
                self.assertEqual(expected_code, result["maven_exit_code"])
                self.assertIn(message, result["diagnostic"])
                self.assertNotIn("synthetic-private-excerpt", process.stdout + process.stderr)
                self.assertIn("Raw Maven marker", Path(result["log"]).read_text())

    def test_missing_cache_or_jdk_never_invokes_wrapper(self):
        self.cache.unlink()
        _, result = self.evidence(self.cli("test", "ExampleTest"), 1)
        self.assertIn("wrapper cache", result["diagnostic"])
        self.assertFalse((self.root / "target/reached").exists())
        self.env["JAVA_HOME"] = "/nonexistent-test-jdk"
        _, result = self.evidence(self.cli("test", "ExampleTest"), 1)
        self.assertIn("JDK 17 is unavailable", result["diagnostic"])

    def test_zero_or_missing_selected_tests_cannot_pass(self):
        _, result = self.evidence(self.cli("test", "ExampleTest", "MissingTest"), 1)
        self.assertEqual("incomplete", result["status"])
        self.write("scenario", "no-reports")
        _, result = self.evidence(self.cli("test", "ExampleTest"), 1)
        self.assertEqual("incomplete", result["status"])
        self.assertIsNone(result["test_counts"])

    def test_failure_before_clean_does_not_count_previous_reports(self):
        self.evidence(self.cli("test", "ExampleTest"))
        self.write("scenario", "before-clean")
        _, result = self.evidence(self.cli("test", "ExampleTest"), 6)
        self.assertEqual("failed", result["status"])
        self.assertIsNone(result["test_counts"])

    def test_transient_edit_invalidates_restored_tree(self):
        self.write("scenario", "race")
        report, result = self.evidence(self.cli("test", "ExampleTest"), 1)
        self.assertEqual("stale", result["status"])
        self.assertEqual("original", (self.root / "src/Tracked.java").read_text())
        self.assertEqual(1, self.cli("check", str(report)).returncode)

    def test_transient_file_package_and_resource_in_empty_directory_invalidate_restored_tree(self):
        (self.root / "src/main/resources/empty").mkdir(parents=True)
        for scenario in ("new-file", "new-package", "new-resource"):
            with self.subTest(scenario=scenario):
                self.write("scenario", scenario)
                self.git("add", "scenario")
                tree = self.git("write-tree")
                report, result = self.evidence(self.cli("test", "ExampleTest"), 1)
                self.assertEqual("stale", result["status"])
                self.assertEqual(0, result["maven_exit_code"])
                self.assertEqual("transient build input", (self.root / "target/input-used").read_text())
                self.assertEqual(tree, result["tree"])
                self.assertEqual("M  scenario", self.git("status", "--short", "--untracked-files=all"))
                self.assertFalse((self.root / "src/temporary").exists())
                self.assertEqual(1, self.cli("check", str(report)).returncode)

    def test_fully_qualified_and_simple_nested_names_and_ancestors_pass(self):
        self.write("scenario", "nested")
        _, result = self.evidence(self.cli("test", "example.ExampleTest$Nested$Deeper", "ExampleTest$Nested",
                                           "example.ExampleTest", "ExampleTest$Nested$Deeper"))
        self.assertEqual("passed", result["status"])
        self.assertEqual(4, result["test_counts"]["tests"])
        _, result = self.evidence(self.cli("test", "ExampleTest$Skipped"), 1)
        self.assertEqual("incomplete", result["status"])

    def test_evidence_generated_before_input_isolation_changes_requires_a_recheck_run(self):
        report, data = self.evidence(self.cli("test", "ExampleTest"))
        data["schema_version"] = 1
        report.write_text(json.dumps(data))
        checked = self.cli("check", str(report), "--against", "head")
        self.assertEqual(1, checked.returncode)
        self.assertIn("not passing verification evidence", checked.stderr)

    def test_interruption_and_concurrent_build_are_visible(self):
        self.write("scenario", "wait")
        command = [sys.executable, "-B", str(VERIFY), "test", "--concern", "attempt-start"]
        with subprocess.Popen(command, cwd=self.root, env=self.env, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, text=True) as process:
            try:
                deadline = time.monotonic() + 8
                while not (self.root / "target/reached").exists():
                    if time.monotonic() > deadline or process.poll() is not None:
                        self.fail("Maven fixture did not reach its checkpoint.")
                    time.sleep(0.02)
                concurrent = self.cli("test", "ExampleTest")
                self.assertEqual(1, concurrent.returncode)
                self.assertIn("Another verification", concurrent.stderr)
            finally:
                if process.poll() is None:
                    process.send_signal(signal.SIGTERM)
                stdout, stderr = process.communicate(timeout=8)
        report, result = self.evidence(subprocess.CompletedProcess(command, process.returncode, stdout, stderr),
                                       128 + signal.SIGTERM)
        self.assertEqual("interrupted", result["status"])
        self.assertEqual(1, self.cli("check", str(report)).returncode)


if __name__ == "__main__":
    unittest.main()
