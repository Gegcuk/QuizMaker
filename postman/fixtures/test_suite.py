"""Local suite planning, isolation and error reporting. No Docker or credentials needed."""
import contextlib
import io
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import suite
import suite_cases
import suite_runtime as runtime


class PostmanSuiteTests(unittest.TestCase):
    def test_full_plan_preserves_every_folder_and_isolates_restarts(self):
        all_ids, folders = suite.plan('all', None)
        normal, _ = suite.plan('regression', None)
        special, _ = suite.plan('recovery', None)
        self.assertEqual(all_ids, normal + special)
        self.assertEqual(len(set(all_ids)), len(all_ids))
        self.assertEqual(set(all_ids), {'00', '10', '11', *(str(n) for n in range(20, 71))})
        self.assertEqual(set(special), {'42', '54', '55', '57', '60', '61', '62', '63', '64', '69'})
        for number in all_ids:
            self.assertTrue(list(suite.items(folders[number][2])))
            self.assertIn(suite.POOLS.get(number, 0), range(4))

    def test_selection_is_ordered_and_rejects_the_wrong_collection(self):
        self.assertEqual(suite.plan('all', ['64', '67', '67'])[0], ['67', '64'])
        with self.assertRaises(RuntimeError):
            suite.plan('regression', ['64'])
        with self.assertRaises(RuntimeError):
            suite.plan('all', ['99'])

    def test_single_child_has_its_own_login_and_logout_and_keeps_the_correct_fixture(self):
        numbers, folders = suite.plan('regression', ['70.07', '11.02'])
        self.assertEqual(numbers, ['11', '70'])
        for number, prefix in [('11', 'R11'), ('70', 'A07')]:
            names = [r['name'] for r in suite.items(folders[number][2])]
            self.assertTrue(all(name.startswith(prefix + ' ') for name in names))
            self.assertIn('Login', names[0])
            self.assertIn('Logout', names[-1])
        for bad in (['70.09'], ['11.02', '11'], ['70.02', '70.03'], ['70.']):
            with self.assertRaises(RuntimeError):
                suite.plan('regression', bad)

    def test_shared_users_preserve_permissions_without_reusing_identity(self):
        cohorts = [runtime.personas(i)[0] for i in range(4)]
        names = {p['username'] for cohort in cohorts for p in cohort}
        self.assertEqual(len(names), 24)
        for cohort in cohorts:
            self.assertEqual({p['key']: (p['roles'], p['active']) for p in cohort}, suite.local.APPROVED)

    def test_counter_checks_keep_zero_deltas_and_fail_on_incomplete_evidence(self):
        self.assertEqual(runtime.expected_totals(['4\t2\t4'], ['1\t0\t2']), ['5\t2\t6'])
        with self.assertRaises(ValueError):
            runtime.expected_totals(['4\t2\t4'], ['1\t0'])

    def test_adaptive_checks_count_each_private_draft_and_both_retained_topic_configurations(self):
        drafts = {f'A{i:02d}': {'id': f'00000000-0000-4000-8000-{i:012d}'} for i in range(1, 9)}
        rows = [draft['id'] + ('\t2' if code == 'A08' else '\t1') for code, draft in drafts.items()]
        with patch.object(suite.local, 'sql', return_value=rows) as query:
            suite.check_adaptive_publications(drafts)
            self.assertEqual(query.call_count, 2)
            for call in query.call_args_list:
                for draft in drafts.values():
                    self.assertIn(suite.local.identifier(draft['id']), call.args[0])
        # Equal totals can hide an extra configuration on one draft and a missing one on another.
        shifted = [rows[0][:-1] + '2', *rows[1:-1], rows[-1][:-1] + '1']
        for wrong in ([shifted], [rows, shifted], [rows, rows[:-1]]):
            with patch.object(suite.local, 'sql', side_effect=wrong), self.assertRaisesRegex(RuntimeError, 'per-quiz'):
                suite.check_adaptive_publications(drafts)

    def test_adaptive_setup_logs_out_even_if_draft_creation_fails(self):
        accounts = {key: dict(id=key, username=key, password=None) for key in ('author_a', 'author_b', 'admin')}
        with patch.object(suite.local, 'login', return_value=None), \
                patch.object(suite.local, 'seed_set', side_effect=RuntimeError('Draft creation failed')), \
                patch.object(suite.local, 'api') as api:
            with self.assertRaisesRegex(RuntimeError, 'Draft creation failed'):
                suite.adaptive_drafts({'users': accounts}, {'A01'})
            api.assert_called_once_with('POST', '/api/v1/auth/logout', token=None, expected=204)

    def test_learning_ignores_background_exam_results_but_counts_both_source_revisions(self):
        sources = ('00000000-0000-4000-8000-000000000062', '00000000-0000-4000-8000-000000000063')
        with contextlib.closing(sqlite3.connect(':memory:')) as db:
            db.create_function('UNHEX', 1, bytes.fromhex)
            db.executescript("""
                CREATE TABLE learning_session(id, source_kind, set_id, learner_id);
                CREATE TABLE learning_session_start(session_id, review_mode, superseded);
                CREATE TABLE learning_cycle_session(session_id, released);
                CREATE TABLE learning_set(id, learner_id, deleted);
                CREATE TABLE learning_fsrs_state(sequence);
                CREATE TABLE attempt_automatic_result(id, quiz_revision_id);
                CREATE TABLE attempt_result_release(result_id);
                INSERT INTO attempt_automatic_result VALUES (1, X'00000000000040008000000000000060');
                INSERT INTO attempt_result_release VALUES (1);
            """)
            for name in ('learning_schedule_cycle', 'learning_session_response', 'learning_review_event',
                         'learning_enrollment', 'learning_history_result', 'attempts'):
                db.execute(f'CREATE TABLE {name}(id)')

            def counters(ids):
                return [db.execute(module.count_query(ids)).fetchone()[-1]
                        for module in (suite_cases.nested, suite_cases.history)]

            self.assertEqual(counters(None), [1, 1])
            self.assertEqual(counters(sources), [0, 0])
            for index, source in enumerate(sources, start=2):
                db.execute('INSERT INTO attempt_automatic_result VALUES (?, UNHEX(?))', (index, source.replace('-', '')))
                self.assertEqual(counters(sources), [index - 1, index - 2])
                db.execute('INSERT INTO attempt_result_release VALUES (?)', (index,))
                self.assertEqual(counters(sources), [index - 1, index - 1])

    def test_author_draft_preserves_other_users_progress_and_stays_unpublished(self):
        author = suite_cases.author
        baseline = ['7\t3\t3\t5\t5\t4\t5\t0\t0\t0']
        quiz = '00000000-0000-4000-8000-000000000064'
        people, groups = runtime.local.load_definitions()
        group = next(g for g in groups if g['ownerPersona'] == 'author_a')
        question = next(q for q in group['questions'] if q['request']['type'] == 'TRUE_FALSE')
        with patch.object(author.fixture, 'local') as app, patch.object(author.fixture, 'database') as db:
            app.load_definitions.return_value = people, groups
            app.load_state.return_value = {
                'users': {'author_a': {'username': 'author_a', 'password': None}},
                'sets': {'author-learning-draft': {'id': quiz, 'questions': {question['key']: 'question'}}},
            }
            app.identifier = runtime.local.identifier
            app.require = runtime.local.require
            db.side_effect = [['0'], baseline]
            self.assertEqual(author.seed_unpublished_draft(Path('.'), 'suite', baseline)[1], quiz)
            self.assertIn('WHERE quiz_id=' + runtime.local.identifier(quiz), db.call_args_list[0].args[0])
            for rows in ([['1']], [['0'], ['8\t3\t3\t5\t5\t4\t5\t0\t0\t0']]):
                db.side_effect = rows
                with self.assertRaisesRegex(RuntimeError, 'private draft'):
                    author.seed_unpublished_draft(Path('.'), 'suite', baseline)

    def test_wrong_catalog_cannot_be_queried_or_cleaned_up(self):
        with patch.object(runtime.local, 'docker') as docker, tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            runtime.local.save_private(root / 'runtime.json', dict(root=str(root), catalog='quizmaker_local'))
            with self.assertRaises(RuntimeError):
                runtime.restore(root)
            with self.assertRaises(RuntimeError):
                runtime.mysql('SELECT 1', 'quizmaker_local')
            docker.assert_not_called()

    def test_case_bindings_do_not_escape_failed_setup(self):
        old = runtime.local.STATE_PATH
        with self.assertRaises(RuntimeError):
            with suite_cases.bind(runtime.local, STATE_PATH=Path('one-case')):
                raise RuntimeError('Interrupted setup')
        self.assertEqual(runtime.local.STATE_PATH, old)

    def test_cli_failure_keeps_counters_and_omits_raw_output(self):
        folder = dict(name='00 Smoke', item=[dict(name='Check', request={})])
        stream = ['Sub-folder Check', 'GET private-address [409 Conflict, 10B, 2ms]',
                  '1. Expected conflict envelope', '| requests | 1 | 0 |', '| assertions | 2 | 1 |',
                  '1. AssertionError', 'Untrusted response detail']
        report = {}
        with patch.object(suite.subprocess, 'Popen') as start:
            proc = start.return_value.__enter__.return_value
            proc.stdout = stream
            proc.wait.return_value = 1
            self.assertFalse(suite.newman(Path('.'), ('regression', 'collection', folder), '00', report))
        self.assertEqual(report['assertions'], [2, 1])
        self.assertEqual(report['failedRequests'], [['Check', 409]])
        self.assertNotIn('private-address', str(report))
        self.assertNotIn('Untrusted response detail', str(report))

    def test_repeated_polls_cannot_mask_missing_steps(self):
        folder = dict(item=[dict(name='Poll', request={}), dict(name='Sign out', request={})])
        report = dict(planned=2)
        progress = suite.NewmanProgress(folder, report)
        for line in ('Sub-folder Poll', 'Sub-folder Poll', 'GET /status [200 OK, 3B, 1ms]',
                     '1. Phone submitAttempt HTTP 409 returns application/json'):
            progress.record(line)
        self.assertEqual(report['steps'], 2)
        self.assertEqual(report['visited'], 1)
        self.assertEqual(report['failedRequests'], [['Poll', 409]])
        with self.assertRaises(RuntimeError):
            progress.verify_complete()
        progress.record('Sub-folder Sign out')
        progress.verify_complete()

    def test_login_window_counts_revoked_sessions_for_the_same_user(self):
        with patch.object(suite, 'mysql', return_value=['a\t1', 'b\t2', 'a\t7', 'a\t10']), \
                patch.object(suite.time, 'sleep') as sleep, contextlib.redirect_stdout(io.StringIO()):
            suite.login_budget('test', {'users': {'person': {'id': '00000000-0000-4000-8000-000000000001'}}}, '67')
            sleep.assert_called_once_with(52)


if __name__ == '__main__':
    unittest.main()
