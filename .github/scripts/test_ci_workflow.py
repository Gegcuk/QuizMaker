"""Protect the CI and deployment conditions that GitHub Actions evaluates."""

import ast
from pathlib import Path
import re
import subprocess
import textwrap
import unittest

from verify_production_mysql import MYSQL_IMAGE


WORKFLOWS = Path(__file__).resolve().parents[1] / "workflows"
ROOT = WORKFLOWS.parent.parent


def block(workflow, heading):
    """Read a named, indented workflow block through its next sibling."""
    indent = len(heading) - len(heading.lstrip())
    lines = workflow.splitlines()
    start = lines.index(heading) + 1
    end = next((index for index in range(start, len(lines))
                if lines[index].strip() and not lines[index].startswith(" " * (indent + 1))), len(lines))
    return "\n".join(lines[start:end])


def value(section, key, indent):
    """Read a scalar, including a folded expression, at an exact YAML indentation."""
    match = re.search(rf"^ {{{indent}}}{re.escape(key)}: (.+)$", section, re.MULTILINE)
    if not match:
        raise ValueError(f"Missing workflow field {key}")
    scalar = match[1]
    if scalar == ">-":
        scalar = block(section, match[0])
    return " ".join(scalar.strip().removeprefix("${{").removesuffix("}}").split())


class CiWorkflowContractTest(unittest.TestCase):
    def setUp(self):
        self.ci = (WORKFLOWS / "ci.yml").read_text(encoding="utf-8")
        self.deploy = (WORKFLOWS / "deploy-backend.yml").read_text(encoding="utf-8")

    def test_branch_pushes_and_pull_requests_run_the_classifier_and_manual_runs_bypass_it(self):
        triggers = block(self.ci, "on:")
        for event in ("push", "pull_request"):
            with self.subTest(event=event):
                self.assertEqual("[ master, main ]", value(block(triggers, f"  {event}:"), "branches", 4))
        self.assertIn("  workflow_dispatch:\n", triggers)
        classifier = block(self.ci, "  classify-changes:")
        self.assertEqual("github.event_name == 'pull_request' || github.event_name == 'push'",
                         value(classifier, "if", 4))

    def test_detector_uses_the_event_endpoints_and_full_git_history(self):
        classifier = block(self.ci, "  classify-changes:")
        checkout = block(classifier, "      - uses: actions/checkout@v4")
        self.assertEqual("0", value(checkout, "fetch-depth", 10))
        detector = block(classifier, "      - name: Detect documentation-only change")
        self.assertEqual("changes", value(detector, "id", 8))
        self.assertEqual("true", value(detector, "continue-on-error", 8))
        self.assertEqual("bash", value(detector, "shell", 8))
        self.assertEqual("github.event_name", value(detector, "EVENT_NAME", 10))
        self.assertEqual("github.event.pull_request.base.sha || github.event.before", value(detector, "BASE_SHA", 10))
        self.assertEqual("github.event.pull_request.head.sha || github.event.after", value(detector, "HEAD_SHA", 10))
        self.assertEqual('python3 -B .github/scripts/pr_docs_only.py "$EVENT_NAME" "$BASE_SHA" "$HEAD_SHA" '
                         '| tee -a "$GITHUB_OUTPUT"', value(detector, "run", 8))

    def test_only_successful_documentation_classification_skips_the_required_build(self):
        classifier = block(self.ci, "  classify-changes:")
        self.assertEqual("steps.confirm-docs-only.outputs.docs_only", value(classifier, "docs_only", 6))
        marker = block(classifier, "      - name: Confirm documentation-only change")
        self.assertEqual("confirm-docs-only", value(marker, "id", 8))
        self.assertEqual("steps.changes.outcome == 'success' && steps.changes.outputs.docs_only == 'true'",
                         value(marker, "if", 8))
        self.assertIn('echo \'docs_only=true\' >> "$GITHUB_OUTPUT"', marker)

        build = block(self.ci, "  build-and-test:")
        self.assertEqual("classify-changes", value(build, "needs", 4))
        self.assertEqual("!cancelled() && (needs.classify-changes.result != 'success' || "
                         "needs.classify-changes.outputs.docs_only != 'true')", value(build, "if", 4))

    def test_timings_are_available_on_ordinary_and_failed_verifications_without_a_new_artifact(self):
        summary = block(self.ci, "      - name: Publish test timing summary")
        self.assertEqual("always() && !cancelled()", value(summary, "if", 8))
        self.assertEqual("true", value(summary, "continue-on-error", 8))
        self.assertIn('"${RUNNER_TEMP}/quizmaker-verify.log" >> "$GITHUB_STEP_SUMMARY"', summary)
        self.assertNotIn("upload-artifact", summary)

    def test_flyway_command_always_checks_the_jar_and_defaults_to_extended_coverage(self):
        classifier = block(self.ci, "  classify-changes:")
        self.assertEqual("steps.changes.outcome != 'success' || steps.changes.outputs.flyway_regressions != 'false'",
                         value(classifier, "flyway_regressions", 6))
        step = block(self.ci, "      - name: Verify packaged Flyway upgrade and readiness")
        self.assertEqual("needs.classify-changes.result != 'success' || "
                         "needs.classify-changes.outputs.flyway_regressions != 'false'",
                         value(step, "FLYWAY_REGRESSIONS", 10))
        script = textwrap.dedent(block(step, "        run: |"))
        stubs = """
        docker() { return 0; }
        python3() { printf '%s\\n' "$@"; }
        """
        for mode in ("false", "true", "", "invalid"):
            with self.subTest(mode=mode):
                result = subprocess.run(["bash", "-c", stubs + script], check=True, text=True,
                                        capture_output=True, env={"FLYWAY_REGRESSIONS": mode, "RUNNER_TEMP": "/ci tmp"})
                expected = ["-B", "tools/testing/flyway_upgrade.py", "--baseline", "/ci tmp/serving.json"]
                if mode != "false":
                    expected.append("--regressions")
                self.assertEqual(expected, result.stdout.splitlines())

    def test_only_master_push_builds_upload_an_artifact_and_successful_ones_can_seek_release(self):
        build = block(self.ci, "  build-and-test:")
        upload = block(build, "      - name: Upload tested backend artifact")
        self.assertEqual("github.event_name == 'push' && github.ref == 'refs/heads/master'", value(upload, "if", 8))
        eligibility = block(self.deploy, "  release-eligibility:")
        self.assertEqual("github.event.workflow_run.conclusion == 'success' && "
                         "github.event.workflow_run.event == 'push' && github.event.workflow_run.head_branch == 'master'",
                         value(eligibility, "if", 4))

    def test_production_rollouts_queue_multiple_candidates_without_interrupting_the_active_one(self):
        deploy = block(self.deploy, "  deploy-backend:")
        concurrency = block(deploy, "    concurrency:")
        self.assertEqual("production-backend", value(concurrency, "group", 6))
        self.assertEqual("false", value(concurrency, "cancel-in-progress", 6))
        self.assertEqual("max", value(concurrency, "queue", 6))

    def test_automatic_release_storage_handling_has_no_docker_image_deletion(self):
        rollout = block(self.deploy, "      - name: Roll out CI-verified backend")
        self.assertIn('python3 -B "$deployment_bundle/rollout_backend.py"', rollout)
        self.assertNotRegex(rollout, r"docker\s+(?:(?:image|system)\s+(?:prune|rm)|rmi)\b")

    def test_mysql_pin_matches_compose_ci_and_local_verification(self):
        self.assertRegex(MYSQL_IMAGE, r"^mysql:8\.4\.13@sha256:[a-f0-9]{64}$")
        for path in ("server/backend/docker-compose.yml", "server/local/compose.yaml"):
            with self.subTest(path=path):
                mysql = block((ROOT / path).read_text(encoding="utf-8"), "  mysql:")
                self.assertEqual(MYSQL_IMAGE, value(mysql, "image", 4))
        build = block(self.ci, "  build-and-test:")
        self.assertEqual(MYSQL_IMAGE, value(block(build, "      mysql:"), "image", 8))
        launcher = ast.parse((ROOT / "tools/testing/context_benchmark.py").read_text(encoding="utf-8"))
        pin, = [node.value for node in launcher.body if isinstance(node, ast.Assign)
                and any(isinstance(target, ast.Name) and target.id == "MYSQL_IMAGE" for target in node.targets)]
        self.assertEqual(MYSQL_IMAGE, ast.literal_eval(pin))

    def test_mysql_workers_use_the_ci_service_image_id(self):
        prepare = block(self.ci, "      - name: Prepare isolated context databases")
        self.assertEqual("job.services.mysql.id", value(prepare, "MYSQL_SERVICE_CONTAINER", 10))
        run = block(prepare, "        run: |")
        self.assertIn('docker inspect --type container --format \'{{.Image}}\' "$MYSQL_SERVICE_CONTAINER"', run)
        self.assertIn('--image "$mysql_image"', run)

    def test_hybrid_storage_is_opt_in_and_only_for_isolated_mysql_workers(self):
        selector = block(self.ci, "      context_mysql_storage:")
        self.assertEqual("'disk'", value(selector, "default", 8))
        self.assertEqual("['disk', 'hybrid']", value(selector, "options", 8))
        prepare = block(self.ci, "      - name: Prepare isolated context databases")
        self.assertEqual("env.CONTEXT_TEST_WORKERS != '0'", value(prepare, "if", 8))
        self.assertEqual("inputs.context_mysql_storage || vars.CONTEXT_MYSQL_STORAGE || 'disk'",
                         value(prepare, "CONTEXT_MYSQL_STORAGE", 10))
        self.assertIn('--mysql-storage "$CONTEXT_MYSQL_STORAGE"', block(prepare, "        run: |"))
        upgrade = block(self.ci, "      - name: Verify packaged Flyway upgrade and readiness")
        self.assertNotIn("MYSQL_STORAGE", upgrade)
        self.assertNotIn("--mysql-storage", upgrade)

    def test_log_sync_profile_is_confined_to_the_disposable_context_worker_step(self):
        selector = block(self.ci, "      context_mysql_writes:")
        self.assertEqual("disposable", value(selector, "default", 8).strip("'"))
        self.assertIn("['durable', 'disposable']", selector)
        prepare = block(self.ci, "      - name: Prepare isolated context databases")
        self.assertEqual("inputs.context_mysql_writes || vars.CONTEXT_MYSQL_WRITES || 'disposable'",
                         value(prepare, "CONTEXT_MYSQL_WRITES", 10))
        self.assertIn('--mysql-writes "$CONTEXT_MYSQL_WRITES"', block(prepare, "        run: |"))
        self.assertNotIn("CONTEXT_MYSQL_WRITES", self.ci.replace(prepare, ""))
        self.assertNotIn("--sync-binlog", self.ci)
        self.assertNotIn("--innodb-flush-log-at-trx-commit", self.ci)

    def test_mysql_preflight_runs_before_replacing_compose_and_environment(self):
        rollout = block(self.deploy, "      - name: Roll out CI-verified backend")
        script = block(rollout, "          script: |")
        guard = 'mysql_target=$(python3 -B "$deployment_bundle/verify_production_mysql.py"'
        candidate = 'python3 -B "$deployment_bundle/rollout_backend.py" "$candidate_env" "$mysql_container"'
        self.assertIn('.env "$candidate_env" "$deployment_bundle/docker-compose.yml")', script)
        self.assertLess(script.index(guard), script.index(candidate))
        self.assertLess(script.index('if [ "$mysql_status" != running ]'), script.index(candidate))
        self.assertNotIn('mv -- "$candidate_env" .env', script)
        self.assertNotIn('docker start "$mysql_container"', script)
        self.assertNotIn("up -d mysql", script)
        self.assertLess(self.deploy.index("      - name: Stage deployment tooling"),
                        self.deploy.index("      - name: Checkout the CI-verified commit"))
        bundle = block(self.deploy, "      - name: Prepare deployment bundle")
        self.assertIn('"$tools"/verify_production_mysql.py deployment/', bundle)

    def test_build_and_load_use_the_same_unique_reference_from_the_cd_attempt(self):
        build = block(self.deploy, "      - name: Build CI-tested release image")
        rollout = block(self.deploy, "      - name: Roll out CI-verified backend")
        tag = 'build_image="quizmaker-backend:build-${RELEASE_SHA}-${DEPLOYMENT_ID}"'
        self.assertEqual("github.run_id }}-${{ github.run_attempt", value(build, "DEPLOYMENT_ID", 10))
        self.assertEqual(value(build, "DEPLOYMENT_ID", 10), value(rollout, "DEPLOYMENT_ID", 10))
        self.assertIn(tag, build)
        self.assertIn('--tag "$build_image" image-build', build)
        self.assertIn('docker save --output deployment/quizmaker-backend.tar "$build_image"', build)
        self.assertIn(tag, rollout)
        self.assertLess(rollout.index('docker image ls --quiet --no-trunc "$build_image"'), rollout.index("docker load"))

    def test_running_release_is_checked_inside_the_lock_before_any_release_side_effect(self):
        deploy = block(self.deploy, "  deploy-backend:")
        checkout = block(deploy, "      - name: Checkout release guard and Git history")
        self.assertEqual("github.workflow_sha", value(checkout, "ref", 10))
        self.assertEqual("0", value(checkout, "fetch-depth", 10))
        active = block(deploy, "      - name: Read active backend release")
        self.assertEqual("active-release", value(active, "id", 8))
        self.assertEqual(".github/scripts/read_active_backend_release.sh", value(active, "script_path", 10))
        self.assertEqual("true", value(active, "capture_stdout", 10))
        order = block(deploy, "      - name: Verify deployment order")
        self.assertEqual("release-order", value(order, "id", 8))
        self.assertEqual("steps.active-release.outputs.stdout", value(order, "ACTIVE_RELEASE_OBSERVATION", 10))
        self.assertEqual("python3 -B .github/scripts/deploy_artifact.py order", value(order, "run", 8))

        for name in ("Checkout the CI-verified commit", "Verify source CI artifact", "Prepare deployment bundle",
                     "Build CI-tested release image", "Copy deployment bundle", "Roll out CI-verified backend"):
            with self.subTest(step=name):
                heading = f"      - name: {name}"
                self.assertGreater(deploy.index(heading), deploy.index("      - name: Verify deployment order"))
                self.assertEqual("steps.release-order.outputs.decision == 'deploy'", value(block(deploy, heading), "if", 8))
        self.assertIn('--label "org.opencontainers.image.revision=${RELEASE_SHA}"',
                      block(deploy, "      - name: Build CI-tested release image"))


if __name__ == "__main__":
    unittest.main()
