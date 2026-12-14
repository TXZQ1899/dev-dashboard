#!/usr/bin/env python3
"""Tests for nginx_route_modify."""
import base64
import hashlib
import io
import json
import re
import stat
import subprocess
import sys
import tempfile
import threading
import types
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import service
from nginx_route_modify import (
    ModifyError,
    backup_remote_file,
    load_collected_files,
    match_route,
    nginx_master,
    plan,
    plan_upstream,
    read_remote_file,
    remote_write_command,
    test_and_reload,
    upstream_source,
    validate_conf,
    validate_target,
    write_remote_changes,
)


def route(**overrides):
    base = {'domains': ['vpcfcrm.folidaymall.com'], 'listen': ['80'], 'uri': '/fyh_survey/',
            'directive': 'proxy_pass', 'target': 'http://10.179.4.251:8091/',
            'upstream': '10.179.4.251:8091', 'file': '/etc/nginx/conf.d/vpcfcrm.conf',
            'context': 'http', 'instance': '/proc/123/exe',
            'backends': [{'host': '10.179.4.251', 'port': '8091', 'resolution': 'ip'}]}
    base.update(overrides)
    return base


CONF = """
server {
    listen 80;
    server_name vpcfcrm.folidaymall.com;

    location /fyh_survey/ {
        proxy_set_header Host $host;
        proxy_pass http://10.179.4.251:8091/;  # old backend
    }

    location / {
        proxy_pass http://folidaymeb/;
    }
}

upstream folidaymeb {
    server 10.179.5.149:8080;
}
"""


class FakeTerminal:
    def __init__(self, handler):
        self.handler = handler
        self.commands = []

    def run(self, command, timeout=60):
        self.commands.append(command)
        return self.handler(command)


class ValidateTargetTest(unittest.TestCase):
    def test_accepts_private_ipv4_and_digit_string_port(self):
        self.assertEqual(validate_target('10.179.5.147', '8091'), ('10.179.5.147', 8091))

    def test_rejects_public_loopback_ipv6_and_bad_port(self):
        for host, port in [('8.8.8.8', 80), ('127.0.0.1', 80), ('169.254.1.1', 80),
                           ('192.0.2.1', 80), ('0.0.0.0', 80), ('255.255.255.255', 80),
                           ('fe80::1', 80), ('nginx', 80), ('10.179.5.147', 0),
                           ('10.179.5.147', 70000), ('10.179.5.147', 'abc'), ('10.179.5.147', None)]:
            with self.assertRaises(ModifyError, msg=f'{host}:{port} 应被拒绝'):
                validate_target(host, port)


class MatchRouteTest(unittest.TestCase):
    def test_unique_direct_ip_route_matches(self):
        matched = match_route([route()], '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')
        self.assertEqual(matched['backends'][0]['host'], '10.179.4.251')

    def test_rejects_missing_and_duplicate(self):
        with self.assertRaises(ModifyError):
            match_route([], '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')
        with self.assertRaises(ModifyError):
            match_route([route(), route()], '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')

    def test_rejects_unsupported_kinds(self):
        with self.assertRaises(ModifyError):
            match_route([route(directive='static/other')], '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')
        with self.assertRaises(ModifyError):
            match_route([route(context='stream')], '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')
        with self.assertRaises(ModifyError):
            match_route([route(backends=[])], '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')
        with self.assertRaises(ModifyError):
            match_route([route(backends=[{'host': 'example.com', 'port': '80', 'resolution': 'hostname'}])],
                        '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')
        with self.assertRaises(ModifyError):
            match_route([route(backends=[{'host': '$backend', 'port': None, 'resolution': 'dynamic'}])],
                        '/etc/nginx/conf.d/vpcfcrm.conf', '/fyh_survey/')


class PlanTest(unittest.TestCase):
    def test_plans_single_replacement_with_sha(self):
        change = plan(CONF, '/fyh_survey/', '10.179.5.147', 8091, '10.179.4.251', '8091')
        self.assertEqual(change['line'], 8)
        self.assertEqual(change['old'], 'proxy_pass http://10.179.4.251:8091/;  # old backend')
        self.assertEqual(change['new'], 'proxy_pass http://10.179.5.147:8091/;  # old backend')
        self.assertEqual(change['oldSha256'], hashlib.sha256(change['old'].encode()).hexdigest())

    def test_rejects_unknown_location_and_multiple_proxy_pass(self):
        with self.assertRaises(ModifyError):
            plan(CONF, '/missing/', '10.179.5.147', 8091, None, None)
        multi = 'server { location /a/ { proxy_pass http://1.1.1.1:80/; proxy_pass http://2.2.2.2:80/; } }'
        with self.assertRaises(ModifyError):
            plan(multi, '/a/', '10.179.5.147', 8091, None, None)

    def test_rejects_upstream_and_variable_targets(self):
        with self.assertRaises(ModifyError):
            plan(CONF, '/', '10.179.5.147', 8080, None, None)
        variable = 'server { location /x/ { set $b 1.2.3.4; proxy_pass http://$b:80/; } }'
        with self.assertRaises(ModifyError):
            plan(variable, '/x/', '10.179.5.147', 80, None, None)


class CollectedFilesTest(unittest.TestCase):
    def test_load_and_validate_conf(self):
        with tempfile.TemporaryDirectory() as folder:
            data = Path(folder)
            asset_id = '12345678-1234-1234-1234-123456789abc'
            filename = hashlib.sha256(asset_id.encode()).hexdigest() + '.json'
            path = data/'versions'/'v1'/'nginx-configs'/filename
            path.parent.mkdir(parents=True)
            path.write_text(json.dumps({'files': [{'path': '/etc/nginx/conf.d/a.conf'}]}))
            files = load_collected_files(data, 'v1', asset_id, lambda p, default=None: json.loads(p.read_text()))
            validate_conf('/etc/nginx/conf.d/a.conf', files, '/etc/nginx/conf.d/a.conf')
            for bad in ('a.conf', '/etc/nginx/../nginx/conf.d/a.conf', '/etc/nginx/other.conf'):
                with self.assertRaises(ModifyError, msg=bad):
                    validate_conf(bad, files, '/etc/nginx/conf.d/a.conf')


def file_read_handler(content):
    def handler(command):
        marker = re.search(r'(\S+) _FILE', command)
        encoded = base64.b64encode(content.encode()).decode()
        return 0, f"{marker.group(1)}_FILE\n{encoded}\n{marker.group(1)}_DONE:0"
    return handler


class RemoteFileTest(unittest.TestCase):
    def test_read_remote_file_decodes_base64(self):
        terminal = FakeTerminal(file_read_handler(CONF))
        self.assertEqual(read_remote_file(terminal, '/etc/nginx/conf.d/a.conf'), CONF)

    def test_read_remote_file_failure(self):
        terminal = FakeTerminal(lambda command: (1, ''))
        with self.assertRaises(ModifyError):
            read_remote_file(terminal, '/etc/nginx/conf.d/a.conf')

    def test_write_remote_changes_ok_and_mismatch(self):
        change = plan(CONF, '/fyh_survey/', '10.179.5.147', 8091, '10.179.4.251', '8091')
        command = remote_write_command('/etc/nginx/conf.d/a.conf', [change])
        ok = FakeTerminal(lambda command: (0, 'OK') if 'exec(' in command else (0, ''))
        write_remote_changes(ok, command)
        self.assertIn(change['fileSha256'], ok.commands[-1])
        mismatch = FakeTerminal(lambda command: (3, 'MISMATCH'))
        with self.assertRaises(ModifyError):
            write_remote_changes(mismatch, command)
        failure = FakeTerminal(lambda command: (1, 'Permission denied'))
        with self.assertRaises(ModifyError):
            write_remote_changes(failure, command)

    def test_backup_remote_file(self):
        ok = FakeTerminal(lambda command: (0, ''))
        name = backup_remote_file(ok, '/etc/nginx/conf.d/a.conf')
        self.assertTrue(re.fullmatch(r'/etc/nginx/conf.d/\.a\.conf\.bak\.\d{14}\.[a-f0-9]{12}', name))
        failed = FakeTerminal(lambda command: (1, 'Read-only file system'))
        with self.assertRaises(ModifyError):
            backup_remote_file(failed, '/etc/nginx/conf.d/a.conf')

    @unittest.skipUnless(sys.platform == 'linux', 'requires GNU cp on the target runtime')
    def test_write_script_preserves_metadata_and_unrelated_bytes(self):
        def execute(command):
            result = subprocess.run(command, shell=True, capture_output=True, text=True, check=False)
            return result.returncode, result.stdout

        original = ('upstream pool {\r\n    server 10.0.0.1:8080 weight=100; # keep   \r\n'
                    '    server 10.0.0.3:8080;\r\n'
                    '    server 10.0.0.2:8080 backup;\r\n}')
        changes = [plan_upstream(original, 'pool', '10.0.0.1:8080', '10.0.0.2:8080'),
                   plan_upstream(original, 'pool', '10.0.0.3:8080', None),
                   plan_upstream(original, 'pool', '10.0.0.2:8080', '10.0.0.1:8080')]
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / 'pool.conf'
            file.write_bytes(original.encode())
            file.chmod(0o640)
            original_stat = file.stat()
            terminal = FakeTerminal(execute)
            mismatch = remote_write_command(str(file), [*changes[:2], {**changes[2], 'old': 'unexpected third line'}])
            with self.assertRaisesRegex(ModifyError, '已被修改'):
                write_remote_changes(terminal, mismatch)
            self.assertEqual(file.read_bytes(), original.encode())
            self.assertEqual(file.stat().st_ino, original_stat.st_ino)
            command = remote_write_command(str(file), changes)
            write_remote_changes(terminal, command)
            expected = ('upstream pool {\r\n    server 10.0.0.2:8080 weight=100; # keep   \r\n'
                        '    server 10.0.0.1:8080 backup;\r\n}')
            self.assertEqual(file.read_bytes(), expected.encode())
            self.assertEqual(stat.S_IMODE(file.stat().st_mode), 0o640)
            self.assertEqual((file.stat().st_uid, file.stat().st_gid), (original_stat.st_uid, original_stat.st_gid))
            file.write_bytes(original.replace('# keep', '# updated by another editor').encode())
            with self.assertRaisesRegex(ModifyError, '已被修改'):
                write_remote_changes(terminal, command)
            self.assertIn(b'# updated by another editor', file.read_bytes())


def master_handler(test_rc=0, reload_rc=0, restore_rc=0, containerized=False):
    def handler(command):
        if 'stat -L' in command:
            return 0, ('100:2 100:2 3:4 3:4' if not containerized else '100:2 100:2 3:5 3:4')
        if '/exe -t' in command:
            return test_rc, 'nginx: configuration file test failed'
        if '-s reload' in command:
            return reload_rc, ''
        if command.startswith('cp -a --'):
            return restore_rc, ''
        if 'readlink' in command:
            return 0, '/usr/sbin/nginx'
        if 'cmdline' in command:
            return 0, 'nginx: master process nginx -c /etc/nginx/nginx.conf'
        return 0, ''
    return handler


class NginxMasterTest(unittest.TestCase):
    def test_builds_master_without_container(self):
        master = nginx_master(FakeTerminal(master_handler()), '/proc/123/exe')
        self.assertEqual(master['pid'], 123)
        self.assertEqual(master['exe'], '/proc/123/exe')
        self.assertEqual(master['opts'], ['-c', '/etc/nginx/nginx.conf'])

    def test_rejects_containerized_and_changed_process(self):
        with self.assertRaises(ModifyError):
            nginx_master(FakeTerminal(master_handler(containerized=True)), '/proc/123/exe')
        with self.assertRaises(ModifyError):
            nginx_master(FakeTerminal(lambda command: (1, '')), '/proc/123/exe')
        with self.assertRaises(ModifyError):
            nginx_master(FakeTerminal(lambda command: (0, '')), 'folidev')


class TestAndReloadTest(unittest.TestCase):
    MASTER = {'pid': 123, 'exe': '/proc/123/exe', 'opts': ['-c', '/etc/nginx/nginx.conf']}

    def test_success_reloads(self):
        result = test_and_reload(FakeTerminal(master_handler()), self.MASTER, '/a.conf', '/a.conf.bak.1')
        self.assertEqual(result['status'], 'reloaded')
        self.assertEqual(result['backup'], '/a.conf.bak.1')

    def test_test_failure_restores_backup(self):
        terminal = FakeTerminal(master_handler(test_rc=1, restore_rc=0))
        result = test_and_reload(terminal, self.MASTER, '/a.conf', '/a.conf.bak.1')
        self.assertEqual(result['status'], 'test_failed')
        self.assertIn('已自动还原', result['error'])
        restore_commands = [c for c in terminal.commands if c.startswith('cp -a -- /a.conf.bak.1 /a.conf.bak.1.restore && mv -fT')]
        self.assertEqual(len(restore_commands), 1)

    def test_restore_failure_is_explicit(self):
        result = test_and_reload(FakeTerminal(master_handler(test_rc=1, restore_rc=1)), self.MASTER, '/a.conf', '/a.conf.bak.1')
        self.assertEqual(result['status'], 'restore_failed')
        self.assertIn('/a.conf.bak.1', result['error'])

    def test_reload_failure_keeps_config(self):
        terminal = FakeTerminal(master_handler(reload_rc=1))
        result = test_and_reload(terminal, self.MASTER, '/a.conf', '/a.conf.bak.1')
        self.assertEqual(result['status'], 'reload_failed')
        self.assertFalse(any(c.startswith('cp -a -- /a.conf.bak.1 /a.conf') for c in terminal.commands))


ASSET = '12345678-1234-1234-1234-123456789abc'
CONF_PATH = '/etc/nginx/conf.d/vpcfcrm.conf'
UPSTREAM_CONF = '/etc/nginx/upstreams/dpopen.conf'
MAIN_CONF = '/etc/nginx/nginx.conf'
UPSTREAM_TEXT = ('upstream dpopen {\n    server 10.0.0.1:8080 weight=100;\n'
                 '    server 10.0.0.2:8080 weight=100 backup;\n    server 10.0.0.6:8080 weight=50;\n}\n')
NAMED_ROUTE = route(domains=['example.com'], uri='/dolphin-open/', target='http://dpopen', upstream='dpopen',
                    backends=[{'host': ip, 'port': '8080', 'resolution': 'ip'} for ip in ('10.0.0.1', '10.0.0.2', '10.0.0.6')])
NAMED_ROUTE_TEXT = ('server {\n listen 80;\n server_name example.com;\n location /dolphin-open/ {\n'
                    ' proxy_pass http://dpopen;\n }\n location /another/ {\n proxy_pass http://dpopen;\n }\n}\n')
NAMED_DUMP = '\n'.join(f'# configuration file {path}:\n{content}' for path, content in (
    (MAIN_CONF, f'http {{ include {UPSTREAM_CONF}; include {CONF_PATH}; }}\n'),
    (UPSTREAM_CONF, UPSTREAM_TEXT), (CONF_PATH, NAMED_ROUTE_TEXT)))


class UpstreamPlanTest(unittest.TestCase):
    def test_replaces_only_selected_member_in_selected_group(self):
        text = 'upstream different {\n    server 10.0.0.2:8080;\n}\n' + UPSTREAM_TEXT
        change = plan_upstream(text, 'dpopen', '10.0.0.2:8080', '10.0.0.3:8081')
        self.assertEqual(change['line'], 6)
        self.assertEqual(change['old'], 'server 10.0.0.2:8080 weight=100 backup;')
        self.assertEqual(change['new'], 'server 10.0.0.3:8081 weight=100 backup;')
        with self.assertRaises(ModifyError):
            plan_upstream(text, 'dpopen', '10.0.0.8:8080', '10.0.0.3:8081')
        with self.assertRaisesRegex(ModifyError, '成员相同'):
            plan_upstream(text, 'dpopen', '10.0.0.2:8080', '10.0.0.2:8080')

    def test_rejects_duplicate_upstream_definitions(self):
        files = [{'instance': '/proc/123/exe', 'path': path, 'content': UPSTREAM_TEXT}
                 for path in (CONF_PATH, UPSTREAM_CONF)]
        with self.assertRaisesRegex(ModifyError, '2 个 upstream'):
            upstream_source(files, 'dpopen', '/proc/123/exe')
        files[0]['instance'] = '/proc/124/exe'
        self.assertEqual(upstream_source(files, 'dpopen', '/proc/123/exe'), UPSTREAM_CONF)

    def test_removal_requires_a_standalone_server_in_the_selected_group(self):
        other = 'upstream other {\n    server 10.0.0.6:8080 weight=50;\n}\n'
        change = plan_upstream(other + UPSTREAM_TEXT, 'dpopen', '10.0.0.6:8080', None)
        self.assertEqual((change['line'], change['new']), (7, None))
        inline = UPSTREAM_TEXT.replace('weight=50;', 'weight=50; keepalive 10;')
        with self.assertRaisesRegex(ModifyError, '指令格式'):
            plan_upstream(inline, 'dpopen', '10.0.0.6:8080', None)


class RouteTargetApiTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.data = Path(self.folder.name)
        self.original_data = service.DATA
        service.DATA = self.data
        (self.data/'versions'/'v1').mkdir(parents=True)
        (self.data/'current.json').write_text(json.dumps({'id': 'v1'}))
        (self.data/'versions'/'v1'/'jumpserver-snapshot.json').write_text(json.dumps(
            {'assets': [{'id': ASSET, 'ip': '10.179.4.42', 'hostname': 'ng01',
                         'inspection': {'nginxRoutes': [route()]}}]}))
        filename = hashlib.sha256(ASSET.encode()).hexdigest() + '.json'
        (self.data/'versions'/'v1'/'nginx-configs').mkdir()
        (self.data/'versions'/'v1'/'nginx-configs'/filename).write_text(json.dumps(
            {'files': [{'path': CONF_PATH}]}))

    def tearDown(self):
        service.DATA = self.original_data
        self.folder.cleanup()

    def make_service(self):
        instance = object.__new__(service.Service)
        instance.lock = threading.RLock()
        instance.nginx_change_locks = {}
        instance.version = lambda identifier: self.data/'versions'/identifier
        return instance

    @staticmethod
    def make_handler(svc):
        handler = object.__new__(service.Handler)
        handler.allowed_host = lambda: True
        handler.server = types.SimpleNamespace(service=svc)
        handler.json = Mock(return_value=None)
        return handler

    @staticmethod
    def post(handler, path, payload, origin='http://localhost'):
        body = json.dumps(payload).encode()
        handler.headers = {'Host': 'localhost', 'Origin': origin, 'Content-Type': 'application/json',
                           'Content-Length': str(len(body))}
        handler.rfile = io.BytesIO(body)
        handler.path = path
        handler.do_POST()

    def test_post_routes_dispatch_to_service_methods(self):
        svc = Mock()
        svc.nginx_route_target_preview.return_value = {'ok': True}
        handler = self.make_handler(svc)
        self.post(handler, '/api/nginx/route-target/preview', {'asset': ASSET})
        self.assertEqual(handler.json.call_args.args[0], 200)
        svc.nginx_route_target_preview.assert_called_once_with({'asset': ASSET})
        svc2 = Mock()
        svc2.nginx_route_target_apply.return_value = {'ok': True}
        handler = self.make_handler(svc2)
        self.post(handler, '/api/nginx/route-target/apply', {'asset': ASSET})
        self.assertEqual(handler.json.call_args.args[0], 200)

    def test_post_requires_same_origin(self):
        svc = Mock()
        handler = self.make_handler(svc)
        self.post(handler, '/api/nginx/route-target/preview', {'asset': ASSET}, origin='http://evil')
        self.assertEqual(handler.json.call_args.args[0], 403)
        svc.nginx_route_target_preview.assert_not_called()

    def test_preview_validation_rejects_before_remote_access(self):
        instance = self.make_service()
        bad_targets = [
            {'asset': ASSET, 'conf': CONF_PATH, 'uri': '/fyh_survey/', 'location': '/fyh_survey/',
             'newHost': '8.8.8.8', 'newPort': 8091},
            {'asset': ASSET, 'conf': CONF_PATH, 'uri': '/fyh_survey/', 'location': '/fyh_survey/',
             'newHost': '10.179.5.147', 'newPort': 70000},
            {'asset': ASSET, 'conf': '/other.conf', 'uri': '/fyh_survey/', 'location': '/fyh_survey/',
             'newHost': '10.179.5.147', 'newPort': 8091},
            {'asset': 'not-a-uuid', 'conf': CONF_PATH, 'uri': '/fyh_survey/', 'location': '/fyh_survey/',
             'newHost': '10.179.5.147', 'newPort': 8091},
        ]
        for payload in bad_targets:
            with self.assertRaises(ValueError, msg=payload['newHost']):
                instance.nginx_route_target_preview(payload)

    def test_apply_requires_preview_sha(self):
        instance = self.make_service()
        with self.assertRaises(ValueError):
            instance.nginx_route_target_apply({'asset': ASSET, 'conf': CONF_PATH, 'uri': '/fyh_survey/',
                                               'location': '/fyh_survey/', 'newHost': '10.179.5.147',
                                               'newPort': 8091})

    def test_named_upstream_preview_apply_and_audit_use_definition_not_route_file(self):
        folder = self.data/'versions'/'v1'
        (folder/'jumpserver-snapshot.json').write_text(json.dumps({'assets': [{'id': ASSET, 'ip': '10.0.0.42',
            'inspection': {'configurationVersion': 'v1', 'nginxRoutes': [NAMED_ROUTE]}}]}))
        archive = folder/'nginx-configs'/(hashlib.sha256(ASSET.encode()).hexdigest()+'.json')
        archive.write_text(json.dumps({'files': [{'path': path, 'content': content, 'instance': NAMED_ROUTE['instance']}
                                                  for path, content in ((CONF_PATH, NAMED_ROUTE_TEXT), (UPSTREAM_CONF, UPSTREAM_TEXT))]}))
        state = {'dump': NAMED_DUMP, 'test_rc': 0}

        def responses(command):
            if '-T ' in command:
                return 0, state['dump']
            if ' _FILE' in command:
                self.assertIn(UPSTREAM_CONF, command)
                return file_read_handler(UPSTREAM_TEXT)(command)
            if command.startswith('python3 -c '):
                return 0, 'OK'
            return master_handler(test_rc=state['test_rc'])(command)

        terminal = FakeTerminal(responses)
        terminal.account = {'username': 'fixture'}
        terminal.close = Mock()
        svc = self.make_service()
        first_edit = {'member': '10.0.0.1:8080', 'newHost': '10.0.0.3', 'newPort': 8081}
        second_edit = {'member': '10.0.0.2:8080', 'newHost': '10.0.0.4', 'newPort': 8082}
        removal = {'member': '10.0.0.6:8080', 'operation': 'remove'}
        route_request = {'asset': ASSET, 'conf': CONF_PATH, 'uri': '/dolphin-open/'}
        payload = {**route_request, 'memberEdits': [first_edit, removal, second_edit]}
        with patch('application_check.open_terminal', return_value=(terminal, 'root')), patch('service.credentials', return_value={}):
            legacy = svc.nginx_route_target_preview({**route_request, **second_edit})
            self.assertEqual(legacy['change']['line'], 3)
            preview = svc.nginx_route_target_preview(payload)
            self.assertEqual(preview['conf'], UPSTREAM_CONF)
            self.assertEqual(preview['routeFile'], CONF_PATH)
            self.assertEqual([change['line'] for change in preview['changes']], [2, 3, 4])
            self.assertIsNone(preview['changes'][2]['new'])
            self.assertEqual({ref['uri'] for ref in preview['relatedRoutes']}, {'/dolphin-open/', '/another/'})
            confirm = {**payload, 'previewToken': preview['previewToken']}
            self.assertFalse(any('cp -a' in command for command in terminal.commands))
            with self.assertRaisesRegex(ValueError, '重新预览'):
                svc.nginx_route_target_apply({**confirm, 'memberEdits': [first_edit, second_edit]})
            state['dump'] = NAMED_DUMP.replace('location /another/', 'location /changed/')
            with self.assertRaisesRegex(ValueError, '相关路由已变化'):
                svc.nginx_route_target_apply(confirm)
            self.assertFalse(any('cp -a' in command for command in terminal.commands))
            state['dump'] = NAMED_DUMP
            with self.assertRaisesRegex(ValueError, '重复的新地址'):
                svc.nginx_route_target_preview({**payload, 'memberEdits': [first_edit, {**second_edit, 'newHost': '10.0.0.3', 'newPort': 8081}]})
            with self.assertRaisesRegex(ValueError, '保留成员'):
                svc.nginx_route_target_preview({**payload, 'memberEdits': [{**first_edit, 'newHost': '10.0.0.2', 'newPort': 8080}]})
            with self.assertRaisesRegex(ValueError, '重复提交'):
                svc.nginx_route_target_preview({**payload, 'memberEdits': [first_edit, first_edit]})
            with self.assertRaisesRegex(ValueError, '至少需要保留一个成员'):
                svc.nginx_route_target_preview({**payload, 'memberEdits': [
                    {'member': edit['member'], 'operation': 'remove'} for edit in payload['memberEdits']]})
            reused = svc.nginx_route_target_preview({**payload, 'memberEdits': [
                {**first_edit, 'newHost': '10.0.0.6', 'newPort': 8080}, removal]})
            self.assertEqual([change['line'] for change in reused['changes']], [2, 4])
            swapped = svc.nginx_route_target_preview({**payload, 'memberEdits': [
                {**first_edit, 'newHost': '10.0.0.2', 'newPort': 8080},
                {**second_edit, 'newHost': '10.0.0.1', 'newPort': 8080}]})
            self.assertEqual([change['line'] for change in swapped['changes']], [2, 3])
            self.assertFalse(any('cp -a' in command for command in terminal.commands))
            terminal.commands.clear()
            state['test_rc'] = 1
            rolled_back = svc.nginx_route_target_apply(confirm)
            self.assertEqual(rolled_back['status'], 'test_failed')
            self.assertEqual(sum('mv -fT --' in command for command in terminal.commands), 1)
            self.assertFalse(any('-s reload' in command for command in terminal.commands))
            terminal.commands.clear()
            state['test_rc'] = 0
            result = svc.nginx_route_target_apply(confirm)
        self.assertEqual(result['status'], 'reloaded')
        self.assertEqual(len(result['changes']), 3)
        self.assertEqual(sum(command.startswith('test -f ') and 'cp -a --' in command for command in terminal.commands), 1)
        self.assertEqual(sum('/exe -t' in command for command in terminal.commands), 1)
        self.assertEqual(sum('-s reload' in command for command in terminal.commands), 1)
        writes = [command for command in terminal.commands if command.startswith('python3 -c ')]
        self.assertEqual(len(writes), 1)
        self.assertIn(UPSTREAM_CONF, writes[0])
        entry = json.loads((self.data/'nginx-change-log.jsonl').read_text().splitlines()[-1])
        self.assertEqual((entry['account'], entry['conf'], entry['routeFile']), ('fixture', UPSTREAM_CONF, CONF_PATH))
        self.assertEqual([change['line'] for change in entry['changes']], [2, 3, 4])
        self.assertIsNone(entry['changes'][2]['new'])


if __name__ == '__main__':
    unittest.main()
