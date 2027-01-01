"""Offline contracts for the two upgrade paths and bounded diagnostics."""
from contextlib import contextmanager, nullcontext, redirect_stdout
import hashlib
import io
import json
import os
from pathlib import Path
import tempfile
from threading import Barrier
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import flyway_upgrade as gate
from flyway_release import verify
from deploy_artifact import SourceRun


class UpgradeFixtureTest(unittest.TestCase):
    def test_only_exact_reviewed_differences_are_allowed(self):
        clean = {"common", "fresh FK", "fresh mode"}
        installed = {"common", "installed FK", "installed mode", "old procedure"}
        delta = (clean - installed, installed - clean)
        gate.check_delta(clean | {"new table"}, installed | {"new table"}, delta)
        for changed in (installed - {"common"}, installed | {"extra"}, installed - {"old procedure"},
                        installed | {"fresh FK"}, installed ^ {"installed mode", "new mode"}):
            with self.assertRaises(gate.GateError):
                gate.check_delta(clean, changed, delta)

    def test_newer_baseline_replays_under_runtime_grants_and_checks_installed_digest(self):
        clean, installed = {"table", "original FK"}, {"table", "historical FK"}
        serving = installed | {"added in V239"}
        source = {"version": 239, "count": 235, "history": "a" * 64}
        baseline = {**source, "objects": gate.physical_digest(serving)}
        with patch.object(gate, "CLEAN_V238", gate.physical_digest(clean)), \
                patch.object(gate, "INSTALLED_V238", gate.physical_digest(installed)), \
                patch.object(gate, "installed_fixture") as ddl, \
                patch.object(gate, "flyway", return_value=SimpleNamespace(returncode=0)) as migrate, \
                patch.object(gate, "snapshot", return_value=baseline) as snapshot, \
                patch.object(gate, "object_rows", side_effect=[clean, installed, serving] * 2):
            rows, delta = gate.replay("fixture", {}, None, baseline, installed=True)
            ddl.assert_called_once()
            snapshot.assert_called_once_with("fixture")
            self.assertEqual(serving, rows)
            gate.check_delta(clean | {"added in V239"}, rows, delta)
            self.assertEqual({"admin": True}, migrate.call_args_list[0].kwargs)
            migrate.assert_called_with("fixture", None, {}, 239)
            with self.assertRaisesRegex(gate.GateError, "physical schema"):
                gate.replay("fixture", {}, None, {**baseline, "objects": "b" * 64}, installed=True)

    def test_control_uses_an_independent_container_with_the_candidate_database_name(self):
        with patch.object(gate, "database", return_value=nullcontext(("control-db", {}))), \
                patch.object(gate, "flyway", return_value=SimpleNamespace(returncode=0)) as migrate, \
                patch.object(gate, "object_rows", return_value={"view"}) as rows:
            self.assertEqual({"view"}, gate.clean_install("fixture", 239))
            migrate.assert_called_once_with("control-db", "fixture", {}, 239, admin=True)
            rows.assert_called_once_with("control-db", gate.DB)
        env = {"MYSQL_ROOT_PASSWORD": "fixture", "MYSQL_PASSWORD": "fixture"}
        self.assertEqual(gate.datasource(env, admin=True)["SPRING_DATASOURCE_URL"],
                         gate.datasource(env)["SPRING_DATASOURCE_URL"])

    def test_admin_visibility_cannot_mask_incomplete_runtime_inventory(self):
        rows = {"table", "routine"}
        with patch.object(gate, "snapshot", side_effect=gate.GateError("Object definition not visible")), \
                self.assertRaisesRegex(gate.GateError, "not visible"):
            gate.runtime_snapshot("db", rows)
        with patch.object(gate, "snapshot", return_value={"objects": gate.physical_digest({"table"})}), \
                self.assertRaisesRegex(gate.GateError, "observations differ"):
            gate.runtime_snapshot("db", rows)

    def test_check_after_both_launches_uses_the_cd_snapshot(self):
        rows = {"view", "routine"}
        schema = {"objects": gate.physical_digest(rows), "version": 239, "count": 235}
        with redirect_stdout(io.StringIO()), patch.object(gate, "fixture_sql"), patch.object(gate, "start"), \
                patch.object(gate, "object_rows", return_value=rows), \
                patch.object(gate, "read_mysql", return_value=["1"]), \
                patch.object(gate, "flyway", return_value=SimpleNamespace(returncode=0)), \
                patch.object(gate, "snapshot", side_effect=[schema, gate.GateError("invisible on restart")]), \
                self.assertRaisesRegex(gate.GateError, "invisible on restart"):
            gate.run_candidate("db", {}, None, 239, 235, rows, (set(), set()), {"variant": "installed"})

    def test_unavailable_history_keeps_bounded_flyway_diagnostics(self):
        result = SimpleNamespace(returncode=1, stdout="FlywayMigrateException V108__fixture.sql",
                                 stderr="Error Code : 1419\nprivate text")
        with patch.object(gate, "read_mysql", side_effect=gate.GateError("history unavailable")), \
                self.assertRaises(gate.UpgradeFailure) as caught:
            gate.check_flyway(result, db="fixture")
        fields = caught.exception.fields
        self.assertEqual(("flyway-migration", "108", "1419"),
                         (fields["category"], fields["version"], fields["mysql"]))
        self.assertNotIn("private text", str(caught.exception))

    def test_historical_ddl_is_limited_to_disposable_containers(self):
        with patch.object(gate, "admin_query") as query, self.assertRaises(gate.GateError):
            gate.installed_fixture("existing-mysql", Path("."))
        query.assert_not_called()
        with patch.object(gate, "docker") as docker, patch.object(gate, "objects", return_value="other"):
            for db in ("existing-mysql", "qm-upgrade-" + "a" * 20):
                with self.assertRaises(gate.GateError):
                    gate.restore_v238_ownership(db)
            docker.assert_not_called()


class ParallelUpgradeTest(unittest.TestCase):
    def exercise(self, *, fail=None):
        # Synchronization points would time out if either phase regressed to sequential execution.
        bootstrap = Barrier(3, timeout=5)
        startup = Barrier(2, timeout=5)
        closed, launches, variants = [], [], {}
        status = {}
        rows = {"table"}
        schema = {"objects": gate.physical_digest(rows), "version": 239, "count": 235, "history": "a" * 64}

        @contextmanager
        def database():
            db = object()
            try:
                bootstrap.wait()
                yield db, {}
            finally:
                closed.append(db)

        def replay(db, env, fixture, source, *, installed):
            variants[db] = "installed" if installed else "clean"
            if fail == "bootstrap" and installed:
                raise gate.GateError("bootstrap rejected")
            return rows, (set(), set())

        def start(db, env, fixture):
            variant = variants[db]
            if variant not in launches:
                startup.wait()
            launches.append(variant)
            if fail == variant:
                raise gate.GateError("startup rejected")

        with redirect_stdout(io.StringIO()), patch.object(gate, "database", database), \
                patch.object(gate, "replay", replay), patch.object(gate, "start", start), \
                patch.object(gate, "fixture_sql"), patch.object(gate, "object_rows", return_value=rows), \
                patch.object(gate, "read_mysql", return_value=["1"]), patch.object(gate, "snapshot", return_value=schema), \
                patch.object(gate, "flyway", return_value=SimpleNamespace(returncode=0)):
            if fail:
                with self.assertRaisesRegex(gate.GateError, "rejected"):
                    gate.upgrade(None, gate.INITIAL, 239, 235, status)
            else:
                self.assertEqual(schema, gate.upgrade(None, gate.INITIAL, 239, 235, status))
        self.assertEqual(3, len(set(closed)))
        return launches, status

    def test_parallel_bootstrap_and_launch_only_restart_installed_schema(self):
        launches, _ = self.exercise()
        self.assertCountEqual(["clean", "installed", "installed"], launches)

    def test_bootstrap_failure_prevents_launch_and_cleans_all_databases(self):
        launches, status = self.exercise(fail="bootstrap")
        self.assertEqual([], launches)
        self.assertEqual({"variant": "installed", "stage": "bootstrap"}, status)

    def test_sibling_progress_cannot_overwrite_failure_diagnostics(self):
        for variant in ("clean", "installed"):
            with self.subTest(variant=variant):
                _, status = self.exercise(fail=variant)
                self.assertEqual({"variant": variant, "stage": "startup"}, status)

    def test_parallel_historical_cases_must_all_agree(self):
        ready = Barrier(3, timeout=5)

        def historical(fixture, version, table):
            ready.wait()
            return "changed" if version == 236 else "unchanged"

        with patch.object(gate, "historical_upgrade", historical), self.assertRaisesRegex(gate.GateError, "views"):
            gate.regressions(None)


class FailureReportTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        (self.root / "target").mkdir()
        self.jar = self.root / "target/QuizMaker-test.jar"
        self.jar.write_bytes(b"packaged application")
        (self.root / "server/backend").mkdir(parents=True)
        (self.root / "server/backend/application-prod.properties").touch()
        self.args = SimpleNamespace(output=self.root / "flyway-upgrade.json",
                                    baseline=self.root / "serving.json", regressions=False)
        self.args.baseline.write_text(json.dumps(gate.INITIAL))
        self.source = SourceRun("example/project", 1, 8, 2, "b" * 40)
        self.env = {"GITHUB_SHA": self.source.sha, "GITHUB_RUN_ID": "8", "GITHUB_RUN_ATTEMPT": "2"}

    def rejected(self, error):
        output = io.StringIO()
        with patch.object(gate, "ROOT", self.root), patch.dict(os.environ, self.env), \
                patch.object(gate, "prepare", return_value=(239, 235)), \
                patch.object(gate, "upgrade", side_effect=error), redirect_stdout(output), \
                self.assertRaises(gate.GateError):
            gate.run_check(self.args)
        self.assertFalse(self.args.output.exists())
        failure = self.root / "flyway-upgrade-failed.json"
        self.assertLessEqual(failure.stat().st_size, 4096)
        self.assertEqual(output.getvalue(), failure.read_text())
        self.assertNotIn("private text", output.getvalue())
        report = json.loads(output.getvalue())
        self.assertFalse(report["ready"])
        self.assertNotIn("final", report)
        with self.assertRaises(gate.GateError):
            verify(report, self.source, gate.INITIAL["release"], self.jar)
        return report

    def test_migration_failure_is_diagnostic_only(self):
        def reject(fixture, baseline, version, count, progress):
            progress.update(stage="startup", variant="installed")
            raise gate.UpgradeFailure("FlywayMigrateException V238__old.sql Error Code : 1419\n"
                                      + "private text" * 2000, ["239"])

        report = self.rejected(reject)
        self.assertEqual(gate.INITIAL, report["baseline"])
        self.assertEqual(hashlib.sha256(self.jar.read_bytes()).hexdigest(), report["jar"])
        self.assertEqual(("startup", "installed", "flyway-migration", "239", "1419"),
                         tuple(report[key] for key in ("stage", "variant", "category", "version", "mysql")))
        self.assertTrue(report["failed_history"])
        self.assertGreaterEqual(report["seconds"], 0)

    def test_parallel_fixture_reports_the_failed_migration_separately_from_the_case(self):
        self.args.regressions = True
        historical = gate.historical_upgrade
        ready = Barrier(3, timeout=5)

        def exercise(fixture, version, table):
            ready.wait()
            if version == 236:
                return historical(fixture, version, table)
            return "same view"

        result = SimpleNamespace(returncode=1, stdout="private text" * 2000,
                                 stderr="FlywayMigrateException V108__fixture.sql\nError Code : 1419")
        with patch.object(gate, "historical_upgrade", exercise), \
                patch.object(gate, "database", return_value=nullcontext(("db", {}))), \
                patch.object(gate, "view_probe", return_value="same view"), \
                patch.object(gate, "flyway", return_value=result) as migrate, \
                patch.object(gate, "read_mysql", return_value=["108"]):
            report = self.rejected(AssertionError("candidate must not start"))
        self.assertEqual(235, migrate.call_args.args[3])
        self.assertEqual(("regressions", "V236", "flyway-migration", "108", "1419"),
                         tuple(report.get(key) for key in ("stage", "scenario", "category", "version", "mysql")))
        self.assertTrue(report["failed_history"])
        self.assertEqual("possible", report["partial_ddl"])

    def test_unexpected_trigger_error_retains_its_own_code_and_line(self):
        result = SimpleNamespace(returncode=1, stdout="FlywayMigrateException V222__example.sql",
                                 stderr="Line : 1\nError Code : 1061")
        (self.root / "migrations").mkdir()
        (self.root / "migrations/V222__example.sql").write_text("CREATE TRIGGER example")
        with patch.object(gate, "database", return_value=nullcontext(("db", {}))), \
                patch.object(gate, "view_probe"), patch.object(gate, "read_mysql", return_value=["222"]), \
                patch.object(gate, "flyway", side_effect=[SimpleNamespace(returncode=0), result]), \
                self.assertRaises(gate.UpgradeFailure) as caught:
            gate.historical_upgrade(self.root, 222, "table")
        fields = caught.exception.fields
        self.assertEqual(("222", "1061", 1), (fields["version"], fields["mysql"], fields["line"]))

    def test_no_raw_exception_or_unverified_baseline_is_published(self):
        self.args.baseline.write_text(json.dumps({**gate.INITIAL, "other": "private text"}))
        invalid = self.rejected(gate.GateError("private text"))
        self.assertNotIn("baseline", invalid)
        self.assertEqual("input", invalid["stage"])
        self.args.baseline.write_text(json.dumps(gate.INITIAL))
        self.assertEqual("verification", self.rejected(gate.GateError("private text"))["category"])
