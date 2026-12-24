"""Run the assigned reflection scenario with a disposable localhost catalog."""
import copy
from datetime import datetime, timedelta, timezone
import fcntl
import json
from pathlib import Path
import shutil
import sys
from urllib.request import Request
import uuid

import assigned_scenario as stack
from formal_assignment import CONFIG, example, execute, local, switch_app
from scenario_authoring import PUBLICATIONS


FOLDER = '57 Assigned completion activity'
FLAGS = ('ASSIGNED_COMPLETION_ACTIVITY_START_ENABLED', 'UNGRADED_PARTICIPANT_ENABLED')
LAUNCH = '/api/v2/attempts/assignments/{assignmentId}/activities/{activityId}'
PARTICIPANT = '/api/v2/attempts/{attemptId}'
ACTIVITIES = PUBLICATIONS + '/activities'


def seed(root, catalog, documents):
    local.sql = lambda statement: stack.database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] in ('author_a', 'reader', 'author_b'):
            local.seed_user(persona, state)
    teacher, learner, outsider = (state['users'][name] for name in ('author_a', 'reader', 'author_b'))
    for name, account, permissions in [('teacher', teacher, ('ASSIGNMENT_CREATE', 'ASSIGNMENT_PUBLISH')),
                                       ('learner', learner, ('ATTEMPT_READ', 'ATTEMPT_CREATE')),
                                       ('outsider', outsider, ('ATTEMPT_READ', 'ATTEMPT_CREATE'))]:
        grants = ','.join(map(local.text_literal, permissions))
        local.sql(f"""
            INSERT INTO roles(role_name,is_default) VALUES ({local.text_literal('reflection-' + name)},FALSE);
            SET @role=LAST_INSERT_ID();
            INSERT INTO role_permissions(role_id,permission_id)
                SELECT @role,permission_id FROM permissions WHERE permission_name IN ({grants});
            INSERT INTO user_roles(user_id,role_id) VALUES ({local.identifier(account['id'])},@role);
            """)

    group = copy.deepcopy(next(group for group in groups if group['ownerPersona'] == 'author_a'))
    group['quiz']['title'] = 'Assigned reflection ' + catalog.split('_')[-1]
    template = next(question for question in group['questions'] if question['request']['type'] == 'TRUE_FALSE')
    group['questions'] = []
    for key, prompt in [('required', 'I tried the exercise'), ('optional', 'I discussed the exercise')]:
        question = copy.deepcopy(template)
        question['key'] = key
        question['request'].update(questionText=prompt, content={'answer': True})
        group['questions'].append(question)

    quizzes = documents['quizzes']['paths']
    token = local.login(teacher)
    try:
        local.seed_set(group, state, token)
        saved = state['sets'][group['key']]
        flat = example(quizzes[PUBLICATIONS]['post'])
        flat.update(commandId=str(uuid.uuid4()), questionOrder=list(saved['questions'].values()))
        revision = local.api('POST', PUBLICATIONS.format(quizId=saved['id']), flat, token)
        settings = example(quizzes[ACTIVITIES]['post'])
        settings.update(commandId=str(uuid.uuid4()), quizRevisionId=revision['quizRevisionId'],
                        quizPublicationVersion=revision['publicationVersion'], expectedActivityVersion=0,
                        requiredQuestionRevisionIds=revision['questionRevisionIds'][:1])
        activity = local.api('POST', ACTIVITIES.format(quizId=saved['id']), settings, token)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    assignment, roster, key = (str(uuid.uuid4()) for _ in range(3))
    identifiers = ','.join(map(local.identifier, (assignment, teacher['id'], revision['quizRevisionId'], learner['id'], roster)))
    local.sql(f"""
        CREATE TABLE IF NOT EXISTS fixture_scenario_scope (assignment_id BINARY(16) PRIMARY KEY, author_id BINARY(16) NOT NULL,
            revision_id BINARY(16) NOT NULL, member_id BINARY(16) NOT NULL, roster_id BINARY(16) NOT NULL);
        INSERT INTO fixture_scenario_scope VALUES ({identifiers});
        """)
    drafts = documents['assignments']['paths']['/api/v1/assignments/drafts']['post']
    draft = example(drafts, 'Assigned completion activity')
    draft.update(assignmentId=assignment, commandId=str(uuid.uuid4()))
    config = draft['configuration']
    config['quizRevisionId'] = revision['quizRevisionId']
    config['policy']['completionActivityPublicationId'] = activity['publicationId']
    config['audience'].update(sourceVersionId=roster, memberIds=[learner['id']])
    deadline = (datetime.now(timezone.utc).replace(microsecond=0) + timedelta(hours=1)).isoformat().replace('+00:00', 'Z')
    config['availability']['closesAt'] = deadline
    attempts = documents['attempts-v2']['paths']
    data = {'baseUrl': local.BASE_URL, 'q1072Assignment': assignment, 'q1072Draft': json.dumps(draft),
            'q1072Activity': activity['publicationId'], 'q1072Title': group['quiz']['title'], 'q1072Deadline': deadline,
            'q1072StartKey': key, 'q1072Revision': revision['quizRevisionId'],
            'q1072PreviewExample': json.dumps(example(attempts[LAUNCH + '/preview']['post'])),
            'q1072StartExample': json.dumps(example(attempts[LAUNCH]['post'])),
            'q1072PublishExample': json.dumps(example(documents['assignments']['paths']['/api/v1/assignments/{assignmentId}/publish']['post'])),
            'q1072ResponseExample': json.dumps(example(attempts[PARTICIPANT + '/responses']['post'])),
            'q1072SubmitExample': json.dumps(example(attempts[PARTICIPANT + '/submit']['post'], 'Flat attempt'))}
    for prefix, account in [('q1072Teacher', teacher), ('q1072Learner', learner), ('q1072Outsider', outsider)]:
        data.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
    local.save_private(root / 'runner.private.json', {'name': 'Disposable assigned reflection fixture',
        '_postman_variable_scope': 'environment',
        'values': [{'key': name, 'value': value, 'enabled': True, 'type': 'secret'} for name, value in data.items()]})
    return assignment, activity['publicationId'], learner, key


def check(catalog, assignment):
    rows = stack.database(f"""
        SELECT BIN_TO_UUID(b.attempt_id), BIN_TO_UUID(v.id), v.version, BIN_TO_UUID(n.id), p.notice_version,
               JSON_LENGTH(v.audience_members), p.question_count, l.submitted_at IS NOT NULL,
               (SELECT COUNT(*) FROM attempt_ungraded_participation u WHERE u.attempt_id=b.attempt_id AND u.normalized_response IS NULL),
               (SELECT COUNT(*) FROM attempt_ungraded_participation u WHERE u.attempt_id=b.attempt_id AND u.normalized_response IS NOT NULL),
               (SELECT COUNT(*) FROM attempt_start_binding a WHERE a.attempt_id=b.attempt_id),
               (SELECT COUNT(*) FROM attempt_submission s WHERE s.attempt_id=b.attempt_id)
        FROM attempt_assignment_start_binding b JOIN assignment_versions v ON v.id=b.assignment_version_id
        JOIN quiz_activity_publications p ON p.id=v.completion_activity_id
        JOIN attempt_assigned_activity_notice n ON n.attempt_id=b.attempt_id AND n.assignment_version_id=v.id
        JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id
        WHERE b.assignment_id={local.identifier(assignment)};
        """, catalog)
    local.require(len(rows) == 1, 'Expected one durable attempt and notice for the assignment.')
    attempt, publication, number, notice, notice_version, *counts = rows[0].split('\t')
    local.require(counts == ['1', '2', '1', '1', '0', '0', '0'], 'Unexpected roster, participation, or assessment data.')
    return attempt, {'assignmentPublicationId': publication, 'assignmentPublicationNumber': int(number),
                     'noticeId': notice, 'noticeVersion': int(notice_version)}


def verify_restart(root, catalog, assignment, activity, learner, key):
    attempt, body = check(catalog, assignment)
    local.require(stack.label(stack.LABEL) == catalog, 'The disposable fixture must own the localhost app.')
    overlay = root / 'overlay.json'
    configuration = json.loads(overlay.read_text())
    configuration['services']['app']['environment']['QUIZMAKER_ATTEMPTS_ASSIGNED_COMPLETION_ACTIVITY_START_ENABLED'] = 'false'
    local.save_private(overlay, configuration)
    switch_app(root, overlay)
    token = local.login(learner)
    try:
        request = Request(local.BASE_URL + LAUNCH.format(assignmentId=assignment, activityId=activity), method='POST',
                          headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json', 'Idempotency-Key': key},
                          data=json.dumps(body).encode())
        with local.HTTP.open(request, timeout=30) as response:
            ack = json.load(response)
        local.require(ack['replayed'] and ack['attemptId'] == attempt, 'Exact replay did not return the original attempt after restart.')
        view = local.api('GET', PARTICIPANT.format(attemptId=attempt), token=token)
        local.require(view['state'] == 'COMPLETED' and view['completedAt'], 'Completion did not survive restart.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    check(catalog, assignment)
    print('One completed attempt and one participation without a retained answer, allowance or scored submission. Exact start replay survived restart.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'cleanup'):
        raise SystemExit('Usage: assigned_completion_activity.py contract|run|cleanup /private/tmp/quizmaker-1072-postman-...')
    mode, root = sys.argv[1], Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith('quizmaker-1072-postman-')
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #1072 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if mode == 'cleanup':
            stack.cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up this run before retrying.')
        try:
            catalog = stack.prepare(root, FLAGS)
            documents = stack.contract(root)
            if mode == 'run':
                assignment, activity, learner, key = seed(root, catalog, documents)
                installed = shutil.which('newman')
                runner = [installed] if installed else ['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman']
                execute(runner + ['run', str(local.ROOT / 'postman/QuizMaker.Recovery.postman_collection.json'), '--folder', FOLDER,
                                  '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
                                  '--reporter-cli-no-console'], root / 'postman.log')
                verify_restart(root, catalog, assignment, activity, learner, key)
        finally:
            stack.cleanup(root)


if __name__ == '__main__':
    main()
