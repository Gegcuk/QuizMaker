"""Use the verified JAR and the existing localhost stack for D38."""
import base64
import copy
from datetime import datetime, timedelta, timezone
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid
import zipfile
from urllib.error import HTTPError
from urllib.request import Request

from assigned_scenario import label
from formal_assignment import CONFIG, FIXTURES, example, execute, local, scenario_scope_sql, switch_app


PREFIX = 'quizmaker-668-postman-'
LABEL = 'quizmaker.formal-exam-conformance-fixture'
CATALOG = re.compile(r'quizmaker_668_[a-f0-9]{12}')
FOLDER = '60 Formal exam D38'
DEADLINE_FOLDER = '65 Formal exam deadline extensions'
ADJUSTMENT_FOLDER = '66 Formal exam attempt adjustments'
GRANT = '/api/v1/assignments/{assignmentId}/extra-attempt-grants'
RESTORE = '/api/v1/assignments/{assignmentId}/attempt-restorations'
START = '/api/v2/attempts/assignments/{assignmentId}/formal'
EXTRA_TIME = '/api/v1/assignments/{assignmentId}/accommodation-grants'
OFFER = START + '/accommodation/preview'
ACCEPT = START + '/accommodation/start'
PARTICIPANT = '/api/v2/attempts/{attemptId}'
QUIZ_PUBLICATION = '/api/v1/quizzes/{quizId}/publications'
RELEASE_CONFIGURATION = '/api/v1/quizzes/{quizId}/revisions/{revisionId}/release-configurations'
ASSIGNMENT_PUBLICATION = '/api/v1/assignments/{assignmentId}/publish'


def database(statement, catalog=None):
    args = ['exec', '-i', local.MYSQL, 'sh', '-c',
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --user=root --batch --skip-column-names "$@"', 'mysql']
    if catalog:
        local.require(CATALOG.fullmatch(catalog), 'Unexpected D38 catalog.')
        args += ['--database', catalog]
    return local.docker(*args, stdin=statement).splitlines()


def prepare(root, deadlines=False, adjustments=False):
    local.check_target()
    local.require(label('com.docker.compose.project.config_files') == str(CONFIG) and not label(LABEL),
                  'Another fixture owns the localhost application.')
    jars = list((local.ROOT / 'target').glob('QuizMaker-*.jar'))
    local.require(len(jars) == 1, 'Expected one verified backend JAR.')
    jar = jars[0]
    catalog = 'quizmaker_668_' + uuid.uuid4().hex[:12]
    local.save_private(root / 'runtime.json', {'catalog': catalog})
    classes = root / 'classes'
    classes.mkdir()
    with zipfile.ZipFile(jar) as archive:
        for member in archive.namelist():
            if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                archive.extract(member, root)
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    execute([str(Path(java) / 'bin/javac'), '--release', '17', '-d', str(classes), '-cp',
             f'{root}/BOOT-INF/classes:{root}/BOOT-INF/lib/*', str(FIXTURES / 'AssignedScenarioLocal.java'),
             str(FIXTURES / 'FormalExamLocal.java')], root / 'compile.log')
    database(f"CREATE DATABASE `{catalog}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; "
             f"GRANT ALL PRIVILEGES ON `{catalog}`.* TO 'quizmaker'@'%';")
    flags = ('FORMAL_EXAM_FLOW', 'FORMAL_EXAM_START', 'FORMAL_EXAM_RESULTS', 'FLAT_DELIVERY', 'PARTICIPANT_VIEW',
             'NAVIGATION_COMMANDS', 'RESPONSE_ACCEPTANCE', 'SUBMISSION')
    overlay = root / 'overlay.json'
    local.save_private(overlay, {'services': {'app': {
        'labels': {LABEL: catalog},
        'entrypoint': ['java', '-Dloader.path=/q668/', '-Dloader.main=FormalExamLocal',
                       '-cp', '/app/app.jar', 'org.springframework.boot.loader.launch.PropertiesLauncher',
                       '--spring.config.additional-location=file:/app/config/application-local.properties'],
        'environment': {
            **dict.fromkeys((f'QUIZMAKER_ATTEMPTS_{flag}_ENABLED' for flag in flags), 'true'),
            'QUIZMAKER_ASSIGNMENTS_DRAFTS_ENABLED': 'true',
            'QUIZMAKER_ASSIGNMENTS_PUBLICATION_ENABLED': 'true',
            'QUIZMAKER_ASSIGNMENTS_DEADLINE_EXTENSIONS_ENABLED': str(deadlines).lower(),
            'QUIZMAKER_ASSIGNMENTS_ATTEMPT_ADJUSTMENTS_ENABLED': str(adjustments).lower(),
            'QUIZMAKER_RESULTS_RELEASE_CONFIGURATION_ENABLED': 'true',
            'QUIZMAKER_ATTEMPTS_FORMAL_EXAM_RESULT_BATCH_SIZE': '20',
            'QUIZMAKER_ATTEMPTS_FORMAL_EXAM_RESULT_POLL_DELAY': 'PT0.5S',
            'QUIZMAKER_ATTEMPT_EXPIRY_ENABLED': 'true',
            'QUIZMAKER_ATTEMPT_EXPIRY_BATCH_SIZE': '20',
            'QUIZMAKER_ATTEMPT_EXPIRY_POLL_DELAY': 'PT0.5S',
            'QUIZMAKER_ATTEMPT_SELECTION_SEED_KEY_VERSION': '7',
            'QUIZMAKER_ATTEMPT_SELECTION_SEED_KEY_BASE64': base64.b64encode(bytes(32)).decode(),
            'SPRING_DATASOURCE_URL': f'jdbc:mysql://mysql:3306/{catalog}'
            '?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'},
        'volumes': [f'{jar}:/app/app.jar:ro', f'{classes}:/q668:ro']}}})
    switch_app(root, overlay)
    with jar.open('rb') as artifact:
        digest = hashlib.file_digest(artifact, 'sha256').hexdigest()
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0] == digest,
                  'The localhost application JAR differs from the verified build.')
    (root / 'jar.sha256').write_text(digest + '\n')
    return catalog


def contract(root):
    specifications = {}
    for name, route in {'discovery': '/api/v1/api-summary', 'auth': '/v3/api-docs/auth',
                        'quizzes': '/v3/api-docs/quizzes', 'assignments': '/v3/api-docs/assignments',
                        'attempts-v2': '/v3/api-docs/attempts-v2'}.items():
        specifications[name] = local.api('GET', route)
        local.save_private(root / (name + '.json'), specifications[name])
    return specifications


def command(path, body, token, key, expected=200):
    request = Request(local.BASE_URL + path, method='POST', data=json.dumps(body).encode(), headers={
        'Accept': 'application/json', 'Content-Type': 'application/json', 'Idempotency-Key': key,
        'Authorization': f'Bearer {token}'})
    try:
        response = local.HTTP.open(request, timeout=30)
    except HTTPError as rejected:
        response = rejected
    with response:
        local.require(response.status == expected, f'Formal command returned HTTP {response.status}; expected {expected}.')
        return json.load(response), response.headers


def restart(root, phase, pause=False):
    overlay = root / 'overlay.json'
    settings = json.loads(overlay.read_text())
    app = settings['services']['app']
    app['labels'][LABEL + '-phase'] = phase
    if pause:
        app['environment']['QUIZMAKER_ATTEMPTS_FORMAL_EXAM_START_ENABLED'] = 'false'
    previous = local.docker('inspect', '--format', '{{.Id}}', local.APP)
    local.save_private(overlay, settings)
    switch_app(root, overlay)
    local.require(local.docker('inspect', '--format', '{{.Id}}', local.APP) != previous,
                  'Expected a new application container.')
    local.require(local.docker('exec', local.APP, 'sha256sum', '/app/app.jar').split()[0]
                  == (root / 'jar.sha256').read_text().strip(), 'The restarted application JAR changed.')


def form_rows(catalog, attempt, form):
    return [row.split('\t') for row in database(f"""
        SELECT LOWER(BIN_TO_UUID(i.id)), LOWER(BIN_TO_UUID(i.source_item_id)), LOWER(BIN_TO_UUID(a.id))
        FROM attempt_form_item i LEFT JOIN attempt_accepted_response a
            ON a.form_id=i.form_id AND a.form_item_id=i.id AND a.attempt_id={local.identifier(attempt)}
        WHERE i.form_id={local.identifier(form)} ORDER BY i.position;
        """, catalog)]


def prepare_active_restart(root, catalog, paths, learner, assignment, launch, start_key, closes_at):
    token = local.login(learner)
    try:
        started, _ = command(START.format(assignmentId=assignment), launch, token, start_key)
        local.require(started['replayed'] is False, 'Expected a new formal start.')
        attempt, form = started['attemptId'], started['formId']
        route = PARTICIPANT.format(attemptId=attempt)
        first = local.api('GET', route + '/form', token=token)
        local.require(first['formId'] == form and len(first['items']) == 1
                      and first['items'][0]['position'] == 0, 'Expected the first item of the saved form.')
        next_item = example(paths[PARTICIPANT + '/navigation/next']['post'], 'next')
        next_item.update(expectedStateVersion=first['stateVersion'], expectedNavigationVersion=first['navigation']['version'])
        command(route + '/navigation/next', next_item, token, str(uuid.uuid4()), expected=409)
        answer = example(paths[PARTICIPANT + '/responses']['post'])
        answer.update(formItemId=first['items'][0]['id'], expectedStateVersion=first['stateVersion'])
        answer_key, move_key = (str(uuid.uuid4()) for _ in range(2))
        accepted, _ = command(route + '/responses', answer, token, answer_key)
        local.require(accepted['replayed'] is False and 'feedback' not in accepted,
                      'Expected an original acceptance with feedback withheld.')
        next_item['expectedStateVersion'] = accepted['stateVersion']
        moved, _ = command(route + '/navigation/next', next_item, token, move_key)
        view = local.api('GET', route, token=token)
        local.require(moved['replayed'] is False and view['execution'] == 'IN_PROGRESS'
                      and view['timingDetails']['effectiveDeadline'] == closes_at,
                      'Expected an active exam with the captured deadline.')
        rows = form_rows(catalog, attempt, form)
        local.require(len(rows) == 20 and rows[0][0] == answer['formItemId']
                      and rows[0][2] == accepted['acceptedResponseId'] and rows[1][0] == moved['formItemId']
                      and all(row[2] == 'NULL' for row in rows[1:]), 'Expected the original answer and ordered form.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    restart(root, 'active-resume')
    local.require(form_rows(catalog, attempt, form) == rows,
                  'The active restart changed the accepted answer or the twenty ordered items.')
    token = local.login(learner)
    try:
        resumed = local.api('GET', route, token=token)
        second = local.api('GET', route + '/form', token=token)
        local.require(resumed['execution'] == 'IN_PROGRESS' and resumed['formId'] == form
                      and resumed['timingDetails']['effectiveDeadline'] == view['timingDetails']['effectiveDeadline'],
                      'The active restart changed the form, execution state or saved deadline.')
        local.require(second['formId'] == form and len(second['items']) == 1
                      and second['items'][0]['id'] == moved['formItemId'] and second['items'][0]['position'] == 1
                      and second['navigation']['version'] == moved['navigation']['version'],
                      'Expected the saved second item before replaying any command.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    observation = 'Recreated the active application and verified the same second item, deadline, answer and ordered form.'
    (root / 'active-restart.log').write_text(observation + '\n')
    print(observation, flush=True)
    return {'d38ResumeAttempt': attempt, 'd38ResumeForm': form, 'd38ResumeItem': moved['formItemId'],
            'd38AnswerKey': answer_key, 'd38AnswerBody': json.dumps(answer), 'd38AnswerAck': json.dumps(accepted),
            'd38MoveKey': move_key, 'd38MoveBody': json.dumps(next_item), 'd38MoveAck': json.dumps(moved)}


def seed(root, catalog, specs, deadlines=False, adjustments=False, *, accommodation_peer=None):
    accommodations = accommodation_peer is not None
    local.sql = lambda statement: database(statement, catalog)
    local.STATE_PATH = root / 'users.private.json'
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    for persona in personas:
        if persona['key'] in ('author_a', 'author_b', 'reader'):
            local.seed_user(persona, state)
    teacher, learner = (state['users'][name] for name in ('author_a', 'reader'))
    other = accommodation_peer if accommodations else state['users']['author_b']
    roles = [
            ('d38-teacher', (teacher,), ('QUIZ_UPDATE', 'ASSIGNMENT_CREATE', 'ASSIGNMENT_PUBLISH')),
            ('d38-participant', (learner, other), ('ATTEMPT_CREATE', 'ATTEMPT_READ'))]
    if deadlines:
        roles += [('deadline-teacher', (teacher,), ('ASSIGNMENT_EXTEND_DEADLINE', 'ATTEMPT_EXTEND_TIME')),
                  ('deadline-foreign', (other,), ('ASSIGNMENT_EXTEND_DEADLINE',))]
    if adjustments:
        roles += [('adjustment-authority', (teacher, other), ('ASSIGNMENT_MANAGE_ATTEMPTS',))]
    if accommodations:
        roles += [('time-manager', (teacher,), ('ASSIGNMENT_MANAGE_ACCOMMODATIONS',))]
    for name, accounts, permissions in roles:
        permissions_sql = ','.join(map(local.text_literal, permissions))
        assignments_sql = ','.join(f'({local.identifier(account["id"])}, @role)' for account in accounts)
        database(f"""
            INSERT INTO roles(role_name,is_default) VALUES ({local.text_literal(name + '-' + uuid.uuid4().hex[:8])},FALSE);
            SET @role=LAST_INSERT_ID();
            INSERT INTO role_permissions(role_id,permission_id)
                SELECT @role,permission_id FROM permissions WHERE permission_name IN ({permissions_sql});
            INSERT INTO user_roles(user_id,role_id) VALUES {assignments_sql};
            """, catalog)

    group = copy.deepcopy(next(value for value in groups if value['ownerPersona'] == 'author_a'))
    template = next(question for question in group['questions'] if question['request']['type'] == 'TRUE_FALSE')
    group['quiz']['title'] = 'D38 scheduled result ' + str(uuid.uuid4())
    group['questions'] = []
    for index in range(40):
        question = copy.deepcopy(template)
        question['key'] = f'formal-exam-{index}'
        question['request'].update(questionText=f'Item {index + 1}. Water is made of hydrogen and oxygen.', content={'answer': True})
        group['questions'].append(question)

    assignment, roster, start_key = (str(uuid.uuid4()) for _ in range(3))
    token = local.login(teacher)
    try:
        local.seed_set(group, state, token)
        saved = state['sets'][group['key']]
        quiz_id = saved['id']
        quiz_paths = specs['quizzes']['paths']
        flat = example(quiz_paths[QUIZ_PUBLICATION]['post'])
        flat.update(commandId=str(uuid.uuid4()), questionOrder=list(saved['questions'].values()))
        revision = local.api('POST', QUIZ_PUBLICATION.format(quizId=quiz_id), flat, token)['quizRevisionId']
        members = [learner['id'], other['id']] if accommodations else [learner['id']]
        database(scenario_scope_sql(assignment, teacher['id'], revision, roster, members), catalog)
        now = datetime.now(timezone.utc).replace(microsecond=0)
        window = 3600 if accommodations else (300 if deadlines or adjustments else 120)
        close = now + timedelta(seconds=window)
        closes_at = close.isoformat().replace('+00:00', 'Z')
        scheduled = example(quiz_paths[RELEASE_CONFIGURATION + '/preview']['post'])
        scheduled['schedule'].update(localTime=close.replace(tzinfo=None).isoformat(), zoneId='UTC', offset='Z')
        release_request = example(quiz_paths[RELEASE_CONFIGURATION]['post'])
        release_request.update(commandId=str(uuid.uuid4()), expectedVersion=0, rule=scheduled)
        release_id = local.api('POST', RELEASE_CONFIGURATION.format(quizId=quiz_id, revisionId=revision), release_request, token)['id']
        assignment_paths = specs['assignments']['paths']
        draft = example(assignment_paths['/api/v1/assignments/drafts']['post'], 'Formal exam')
        draft.update(assignmentId=assignment, commandId=str(uuid.uuid4()))
        definition = draft['configuration']
        definition.update(quizRevisionId=revision, availability={'closesAt': closes_at})
        definition['audience'].update(sourceVersionId=roster, memberIds=members)
        definition['policy']['formalExam'].update(examTimeZone='UTC', policyReleaseConfigurationId=release_id)
        draft_version = local.api('POST', '/api/v1/assignments/drafts', draft, token, expected=201)['version']
        publish = example(assignment_paths[ASSIGNMENT_PUBLICATION]['post'])
        publish['expectedVersion'] = draft_version
        published, _ = command(ASSIGNMENT_PUBLICATION.format(assignmentId=assignment), publish, token, str(uuid.uuid4()))
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)

    attempt_paths = specs['attempts-v2']['paths']
    launch = example(attempt_paths[START]['post'])
    launch.update(publicationId=published['publicationId'], publicationNumber=published['publicationNumber'])
    values = {'baseUrl': local.BASE_URL, 'd38Assignment': assignment, 'd38Revision': revision,
              'd38StartKey': start_key, 'd38StartBody': json.dumps(launch), 'd38Deadline': closes_at}
    if deadlines:
        values.update(deadline_values(specs, published['version'], close))
    elif adjustments:
        values.update(adjustment_values(specs, published['version'], learner['id']))
    elif accommodations:
        values.update(accommodation_values(specs, teacher, learner, assignment, published['version'],
                                           launch, start_key, now, close))
    else:
        values.update(prepare_active_restart(root, catalog, attempt_paths, learner, assignment, launch, start_key, closes_at))
    for prefix, account in [('d38Learner', learner), ('d38Outsider', other), ('d38Teacher', teacher)]:
        if not (deadlines or adjustments or accommodations) and account == teacher:
            continue
        if accommodations and account == other:
            continue
        values.update({prefix + field.capitalize(): account[field] for field in ('username', 'password')})
    local.save_private(root / 'runner.private.json', {'name': 'Disposable D38 fixture', '_postman_variable_scope': 'environment',
        'values': [{'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items()]})
    return assignment, learner, launch, start_key, release_id


def accommodation_values(specs, teacher, learner, assignment, version, launch, key, now, close):
    paths = specs['attempts-v2']['paths']
    grants = specs['accommodations']['paths']
    create = grants[EXTRA_TIME]['post']
    revoke = grants[EXTRA_TIME + '/{grantId}/revoke']['post']
    local.require(create['operationId'] == 'grantAssignmentAccommodation'
                  and revoke['operationId'] == 'revokeAssignmentAccommodation'
                  and paths[OFFER]['post']['operationId'] == 'previewAccommodatedExam'
                  and paths[ACCEPT]['post']['operationId'] == 'startAccommodatedExam',
                  'Expected the grant, revoke, preview and confirmation contracts.')
    grant = example(create)
    grant.update(expectedVersion=version, learnerId=learner['id'], effectiveFrom=now.isoformat().replace('+00:00', 'Z'),
                 expiresAt=close.isoformat().replace('+00:00', 'Z'))
    local.require(grant['code'] == 'EXTRA_TIME_50', 'Expected the documented half-time increase.')
    token = local.login(teacher)
    try:
        granted, _ = command(EXTRA_TIME.format(assignmentId=assignment), grant, token, str(uuid.uuid4()))
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    token = local.login(learner)
    try:
        offer, _ = command(OFFER.format(assignmentId=assignment), launch, token, key)
        local.require(offer['timing']['nominalSeconds'] == 2700 and not offer['timing']['cappedByClose'],
                      'Expected a full 45-minute offer before granting consent.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    confirmation = example(paths[ACCEPT]['post'])
    confirmation.update(launch, offerReference=offer['offerReference'])
    withdrawal = example(revoke)
    withdrawal.update(expectedVersion=granted['version'])
    return dict(timeGrant=granted['grantId'], timeRevokeKey=str(uuid.uuid4()), timeRevokeBody=json.dumps(withdrawal),
                timeConfirmation=json.dumps(confirmation))


def start_ordinary_after_rollback(assignment, peer, values):
    token = local.login(peer)
    try:
        started, _ = command(START.format(assignmentId=assignment), json.loads(values['d38StartBody']),
                             token, str(uuid.uuid4()), expected=200)
        local.require(started['replayed'] is False and started['quizRevisionId'] == values['d38Revision'],
                      'Rollback must allow a fresh ordinary start on the same publication.')
        view = local.api('GET', PARTICIPANT.format(attemptId=started['attemptId']), token=token)
        timing = view['timingDetails']
        start = datetime.fromisoformat(timing['startedAt'].replace('Z', '+00:00'))
        deadline = datetime.fromisoformat(timing['effectiveDeadline'].replace('Z', '+00:00'))
        local.require(view['attemptId'] == started['attemptId'] and view['execution'] == 'IN_PROGRESS'
                      and 'accommodation' not in timing and not timing['expired']
                      and deadline - start == timedelta(seconds=1800),
                      'The ordinary participant must receive exactly 30 minutes without an increase.')
        return started['attemptId']
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)


def verify_accommodation_restart(root, catalog, assignment, learner, peer, configure):
    # Read back the original private input. The command key and body must survive a lost HTTP response.
    values = {v['key']: v['value'] for v in json.loads((root / 'runner.private.json').read_text())['values']}
    identity = local.identifier(assignment)
    query = f"""
        SELECT LOWER(BIN_TO_UUID(b.formal_participant_id)), LOWER(BIN_TO_UUID(b.attempt_id)),
               LOWER(BIN_TO_UUID(g.grant_id)), g.grant_version,
               t.duration_seconds, t.effective_deadline
        FROM attempt_assignment_start_binding b
        JOIN attempt_timing t USING (attempt_id)
        LEFT JOIN attempt_accommodation_grant g USING (attempt_id)
        WHERE b.assignment_id={identity} ORDER BY b.attempt_id
    """
    rows = database(query, catalog)
    local.require(len(rows) == 1, 'Expected one committed start with one captured grant.')
    participant, attempt, grant, version, seconds, deadline = rows[0].split('\t')
    local.require((participant, grant, version, seconds) == (learner['id'], values['timeGrant'], '1', '2700'),
                  'The original grant version and timer must survive revocation.')
    path = PARTICIPANT.format(attemptId=attempt)
    configure(QUIZMAKER_ATTEMPTS_ACCOMMODATION_API_ENABLED='false',
              QUIZMAKER_ASSIGNMENTS_ACCOMMODATION_GRANTS_ENABLED='false')
    paths = local.api('GET', '/v3/api-docs/attempts-v2')['paths']
    local.require(paths[START]['post']['operationId'] == 'startFormalExamAttempt'
                  and not any(p in paths for p in (ACCEPT, OFFER, PARTICIPANT + '/accommodation')),
                  'Disabling accommodations must preserve ordinary D38 without the optional routes.')
    groups = local.api('GET', '/api/v1/api-summary')['groups']
    local.require(not any(group['group'] == 'accommodations' for group in groups),
                  'Grant administration must disappear from discovery on rollback.')
    token = local.login(learner)
    try:
        timing = local.api('GET', path, token=token)['timingDetails']
        local.require('accommodation' not in timing and not timing['expired'],
                      'A rollback must preserve the active timer without the optional representation.')
        local.require(datetime.fromisoformat(timing['effectiveDeadline'].replace('Z', '+00:00'))
                      == datetime.fromisoformat(deadline).replace(tzinfo=timezone.utc),
                      'The resumed deadline must equal the one stored before restart.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    ordinary = start_ordinary_after_rollback(assignment, peer, values)
    both = database(query, catalog)
    local.require(len(both) == 2 and rows[0] in both and ordinary != attempt,
                  'Expected the original attempt and one new ordinary start.')
    peer_row = next(row for row in both if row != rows[0]).split('\t')
    local.require(peer_row[:5] == [peer['id'], ordinary, 'NULL', 'NULL', '1800'],
                  'The second learner must have a base timer and no captured grant.')
    configure(QUIZMAKER_ATTEMPTS_ACCOMMODATION_API_ENABLED='true',
              QUIZMAKER_ASSIGNMENTS_ACCOMMODATION_GRANTS_ENABLED='true',
              QUIZMAKER_ATTEMPTS_FORMAL_EXAM_START_ENABLED='false')
    token = local.login(learner)
    try:
        route = ACCEPT.format(assignmentId=assignment)
        confirmation = json.loads(values['timeConfirmation'])
        replay, _ = command(route, confirmation, token, values['d38StartKey'])
        resumed = local.api('GET', path, token=token)['timingDetails']
        local.require(replay['status'] == 'STARTED' and replay['start']['replayed'] is True
                      and replay['start']['attemptId'] == attempt and replay['timing'] == resumed['accommodation']
                      and replay['timing']['deadline'] == timing['effectiveDeadline'] == resumed['effectiveDeadline'],
                      'Paused replay must recover the original attempt and deadline after restart.')
        problem, headers = command(route, confirmation, token, str(uuid.uuid4()), expected=503)
        local.require(problem.get('code') == 'TARGET_EXECUTION_TEMPORARILY_PAUSED' and headers.get('Retry-After') == '900',
                      'A fresh command must honor the formal-start pause.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    local.require(database(query, catalog) == both, 'Restart or replay changed the captured timing or grant.')


def adjustment_values(specs, version, learner):
    paths = specs['assignments']['paths']
    grant, restore = (paths[path]['post'] for path in (GRANT, RESTORE))
    local.require(grant['operationId'] == 'grantFormalExamAttempts'
                  and restore['operationId'] == 'restoreFormalExamAttempt',
                  'Both attempt adjustment operations must be documented.')
    grant_body = example(grant)
    restore_body = example(restore)
    for body in (grant_body, restore_body):
        body.update(learnerId=learner, expectedVersion=version)
    local.require(grant_body['amount'] == 1 and grant_body['confirmed'] and restore_body['confirmed'],
                  'Expected a confirmed single-attempt grant and a confirmed restoration example.')
    return {'d38GrantKey': str(uuid.uuid4()), 'd38GrantBody': json.dumps(grant_body),
            'd38RestoreKey': str(uuid.uuid4()), 'd38RestoreBody': json.dumps(restore_body)}


def verify_adjustments(catalog, assignment):
    identity = local.identifier(assignment)
    observed = database(f"""
        SELECT (SELECT COUNT(*) FROM formal_attempt_adjustments WHERE assignment_id={identity}),
               (SELECT COUNT(*) FROM formal_attempt_adjustments WHERE assignment_id={identity}
                   AND restored_attempt_id IS NULL AND amount=1),
               (SELECT COUNT(*) FROM execution_audit_fact f JOIN formal_attempt_adjustments a ON a.id=f.fact_id
                   WHERE a.assignment_id={identity} AND f.operation IN ('GRANT_EXAM_ATTEMPTS','RESTORE_EXAM_ATTEMPT')),
               (SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE assignment_id={identity}),
               (SELECT COUNT(*) FROM assignment_attempt_policy_freezes WHERE assignment_id={identity});
        """, catalog)
    local.require(observed == ['2\t1\t2\t1\t1'],
                  'Expected one grant, one restoration, two audit facts, the original start and frozen terms.')


def deadline_values(specs, version, close):
    paths = specs['assignments']['paths']
    overall = paths['/api/v1/assignments/{assignmentId}/deadline-extensions']['post']
    personal = paths['/api/v1/assignments/{assignmentId}/attempts/{attemptId}/time-extensions']['post']
    local.require(overall['operationId'] == 'extendFormalExamDeadline'
                  and personal['operationId'] == 'extendFormalExamAttemptTime'
                  and any(group['group'] == 'assignments' for group in specs['discovery']['groups']),
                  'The formal extension operations are unavailable in the local contract.')
    exam_body = example(overall)
    new_close = (close + timedelta(minutes=5)).isoformat().replace('+00:00', 'Z')
    exam_body.update(expectedVersion=version, newClosesAt=new_close, includeActiveAttempts=True)
    personal_body = example(personal)
    personal_body.update(expectedVersion=version + 1,
                         newPersonalDeadline=(close + timedelta(hours=1)).isoformat().replace('+00:00', 'Z'))
    return {'q1068ExamBody': json.dumps(exam_body), 'q1068ExamKey': str(uuid.uuid4()),
            'q1068PersonalBody': json.dumps(personal_body), 'q1068PersonalKey': str(uuid.uuid4()),
            'q1068NewClose': new_close}


def verify_deadlines(catalog, assignment, release_id=None):
    identity = local.identifier(assignment)
    release = (' WHERE id=' + local.identifier(release_id)) if release_id else ''
    local.require(database(f"""
        SELECT (SELECT COUNT(*) FROM formal_exam_deadline_commands WHERE assignment_id={identity}),
               (SELECT COUNT(*) FROM formal_exam_attempt_deadlines d JOIN formal_exam_deadline_commands c
                   ON c.id=d.decision_id WHERE c.assignment_id={identity}),
               (SELECT COUNT(*) FROM execution_audit_fact f JOIN formal_exam_deadline_commands c ON c.id=f.fact_id
                   WHERE c.assignment_id={identity} AND f.operation IN ('EXTEND_ASSIGNMENT_DEADLINE','EXTEND_ATTEMPT_TIME')),
               (SELECT COUNT(*) FROM result_release_configurations{release});
        """, catalog) == ['2\t2\t2\t1'], 'Expected two decisions and adjustments, two audits and one original release rule.')


def check(catalog, assignment, release_id):
    aid = local.identifier(assignment)
    configuration = local.identifier(release_id)
    saved = database(f"""
        SELECT LOWER(BIN_TO_UUID(b.attempt_id)), COUNT(s.id), COUNT(r.id), COUNT(p.id),
            (SELECT COUNT(*) FROM attempt_accepted_response a WHERE a.attempt_id=b.attempt_id),
            (SELECT COUNT(*) FROM attempt_command_receipt WHERE context_id={aid} AND operation='START'),
            SUM(j.configuration_id={configuration} AND j.work_state='RELEASED' AND p.released_at>=j.due_at)
        FROM attempt_assignment_start_binding b
        LEFT JOIN attempt_submission s ON s.attempt_id=b.attempt_id
        LEFT JOIN attempt_automatic_result r ON r.submission_id=s.id
        LEFT JOIN attempt_result_release p ON p.result_id=r.id
        LEFT JOIN attempt_scheduled_release j ON j.submission_id=s.id
        WHERE b.assignment_id={aid}
        GROUP BY b.attempt_id;
        """, catalog)
    local.require(len(saved) == 1, 'Expected one committed learner attempt.')
    attempt, *counts = saved[0].split('\t')
    local.require(counts == ['1', '1', '1', '20', '1', '1'],
                  'Expected one submission, grade, release and start receipt, and twenty responses.')
    return str(uuid.UUID(attempt))


def verify_restart(root, catalog, assignment, learner, launch, key, release_id):
    attempt = check(catalog, assignment, release_id)
    restart(root, 'paused-replay', pause=True)
    token = local.login(learner)
    try:
        route = START.format(assignmentId=assignment)
        recovered, _ = command(route, launch, token, key)
        local.require(recovered['attemptId'] == attempt and recovered['replayed'] is True,
                      'Paused start did not recover the original committed attempt.')
        problem, headers = command(route, launch, token, str(uuid.uuid4()), expected=503)
        local.require(problem.get('code') == 'TARGET_EXECUTION_TEMPORARILY_PAUSED' and headers.get('Retry-After') == '900',
                      'Fresh start did not return the documented pause.')
        result = local.api('GET', '/api/v2/attempts/' + attempt, token=token)['result']
        local.require(result['totalScore'] == {'earned': 14, 'possible': 20, 'basisPoints': 7000} and result['passed'] is True,
                      'Restart changed the released score.')
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    local.require(check(catalog, assignment, release_id) == attempt, 'Restart or replay changed the durable outcome.')
    observation = 'Verified one attempt, submission, grade, release, start receipt and twenty responses after paused restart.'
    (root / 'paused-restart.log').write_text(observation + '\n')
    print(observation, flush=True)


def cleanup(root):
    state = root / 'runtime.json'
    if not state.exists():
        return
    catalog = json.loads(state.read_text())['catalog']
    local.require(CATALOG.fullmatch(catalog), 'Unexpected D38 catalog.')
    owner = label(LABEL)
    local.require(owner == catalog or not owner and label('com.docker.compose.project.config_files') == str(CONFIG),
                  'Another fixture owns the stack. Keep this run for recovery.')
    if owner == catalog:
        switch_app(root)
        local.require(not label(LABEL), 'The previous localhost application was not restored.')
    schema = f"SELECT 1 FROM information_schema.schemata WHERE schema_name='{catalog}';"
    grant = f"SELECT 1 FROM information_schema.SCHEMA_PRIVILEGES WHERE TABLE_SCHEMA='{catalog}' LIMIT 1;"
    if database(grant):
        database(f"REVOKE ALL PRIVILEGES ON `{catalog}`.* FROM 'quizmaker'@'%';")
    if database(schema):
        database(f"DROP DATABASE `{catalog}`;")
    local.require(not database(schema) and not database(grant), 'The disposable catalog or its grant still exists.')
    for name in ('runner.private.json', 'users.private.json', 'overlay.json', 'runtime.json'):
        (root / name).unlink(missing_ok=True)
    for name in ('classes', 'BOOT-INF'):
        if (root / name).is_dir():
            shutil.rmtree(root / name)
    print('Restored the localhost application and removed the disposable catalog, grant and private fixtures.')


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ('contract', 'run', 'deadlines', 'adjustment-contract', 'adjustments', 'cleanup'):
        raise SystemExit('Usage: formal_exam.py contract|run|deadlines|adjustment-contract|adjustments|cleanup /private/tmp/quizmaker-668-postman-...')
    root = Path(sys.argv[2]).resolve()
    local.require(root.parent == Path('/private/tmp') and root.name.startswith(PREFIX)
                  and root.is_dir() and not root.stat().st_mode & 0o077, 'Use a private #668 scratch directory.')
    with (CONFIG.parent / 'fixtures.lock').open('r+') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1] == 'cleanup':
            cleanup(root)
            return
        local.require(not (root / 'runtime.json').exists(), 'Clean up the prior fixture first.')
        try:
            deadlines = sys.argv[1] == 'deadlines'
            adjustments = sys.argv[1] in ('adjustment-contract', 'adjustments')
            catalog = prepare(root, deadlines, adjustments)
            specs = contract(root)
            if sys.argv[1] in ('run', 'deadlines', 'adjustments'):
                args = seed(root, catalog, specs, deadlines, adjustments)
                folder = DEADLINE_FOLDER if deadlines else ADJUSTMENT_FOLDER if adjustments else FOLDER
                collection = ('QuizMaker.Recovery.postman_collection.json' if folder == FOLDER
                              else 'QuizMaker.postman_collection.json')
                execute(['npx', '--offline', '--yes', '--package', 'newman@6.2.1', 'newman', 'run',
                         str(local.ROOT / 'postman' / collection), '--folder', folder,
                         '--environment', str(root / 'runner.private.json'), '--ignore-redirects',
                         '--disable-unicode', '--reporter-cli-no-console'], root / 'postman.log')
                if deadlines:
                    verify_deadlines(catalog, args[0])
                elif adjustments:
                    verify_adjustments(catalog, args[0])
                else:
                    verify_restart(root, catalog, *args)
        finally:
            cleanup(root)


if __name__ == '__main__':
    main()
