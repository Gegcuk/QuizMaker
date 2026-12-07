#!/usr/bin/env python3
"""Prepare and remove synthetic current/expired rounds in the dedicated local stack."""

import copy
import fcntl
import hashlib
import json
import os
from pathlib import Path
import secrets
import sys
import uuid


sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
import local_api_fixtures as local


STATE = local.ROOT / 'postman/data/LiveResponses.private.json'


def prepare(groups, state, owner, token):
    local.require(not STATE.exists(), 'Clean up the previous Live response fixture first.')
    swagger = local.api('GET', '/v3/api-docs/live')
    operation = swagger['paths']['/api/v2/live/sessions/{sessionId}/responses']['post']
    local.require(operation['operationId'] == 'submitLiveRoundResponse', 'The Live response operation must be enabled.')
    template = next(group for group in groups if group['key'] == 'java-basics')
    marker = str(uuid.uuid4())
    title = 'Local Live response ' + marker
    quiz = local.api('POST', '/api/v1/quizzes', {**template['quiz'], 'title': title}, token, expected=201)['quizId']
    run = {'quizId': quiz, 'hostId': owner['id'], 'marker': marker, 'sessions': {}}
    local.save_private(STATE, run)

    question = copy.deepcopy(next(q['request'] for q in template['questions'] if q['request']['type'] == 'TRUE_FALSE'))
    question['questionText'] = title
    question['quizIds'] = [quiz]
    run['questionId'] = local.api('POST', '/api/v1/questions', question, token, expected=201)['questionId']
    local.save_private(STATE, run)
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
    for role, opened in [('current', 'UTC_TIMESTAMP(6)'), ('expired', 'UTC_TIMESTAMP(6) - INTERVAL 320 SECOND')]:
        prepared = {'id': str(uuid.uuid4()), 'marker': str(uuid.uuid4()), 'grant': secrets.token_urlsafe(32)}
        run['sessions'][role] = prepared
        statements.extend(session_sql(run, prepared, participant, revision, opened))
    local.save_private(STATE, run)
    local.sql('START TRANSACTION;\n' + '\n'.join(statements) + '\nCOMMIT;')
    print('Live response fixture ready. Load the private file into the local environment Value.')


def session_sql(run, prepared, participant, revision, opened):
    ids = local.identifier
    sid, host, qid = (ids(value) for value in (prepared['id'], run['hostId'], run['quizId']))
    command = ids(prepared['marker'])
    grant, membership, join, start, opening = (ids(str(uuid.uuid4())) for _ in range(5))
    digest = hashlib.sha256(prepared['grant'].encode('ascii')).hexdigest()
    return [f'SET @opened={opened};', f"""INSERT INTO live_sessions
        (id,host_id,quiz_id,revision_id,create_command_id,start_command_id,mode,config_version,capacity,
         round_seconds,state_version,created_at,started_at)
        VALUES ({sid},{host},{qid},{revision},{command},{start},'INDIVIDUAL',1,2,300,1,
                @opened - INTERVAL 2 SECOND,@opened);""", f"""INSERT INTO live_join_grants
        (id,session_id,participant_id,credential_digest,expires_at)
        VALUES ({grant},{sid},{participant},UNHEX('{digest}'),UTC_TIMESTAMP(6) + INTERVAL 20 MINUTE);""",
        f"""INSERT INTO live_memberships(id,session_id,participant_id,grant_id,command_id,admitted_at)
        VALUES ({membership},{sid},{participant},{grant},{join},@opened - INTERVAL 1 SECOND);""",
        f"""INSERT INTO live_round_transitions
        (session_id,revision_id,state_version,command_id,operation,actor_id,phase,round_number,
         item_id,item_position,opened_at,deadline)
        VALUES ({sid},{revision},2,{opening},'OPEN_NEXT',{host},'OPEN',1,{ids(run['itemId'])},0,
                @opened,@opened + INTERVAL 300 SECOND);"""]


def cleanup(owner, token):
    local.require(STATE.is_file() and STATE.stat().st_mode & 0o077 == 0, 'Expected private Live response state.')
    run = json.loads(STATE.read_text())
    local.require(run['hostId'] == owner['id'], 'Live response fixture owner differs from the prepared author.')
    ids = local.identifier
    quiz, host = ids(run['quizId']), ids(owner['id'])
    title = local.text_literal('Local Live response ' + str(uuid.UUID(run['marker'])))
    quiz_filter = f'quiz_id={quiz} AND creator_id={host} AND title={title}'
    quiz_state = local.single(local.sql(f'SELECT is_deleted FROM quizzes WHERE {quiz_filter};'), 'response quiz')
    local.require(quiz_state in ('0', '1'), 'Live response quiz UUID, owner or marker does not match.')
    responses = memberships = 0
    for prepared in run['sessions'].values():
        sid, marker = ids(prepared['id']), ids(prepared['marker'])
        scope = f'id={sid} AND host_id={host} AND quiz_id={quiz} AND create_command_id={marker}'
        if local.sql(f'SELECT COUNT(*) FROM live_sessions WHERE id={sid};') == ['0']:
            continue
        local.require(local.sql(f'SELECT COUNT(*) FROM live_sessions WHERE {scope};') == ['1'],
                      'Live response session UUID, owner or marker does not match.')
        child = f'session_id IN (SELECT id FROM live_sessions WHERE {scope})'
        response_count, member_count, remaining = local.sql(f"""START TRANSACTION;
            SELECT COUNT(*) FROM live_round_responses WHERE {child};
            SELECT COUNT(*) FROM live_memberships WHERE {child};
            DELETE FROM live_round_responses WHERE {child};
            DELETE FROM live_round_transitions WHERE {child};
            DELETE FROM live_memberships WHERE {child};
            DELETE FROM live_join_grants WHERE {child};
            DELETE FROM live_sessions WHERE {scope};
            SELECT COUNT(*) FROM live_sessions WHERE id={sid};
            COMMIT;""")
        local.require(remaining == '0', 'The Live response session was not removed.')
        responses += int(response_count)
        memberships += int(member_count)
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
    STATE.unlink()
    print(f'Guarded cleanup verified: {responses} response rows and {memberships} memberships removed.')


def main():
    local.require(sys.argv[1:] in (['prepare'], ['cleanup']), 'Choose prepare or cleanup.')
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
            if sys.argv[1] == 'prepare':
                prepare(groups, state, owner, token)
            else:
                cleanup(owner, token)
        finally:
            local.api('POST', '/api/v1/auth/logout', token=token, expected=204)


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
