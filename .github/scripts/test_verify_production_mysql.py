import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import verify_production_mysql as guard


class VerifyProductionMysqlTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.current = Path(temporary.name) / '.env'
        self.candidate = Path(temporary.name) / '.env.deploy'
        self.installed_compose = self.current.with_name('docker-compose.yml')
        self.installed_compose.touch()
        self.staged_compose = self.current.parent / '.deployments' / '123-1' / 'docker-compose.yml'
        self.staged_compose.parent.mkdir(parents=True)
        self.staged_compose.touch()
        self.selection = 'docker-compose.yml:docker-compose.override.yml:mysql-cutover.yml'
        self.current.write_text(f'COMPOSE_FILE={self.selection}\n')
        self.candidate.write_text('BACKEND_IMAGE=quizmaker-backend:candidate\n')
        self.container = '1' * 64
        self.candidate_container = self.container
        self.volume = 'restored-mysql-data'
        self.config = {
            'services': {'mysql': {
                'image': f'mysql@{guard.AMD64_MANIFEST}',
                'volumes': [{'type': 'volume', 'source': 'cutover', 'target': '/var/lib/mysql'}],
            }},
            'volumes': {'cutover': {'name': self.volume, 'external': True}},
        }
        self.container_info = {
            'Mounts': [{'Type': 'volume', 'Name': self.volume, 'Destination': '/var/lib/mysql', 'RW': True}],
            'Image': 'sha256:' + '2' * 64,
            'State': {'Status': 'running', 'Health': {'Status': 'healthy'}},
        }
        self.image_info = {'Os': 'linux', 'Architecture': 'amd64', 'RepoDigests': [f'mysql@{guard.AMD64_MANIFEST}']}
        self.commands = []
        mock = patch.object(guard, 'docker', side_effect=self.docker)
        mock.start()
        self.addCleanup(mock.stop)

    def docker(self, args, operation):
        self.commands.append(args)
        if args[:2] == ['compose', '--env-file']:
            env_file = Path(args[2])
            options = args[3:]
            if options[:1] == ['--project-directory']:
                self.assertEqual(['--project-directory', str(self.current.parent.resolve()),
                                  '-f', str(self.staged_compose.resolve())], options[:4])
                options = options[4:]
                while options[:1] == ['-f']:
                    options = options[2:]
            match options:
                case ['config', '--environment']:
                    return '\n'.join(line.replace("'", '') for line in env_file.read_text().splitlines()
                                     if line.startswith(('COMPOSE_FILE=', 'COMPOSE_PATH_SEPARATOR=')))
                case ['config', '--format', 'json']:
                    return json.dumps(self.config)
                case ['ps', '--all', '--quiet', 'mysql']:
                    return self.container if env_file == self.current else self.candidate_container
        if args == ['inspect', '--type', 'container', self.container]:
            return json.dumps([self.container_info])
        if args == ['image', 'inspect', self.container_info['Image']]:
            return json.dumps([self.image_info])
        self.fail(f'Unexpected Docker command for operation: {operation}')

    def verify(self):
        return guard.verify(self.current, self.candidate, self.staged_compose)

    def test_preserves_the_production_override_and_accepts_existing_amd64_image(self):
        original = self.current.read_text()
        self.assertEqual((self.container, 'running'), self.verify())
        self.assertIn(f"COMPOSE_FILE='{self.selection}'", self.candidate.read_text())
        self.assertEqual(original, self.current.read_text())
        self.assertIn(['compose', '--env-file', str(self.candidate), '--project-directory',
                       str(self.current.parent.resolve()), '-f', str(self.staged_compose.resolve()),
                       '-f', 'docker-compose.override.yml', '-f', 'mysql-cutover.yml',
                       'config', '--format', 'json'], self.commands)

    def test_preserves_an_explicit_path_separator(self):
        self.current.write_text('COMPOSE_FILE=docker-compose.yml;mysql-cutover.yml\nCOMPOSE_PATH_SEPARATOR=;\n')
        self.assertEqual((self.container, 'running'), self.verify())
        self.assertIn("COMPOSE_PATH_SEPARATOR=';'", self.candidate.read_text())
        self.assertTrue(any(command[-5:] == ['-f', 'mysql-cutover.yml', 'config', '--format', 'json']
                            for command in self.commands))

    def test_includes_the_default_override_when_compose_file_is_unset(self):
        self.current.write_text('BACKEND_IMAGE=quizmaker-backend:current\n')
        self.current.with_name('docker-compose.override.yml').touch()
        self.assertEqual((self.container, 'running'), self.verify())
        self.assertTrue(any(command[-5:] == ['-f', 'docker-compose.override.yml', 'config', '--format', 'json']
                            for command in self.commands))

    def test_rejects_a_compose_selection_that_does_not_use_the_installed_base(self):
        self.current.write_text('COMPOSE_FILE=other.yml\n')
        with self.assertRaisesRegex(guard.GuardError, 'first production Compose file'):
            self.verify()

    def test_rejects_an_override_that_reloads_the_installed_base(self):
        self.current.write_text('COMPOSE_FILE=docker-compose.yml:./docker-compose.yml\n')
        with self.assertRaisesRegex(guard.GuardError, 'appears more than once'):
            self.verify()

    def test_returns_the_verified_stopped_container_for_an_exact_restart(self):
        self.container_info['State'] = {'Status': 'exited', 'ExitCode': 0, 'OOMKilled': False, 'Error': ''}
        self.config['services']['mysql']['image'] = guard.MYSQL_IMAGE
        self.assertEqual((self.container, 'exited'), self.verify())

    def test_rejects_failed_or_unverified_exits(self):
        clean_exit = {'Status': 'exited', 'ExitCode': 0, 'OOMKilled': False, 'Error': ''}
        for changes in ({'ExitCode': 1}, {'ExitCode': 137}, {'OOMKilled': True},
                        {'Error': 'private diagnostic'}, {'OOMKilled': None}, {'Error': None}, {'ExitCode': None}):
            with self.subTest(changes=changes):
                self.candidate.write_text('BACKEND_IMAGE=quizmaker-backend:candidate\n')
                self.container_info['State'] = clean_exit | changes
                with self.assertRaisesRegex(guard.GuardError, '^The MySQL container did not stop cleanly; recover the database separately$'):
                    self.verify()

    def test_requires_health_for_a_running_container(self):
        for health in ('unhealthy', 'starting', None):
            with self.subTest(health=health):
                self.candidate.write_text('BACKEND_IMAGE=quizmaker-backend:candidate\n')
                self.container_info['State']['Health'] = {'Status': health} if health else None
                with self.assertRaisesRegex(guard.GuardError, 'running MySQL container must be healthy'):
                    self.verify()

    def test_rejects_the_old_configured_image_even_if_the_container_is_current(self):
        self.config['services']['mysql']['image'] = 'mysql:8.0'
        with self.assertRaisesRegex(guard.GuardError, 'approved MySQL 8.4.13 image'):
            self.verify()

    def test_rejects_a_lost_override_even_when_the_base_image_is_pinned(self):
        self.current.write_text('BACKEND_IMAGE=quizmaker-backend:current\n')
        self.config['services']['mysql']['image'] = guard.MYSQL_IMAGE
        self.config['volumes']['cutover'] = {'name': 'original-mysql-data'}
        with self.assertRaisesRegex(guard.GuardError, 'migrated external MySQL data volume'):
            self.verify()

    def test_rejects_a_different_external_volume(self):
        self.config['volumes']['cutover']['name'] = 'another-external-volume'
        with self.assertRaisesRegex(guard.GuardError, 'differs from the existing MySQL data mount'):
            self.verify()

    def test_rejects_a_container_using_an_unapproved_image(self):
        self.image_info['RepoDigests'] = ['mysql@sha256:' + '3' * 64]
        with self.assertRaisesRegex(guard.GuardError, 'approved amd64 MySQL 8.4.13 image'):
            self.verify()

    def test_refuses_to_provision_a_missing_mysql_container(self):
        self.candidate_container = ''
        with self.assertRaisesRegex(guard.GuardError, 'recover the database separately'):
            self.verify()
        self.assertFalse(any(command[0] in {'start', 'run', 'up', 'volume'} for command in self.commands))

    def test_rejects_a_candidate_that_resolves_to_another_service_container(self):
        self.candidate_container = '4' * 64
        with self.assertRaisesRegex(guard.GuardError, 'different MySQL service container'):
            self.verify()


class DockerDiagnosticsTest(unittest.TestCase):
    def test_command_failure_does_not_expose_compose_output(self):
        response = subprocess.CompletedProcess([], 1, 'synthetic private config', 'synthetic private diagnostic')
        with patch.object(guard.subprocess, 'run', return_value=response):
            with self.assertRaisesRegex(guard.GuardError, '^Docker could not resolve the MySQL service$'):
                guard.docker(['compose', 'config'], 'resolve the MySQL service')
