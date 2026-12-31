"""The Desktop export uses the real collection and an isolated fixture protocol."""
from http.client import HTTPConnection
from http.server import HTTPServer
import json
from pathlib import Path
from queue import Queue
import tempfile
import threading
import unittest
from unittest.mock import patch

import desktop_collection as collection
import desktop_runner as desktop
import suite


class DesktopTests(unittest.TestCase):
    def test_full_export_matches_the_regression_plan_without_mutating_the_source(self):
        numbers, folders = suite.plan('regression', None)
        exported, version = collection.build(numbers, folders)
        self.assertEqual([f['name'][:2] for f in exported['item']], numbers)
        self.assertEqual(len(numbers), 44)
        total = 0
        for n, folder in zip(numbers, exported['item'], strict=True):
            requests = list(suite.items(folder))
            self.assertEqual(requests[0]['name'], 'QM Start ' + n)
            self.assertEqual(requests[-1]['name'], 'QM Check ' + n)
            self.assertEqual(requests[0]['request']['header'][0]['value'], version)
            source = list(suite.items(folders[n][2]))
            self.assertEqual([r['name'] for r in requests[1:-1]], [r['name'] for r in source])
            for original, generated in zip(source, requests[1:-1], strict=True):
                for key in ('method', 'url', 'auth'):
                    self.assertEqual(original['request'].get(key), generated['request'].get(key))
                self.assertNotIn('_qmVisited', json.dumps(original))
                self.assertIn('_qmVisited', json.dumps(generated))
                self.assertTrue(generated['protocolProfileBehavior']['disableCookies'])
                self.assertFalse(generated['protocolProfileBehavior']['followRedirects'])
            total += len(source)
        self.assertEqual(total, 1087)
        output = json.dumps(exported)
        self.assertNotIn('pm.iterationData.get(', output)
        self.assertNotIn('pm.environment.get(', output)
        self.assertNotIn('QM Start 42', output)
        self.assertEqual(output.count('quizmaker-desktop/session.bin'), 1)
        first = next(suite.items(exported))
        self.assertEqual(first['request']['body']['mode'], 'formdata')
        for folder in exported['item']:
            # Desktop v3 sorts folders before sibling requests during import.
            kinds = ['item' in item for item in folder['item']]
            self.assertEqual(len(set(kinds)), 1)
        for n, hooks in collection.HOOKS.items():
            for tag in hooks.values():
                self.assertEqual(output.count(f'{collection.ORIGIN}/{n}/{tag}'), 1)

    def test_recovery_cannot_be_exported(self):
        with self.assertRaisesRegex(RuntimeError, 'profile'):
            collection.build(*suite.plan('all', None))

    def test_37_only_the_two_fallback_deletes_are_counted_by_their_guards(self):
        exported, _ = collection.build(*suite.plan('regression', None))
        guards = [req['name'] for req in suite.items(exported)
                  for script in req['event'] if script['listen'] == 'prerequest'
                  and any("pm.variables.set('_qmVisited', pm.variables.get(" in line
                          for line in script['script']['exec'])]
        self.assertEqual(guards, ['Remove remaining first run question', 'Remove remaining second run question'])

    def test_multipart_accepts_only_one_matching_ticket(self):
        content_type = 'multipart/form-data; boundary=runner'
        part = (b'--runner\r\nContent-Disposition: form-data; name="ticket"; filename="session.bin"\r\n'
                b'Content-Type: application/octet-stream\r\n\r\nlocal-only\r\n')
        end = b'--runner--\r\n'
        self.assertTrue(desktop.ticket_matches(content_type, part + end, b'local-only'))
        self.assertFalse(desktop.ticket_matches(content_type, part + end, b'other'))
        self.assertFalse(desktop.ticket_matches(content_type, part + part + end, b'local-only'))
        self.assertFalse(desktop.ticket_matches('application/json', b'local-only', b'local-only'))

    def test_real_failed_assertions_do_not_prevent_checking_remaining_steps(self):
        result = {'planned': 2}
        self.assertEqual(desktop.record_steps(result, b'{"visited":"1,1,2,","assertions":3,"failed":1}'),
                         (False, None))
        self.assertEqual(result['visited'], 2)
        self.assertEqual(result['steps'], 3)
        for steps in ('1,1,', '1,2,3,', '2,'):
            with self.assertRaises(RuntimeError):
                desktop.record_steps(result, json.dumps(dict(visited=steps, assertions=1, failed=0)))

    def test_cancellation_and_out_of_order_commands(self):
        with tempfile.TemporaryDirectory() as directory:
            run = desktop.Desktop(Path(directory), 'v1')
            wrong, right = Queue(), Queue()
            run.inbox.put(('/00/check', b'', wrong))
            run.inbox.put(('/00/start', b'', right))
            run.begin('00')
            self.assertEqual(wrong.get_nowait()[0], 409)
            run.send({})
            self.assertEqual(right.get_nowait()[0], 200)
            (run.root / 'finish').touch()
            with self.assertRaises(desktop.Cancelled):
                run.wait('check')

    def test_loopback_rejects_foreign_host_origin_stale_version_and_replayed_ticket(self):
        with HTTPServer(('127.0.0.1', 0), desktop.Handler) as server:
            server.run = desktop.Desktop(Path('.'), 'v1')
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                for headers, expected in [({'Host': 'other.invalid'}, 403), ({'Origin': 'null'}, 403),
                                          ({'X-QM-Collection': 'v0'}, 409), ({}, 403)]:
                    conn = HTTPConnection(*server.server_address, timeout=3)
                    conn.request('POST', '/00/start', b'invalid', {'Host': '127.0.0.1:17843',
                                 'X-QM-Collection': 'v1', **headers})
                    self.assertEqual(conn.getresponse().status, expected)
                    conn.close()
                server.run.started = True
                conn = HTTPConnection(*server.server_address, timeout=3)
                conn.request('POST', '/00/start', server.run.ticket,
                             {'Host': '127.0.0.1:17843', 'X-QM-Collection': 'v1'})
                self.assertEqual(conn.getresponse().status, 403)
                conn.close()
                self.assertTrue(server.run.inbox.empty())
            finally:
                server.shutdown()
                worker.join()

    def test_cleanup_cannot_remove_another_run_or_unrelated_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with patch.object(desktop, 'ACTIVE', root / 'active.json'), patch.object(desktop, 'UPLOADS', root / 'files'):
                desktop.ACTIVE.write_text(json.dumps(dict(root=str(root))))
                desktop.UPLOADS.mkdir()
                owner = desktop.UPLOADS / '.owner'
                owner.write_text('other')
                marker = desktop.UPLOADS / 'session.bin'
                marker.touch()
                with self.assertRaises(RuntimeError):
                    desktop.remove_files(root)
                self.assertTrue(marker.exists())
                owner.write_text(str(root))
                desktop.remove_files(root)
                self.assertFalse(desktop.UPLOADS.exists())
                self.assertFalse(desktop.ACTIVE.exists())


if __name__ == '__main__':
    unittest.main()
