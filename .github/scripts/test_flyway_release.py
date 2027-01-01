"""Offline tests for the evidence boundary and Actions wiring."""
import copy
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from deploy_artifact import SourceRun
import flyway_release as release
import flyway_schema as schema
from flyway_schema import GateError, INITIAL, PROFILE


ROOT = Path(__file__).resolve().parents[2]
RUN = {"path": ".github/workflows/deploy-backend.yml", "id": 9, "run_attempt": 2,
       "status": "completed", "head_branch": "master", "event": "workflow_run",
       "conclusion": "success", "updated_at": "2026-12-31T23:10:30Z"}
JOB = {"name": "deploy-backend", "run_id": 9, "run_attempt": 2,
       "steps": [{"name": "Roll out CI-verified backend", "conclusion": "success"}]}
SHA = "d" * 40


def archive(payload):
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w") as z:
        z.writestr("serving.json", json.dumps(payload))
    data = stream.getvalue()
    item = {"id": 11, "name": "flyway-serving-9-2", "size_in_bytes": len(data),
            "expired": False, "workflow_run": {"id": 9},
            "digest": "sha256:" + hashlib.sha256(data).hexdigest()}
    return {"total_count": 1, "artifacts": [item]}, data


class ServingReleaseTest(unittest.TestCase):
    def test_skipped_failed_and_superseded_runs_do_not_replace_actual_release(self):
        newest = {**RUN, "updated_at": "2027-01-01T00:00:00Z"}
        inventory = {"workflow_runs": [RUN, {**newest, "conclusion": "skipped"},
                                       {**newest, "id": 10}, {**newest, "id": 11, "conclusion": "failure"}]}
        jobs = [{"total_count": 1, "jobs": [{**JOB, "run_id": n, "steps": [
            {"name": "Roll out CI-verified backend", "conclusion": result}]}]}
            for n, result in [(10, "skipped"), (11, "failure")]]
        with patch.object(release, "api", side_effect=[
                inventory, *jobs, {"total_count": 1, "jobs": [JOB]}, *archive(INITIAL)]) as api:
            self.assertEqual(INITIAL, release.last_serving())
            self.assertIn("runs/9/attempts/2/jobs", api.call_args_list[3].args[0])

    def test_seed_is_bound_to_one_verified_attempt(self):
        with patch.object(release, "api") as api:
            self.assertEqual(INITIAL, release.serving_report(*release.SEED))
            api.assert_not_called()

    def test_missing_expired_wrong_attempt_oversized_or_corrupt_report_never_uses_seed(self):
        for field, value in (("expired", True), ("workflow_run", {"id": 8}), ("size_in_bytes", 4097),
                             ("name", "flyway-serving-9-1"), ("digest", "sha256:" + "0" * 64)):
            page, data = archive(INITIAL)
            page["artifacts"][0][field] = value
            with self.subTest(field=field), patch.object(release, "api", side_effect=[page, data]):
                with self.assertRaises(GateError):
                    release.serving_report(9, 2)
        with patch.object(release, "api", return_value={"total_count": 0, "artifacts": []}):
            with self.assertRaises(GateError):
                release.serving_report(9, 2)

    def test_unknown_baseline_and_untrusted_workflow_block(self):
        for runs in ([], [{**RUN, "path": ".github/workflows/ci.yml"}]):
            with patch.object(release, "api", return_value={"workflow_runs": runs}):
                with self.assertRaises(GateError):
                    release.last_serving()


class CandidateTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.jar = Path(folder.name) / "sample.jar"
        self.jar.write_bytes(b"synthetic release")
        self.source = SourceRun("org/repo", 1, 5, 2, SHA)
        self.report = {"format": 1, "ready": True, "profile": PROFILE, "baseline": INITIAL, "run": 5,
                       "attempt": 2, "release": SHA, "jar": hashlib.sha256(self.jar.read_bytes()).hexdigest(),
                       "final": {"version": 239, "history": "b" * 64, "count": 235}}

    def verify(self, **overrides):
        return release.verify({**self.report, **overrides}, self.source, INITIAL["release"], self.jar)

    def test_compatible_and_unchanged_schema_are_eligible(self):
        for final in (self.report["final"], INITIAL["schema"]):
            self.assertEqual({"release": SHA, "schema": final}, self.verify(final=final))
            schema.verify_stage(self.report, SHA, INITIAL["release"], INITIAL["schema"])
        schema.verify_stage(self.report, SHA, INITIAL["release"], self.report["final"], after=True)

    def test_wrong_attempt_digest_or_failed_checks_block_before_rollout(self):
        for field, bad in [("run", 6), ("attempt", 1), ("release", "e" * 40), ("ready", False),
                           ("profile", {**PROFILE, "log_bin": False}), ("format", 0),
                           ("baseline", {**INITIAL, "release": "0" * 40}),
                           ("final", {**INITIAL["schema"], "history": "a" * 64})]:
            with self.subTest(field=field), self.assertRaises(GateError):
                self.verify(**{field: bad})
        self.jar.write_bytes(b"other build")
        with self.assertRaisesRegex(GateError, "digest"):
            self.verify()

    def test_incorrect_live_history_even_at_same_version_refuses_start(self):
        observed = {**INITIAL["schema"], "history": "a" * 64}
        with self.assertRaises(GateError):
            schema.verify_stage(self.report, SHA, INITIAL["release"], observed)
        with self.assertRaises(GateError):
            schema.verify_stage(self.report, SHA, SHA, INITIAL["schema"])
        with self.assertRaises(GateError):
            schema.verify_stage(self.report, SHA, INITIAL["release"], INITIAL["schema"], after=True)


class EnvironmentTest(unittest.TestCase):
    def test_unknown_or_failed_history_is_never_repaired(self):
        row = "1\t1\tSQL\tV1__first.sql\tfirst\t11\t1"
        self.assertEqual(1, schema.fingerprint([row], installed=False)["version"])
        for rows in ([], [row[:-1] + "0"], [row, row], [row.replace("SQL", "DELETE")],
                     [row, "2\t1\tSQL\tV1__first.sql\tfirst\t12\t1"]):
            with self.assertRaises(GateError):
                schema.fingerprint(rows, installed=False)
        with self.assertRaises(GateError):
            schema.fingerprint([row], installed=True)

    def test_identity_and_grants_are_checked_separately_from_binary_logging(self):
        settings = f"8.4.13\t1\t0\tutf8mb4_unicode_ci\t{schema.SQL_MODE}\tNONE\t1"
        grants = ["GRANT USAGE ON *.* TO u@%", "GRANT ALL PRIVILEGES ON `quizmakerdb`.* TO u@%"]
        with patch.object(schema, "read_mysql", return_value=[settings, *grants]):
            self.assertEqual(PROFILE, schema.profile("fixture"))
        for invalid in ([settings, grants[0]], [settings, *grants, "GRANT SUPER ON *.* TO u@%"],
                        [settings, grants[0], grants[1] + " WITH GRANT OPTION"],
                        [settings.replace("1\t0", "0\t0"), *grants], [settings.replace("1\t0", "1\t1"), *grants]):
            with patch.object(schema, "read_mysql", return_value=invalid), self.assertRaises(GateError):
                schema.profile("fixture")

    def test_changed_candidate_migration_identity_or_target_blocked(self):
        env = ["MYSQL_USER=fixture", "MYSQL_PASSWORD=synthetic"]
        compose = {"services": {"quizmaker-backend": {"environment": {
            "SPRING_DATASOURCE_URL": "jdbc:mysql://mysql:3306/quizmakerdb?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
            "SPRING_DATASOURCE_USERNAME": "fixture", "SPRING_DATASOURCE_PASSWORD": "synthetic"}}}}
        schema.check_datasource(compose, env)
        for key in ("SPRING_DATASOURCE_USERNAME", "SPRING_DATASOURCE_PASSWORD", "SPRING_DATASOURCE_URL",
                    "SPRING_FLYWAY_USER", "SPRING_APPLICATION_JSON"):
            candidate = copy.deepcopy(compose)
            candidate["services"]["quizmaker-backend"]["environment"][key] = "different"
            with self.assertRaises(GateError):
                schema.check_datasource(candidate, env)

    def test_bounded_diagnosis_uses_terminal_error_not_warning(self):
        logs = "Error Code : 1287\nFlywayMigrateException V238__test.sql\nError Code : 1419\nprivate text"
        self.assertEqual("flyway-migration version=238 mysql=1419", schema.diagnosis(logs))
        self.assertIn("flyway-validation", schema.diagnosis("FlywayValidateException"))
        self.assertIn("hibernate", schema.diagnosis("SchemaManagementException"))


class WorkflowTest(unittest.TestCase):
    def test_required_build_always_checks_packaged_jar_before_single_upload(self):
        ci = (ROOT / ".github/workflows/ci.yml").read_text()
        step = ci.split("      - name: Verify packaged Flyway upgrade and readiness", 1)[1].split("      - name:", 1)[0]
        self.assertNotIn("if:", step)
        self.assertNotIn("continue-on-error", step)
        self.assertIn("--regressions", step)
        self.assertIn("--baseline", step)
        self.assertIn("target/flyway-upgrade.json", ci)
        self.assertEqual(1, ci.count("target/QuizMaker-*.jar"))
        self.assertNotIn("target/site/jacoco/**", ci)
        self.assertLess(ci.index("Verify packaged Flyway"), ci.index("Upload tested backend artifact"))
        self.assertLess(ci.index("Verify backend offline release gate"), ci.index("Verify packaged Flyway"))

    def test_cd_stages_trusted_scripts_and_publishes_report_only_after_rollout(self):
        deploy = (ROOT / ".github/workflows/deploy-backend.yml").read_text()
        self.assertLess(deploy.index(".github/scripts/flyway_release.py"), deploy.index("Checkout the CI-verified commit"))
        self.assertLess(deploy.index('flyway_release.py" bind'), deploy.index("Build CI-tested release image"))
        self.assertIn("Record verified serving release\n        if: steps.rollout.outcome == 'success'", deploy)
        self.assertIn("path: serving.json", deploy)
        self.assertLess(deploy.index("Roll out CI-verified backend"), deploy.index("Record verified serving release"))
