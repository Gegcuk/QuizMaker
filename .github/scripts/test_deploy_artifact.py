"""Test deployment eligibility, artifact identity and cleanup with a GitHub CLI fixture."""

import copy
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest


HELPER = Path(__file__).with_name("deploy_artifact.py").resolve()
WORKFLOWS = HELPER.parents[1] / "workflows"
SHA = "a" * 40
REPOSITORY = "example/backend"
EXPECTED_NAME = f"quizmaker-backend-jar-123-2-{SHA}"
RUN_ARTIFACTS = f"/repos/{REPOSITORY}/actions/runs/123/artifacts?per_page=100"
LIST = ["api", "--paginate", "--slurp", RUN_ARTIFACTS]
SELECT = ["api", "--paginate", "--slurp", f"{RUN_ARTIFACTS}&name={EXPECTED_NAME}"]
DELETE = ["api", "--include", "--method", "DELETE", f"/repos/{REPOSITORY}/actions/artifacts/101"]
JOBS = ["api", "--paginate", "--slurp", f"/repos/{REPOSITORY}/actions/runs/123/attempts/2/jobs?per_page=100"]

EVENT = {
    "repository": {"full_name": REPOSITORY, "id": 44},
    "workflow_run": {
        "repository": {"id": 44},
        "head_repository": {"id": 44},
        "event": "push",
        "head_branch": "master",
        "status": "completed",
        "conclusion": "success",
        "id": 123,
        "run_attempt": 2,
        "head_sha": SHA,
    },
}
ARTIFACT = {
    "id": 101,
    "name": EXPECTED_NAME,
    "expired": False,
    "workflow_run": {
        "id": 123, "repository_id": 44, "head_repository_id": 44,
        "head_branch": "master", "head_sha": SHA,
    },
}
REPLACEMENT = dict(ARTIFACT, id=202)
DELETED = {"stdout": "HTTP/2.0 204 No Content\n\n"}
NOT_FOUND = {"stdout": "HTTP/2.0 404 Not Found\n\n", "status": 1}
BUILD = {"id": 71, "name": "build-and-test", "run_id": 123, "run_attempt": 2, "head_sha": SHA,
         "status": "completed", "conclusion": "success"}
SKIPPED_BUILD = dict(BUILD, conclusion="skipped")
DOCS_MARKER = {"name": "Confirm documentation-only change", "status": "completed", "conclusion": "success"}
CLASSIFIER = dict(BUILD, id=72, name="classify-changes", steps=[DOCS_MARKER])


def page(*artifacts, total_count=None):
    return {"total_count": len(artifacts) if total_count is None else total_count, "artifacts": artifacts}


def reply(*pages):
    return {"stdout": json.dumps(pages)}


def jobs_page(*jobs, total_count=None):
    return {"total_count": len(jobs) if total_count is None else total_count, "jobs": jobs}


def deployment_step(name):
    workflow = (WORKFLOWS / "deploy-backend.yml").read_text(encoding="utf-8")
    return workflow.split(f"      - name: {name}\n", 1)[1].split("\n      - name: ", 1)[0]


def deployment_shell_step(name):
    return textwrap.dedent(deployment_step(name).split("        run: |\n", 1)[1])


class DeployArtifactTest(unittest.TestCase):
    def invoke(self, operation, responses, *, event=EVENT, consumed="101"):
        with tempfile.TemporaryDirectory(prefix="quizmaker-deploy-artifact-") as directory:
            root = Path(directory)
            (root / "event.json").write_text(json.dumps(event), encoding="utf-8")
            (root / "responses.json").write_text(json.dumps(responses), encoding="utf-8")
            output = root / "outputs"
            calls = root / "calls"
            calls.touch()
            fake = root / "gh"
            fake.write_text(f"#!{sys.executable}\n" + """\
import json
from pathlib import Path
import sys

calls = Path('calls')
index = len(calls.read_text().splitlines())
with calls.open('a') as trace:
    trace.write(json.dumps(sys.argv[1:]) + '\\n')
response = json.loads(Path('responses.json').read_text())[index]
sys.stdout.write(response.get('stdout', ''))
sys.stderr.write(response.get('stderr', ''))
sys.exit(response.get('status', 0))
""", encoding="utf-8")
            fake.chmod(0o700)
            environment = {
                "PATH": str(root) + os.pathsep + os.defpath,
                "GITHUB_EVENT_PATH": str(root / "event.json"),
                "GITHUB_REPOSITORY": REPOSITORY,
                "GITHUB_RUN_ATTEMPT": "9",  # This is the deployment's own attempt.
                "GITHUB_OUTPUT": str(output),
                "CONSUMED_ARTIFACT_ID": consumed,
            }
            result = subprocess.run([sys.executable, "-B", str(HELPER), operation], cwd=root,
                                    env=environment, capture_output=True, text=True, timeout=10)
            trace = [json.loads(line) for line in calls.read_text().splitlines()]
            outputs = output.read_text().splitlines() if output.exists() else []
            return result, trace, outputs

    def assert_selection(self, responses, *, expected=None):
        result, calls, outputs = self.invoke("select", responses)
        self.assertEqual([SELECT], calls)
        if expected is None:
            self.assertEqual(1, result.returncode, result.stderr)
            self.assertIn("::error::", result.stdout)
            self.assertEqual([], outputs)
        else:
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertEqual([f"artifact_id={expected}"], outputs)

    def assert_cleanup(self, responses, calls, outcome, *, consumed="101"):
        result, trace, outputs = self.invoke("cleanup", responses, consumed=consumed)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(calls, trace)
        self.assertEqual([f"outcome={outcome}"], outputs)
        self.assertEqual(outcome == "warning", "::warning::" in result.stdout)
        self.assertNotIn("private-response-marker", result.stdout + result.stderr)

    def assert_eligibility(self, response, *, expected=None):
        result, calls, outputs = self.invoke("eligibility", [response])
        self.assertEqual([JOBS], calls)
        self.assertNotIn("private-response-marker", result.stdout + result.stderr)
        if expected is None:
            self.assertEqual(1, result.returncode, result.stderr)
            self.assertIn("::error::", result.stdout)
            self.assertEqual([], outputs)
        else:
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertEqual([f"decision={expected}"], outputs)

    def test_confirmed_docs_skip_never_looks_up_an_artifact(self):
        self.assert_eligibility(reply(jobs_page(CLASSIFIER, total_count=2), jobs_page(SKIPPED_BUILD, total_count=2)),
                                expected="documentation-only")

    def test_full_build_is_eligible_after_classifier_failure_and_still_requires_an_artifact(self):
        failed_classifier = dict(CLASSIFIER, conclusion="failure", steps=[])
        self.assert_eligibility(reply(jobs_page(failed_classifier, BUILD)), expected="build-verified")
        self.assert_selection([reply(page(ARTIFACT))], expected=101)
        self.assert_selection([reply(page())])

    def test_a_skipped_build_requires_the_completed_classifier_marker(self):
        for classifier in (dict(CLASSIFIER, steps=[]), dict(CLASSIFIER, steps=[DOCS_MARKER, DOCS_MARKER]),
                           dict(CLASSIFIER, steps=[dict(DOCS_MARKER, conclusion="skipped")]),
                           dict(CLASSIFIER, steps=[dict(DOCS_MARKER, status="in_progress")]),
                           dict(CLASSIFIER, conclusion="failure"), dict(CLASSIFIER, run_attempt=1)):
            with self.subTest(classifier=classifier):
                self.assert_eligibility(reply(jobs_page(SKIPPED_BUILD, classifier)))

    def test_job_evidence_must_match_the_run_attempt_sha_and_terminal_status(self):
        for field, value in {"run_id": 456, "run_attempt": 1, "head_sha": "b" * 40,
                             "status": "in_progress", "conclusion": "cancelled"}.items():
            with self.subTest(field=field):
                self.assert_eligibility(reply(jobs_page(dict(BUILD, **{field: value}))))

    def test_unavailable_incomplete_or_ambiguous_job_evidence_cannot_deploy(self):
        for response in ({"status": 1, "stderr": "private-response-marker"}, reply(jobs_page()),
                         reply(jobs_page(BUILD, total_count=2)), reply(jobs_page(BUILD, BUILD)),
                         reply(jobs_page(BUILD, dict(BUILD, id=73))), reply(jobs_page(SKIPPED_BUILD))):
            with self.subTest(response=response):
                self.assert_eligibility(response)

    def test_selects_exact_artifact_for_source_attempt(self):
        self.assert_selection([reply(page(ARTIFACT))], expected=101)

    def test_missing_duplicate_expired_old_attempt_or_unversioned_name_cannot_deploy(self):
        for name, pages in {
            "missing": [page()],
            "multiple pages": [page(ARTIFACT, total_count=2), page(REPLACEMENT, total_count=2)],
            "expired": [page(dict(ARTIFACT, expired=True))],
            "old attempt": [page(dict(ARTIFACT, name=f"quizmaker-backend-jar-123-1-{SHA}"))],
            "unversioned": [page(dict(ARTIFACT, name="quizmaker-backend-jar"))],
        }.items():
            with self.subTest(name=name):
                self.assert_selection([reply(*pages)])

    def test_same_name_cannot_override_wrong_run_repository_branch_or_sha(self):
        for field, value in {"id": 456, "repository_id": 55, "head_repository_id": 55,
                             "head_branch": "feature", "head_sha": "b" * 40}.items():
            with self.subTest(field=field):
                wrong = dict(ARTIFACT, workflow_run=dict(ARTIFACT["workflow_run"], **{field: value}))
                self.assert_selection([reply(page(wrong))])

    def test_malformed_artifact_id_or_inventory_cannot_deploy(self):
        for value in ("101", 0, True, 2**53):
            with self.subTest(value=value):
                self.assert_selection([reply(page(dict(ARTIFACT, id=value)))])
        for stdout in ("[]", "not json", '[{"artifacts":null}]'):
            with self.subTest(stdout=stdout):
                self.assert_selection([{"stdout": stdout}])

    def test_reported_total_must_match_the_artifacts_received_before_selection(self):
        for total_count in (2, 0):
            with self.subTest(total_count=total_count):
                self.assert_selection([reply(page(ARTIFACT, total_count=total_count))])

    def test_missing_or_invalid_reported_total_cannot_deploy(self):
        self.assert_selection([reply({"artifacts": [ARTIFACT]})])
        for count in (None, -1, "1", 1.0, True):
            with self.subTest(count=count):
                self.assert_selection([reply(dict(page(ARTIFACT), total_count=count))])

    def test_wrong_source_event_stops_before_contacting_github(self):
        for key, value in {"head_repository": {"id": 55}, "repository": {"id": 55},
                           "event": "pull_request", "head_branch": "main", "conclusion": "failure",
                           "status": "in_progress", "run_attempt": 0, "head_sha": "unverified"}.items():
            with self.subTest(key=key):
                event = copy.deepcopy(EVENT)
                event["workflow_run"][key] = value
                for operation in ("eligibility", "select"):
                    result, calls, outputs = self.invoke(operation, [], event=event)
                    self.assertEqual(1, result.returncode, result.stderr)
                    self.assertEqual([], calls)
                    self.assertEqual([], outputs)

    def test_manual_and_cancelled_runs_have_no_eligibility(self):
        for event_run in (dict(EVENT["workflow_run"], event="workflow_dispatch"),
                          dict(EVENT["workflow_run"], conclusion="cancelled")):
            result, calls, outputs = self.invoke("eligibility", [], event=dict(EVENT, workflow_run=event_run))
            self.assertEqual(1, result.returncode, result.stderr)
            self.assertEqual([], calls)
            self.assertEqual([], outputs)

    def test_cleanup_requests_only_consumed_id_then_repeat_is_a_no_op(self):
        inventory = reply(page(REPLACEMENT, total_count=2), page(ARTIFACT, total_count=2))
        self.assert_cleanup([inventory, DELETED], [LIST, DELETE], "deleted")
        self.assert_cleanup([reply(page(REPLACEMENT))], [LIST], "already absent")
        self.assert_cleanup([reply(page())], [LIST], "already absent")

    def test_same_name_replacement_after_download_survives_when_consumed_id_is_gone(self):
        self.assert_selection([reply(page(ARTIFACT))], expected=101)
        self.assert_cleanup([reply(page(REPLACEMENT))], [LIST], "already absent")

    def test_concurrent_removal_is_confirmed_by_reading_the_source_inventory(self):
        self.assert_cleanup([reply(page(ARTIFACT)), NOT_FOUND, reply(page(REPLACEMENT))],
                            [LIST, DELETE, LIST], "already absent")
        self.assert_cleanup([reply(page(ARTIFACT)), NOT_FOUND, reply(page(ARTIFACT, REPLACEMENT))],
                            [LIST, DELETE, LIST], "warning")

    def test_cleanup_cannot_confirm_absence_from_an_incomplete_inventory(self):
        self.assert_cleanup([reply(page(total_count=1))], [LIST], "warning")

    def test_delete_404_cannot_confirm_absence_from_an_incomplete_inventory(self):
        incomplete = reply(page(REPLACEMENT, total_count=2))
        self.assert_cleanup([reply(page(ARTIFACT)), NOT_FOUND, incomplete], [LIST, DELETE, LIST], "warning")

    def test_page_totals_must_agree_before_cleanup(self):
        inconsistent = reply(page(ARTIFACT, total_count=2), page(REPLACEMENT, total_count=3))
        self.assert_cleanup([inconsistent], [LIST], "warning")

    def test_duplicate_ids_stop_cleanup_even_when_the_unique_count_matches(self):
        repeated = reply(page(ARTIFACT, REPLACEMENT), page(REPLACEMENT, total_count=2))
        self.assert_cleanup([repeated], [LIST], "warning")

    def test_denied_or_uncertain_github_requests_do_not_broaden_cleanup(self):
        failure = {"status": 1, "stderr": "private-response-marker"}
        self.assert_selection([failure])
        self.assert_cleanup([failure], [LIST], "warning")
        for response in (failure, dict(failure, stdout="HTTP/2.0 403 Forbidden\n\n")):
            with self.subTest(response=response):
                self.assert_cleanup([reply(page(ARTIFACT, REPLACEMENT)), response], [LIST, DELETE], "warning")
        self.assert_cleanup([reply(page(ARTIFACT)), NOT_FOUND, failure], [LIST, DELETE, LIST], "warning")

    def test_uncertain_id_or_provenance_never_reaches_delete(self):
        self.assert_cleanup([], [], "warning", consumed="101,202")
        wrong = dict(ARTIFACT, name=f"quizmaker-backend-jar-123-1-{SHA}")
        self.assert_cleanup([reply(page(wrong, REPLACEMENT))], [LIST], "warning")
        repeated = reply(page(ARTIFACT, total_count=2), page(ARTIFACT, total_count=2))
        self.assert_cleanup([repeated], [LIST], "warning")

    def test_bundle_requires_a_completed_download_even_if_a_jar_is_present(self):
        command = deployment_shell_step("Prepare deployment bundle")
        with tempfile.TemporaryDirectory(prefix="quizmaker-deploy-bundle-") as directory:
            root = Path(directory)
            backend = root / "server" / "backend"
            (backend / "mysql-init").mkdir(parents=True)
            for name in ("docker-compose.yml", "Dockerfile", "application-prod.properties", "rollout_backend.py"):
                (backend / name).write_text("source revision " + name)
            self.assertFalse((backend / "release_storage.py").exists())
            workflow_checkout = HELPER.parents[2]
            runner = root / "runner"
            runner.mkdir()
            stage = subprocess.run(["bash", "-e", "-c", deployment_shell_step("Stage deployment tooling")],
                                   cwd=workflow_checkout, env={"PATH": os.defpath, "RUNNER_TEMP": str(runner)},
                                   capture_output=True, timeout=10)
            self.assertEqual(0, stage.returncode, stage.stderr)
            artifacts = root / "deployment-artifact"
            artifacts.mkdir()
            jar = artifacts / "QuizMaker-fixture.jar"
            jar.write_bytes(b"fixture jar payload")
            image_jar = root / "image-build" / jar.name
            staged_tools = runner / "backend-deploy-tools"
            bundled_guard = root / "deployment" / "verify_production_mysql.py"
            for outcome in ("skipped", "failure", "cancelled", "success"):
                with self.subTest(outcome=outcome):
                    result = subprocess.run(["bash", "-e", "-c", command], cwd=root, capture_output=True,
                                            env={"PATH": os.defpath, "DOWNLOAD_OUTCOME": outcome,
                                                 "RUNNER_TEMP": str(runner)}, timeout=10)
                    if outcome == "success":
                        self.assertEqual(0, result.returncode, result.stderr)
                        self.assertEqual(jar.read_bytes(), image_jar.read_bytes())
                        for name in ("verify_production_mysql.py", "rollout_backend.py", "release_storage.py",
                                     "read_active_backend_release.sh", "write_backend_environment.py"):
                            self.assertEqual((staged_tools / name).read_bytes(),
                                             (root / "deployment" / name).read_bytes())
                        for name, destination in (("docker-compose.yml", "deployment"), ("Dockerfile", "image-build"),
                                                  ("application-prod.properties", "image-build")):
                            self.assertEqual((backend / name).read_bytes(), (root / destination / name).read_bytes())
                    else:
                        self.assertEqual(1, result.returncode, result.stderr)
                        self.assertFalse(image_jar.exists())
                        self.assertFalse(bundled_guard.exists())

    def test_mysql_preflight_leaves_active_configuration_untouched(self):
        server_root = "/var/www/quizmaker-backend"
        deployment_id = "123-2"
        copy_step = deployment_step("Copy deployment bundle")
        target = copy_step.split("          target: ", 1)[1].splitlines()[0]
        target = target.replace("${{ github.run_id }}-${{ github.run_attempt }}", deployment_id)
        self.assertTrue(target.startswith(f"{server_root}/"))
        subdirectory = target.removeprefix(f"{server_root}/")
        self.assertTrue(subdirectory.strip("/"), "SCP would overwrite production configuration before preflight")
        rollout = deployment_step("Roll out CI-verified backend")
        script = textwrap.dedent(rollout.split("          script: |\n", 1)[1])
        script = script.split('build_image="quizmaker-backend:', 1)[0]
        script = re.sub(r"\$\{\{[^}]+}}", "fixture", script)
        script = script.replace(f"cd {server_root}", 'cd "$TEST_ROOT"')

        for decision in ("reject", "allow"):
            with self.subTest(decision=decision), tempfile.TemporaryDirectory() as directory:
                root = Path(directory) / "server"
                root.mkdir()
                live_compose = root / "docker-compose.yml"
                live_env = root / ".env"
                live_compose.write_bytes(b"original production Compose\n")
                live_env.write_bytes(b"COMPOSE_FILE=docker-compose.yml:cutover.yml\n")
                bundle = Path(directory) / "deployment"
                (bundle / "mysql-init").mkdir(parents=True)
                (bundle / "docker-compose.yml").write_bytes(b"new Compose\n")
                (bundle / "verify_production_mysql.py").write_text("""
import os
from pathlib import Path
import sys

current_env, candidate_env, candidate_compose = map(Path, sys.argv[1:])
assert current_env.read_bytes() == b'COMPOSE_FILE=docker-compose.yml:cutover.yml\\n'
assert Path('docker-compose.yml').read_bytes() == b'original production Compose\\n'
assert candidate_compose.read_bytes() == b'new Compose\\n'
assert candidate_env.read_text().startswith('BACKEND_IMAGE="quizmaker-backend:build-' + os.environ['RELEASE_SHA']
                                            + '-' + os.environ['DEPLOYMENT_ID'] + '"')
assert 'DB_USERNAME="isolated-fixture"' in candidate_env.read_text()
assert not any(name.startswith('QM_DEPLOY_') for name in os.environ)
if os.environ['GUARD_DECISION'] == 'reject':
    sys.exit('fixture MySQL preflight rejected the candidate')
with candidate_env.open('a') as stream:
    stream.write(current_env.read_text())
print('1' * 64, 'running')
""", encoding="utf-8")
                shutil.copy(HELPER.with_name("write_backend_environment.py"), bundle)
                shutil.copytree(bundle, root / subdirectory)

                result = subprocess.run(["bash", "-c", script], capture_output=True, text=True, timeout=10,
                                        env={"PATH": os.pathsep.join((str(Path(sys.executable).parent), os.defpath)),
                                             "TEST_ROOT": str(root), "DEPLOYMENT_ID": deployment_id,
                                             "RELEASE_SHA": SHA, "GUARD_DECISION": decision,
                                             "QM_DEPLOY_DB_USERNAME": "isolated-fixture"})
                if decision == "reject":
                    self.assertEqual(1, result.returncode, result.stderr)
                    self.assertIn("fixture MySQL preflight rejected the candidate", result.stderr)
                    self.assertEqual(b"original production Compose\n", live_compose.read_bytes())
                    self.assertEqual(b"COMPOSE_FILE=docker-compose.yml:cutover.yml\n", live_env.read_bytes())
                else:
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertEqual(b"original production Compose\n", live_compose.read_bytes())
                    self.assertEqual(b"COMPOSE_FILE=docker-compose.yml:cutover.yml\n", live_env.read_bytes())
                    self.assertIn("COMPOSE_FILE=docker-compose.yml:cutover.yml\n", live_env.read_text())
                self.assertNotIn("isolated-fixture", result.stdout + result.stderr)
                self.assertFalse(list(root.glob(".env.deploy.*")))
                self.assertFalse((root / subdirectory).exists())

    def test_private_values_use_only_the_non_debug_ssh_environment(self):
        step = deployment_step("Roll out CI-verified backend")
        environment, _ = step.split("\n        with:", 1)
        expected = set(re.findall(r"^          (?:([A-Z_0-9]+)): ", environment, re.MULTILINE))
        transported = step.split("          envs: >-\n", 1)[1].split("          debug: false", 1)[0]
        names = [name.strip() for name in transported.split(",")]
        self.assertEqual(len(set(names)), len(names))
        self.assertEqual(expected, set(names))
        self.assertIn("QM_DEPLOY_DB_PASSWORD", names)
        self.assertIn("          envs_format: 'set +x; export {NAME}={VALUE}'", step)
        script = step.split("          script: |\n", 1)[1]
        self.assertNotIn("${{", script)
        self.assertIn('write_backend_environment.py" "$candidate_env"', script)
        self.assertIn('for deployment_key in "${!QM_DEPLOY_@}"; do unset "$deployment_key"; done', script)

    def test_workflows_wire_the_verified_id_and_gate_cleanup_on_a_healthy_rollout(self):
        ci = (WORKFLOWS / "ci.yml").read_text(encoding="utf-8")
        deploy = (WORKFLOWS / "deploy-backend.yml").read_text(encoding="utf-8")
        self.assertIn("name: quizmaker-backend-jar-${{ github.run_id }}-${{ github.run_attempt }}-${{ github.sha }}", ci)
        self.assertIn("id: artifact-download\n        if: steps.source-artifact.outputs.artifact_id != ''", deploy)
        self.assertIn("artifact-ids: ${{ steps.source-artifact.outputs.artifact_id }}", deploy)
        self.assertIn("CONSUMED_ARTIFACT_ID: ${{ steps.source-artifact.outputs.artifact_id }}", deploy)
        self.assertIn("path: deployment-artifact\n", deploy)
        self.assertIn("merge-multiple: true", deploy)
        self.assertIn("run-id: ${{ github.event.workflow_run.id }}", deploy)
        self.assertIn("id: artifact-cleanup\n        if: success() && "
                      "steps.artifact-download.outcome == 'success' && steps.rollout.outcome == 'success'\n"
                      "        continue-on-error: true", deploy)
        steps = ['deploy_artifact.py" select', "Download CI-tested backend artifact",
                 "Prepare deployment bundle", "Roll out CI-verified backend", 'deploy_artifact.py" cleanup',
                 "Summarize backend artifact and rollout"]
        positions = [deploy.index(step) for step in steps]
        self.assertEqual(sorted(positions), positions)

    def test_only_a_verified_build_enters_the_production_job_and_concurrency_group(self):
        deploy = (WORKFLOWS / "deploy-backend.yml").read_text(encoding="utf-8")
        eligibility, rollout = deploy.split("\n  deploy-backend:\n")
        self.assertIn("    outputs:\n      decision: ${{ steps.source-build.outputs.decision }}", eligibility)
        self.assertIn("deploy_artifact.py eligibility", eligibility)
        self.assertIn("ref: ${{ github.workflow_sha }}", eligibility)
        self.assertNotIn("production-backend", eligibility)
        self.assertNotIn("actions: write", eligibility)
        self.assertNotIn("secrets.", eligibility)
        self.assertIn("    needs: release-eligibility\n"
                      "    if: needs.release-eligibility.outputs.decision == 'build-verified'", rollout)
        self.assertIn("    concurrency:\n      group: production-backend\n      cancel-in-progress: false", rollout)


if __name__ == "__main__":
    unittest.main()
