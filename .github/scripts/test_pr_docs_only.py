"""Exercise PR and push classification against real, isolated Git histories."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("pr_docs_only.py").resolve()


class DocumentationOnlyChangeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="quizmaker-docs-filter-")
        self.addCleanup(temporary.cleanup)
        self.repository = Path(temporary.name)
        self.environment = dict(os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)
        self.git("-c", "init.templateDir=", "init", "--quiet", "--initial-branch=base")
        self.write("README.md", "Initial documentation\n")
        self.write("src/Main.java", "class Main {}\n")
        self.base = self.commit()

    def git(self, *arguments):
        return subprocess.run(
            ["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
             "-c", "commit.gpgsign=false", *arguments],
            cwd=self.repository, env=self.environment, check=True,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        ).stdout.strip()

    def write(self, name, content="Documentation fixture\n"):
        path = self.repository / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def commit(self):
        self.git("add", "--all")
        self.git("commit", "--quiet", "--message=Fixture change")
        return self.git("rev-parse", "HEAD")

    def classify(self, base=None, head=None, *, event="pull_request"):
        return subprocess.run(
            [sys.executable, str(SCRIPT), event, base or self.base, head or self.git("rev-parse", "HEAD")],
            cwd=self.repository, env=self.environment,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        )

    def assert_docs_only(self, expected, base=None, head=None, *, event="pull_request"):
        result = self.classify(base, head, event=event)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(f"docs_only={str(expected).lower()}", result.stdout.splitlines()[0])
        self.assertRegex(result.stdout, r"\nflyway_regressions=(true|false)\n\Z")

    def test_flyway_uses_the_complete_pr_or_push_diff_including_removed_inputs(self):
        self.write("src/Main.java", "class Main { int changed; }")
        self.write("docs/flyway.md")
        code = self.commit()
        self.write("src/main/resources/db/migration/V239__probe.sql", "SELECT 1;")
        sql = self.commit()
        self.git("mv", "src/main/resources/db/migration/V239__probe.sql", "probe.md")
        renamed = self.commit()
        for event in ("pull_request", "push"):
            for base, head, expected in ((self.base, code, "false"), (code, sql, "true"),
                                         (sql, renamed, "true"), (code, code, "true")):
                with self.subTest(event=event, base=base, head=head):
                    result = self.classify(base, head, event=event)
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(f"docs_only=false\nflyway_regressions={expected}\n", result.stdout)

    def test_flyway_inputs_enable_historical_cases_even_with_later_application_changes(self):
        for name in ("pom.xml", ".github/workflows/ci.yml", ".github/scripts/flyway_schema.py",
                     "tools/testing/UpgradeFixture.java", "tools/testing/flyway_upgrade.py",
                     "server/backend/docker-compose.yml", "server/backend/mysql-init/01-init.sh",
                     "server/backend/application-prod.properties", "src/main/resources/application.properties",
                     "src/main/java/example/FlywayConfig.java"):
            with self.subTest(name=name):
                base = self.git("rev-parse", "HEAD")
                self.write(name)
                self.commit()
                self.write("src/Main.java", name)
                head = self.commit()
                for event in ("pull_request", "push"):
                    result = self.classify(base, head, event=event)
                    self.assertIn("flyway_regressions=true", result.stdout.splitlines())

    def test_documentation_allowlist_includes_formats_images_and_templates(self):
        names = ["README.md", "CONTRIBUTING.RST", "agents.ADOC",
                 ".github/ISSUE_TEMPLATE/nested/bug.md",
                 ".github/PULL_REQUEST_TEMPLATE/nested/change.md",
                 ".github/PULL_REQUEST_TEMPLATE.md"]
        names += [f"docs/nested/guide.{suffix}" for suffix in
                  ("md", "rst", "adoc", "txt", "png", "jpg", "jpeg", "gif",
                   "svg", "webp", "pdf", "MD", "PNG")]
        for name in names:
            self.write(name)
        self.commit()
        self.assert_docs_only(True)
        self.assert_docs_only(True, event="push")

    def test_non_documentation_paths_run_tests_even_with_readme_changes(self):
        self.write("README.md", "Updated documentation\n")
        for name in ("src/Main.java", "pom.xml", ".github/workflows/ci.yml",
                     "src/main/resources/prompt.md", "docs/example.py",
                     ".github/ISSUE_TEMPLATE/config.yml",
                     ".github/PULL_REQUEST_TEMPLATE/validator.py",
                     "other/guide.md", "notes.txt"):
            with self.subTest(path=name):
                self.write(name, "Changed non-documentation input\n")
                head = self.commit()
                self.assert_docs_only(False, head=head)
                self.assert_docs_only(False, head=head, event="push")
                self.git("restore", "--source", self.base, "--staged", "--worktree", "--", name)

    def test_code_renamed_into_documentation_still_runs_tests(self):
        self.git("mv", "src/Main.java", "Main.md")
        self.commit()
        self.assert_docs_only(False)
        self.assert_docs_only(False, event="push")

    def test_documentation_renamed_into_source_still_runs_tests(self):
        self.git("mv", "README.md", "src/Guide.java")
        self.commit()
        self.assert_docs_only(False)
        self.assert_docs_only(False, event="push")

    def test_deleting_only_documentation_skips_tests(self):
        self.git("rm", "README.md")
        self.commit()
        self.assert_docs_only(True)
        self.assert_docs_only(True, event="push")

    def test_deleting_source_runs_tests(self):
        self.git("rm", "src/Main.java")
        self.commit()
        self.assert_docs_only(False)
        self.assert_docs_only(False, event="push")

    def test_source_change_after_more_than_300_documentation_files_is_not_truncated(self):
        for index in range(350):
            self.write(f"docs/guide-{index:04}.md")
        self.write("src/Main.java", "class Main { int changed; }\n")
        self.commit()
        self.assert_docs_only(False)
        self.assert_docs_only(False, event="push")

    def test_newlines_in_documentation_filenames_are_not_separate_paths(self):
        self.write("docs/guide\nwith newline.md")
        self.commit()
        self.assert_docs_only(True)

    def test_newlines_cannot_hide_non_documentation_paths(self):
        self.write("docs/guide.md\nsource.py")
        self.commit()
        self.assert_docs_only(False)

    def test_diverged_base_uses_merge_base_not_two_dot_difference(self):
        self.git("checkout", "--quiet", "-b", "pull-request")
        self.write("README.md", "PR documentation change\n")
        head = self.commit()
        self.git("checkout", "--quiet", "base")
        self.write("src/Main.java", "class Main { int baseOnly; }\n")
        advanced_base = self.commit()
        self.assert_docs_only(True, base=advanced_base, head=head)

    def test_empty_diff_does_not_assert_documentation_only(self):
        self.assert_docs_only(False)
        self.assert_docs_only(False, event="push")

    def test_invalid_revision_fails_without_reporting_a_documentation_skip(self):
        for event in ("pull_request", "push"):
            for base, head in (("0" * 40, self.base), ("f" * 40, self.base), (self.base, "f" * 40)):
                with self.subTest(event=event, base=base, head=head):
                    result = self.classify(base, head, event=event)
                    self.assertNotEqual(0, result.returncode)
                    self.assertEqual("", result.stdout)

    def test_push_classifies_from_before_even_if_the_last_commit_is_docs_only(self):
        self.write("src/Main.java", "class Main { int changed; }\n")
        middle = self.commit()
        self.write("docs/guide.md")
        head = self.commit()
        self.assert_docs_only(True, base=middle, head=head, event="push")
        self.assert_docs_only(False, head=head, event="push")

    def test_push_classifies_actual_merge_tree_with_both_parents(self):
        self.git("checkout", "-q", "-b", "documentation")
        self.write("docs/guide.md")
        self.commit()
        self.git("checkout", "-q", "base")
        self.write("src/Main.java", "class Main { int changed; }\n")
        before_merge = self.commit()
        self.git("merge", "--no-ff", "--no-edit", "documentation")
        self.assert_docs_only(True, base=before_merge, event="push")
        self.assert_docs_only(False, base=self.base, event="push")

    def test_push_compares_both_tips_rather_than_a_merge_base(self):
        self.git("checkout", "-q", "-b", "rewritten")
        self.write("docs/guide.md")
        after = self.commit()
        self.git("checkout", "-q", "base")
        self.write("src/Main.java", "class Main { int changed; }\n")
        before = self.commit()
        self.assert_docs_only(True, base=before, head=after)
        self.assert_docs_only(False, base=before, head=after, event="push")

    def test_ambiguous_pr_merge_base_cannot_skip_tests(self):
        tree = self.git("rev-parse", "HEAD^{tree}")
        left = self.git("commit-tree", tree, "-p", self.base, "-m", "Left")
        right = self.git("commit-tree", tree, "-p", self.base, "-m", "Right")
        base = self.git("commit-tree", tree, "-p", left, "-p", right, "-m", "Base tip")
        head = self.git("commit-tree", tree, "-p", right, "-p", left, "-m", "Head tip")
        self.assertEqual({left, right}, set(self.git("merge-base", "--all", head, base).splitlines()))
        result = self.classify(base, head)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("", result.stdout)


if __name__ == "__main__":
    unittest.main()
