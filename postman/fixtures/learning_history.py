"""Run the Learning history folder against the verified JAR and an owned localhost catalog."""

import fcntl
from pathlib import Path
import shutil
import sys

import nested_learning as fixture


ISSUE = '1084'
PREFIX = 'quizmaker-1084-postman-'
FOLDER = '63 Learning history practice'
PRACTICE_ENVIRONMENT = {
    'QUIZMAKER_ATTEMPTS_PARTICIPANT_VIEW_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_RESPONSE_ACCEPTANCE_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_RESPONSE_BATCH_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_PRACTICE_FEEDBACK_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_FLAT_DELIVERY_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_SUBMISSION_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_PRACTICE_FLOW_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_PRACTICE_START_ENABLED': 'true',
    'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_BATCH_SIZE': '4',
    'QUIZMAKER_ATTEMPTS_PRACTICE_RESULT_POLL_DELAY': 'PT1S',
}


def count_query(revisions=None):
    return f"""
        SELECT (SELECT COUNT(*) FROM learning_session_response),
               (SELECT COUNT(*) FROM learning_session_start),
               (SELECT COUNT(*) FROM learning_schedule_cycle),
               (SELECT COUNT(*) FROM learning_cycle_session),
               (SELECT COUNT(*) FROM learning_enrollment),
               (SELECT COUNT(*) FROM learning_review_event),
               (SELECT COUNT(*) FROM learning_history_result),
               (SELECT COUNT(*) FROM attempt_result_release r
                JOIN attempt_automatic_result a ON a.id=r.result_id {fixture.result_scope(revisions)});
        """


def verify_restart(root, catalog, account, command, baseline=None, *, revisions=None):
    counters = count_query(revisions)
    expected = ['1\t3\t0\t0\t0\t0\t1\t1']
    if baseline is not None:
        from suite_runtime import expected_totals
        expected = expected_totals(baseline, expected)
    fixture.local.require(fixture.database(counters, catalog) == expected,
                          'Expected three valid starts, one Learning answer, one released mistake and no schedule changes.')
    row, = fixture.database(f"""
        SELECT BIN_TO_UUID(r.session_id), BIN_TO_UUID(item.source_item_id)
        FROM learning_session_response r
        JOIN learning_form_item item ON item.form_id=r.form_id AND item.position=r.item_position
        WHERE r.command_id={fixture.local.identifier(command)} AND r.next_due_at IS NULL;
        """, catalog)
    session, item = row.split('\t')

    before = fixture.local.docker('inspect', '--format', '{{.State.StartedAt}}', fixture.local.APP)
    overlay = root / 'overlay.json'
    fixture.execute(fixture.COMPOSE + ['-f', str(overlay), 'restart', 'app'], root / 'restart.log')
    fixture.switch_app(root, overlay)
    fixture.local.require(fixture.local.docker('inspect', '--format', '{{.State.StartedAt}}', fixture.local.APP) != before,
                          'The Learning history fixture app did not restart.')
    fixture.local.require(fixture.local.docker('exec', fixture.local.APP, 'sha256sum', '/app/app.jar').split()[0]
                          == (root / 'jar.sha256').read_text().strip(), 'The restarted app differs from the verified JAR.')
    token = fixture.local.login(account)
    try:
        path = '/api/v1/learning/sessions/' + session
        view = fixture.local.api('GET', path, token=token)
        fixture.local.require(view['status'] == 'COMPLETED' and view['items'][0]['sourceItemId'] == item,
                              'Restart did not preserve the completed form.')
        replay = fixture.local.api('POST', path + '/responses', {'commandId': command, 'expectedSessionVersion': 1,
                                   'sourceItemId': item, 'rating': 'GOOD',
                                   'response': {'type': 'TRUE_FALSE', 'answer': True}}, token)
        fixture.local.require(replay['completed'] and replay['commandId'] == command
                              and replay['sourceItemId'] == item and replay['nextDueAt'] is None,
                              'Restart did not replay the original practice acknowledgement.')
    finally:
        fixture.local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    fixture.local.require(fixture.database(counters, catalog) == expected, 'Restart replay changed the durable state.')
    print('Observed one saved answer and one released mistake, with no enrollment, cycle or review event.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit(f'Usage: learning_history.py contract|run|cleanup /private/tmp/{PREFIX}...')
    root = Path(sys.argv[2]).resolve()
    fixture.local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                          and root.is_dir() and not root.stat().st_mode & 0o077,
                          'Use a private Learning history run directory.')
    with (fixture.CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            fixture.cleanup(root, issue=ISSUE)
            return
        fixture.local.require(not (root / 'runtime.json').exists(), 'Clean up the previous run first.')
        try:
            catalog = fixture.prepare(root, issue=ISSUE, extra_environment=PRACTICE_ENVIRONMENT)
            fixture.read_contract(root)
            fixture.local.save_private(root / 'attempts-v2.json',
                                       fixture.local.api('GET', '/v3/api-docs/attempts-v2'))
            if sys.argv[1] == 'run':
                account, command, _ = fixture.seed(root, catalog, issue=ISSUE)
                executable = shutil.which('newman')
                runner = [executable] if executable else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
                fixture.execute(runner + ['run', str(fixture.local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'),
                                          '--folder', FOLDER, '--environment', str(root / 'runner.private.json'),
                                          '--working-dir', str(root), '--delay-request', '200',
                                          '--no-insecure-file-read', '--ignore-redirects',
                                          '--reporter-cli-no-console'], root / 'postman.log')
                verify_restart(root, catalog, account, command)
        finally:
            fixture.cleanup(root, issue=ISSUE)


if __name__ == '__main__':
    main()
