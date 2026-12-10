#!/usr/bin/env python3
"""Prepare and remove synthetic Live fixtures in the dedicated local stack."""

import copy
import fcntl
import hashlib
import json
import os
from pathlib import Path
import secrets
import sys
import urllib.request
import uuid


sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
import local_api_fixtures as local


STATE = local.ROOT / 'postman/data/LiveResponses.private.json'
LATE_ADMISSION_STATE = local.ROOT / 'postman/data/LiveLateAdmission.private.json'
CURRENT_QUESTION_STATE = local.ROOT / 'postman/data/LiveCurrentQuestion.private.json'
SCORING_STATE = local.ROOT / 'postman/data/LiveScoring.private.json'
STREAM_STATE = local.ROOT / 'postman/data/LiveStream.private.json'
CONFORMANCE_STATE = local.ROOT / 'postman/data/LiveConformance.private.json'


def prepare(groups, state, owner, token, resume=False, standings=False, late_admission=False, current_question=False,
            scoring=False, stream=False, conformance=False):
    state_path = LATE_ADMISSION_STATE if late_admission else STATE
    if current_question:
        state_path = CURRENT_QUESTION_STATE
    if scoring:
        state_path = SCORING_STATE
    if stream:
        state_path = STREAM_STATE
    if conformance:
        state_path = CONFORMANCE_STATE
    local.require(not state_path.exists(), 'Clean up the previous Live fixture for this scenario first.')
    swagger = local.api('GET', '/v3/api-docs/live')
    relative_path, method, operation_id = ('snapshot', 'get', 'getLiveParticipantSnapshot') if resume else (
        'responses', 'post', 'submitLiveRoundResponse')
    if standings:
        relative_path, method, operation_id = 'standings', 'get', 'getLiveParticipantStandings'
    if late_admission:
        relative_path, method, operation_id = 'join', 'post', 'joinLiveSession'
    if current_question:
        relative_path, method, operation_id = 'rounds/{roundVersion}/items/{itemId}', 'get', 'getLiveCurrentQuestion'
    if stream:
        relative_path, method, operation_id = 'events', 'get', 'streamLiveParticipantEvents'
    operation = swagger['paths'].get(f'/api/v2/live/sessions/{{sessionId}}/{relative_path}', {}).get(method, {})
    local.require(operation.get('operationId') == operation_id, 'The requested Live operation must be enabled.')
    if scoring:
        contract = swagger['paths'].get('/api/v2/live/sessions/{sessionId}/standings', {}).get('get', {})
        local.require(contract.get('operationId') == 'getLiveParticipantStandings'
                      and 'all accepted responses have' in contract.get('description', ''),
                      'The application must expose the Live scoring recovery contract.')
    template = next(group for group in groups if group['key'] == 'java-basics')
    marker = str(uuid.uuid4())
    title = 'Local Live response ' + marker
    quiz = local.api('POST', '/api/v1/quizzes', {**template['quiz'], 'title': title}, token, expected=201)['quizId']
    run = {'quizId': quiz, 'hostId': owner['id'], 'marker': marker, 'sessions': {}}
    if standings:
        run['standings'] = True
    if scoring:
        run['scoring'] = True
    local.save_private(state_path, run)

    question = copy.deepcopy(next(q['request'] for q in template['questions'] if q['request']['type'] == 'TRUE_FALSE'))
    question['questionText'] = title
    question['quizIds'] = [quiz]
    run['questionId'] = local.api('POST', '/api/v1/questions', question, token, expected=201)['questionId']
    local.save_private(state_path, run)
    publication = local.api('POST', f'/api/v1/quizzes/{quiz}/publications', {
        'commandId': str(uuid.uuid4()), 'expectedPublicationVersion': 0, 'questionOrder': [run['questionId']]
    }, token)
    revision = local.identifier(publication['quizRevisionId'])
    item = local.single(local.sql(f"""SELECT CONCAT(BIN_TO_UUID(i.id), ',', BIN_TO_UUID(q.id))
        FROM quiz_revision_items i JOIN question_revisions q ON q.id=i.question_revision_id
        WHERE i.quiz_revision_id={revision} AND q.question_id={local.identifier(run['questionId'])}
            AND q.question_type='TRUE_FALSE' AND i.authored_position=0;"""), 'Live response item')
    local.require(item is not None, 'The disposable publication is missing its true/false item.')
    run['itemId'], question_revision = item.split(',')

    # The host start/round setup has no HTTP route yet. Only this prerequisite state is synthetic.
    binding = {'bindingFormatVersion': 1, 'questionRevisionId': str(uuid.UUID(question_revision)),
               'response': {'id': 'question.true-false.response', 'version': 1},
               'scoring': {'id': 'question.true-false.binary', 'version': 1}}
    fingerprint = hashlib.sha256(json.dumps(binding, separators=(',', ':')).encode()).hexdigest()
    statements = [f"""INSERT INTO question_revision_contract_bindings VALUES (
        {local.identifier(question_revision)}, 'question.true-false.response', 1,
        'question.true-false.binary', 1, {local.text_literal(fingerprint)});"""]
    participant = local.identifier(state['users']['reader']['id'])
    second = ('gap', 'UTC_TIMESTAMP(6)') if resume else ('expired', 'UTC_TIMESTAMP(6) - INTERVAL 320 SECOND')
    if standings:
        second = ('foreign', 'UTC_TIMESTAMP(6)')
    if late_admission:
        second = ('finished', 'UTC_TIMESTAMP(6)')
    rooms = [('current', 'UTC_TIMESTAMP(6)')]
    if not scoring:
        rooms.append(second)
    for role, opened in rooms:
        prepared = {'id': str(uuid.uuid4()), 'marker': str(uuid.uuid4()), 'grant': secrets.token_urlsafe(32)}
        run['sessions'][role] = prepared
        statements.extend(session_sql(run, prepared, participant, revision, opened, seed_membership=not late_admission))
        if not resume:
            statements.append(open_round_sql(run, prepared, revision))
    if late_admission:
        statements.append(finish_round_sql(run))
    local.save_private(state_path, run)
    local.sql('START TRANSACTION;\n' + '\n'.join(statements) + '\nCOMMIT;')
    if resume:
        prepare_resume_openings(run, state['users']['reader'], revision, state_path, stream)
    if standings:
        prepare_standings_facts(run, state['users'], question['content']['answer'])
    if scoring:
        prepare_scoring_facts(run, state['users']['reader'], question['content']['answer'], state_path)
        if not conformance:
            finish_scoring_fixture(run)
    print('Live fixture ready. Load the private file into the local environment Value.')


def session_sql(run, prepared, participant, revision, opened, seed_membership=True):
    ids = local.identifier
    sid, host, qid = (ids(value) for value in (prepared['id'], run['hostId'], run['quizId']))
    command = ids(prepared['marker'])
    grant, membership, join, start = (ids(str(uuid.uuid4())) for _ in range(4))
    digest = hashlib.sha256(prepared['grant'].encode('ascii')).hexdigest()
    statements = [f'SET @opened={opened};', f"""INSERT INTO live_sessions
        (id,host_id,quiz_id,revision_id,create_command_id,start_command_id,mode,config_version,capacity,
         round_seconds,state_version,created_at,started_at)
        VALUES ({sid},{host},{qid},{revision},{command},{start},'INDIVIDUAL',1,2,300,1,
                @opened - INTERVAL 2 SECOND,@opened);""", f"""INSERT INTO live_join_grants
        (id,session_id,participant_id,credential_digest,expires_at)
        VALUES ({grant},{sid},{participant},UNHEX('{digest}'),UTC_TIMESTAMP(6) + INTERVAL 20 MINUTE);"""]
    if seed_membership:
        statements.append(f"""INSERT INTO live_memberships(id,session_id,participant_id,grant_id,command_id,admitted_at)
            VALUES ({membership},{sid},{participant},{grant},{join},@opened - INTERVAL 1 SECOND);""")
    return statements


def open_round_sql(run, prepared, revision):
    sid = local.identifier(prepared['id'])
    host, item = (local.identifier(run[name]) for name in ('hostId', 'itemId'))
    opening = local.identifier(str(uuid.uuid4()))
    return f"""INSERT INTO live_round_transitions
        (session_id,revision_id,state_version,command_id,operation,actor_id,phase,round_number,
         item_id,item_position,opened_at,deadline)
        VALUES ({sid},{revision},2,{opening},'OPEN_NEXT',{host},'OPEN',1,{item},0,
                @opened,@opened + INTERVAL 300 SECOND);"""


def finish_round_sql(run):
    session = local.identifier(run['sessions']['finished']['id'])
    command = local.identifier(str(uuid.uuid4()))
    return f"""INSERT INTO live_round_transitions (session_id,revision_id,state_version,command_id,operation,
        actor_id,audit_reason,phase,round_number,item_id,item_position,opened_at,deadline,closed_at)
        SELECT session_id,revision_id,3,{command},'FORCE_CLOSE',actor_id,'Local admission fixture','FINISHED',
               round_number,item_id,item_position,opened_at,deadline,opened_at
        FROM live_round_transitions WHERE session_id={session} AND state_version=2;"""


def prepare_resume_openings(run, reader, revision, state_path, stream):
    reader_token = local.login(reader)
    try:
        for session in run['sessions'].values():
            path = '/api/v2/live/sessions/' + str(uuid.UUID(session['id'])) + '/snapshot'
            request = urllib.request.Request(local.BASE_URL + path, headers={
                'Accept': 'application/json', 'Authorization': f'Bearer {reader_token}',
                'X-Live-Join-Grant': session['grant']})
            with local.HTTP.open(request, timeout=30) as response:
                snapshot = json.load(response)
            local.require(snapshot.get('snapshot', {}).get('roundVersion') == 1,
                          'The Live resume fixture must capture the cursor before opening.')
            session['cursor'] = snapshot['cursor']['token']
    finally:
        local.api('POST', '/api/v1/auth/logout', token=reader_token, expected=204)

    # Host round commands have no HTTP surface. Simulate one current and one older writer in fixture setup.
    current = run['sessions']['current']
    current['eventId'] = str(uuid.uuid4())
    sid, event = (local.identifier(current[name]) for name in ('id', 'eventId'))
    local.save_private(state_path, run)
    openings = '\n'.join(open_round_sql(run, session, revision) for session in run['sessions'].values())
    ready = '@opened + INTERVAL 1 DAY' if stream else '@opened'
    local.sql(f"""START TRANSACTION;
        SET @opened=UTC_TIMESTAMP(6);
        {openings}
        INSERT INTO live_round_outbox_events(session_id,round_version,event_id,format_version,queued_at)
        VALUES ({sid},2,{event},1,@opened);
        INSERT INTO live_round_outbox_streams(session_id,head_version,head_queued_at,ready_at)
        VALUES ({sid},2,@opened,{ready});
        COMMIT;""")


def release_stream(owner):
    local.require(STREAM_STATE.is_file() and STREAM_STATE.stat().st_mode & 0o077 == 0,
                  'Prepare a private Live stream fixture first.')
    run = json.loads(STREAM_STATE.read_text())
    local.require(run['hostId'] == owner['id'], 'The stream fixture belongs to another author.')
    current = run['sessions']['current']
    ids = local.identifier
    digest = hashlib.sha256(current['grant'].encode('ascii')).hexdigest()
    title = local.text_literal('Local Live response ' + str(uuid.UUID(run['marker'])))
    # Release one prepared event and give the real stream a finite lifetime for the Runner.
    changed = local.sql(f"""
        UPDATE live_round_outbox_streams s
        JOIN live_sessions l ON l.id=s.session_id
        JOIN quizzes q ON q.quiz_id=l.quiz_id
        JOIN live_round_outbox_events e ON e.session_id=s.session_id AND e.round_version=s.head_version
        JOIN live_join_grants g ON g.session_id=l.id AND g.credential_digest=UNHEX('{digest}')
        SET s.ready_at=UTC_TIMESTAMP(6) + INTERVAL 2 SECOND,
            g.expires_at=UTC_TIMESTAMP(6) + INTERVAL 12 SECOND
        WHERE l.id={ids(current['id'])} AND l.host_id={ids(owner['id'])}
          AND q.quiz_id={ids(run['quizId'])} AND q.creator_id=l.host_id AND q.title={title}
          AND l.create_command_id={ids(current['marker'])} AND e.event_id={ids(current['eventId'])}
          AND e.transport_accepted_at IS NULL AND s.attempts=0
          AND s.ready_at > UTC_TIMESTAMP(6) + INTERVAL 1 HOUR;
        SELECT ROW_COUNT();""")
    local.require(changed == ['2'], 'Expected one parked event and its original grant in the current fixture.')
    print('Prepared stream event released.')


def submit_prepared_response(run, reader, correct_answer):
    current = run['sessions']['current']
    command = {'commandId': str(uuid.uuid4()), 'roundNumber': 1, 'expectedRoundVersion': 2,
               'itemId': run['itemId'], 'response': {'type': 'TRUE_FALSE', 'answer': correct_answer}}
    reader_token = local.login(reader)
    try:
        path = '/api/v2/live/sessions/' + str(uuid.UUID(current['id'])) + '/responses'
        request = urllib.request.Request(local.BASE_URL + path, method='POST', data=json.dumps(command).encode(),
                                         headers={'Content-Type': 'application/json',
                                                  'Authorization': f'Bearer {reader_token}',
                                                  'X-Live-Join-Grant': current['grant']})
        with local.HTTP.open(request, timeout=30) as response:
            receipt = json.load(response)
    finally:
        local.api('POST', '/api/v1/auth/logout', token=reader_token, expected=204)
    return command, receipt


def prepare_standings_facts(run, users, correct_answer):
    current = run['sessions']['current']
    _, receipt = submit_prepared_response(run, users['reader'], correct_answer)
    accepted = local.identifier(receipt['responseId'])

    # Lock the response before checking for a score, as the worker does.
    ids = local.identifier
    sid, host, marker, peer = map(ids, (current['id'], run['hostId'], current['marker'], users['author_b']['id']))
    grant, membership, join, close = (ids(str(uuid.uuid4())) for _ in range(4))
    digest = hashlib.sha256(secrets.token_bytes(32)).hexdigest()
    result = local.sql(f"""START TRANSACTION;
        SELECT id INTO @scoring_response FROM live_round_responses
        WHERE id={accepted} AND session_id={sid} FOR UPDATE;
        UPDATE live_sessions SET standings_policy='HOST_RELEASE'
        WHERE id={sid} AND host_id={host} AND create_command_id={marker};
        INSERT INTO live_join_grants (id, session_id, participant_id, credential_digest, expires_at)
        VALUES ({grant}, {sid}, {peer}, UNHEX('{digest}'), UTC_TIMESTAMP(6) + INTERVAL 20 MINUTE);
        INSERT INTO live_memberships (id, session_id, participant_id, grant_id, command_id, admitted_at)
        SELECT {membership}, {sid}, {peer}, {grant}, {join}, opened_at - INTERVAL 1 SECOND
        FROM live_round_transitions WHERE session_id={sid} AND state_version=2;
        INSERT INTO live_round_scores (response_id, algorithm_version, configuration_version, scoring_contract_id,
            scoring_contract_version, earned_points, possible_points, full_window_us, tie_time_us)
        SELECT r.id, 1, 1, 'question.true-false.binary', 1, 1, 1,
               TIMESTAMPDIFF(MICROSECOND, t.opened_at, t.deadline),
               TIMESTAMPDIFF(MICROSECOND, t.opened_at, r.received_at)
        FROM live_round_responses r JOIN live_round_transitions t ON t.session_id=r.session_id
             AND t.state_version=r.round_version
        WHERE r.id=@scoring_response
          AND NOT EXISTS (SELECT 1 FROM live_round_scores s WHERE s.response_id=r.id);
        INSERT INTO live_round_transitions (session_id, revision_id, state_version, command_id, operation,
            actor_id, audit_reason, phase, round_number, item_id, item_position, opened_at, deadline, closed_at)
        SELECT t.session_id, t.revision_id, 3, {close}, 'FORCE_CLOSE', {host}, 'Local standings fixture',
               'FINISHED', t.round_number, t.item_id, t.item_position, t.opened_at, t.deadline, r.received_at
        FROM live_round_transitions t JOIN live_round_responses r ON r.session_id=t.session_id
             AND r.round_version=t.state_version WHERE r.id={accepted} AND t.session_id={sid};
        SELECT tie_time_us FROM live_round_scores
        WHERE response_id=@scoring_response AND earned_points=1 AND possible_points=1;
        COMMIT;""")
    local.require(len(result) == 1 and result[0].isdigit(), 'Expected a single scored Live response fixture.')
    run['tieTimeMicros'] = int(result[0])
    local.save_private(STATE, run)


def prepare_scoring_facts(run, reader, correct_answer, state_path):
    ids = local.identifier
    current = run['sessions']['current']
    sid, host, marker = map(ids, (current['id'], run['hostId'], current['marker']))
    scope = f'id={sid} AND host_id={host} AND create_command_id={marker}'
    local.require(local.sql(f"""UPDATE live_sessions SET standings_policy='END_OF_SESSION'
        WHERE {scope}; SELECT ROW_COUNT();""") == ['1'], 'Expected one scoring fixture session.')
    command, receipt = submit_prepared_response(run, reader, correct_answer)
    run['responseCommand'] = command
    run['responseReceipt'] = receipt
    local.save_private(state_path, run)


def finish_scoring_fixture(run, conformance=False):
    ids = local.identifier
    current = run['sessions']['current']
    sid, host, marker = map(ids, (current['id'], run['hostId'], current['marker']))
    accepted = ids(run['responseReceipt']['responseId'])
    close = ids(str(uuid.uuid4()))
    quiz_id = ids(run['quizId'])
    title = local.text_literal('Local Live response ' + str(uuid.UUID(run['marker'])))
    event_sql = ''
    if conformance:
        event = ids(str(uuid.uuid4()))
        # The conformance room has a saved outbox head from the opening. Queue the next sequence.
        event_sql = f"""INSERT INTO live_round_outbox_events (session_id,round_version,event_id,format_version,queued_at)
            SELECT session_id,state_version,{event},1,UTC_TIMESTAMP(6) FROM live_round_transitions
            WHERE session_id={sid} AND command_id={close};
            SELECT ROW_COUNT();"""
    # Host round control is internal; seed the final close but never insert a score.
    changed = local.sql(f"""START TRANSACTION;
        INSERT INTO live_round_transitions
        (session_id, revision_id, state_version, command_id, operation, actor_id, audit_reason,
            phase, round_number, item_id, item_position, opened_at, deadline, closed_at)
        SELECT t.session_id,t.revision_id,3,{close},'FORCE_CLOSE',{host},'Local scoring fixture',
               'FINISHED',t.round_number,t.item_id,t.item_position,t.opened_at,t.deadline,r.received_at
        FROM live_round_transitions t JOIN live_round_responses r
            ON r.session_id=t.session_id AND r.round_version=t.state_version
        JOIN live_sessions l ON l.id=t.session_id JOIN quizzes q ON q.quiz_id=l.quiz_id
        WHERE t.session_id={sid} AND r.id={accepted} AND l.host_id={host} AND l.create_command_id={marker}
          AND l.quiz_id={quiz_id} AND q.creator_id={host} AND q.title={title};
        SELECT ROW_COUNT();
        {event_sql}
        COMMIT;""")
    local.require(changed == (['1', '1'] if conformance else ['1']),
                  'Expected one final closure for the accepted response and the configured outbox event.')


def cleanup(owner, token, state_path=STATE):
    local.require(state_path.is_file() and state_path.stat().st_mode & 0o077 == 0, 'Expected private Live fixture state.')
    run = json.loads(state_path.read_text())
    local.require(run['hostId'] == owner['id'], 'Live response fixture owner differs from the prepared author.')
    ids = local.identifier
    quiz, host = ids(run['quizId']), ids(owner['id'])
    title = local.text_literal('Local Live response ' + str(uuid.UUID(run['marker'])))
    quiz_filter = f'quiz_id={quiz} AND creator_id={host} AND title={title}'
    quiz_state = local.single(local.sql(f'SELECT is_deleted FROM quizzes WHERE {quiz_filter};'), 'response quiz')
    local.require(quiz_state in ('0', '1'), 'Live response quiz UUID, owner or marker does not match.')
    responses = memberships = events = 0
    for prepared in run['sessions'].values():
        sid, marker = ids(prepared['id']), ids(prepared['marker'])
        scope = f'id={sid} AND host_id={host} AND quiz_id={quiz} AND create_command_id={marker}'
        if local.sql(f'SELECT COUNT(*) FROM live_sessions WHERE id={sid};') == ['0']:
            continue
        local.require(local.sql(f'SELECT COUNT(*) FROM live_sessions WHERE {scope};') == ['1'],
                      'Live response session UUID, owner or marker does not match.')
        child = f'session_id IN (SELECT id FROM live_sessions WHERE {scope})'
        child_scores = f'response_id IN (SELECT id FROM live_round_responses WHERE {child})'
        response_count, member_count, event_count, remaining = local.sql(f"""
            SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
            START TRANSACTION;
            SELECT COUNT(*) FROM live_round_responses WHERE {child};
            SELECT COUNT(*) FROM live_memberships WHERE {child};
            SELECT COUNT(*) FROM live_round_outbox_events WHERE {child};
            DELETE FROM live_scoring_work WHERE {child_scores};
            DELETE FROM live_standings_publications WHERE {child};
            DELETE FROM live_standings_score_revisions WHERE {child_scores};
            DELETE FROM live_round_scores WHERE {child_scores};
            DELETE FROM live_round_responses WHERE {child};
            DELETE FROM live_round_outbox_streams WHERE {child};
            DELETE FROM live_round_outbox_events WHERE {child};
            DELETE FROM live_round_transitions WHERE {child};
            DELETE FROM live_memberships WHERE {child};
            DELETE FROM live_join_grants WHERE {child};
            DELETE FROM live_sessions WHERE {scope};
            SELECT COUNT(*) FROM live_sessions WHERE id={sid};
            COMMIT;""")
        local.require(remaining == '0', 'The Live response session was not removed.')
        responses += int(response_count)
        memberships += int(member_count)
        events += int(event_count)
    if quiz_state == '0':
        local.api('DELETE', '/api/v1/quizzes/' + run['quizId'], token=token, expected=204)
    local.require(local.sql(f'SELECT is_deleted FROM quizzes WHERE {quiz_filter};') == ['1'], 'The quiz was not archived.')
    if 'questionId' in run:
        question_filter = f'id={ids(run["questionId"])} AND source_owner_id={host} AND question={title}'
        question_state = local.single(local.sql(f'SELECT is_deleted FROM questions WHERE {question_filter};'), 'response question')
        local.require(question_state in ('0', '1'), 'Live response question UUID, owner or marker does not match.')
        if question_state == '0':
            local.api('DELETE', '/api/v1/questions/' + run['questionId'], token=token, expected=204)
        local.require(local.sql(f'SELECT is_deleted FROM questions WHERE {question_filter};') == ['1'],
                      'The disposable question was not archived.')
    state_path.unlink()
    print(f'Guarded cleanup verified: {responses} responses, {memberships} memberships and {events} outbox events removed.')


def main():
    local.require(len(sys.argv) == 2 and sys.argv[1] in (
        'prepare', 'prepare-resume', 'prepare-standings', 'prepare-late-admission', 'prepare-current-question',
        'prepare-scoring', 'prepare-stream', 'prepare-conformance', 'finish-conformance', 'release-stream',
        'cleanup', 'cleanup-late-admission', 'cleanup-current-question', 'cleanup-scoring', 'cleanup-stream',
        'cleanup-conformance'),
        'Choose a Live fixture prepare or cleanup command.')
    operation = sys.argv[1]
    descriptor = os.open(local.ROOT / 'server/local/fixtures.lock', os.O_CREAT | os.O_RDWR, 0o600)
    with os.fdopen(descriptor, 'w') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        local.check_target()
        personas, groups = local.load_definitions()
        local.require(local.STATE_PATH.is_file() and local.ACCESS_DATA_PATH.is_file(), 'Prepare the standard local accounts first.')
        state = local.load_state(personas)
        owner = state['users']['author_a']
        token = local.login(owner)
        try:
            if operation.startswith('prepare'):
                prepare(groups, state, owner, token,
                        resume=operation in ('prepare-resume', 'prepare-stream', 'prepare-conformance'),
                        standings=operation == 'prepare-standings', late_admission=operation == 'prepare-late-admission',
                        current_question=operation == 'prepare-current-question',
                        scoring=operation in ('prepare-scoring', 'prepare-conformance'),
                        stream=operation == 'prepare-stream', conformance=operation == 'prepare-conformance')
            elif operation == 'finish-conformance':
                local.require(CONFORMANCE_STATE.is_file() and CONFORMANCE_STATE.stat().st_mode & 0o077 == 0,
                              'Prepare a private Live conformance fixture first.')
                run = json.loads(CONFORMANCE_STATE.read_text())
                local.require(run['hostId'] == owner['id'], 'The conformance fixture belongs to another author.')
                finish_scoring_fixture(run, conformance=True)
                print('The prepared conformance round is closed.')
            elif operation == 'release-stream':
                release_stream(owner)
            else:
                state_path = {'cleanup-late-admission': LATE_ADMISSION_STATE,
                              'cleanup-current-question': CURRENT_QUESTION_STATE,
                              'cleanup-scoring': SCORING_STATE, 'cleanup-stream': STREAM_STATE,
                              'cleanup-conformance': CONFORMANCE_STATE}.get(operation, STATE)
                cleanup(owner, token, state_path)
        finally:
            local.api('POST', '/api/v1/auth/logout', token=token, expected=204)


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
