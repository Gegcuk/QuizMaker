"""Verify author-only Learning with the verified local JAR and a disposable catalog."""

import copy
import fcntl
import json
from pathlib import Path
import shutil
import sys
import uuid

import nested_learning as fixture


ISSUE = '1082'
PREFIX = 'quizmaker-1082-postman-'
FOLDER = '64 Author publication to first Learning review'
SESSIONS = 'QUIZMAKER_LEARNING_SESSIONS_ENABLED'
BATCH = 'QUIZMAKER_LEARNING_DUE_MAX_BATCH_SIZE'
ENVIRONMENT = {
    BATCH: '20',
    'QUIZMAKER_LEARNING_SETS_ENABLED': 'false',
    'QUIZMAKER_LEARNING_NESTED_SESSIONS_ENABLED': 'false',
    'QUIZMAKER_LEARNING_HISTORY_SESSIONS_ENABLED': 'false',
    'QUIZMAKER_LEARNING_CUSTOM_PLANS_ENABLED': 'false',
    'QUIZMAKER_LEARNING_CUSTOM_REVIEWS_ENABLED': 'false',
}


def seed_unpublished_draft(root, catalog, baseline=None):
    local = fixture.local
    local.sql = lambda statement: fixture.database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    local.seed_user(next(persona for persona in personas if persona['key'] == 'author_a'), state)
    author = state['users']['author_a']
    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['key'] = 'author-learning-draft'
    group['quiz']['title'] = 'Biology basics ' + catalog.rsplit('_', 1)[-1]
    question = next(item for item in group['questions'] if item['request']['type'] == 'TRUE_FALSE')
    question['request'].update(questionText='Mitochondria have DNA', content={'answer': True})
    group['questions'] = [question]
    token = local.login(author)
    try:
        local.seed_set(group, state, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    draft = state['sets'][group['key']]
    expected = baseline if baseline is not None else ['0\t0\t0\t0\t0\t0\t0\t0\t0\t0']
    quiz = local.identifier(draft['id'])
    local.require(fixture.database(f'SELECT COUNT(*) FROM quiz_publications WHERE quiz_id={quiz}', catalog) == ['0']
                  and counters(catalog) == expected,
                  'Creating the private draft must not publish it or change Learning or legacy repetition data.')
    command = str(uuid.uuid4())
    draft_question = draft['questions'][question['key']]
    values = {'baseUrl': local.BASE_URL, 'q1082Quiz': draft['id'],
              'q1082DraftQuestion': draft_question, 'q1082Command': command,
              'q1082Username': author['username'], 'q1082Password': author['password']}
    local.save_private(root / 'runner.private.json', {
        'name': 'Disposable author Learning fixture #1082', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()],
    })
    return author, draft['id'], draft_question, command


def counters(catalog):
    return fixture.database("""
        SELECT (SELECT COUNT(*) FROM quiz_publications),
               (SELECT COUNT(*) FROM learning_enrollment),
               (SELECT COUNT(*) FROM learning_session_start),
               (SELECT COUNT(*) FROM learning_session_response),
               (SELECT COUNT(*) FROM learning_review_event),
               (SELECT COUNT(*) FROM learning_schedule_cycle),
               (SELECT COALESCE(SUM(sequence),0) FROM learning_fsrs_state),
               (SELECT COUNT(*) FROM spaced_repetition_entry),
               (SELECT COUNT(*) FROM repetition_review_log),
               (SELECT COUNT(*) FROM quizzes WHERE is_repetition_enabled=TRUE);
        """, catalog)


def change_availability(root, enabled, batch):
    overlay = root / 'overlay.json'
    configuration = json.loads(overlay.read_text())
    configuration['services']['app']['environment'].update({SESSIONS: str(enabled).lower(), BATCH: str(batch)})
    fixture.local.save_private(overlay, configuration)
    fixture.switch_app(root, overlay)
    mounted = fixture.local.docker('exec', fixture.local.APP, 'sha256sum', '/app/app.jar').split()[0]
    fixture.local.require(mounted == (root / 'jar.sha256').read_text().strip(),
                          'The restarted app differs from the verified JAR.')


def verify_recovery(root, catalog, author, quiz, draft_question, command, baseline=None):
    local = fixture.local
    expected = ['1\t1\t1\t1\t1\t1\t1\t0\t0\t0']
    if baseline is not None:
        from suite_runtime import expected_totals
        expected = expected_totals(baseline, expected)
    local.require(counters(catalog) == expected, 'Expected exactly one publication, enrollment, session and review.')
    row, = fixture.database(f"""
        SELECT BIN_TO_UUID(r.session_id), BIN_TO_UUID(i.source_item_id), BIN_TO_UUID(s.quiz_revision_id),
               BIN_TO_UUID(i.question_revision_id)
        FROM learning_session_response r JOIN learning_session s ON s.id=r.session_id
        JOIN learning_form_item i ON i.form_id=r.form_id AND i.position=r.item_position
        WHERE r.command_id={local.identifier(command)} AND r.next_due_at IS NOT NULL;
        """, catalog)
    session, item, revision, question = row.split('\t')
    path = '/api/v1/learning/sessions/' + session
    response = {'commandId': command, 'expectedSessionVersion': 1, 'sourceItemId': item,
                'rating': 'GOOD', 'response': {'type': 'TRUE_FALSE', 'answer': True}}
    token = local.login(author)
    try:
        saved = local.api('GET', path, token=token)
        accepted = local.api('POST', path + '/responses', response, token)
        local.require(saved['status'] == 'COMPLETED' and saved['items'][0]['questionRevisionId'] == question
                      and accepted['sourceItemId'] == item and accepted['completed'] and accepted['nextDueAt'],
                      'The completed form or first review acknowledgement is missing.')

        change_availability(root, False, 20)
        summary = local.api('GET', '/api/v1/api-summary')
        local.require(all(group['group'] != 'learning' for group in summary['groups']),
                      'Disabled Learning is still discoverable.')
        local.api('GET', path, token=token, expected=404)
        local.require(local.api('GET', '/api/v1/quizzes/' + quiz, token=token)['id'] == quiz,
                      'The ordinary quiz is unavailable while Learning is disabled.')
        started = local.api('POST', '/api/v1/attempts/quizzes/' + quiz, {'mode': 'ALL_AT_ONCE'}, token, expected=201)
        legacy = '/api/v1/attempts/' + started['attemptId']
        local.api('POST', legacy + '/answers', {'questionId': draft_question,
                                                'response': {'type': 'TRUE_FALSE', 'answer': True}}, token)
        result = local.api('POST', legacy + '/complete', token=token)
        local.require(result['correctCount'] == 1, 'Ordinary training did not complete while Learning was disabled.')
        local.require(counters(catalog) == expected, 'Learning disablement or ordinary training changed saved progress.')

        change_availability(root, True, 0)
        enroll = {'commandId': str(uuid.uuid4()), 'configuration': {'strategy': 'fsrs/v1', 'version': 1},
                  'source': {'kind': 'QUIZ_REVISION', 'quizId': quiz, 'quizRevisionId': revision, 'revisionSchemaVersion': 1},
                  'questionRevisionIds': [question]}
        budget_query = 'SELECT credit_units, accounted_us FROM learning_command_budget;'
        budget_before = fixture.database(budget_query, catalog)
        local.api('POST', '/api/v1/learning/enrollments', enroll, token, expected=503)
        local.require(counters(catalog) == expected, 'The invalid batch configuration accepted an enrollment.')
        local.require(fixture.database(budget_query, catalog) == budget_before,
                      'The rejected enrollment changed the command budget.')

        change_availability(root, True, 20)
        local.require(local.api('GET', path, token=token) == saved, 'Re-enabling Learning changed the completed form.')
        local.require(local.api('POST', path + '/responses', response, token) == accepted,
                      'Re-enabling Learning changed the original review acknowledgement.')
        local.require(counters(catalog) == expected, 'Replay after re-enabling advanced progress again.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    print('Verified disabled discovery, ordinary training, invalid batch denial and one retained review after re-enabling.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('run', 'cleanup'):
        raise SystemExit(f'Usage: author_learning.py run|cleanup /private/tmp/{PREFIX}...')
    root = Path(sys.argv[2]).resolve()
    fixture.local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                          and root.is_dir() and not root.stat().st_mode & 0o077,
                          'Use a private author Learning run directory.')
    with (fixture.CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            fixture.cleanup(root, issue=ISSUE)
            return
        fixture.local.require(not (root / 'runtime.json').exists(), 'Clean up the previous run first.')
        try:
            catalog = fixture.prepare(root, issue=ISSUE, extra_environment=ENVIRONMENT)
            fixture.read_contract(root)
            author, quiz, draft_question, command = seed_unpublished_draft(root, catalog)
            executable = shutil.which('newman')
            runner = [executable] if executable else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
            fixture.execute(runner + ['run', str(fixture.local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'),
                                      '--folder', FOLDER, '--environment', str(root / 'runner.private.json'),
                                      '--working-dir', str(root), '--no-insecure-file-read', '--ignore-redirects',
                                      '--reporter-cli-no-console'], root / 'postman.log')
            verify_recovery(root, catalog, author, quiz, draft_question, command)
        finally:
            fixture.cleanup(root, issue=ISSUE)


if __name__ == '__main__':
    main()
