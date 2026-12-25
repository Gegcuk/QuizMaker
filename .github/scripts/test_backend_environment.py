"""Exercise the private Compose dotenv writer without a GitHub or Docker dependency."""

import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest


WRITER = Path(__file__).with_name("write_backend_environment.py")
SHA = "a" * 40
DEPLOYMENT = "123-2"
VALUE = 'fixture with $PREFIX \'quotes\' "double quotes" \\ and\na second line'


class BackendEnvironmentTest(unittest.TestCase):
    def run_writer(self, path, **environment):
        return subprocess.run([sys.executable, "-B", WRITER, path],
                              env={"RELEASE_SHA": SHA, "DEPLOYMENT_ID": DEPLOYMENT, "QM_DEPLOY_DB_PASSWORD": VALUE,
                                   "UNRELATED_TOKEN": "other-fixture-value", **environment},
                              capture_output=True, text=True, timeout=10)

    def test_writes_only_scoped_settings_as_literal_compose_values(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "candidate.env"
            path.write_text("ignored-previous-bytes\n")
            path.chmod(0o644)
            result = self.run_writer(path, QM_DEPLOY_OPTIONAL="")
            self.assertEqual(0, result.returncode)
            self.assertEqual("", result.stdout + result.stderr)
            self.assertEqual(0o600, stat.S_IMODE(path.stat().st_mode))
            values = dict(line.split("=", 1) for line in path.read_text().splitlines())
            self.assertEqual({"BACKEND_IMAGE": f"quizmaker-backend:build-{SHA}-{DEPLOYMENT}",
                              "DB_PASSWORD": VALUE.replace("$", "$$"), "OPTIONAL": ""},
                             {key: json.loads(value) for key, value in values.items()})

    def test_validation_and_path_failure_leave_no_setting_values_in_diagnostics(self):
        with tempfile.TemporaryDirectory() as directory:
            original = Path(directory) / "original"
            original.write_text("must remain intact")
            link = Path(directory) / "link"
            os.symlink(original, link)
            for path, overrides in ((link, {}), (original, {"RELEASE_SHA": "invalid"}),
                                    (original, {"DEPLOYMENT_ID": "invalid"})):
                with self.subTest(path=path, overrides=overrides):
                    result = self.run_writer(path, **overrides)
                    self.assertNotEqual(0, result.returncode)
                    self.assertEqual("Could not prepare private backend deployment settings.\n", result.stderr)
                    self.assertEqual("", result.stdout)
                    self.assertEqual("must remain intact", original.read_text())


if __name__ == "__main__":
    unittest.main()
