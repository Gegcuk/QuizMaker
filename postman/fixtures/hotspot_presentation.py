#!/usr/bin/env python3
"""Local setup and cleanup for the immutable HOTSPOT Postman folder."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import uuid
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
import local_api_fixtures as local

STATE = local.ROOT / 'postman/data/HotspotPresentation.private.json'
DATA = local.ROOT / 'postman/data/HotspotPresentationRunner.private.json'


def seed(quiz, owner, asset):
    """Run the real internal writers with synthetic storage on the isolated stack."""
    artifact, = (local.ROOT / 'target').glob('QuizMaker-*.jar')
    java_home = os.environ.get('JAVA_HOME') or subprocess.check_output(
        ['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    work = f'/tmp/q818-{uuid.uuid4().hex}'
    with tempfile.TemporaryDirectory(prefix='postman-q818-') as temporary:
        tmp = Path(temporary)
        with zipfile.ZipFile(artifact) as jar:
            for member in jar.namelist():
                if member.startswith(('BOOT-INF/classes/', 'BOOT-INF/lib/')):
                    jar.extract(member, tmp)
        compiled = tmp / 'classes'
        compiled.mkdir()
        subprocess.run([str(Path(java_home) / 'bin/javac'), '--release', '17', '-d', str(compiled), '-cp',
                        f'{tmp}/BOOT-INF/classes:{tmp}/BOOT-INF/lib/*',
                        str(Path(__file__).with_name('HotspotPresentationFixture.java'))], check=True)
        local.docker('exec', local.APP, 'mkdir', work)
        try:
            local.docker('cp', f'{compiled}/.', f'{local.APP}:{work}')
            output = local.docker('exec', local.APP, 'java', f'-Dloader.path={work}/',
                                  '-Dloader.main=HotspotPresentationFixture', '-cp', '/app/app.jar',
                                  'org.springframework.boot.loader.launch.PropertiesLauncher',
                                  quiz, owner['id'], owner['username'], asset)
            response = local.single([line.removeprefix('Q818_FIXTURE ') for line in output.splitlines()
                                     if line.startswith('Q818_FIXTURE ')], 'HOTSPOT setup result')
            local.require(response is not None, 'Missing HOTSPOT setup result.')
            return json.loads(response)
        finally:
            local.docker('exec', local.APP, 'rm', '-r', work)


def prepare():
    local.require(not STATE.exists() and not DATA.exists(), 'Clean up the previous HOTSPOT fixture first.')
    discovery = local.api('GET', '/api/v1/api-summary')
    paths = local.api('GET', '/v3/api-docs/attempts-v2')['paths']
    local.require(any(group.get('specUrl') == '/v3/api-docs/attempts-v2' for group in discovery['groups'])
                  and paths['/api/v2/attempts/{attemptId}/form']['get']['operationId'] == 'readAttemptForm'
                  and paths['/api/v2/attempts/{attemptId}']['get']['operationId'] == 'readParticipantAttempt',
                  'Enable the HOTSPOT Postman contracts before preparing fixtures.')
    personas, groups = local.load_definitions()
    state = local.load_state(personas)
    owner, other = (state['users'][name] for name in ('author_a', 'author_b'))
    template = next(group['quiz'] for group in groups if group['key'] == 'java-basics')
    marker = 'Local HOTSPOT ' + str(uuid.uuid4())
    token = local.login(owner)
    try:
        quiz = local.api('POST', '/api/v1/quizzes', {**template, 'title': marker}, token, expected=201)['quizId']
    finally:
        local.api('POST', '/api/v1/auth/logout', token=token, expected=204)
    asset = str(uuid.uuid4())
    local.save_private(STATE, {'quizId': quiz, 'ownerId': owner['id'], 'marker': marker, 'assetId': asset})
    result = seed(quiz, owner, asset)
    local.save_private(DATA, [{**result, 'username': owner['username'], 'password': owner['password'],
                                'otherUsername': other['username'], 'otherPassword': other['password']}])
    print('Prepared two graded v2 attempts and an ungraded survey. Use the private Runner data file.')


def cleanup():
    if not STATE.exists():
        local.require(not DATA.exists(), 'Restore the matching private HOTSPOT fixture state before cleanup.')
        return
    run = json.loads(STATE.read_text())
    quiz, owner, asset = (local.identifier(run[key]) for key in ('quizId', 'ownerId', 'assetId'))
    marker = local.text_literal(run['marker'])
    local.require(run['marker'].startswith('Local HOTSPOT ') and local.sql(
        f'SELECT 1 FROM quizzes WHERE quiz_id={quiz} AND creator_id={owner} AND title={marker};') == ['1'],
        'Refusing to remove an unrelated quiz.')
    local.sql(f"""
        CREATE TEMPORARY TABLE revisions AS SELECT id FROM quiz_revisions WHERE quiz_id={quiz};
        CREATE TEMPORARY TABLE forms AS SELECT id FROM attempt_form WHERE quiz_revision_id IN (SELECT id FROM revisions);
        CREATE TEMPORARY TABLE subjects AS SELECT attempt_id, policy_snapshot_id FROM attempt_trace_stream
          WHERE form_id IN (SELECT id FROM forms);
        CREATE TEMPORARY TABLE source_questions AS SELECT question_id FROM quiz_questions WHERE quiz_id={quiz};
        CREATE TEMPORARY TABLE frozen_questions AS SELECT question_revision_id FROM quiz_revision_items
          WHERE quiz_revision_id IN (SELECT id FROM revisions);
        START TRANSACTION;
        DELETE FROM attempt_start_binding WHERE revision_id IN (SELECT id FROM revisions);
        DELETE FROM attempt_allowance_scope WHERE revision_id IN (SELECT id FROM revisions);
        DELETE FROM attempt_command_receipt WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_ungraded_activity WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_trace_event WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_trace_identity WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_trace_stream WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_participant_subject WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_lifecycle_state WHERE attempt_id IN (SELECT attempt_id FROM subjects);
        DELETE FROM attempt_form_option WHERE form_id IN (SELECT id FROM forms);
        DELETE FROM attempt_form_item_option_order WHERE form_id IN (SELECT id FROM forms);
        DELETE FROM attempt_form_option_order WHERE form_id IN (SELECT id FROM forms);
        DELETE FROM attempt_form_item WHERE form_id IN (SELECT id FROM forms);
        DELETE FROM attempt_form_selection WHERE form_id IN (SELECT id FROM forms);
        DELETE FROM attempt_form WHERE id IN (SELECT id FROM forms);
        DELETE FROM attempt_policy_snapshot WHERE id IN (SELECT policy_snapshot_id FROM subjects);
        DELETE FROM quiz_publication_receipts WHERE quiz_id={quiz};
        DELETE FROM quiz_publication_heads WHERE quiz_id={quiz};
        DELETE FROM quiz_revision_images WHERE quiz_revision_id IN (SELECT id FROM revisions);
        DELETE FROM quiz_publications WHERE quiz_id={quiz};
        DELETE FROM quiz_revision_items WHERE quiz_revision_id IN (SELECT id FROM revisions);
        DELETE FROM quiz_revisions WHERE id IN (SELECT id FROM revisions);
        DELETE FROM question_revision_contract_bindings WHERE question_revision_id IN (SELECT question_revision_id FROM frozen_questions);
        DELETE FROM question_option_revisions WHERE question_revision_id IN (SELECT question_revision_id FROM frozen_questions);
        DELETE FROM question_revisions WHERE id IN (SELECT question_revision_id FROM frozen_questions);
        DELETE FROM quiz_questions WHERE quiz_id={quiz};
        DELETE FROM questions WHERE id IN (SELECT question_id FROM source_questions);
        DELETE FROM saved_image_bindings WHERE asset_id={asset};
        DELETE FROM saved_image_versions WHERE asset_id={asset};
        DELETE FROM media_assets WHERE asset_id={asset};
        DELETE FROM quizzes WHERE quiz_id={quiz};
        COMMIT;
        """)
    local.require(local.sql(f'SELECT COUNT(*) FROM quizzes WHERE quiz_id={quiz};') == ['0'],
                  'The synthetic HOTSPOT quiz still exists.')
    STATE.unlink()
    DATA.unlink(missing_ok=True)
    print('Removed the synthetic HOTSPOT fixture.')


if __name__ == '__main__':
    local.check_target()
    if sys.argv[1:] == ['prepare']:
        prepare()
    elif sys.argv[1:] == ['cleanup']:
        cleanup()
    else:
        raise SystemExit('Usage: hotspot_presentation.py prepare|cleanup')
