#!/usr/bin/env python3
"""Prepare and clean one synthetic flashcard scenario in the localhost stack."""

import fcntl
import json
from pathlib import Path
import sys
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
import local_api_fixtures as local


STATE = local.ROOT / 'postman/data/Flashcards.private.json'
ENVIRONMENT = local.ROOT / 'postman/data/FlashcardRunner.private.json'
TEMPLATE = local.ROOT / 'postman/environments/Local-Docker.postman_environment.json'
COMMANDS = ('deck', 'peer', 'rename', 'card', 'second-card', 'edit', 'attach', 'move', 'detach', 'archive')


def private(path):
    local.require(path.is_file() and path.stat().st_mode & 0o077 == 0, 'Expected a private local fixture file.')
    return json.loads(path.read_text())


def prepare(access):
    local.require(not STATE.exists() and not ENVIRONMENT.exists(), 'Clean up the previous flashcard run first.')
    contract = local.api('GET', '/v3/api-docs/flashcards')
    local.require(contract['paths']['/api/v1/flashcards/decks']['post']['operationId'] == 'createFlashcardDeck',
                  'The private flashcards group must be available.')
    marker = uuid.uuid4()
    state = {'marker': str(marker), 'ownerId': access['readerUserId'],
             'commands': {name: str(uuid.uuid5(marker, name)) for name in COMMANDS}}
    local.save_private(STATE, state)
    env = json.loads(TEMPLATE.read_text())
    values = {'accessFixtureData': json.dumps([access]), 'flashcardFixture': json.dumps(state)}
    env['values'] = [entry for entry in env['values'] if entry['key'] not in values]
    env['values'].extend({'key': key, 'value': value, 'enabled': True, 'type': 'secret'} for key, value in values.items())
    local.save_private(ENVIRONMENT, env)
    print('Flashcard run prepared. Use the private FlashcardRunner environment locally.')


def cleanup(access):
    state = private(STATE)
    marker = uuid.UUID(state['marker'])
    local.require(state['ownerId'] == access['readerUserId'], 'Flashcard fixture owner differs from the prepared owner.')
    expected_commands = {name: str(uuid.uuid5(marker, name)) for name in COMMANDS}
    local.require(state['commands'] == expected_commands, 'Flashcard command identities differ from the run marker.')
    owner = local.identifier(state['ownerId'])
    commands = ','.join(map(local.identifier, expected_commands.values()))
    owner_commands = f'owner_id={owner} AND command_id IN ({commands})'
    titles = ','.join(local.text_literal(f'{prefix} {marker}') for prefix in
                      ('Local Anatomy', 'Local Quick review', 'Local Cardiovascular anatomy'))
    fronts = ','.join(local.text_literal(f'{prefix} {marker}') for prefix in
                      ('Where does the right ventricle pump blood?', 'What valve opens into the aorta?'))
    deck_ids = f"SELECT deck_id FROM flashcard_command WHERE {owner_commands} AND operation='create_deck'"
    card_ids = f"SELECT card_id FROM flashcard_command WHERE {owner_commands} AND operation='create_card'"
    deck_scope = f'owner_id={owner} AND deck_id IN ({deck_ids})'
    card_scope = f'owner_id={owner} AND card_id IN ({card_ids})'
    local.require(local.sql(f"""SELECT COUNT(*) FROM flashcard_deck WHERE {deck_scope} AND title NOT IN ({titles});
        SELECT COUNT(*) FROM flashcard_revision WHERE card_id IN ({card_ids}) AND front NOT IN ({fronts});
        SELECT COUNT(*) FROM flashcard_attachment
        WHERE (deck_id IN ({deck_ids}) AND card_id NOT IN ({card_ids}))
           OR (card_id IN ({card_ids}) AND deck_id NOT IN ({deck_ids}));""") == ['0', '0', '0'],
                  'Flashcard run markers or attachment boundaries do not match.')
    counts = local.sql(f"""START TRANSACTION;
        DELETE FROM flashcard_attachment WHERE owner_id={owner}
            AND deck_id IN ({deck_ids}) AND card_id IN ({card_ids});
        DELETE FROM flashcard_revision WHERE card_id IN
            (SELECT card_id FROM flashcard WHERE {card_scope}) AND front IN ({fronts});
        DELETE FROM flashcard WHERE {card_scope};
        SELECT ROW_COUNT();
        DELETE FROM flashcard_deck WHERE {deck_scope} AND title IN ({titles});
        SELECT ROW_COUNT();
        SELECT COUNT(*) FROM flashcard WHERE {card_scope};
        SELECT COUNT(*) FROM flashcard_deck WHERE {deck_scope};
        DELETE FROM flashcard_command WHERE {owner_commands};
        SELECT COUNT(*) FROM flashcard_command WHERE {owner_commands};
        COMMIT;""")
    local.require(len(counts) == 5 and counts[2:] == ['0', '0', '0'], 'Flashcard cleanup left run-owned rows.')
    ENVIRONMENT.unlink(missing_ok=True)
    STATE.unlink()
    print(f'Flashcard cleanup verified: {int(counts[1])} decks, {int(counts[0])} cards removed.')


def main():
    local.require(len(sys.argv) == 2 and sys.argv[1] in ('prepare', 'cleanup'), 'Choose prepare or cleanup.')
    with (local.ROOT / 'server/local/fixtures.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        local.check_target()
        access, = private(local.ACCESS_DATA_PATH)
        if sys.argv[1] == 'prepare':
            prepare(access)
        else:
            cleanup(access)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, RuntimeError, OSError, KeyError):
        print('Flashcard fixture operation failed. Inspect the local stack and retain the private run state.', file=sys.stderr)
        sys.exit(1)
