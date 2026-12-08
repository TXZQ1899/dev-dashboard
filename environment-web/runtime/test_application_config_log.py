import tempfile
import unittest
import threading
from pathlib import Path
from unittest.mock import patch

import application_config_log as log
import application_config_sync as sync


class ConfigLogTest(unittest.TestCase):
    def test_allowlist_and_path_redaction_and_permissions(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log.reset(root)
            log.append(root, 'tree_start', appId='7', path='src/main/resources', page=2,
                       cookie='private-cookie', content='secret-config', url='https://example.com/?token=x')
            log.append(root, 'file_start', path='https://host/path?token=secret')
            data = (root/'application-config-job.log').read_text()
            self.assertNotIn('private-cookie', data)
            self.assertNotIn('secret-config', data)
            self.assertNotIn('token=secret', data)
            self.assertEqual((root/'application-config-job.log').stat().st_mode & 0o777, 0o600)
            events = log.tail(root)['events']
            self.assertEqual(events[0]['path'], 'src/main/resources')
            self.assertEqual(events[1]['path'], '[路径无法安全显示]')

    def test_rotation_and_tail_limits(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(log, 'MAX_BYTES', 350), patch.object(log, 'MAX_LINES', 2):
            root = Path(directory); log.reset(root)
            for n in range(15): log.append(root, 'phase', appId=str(n), phase='发现资源文件')
            self.assertLessEqual((root/'application-config-job.log').stat().st_size, 350)
            self.assertTrue((root/'application-config-job.log.1').exists())
            tail = log.tail(root)
            self.assertTrue(tail['truncated'])
            self.assertLessEqual(len(tail['events']), 2)
            self.assertEqual(tail['events'][-1]['appId'], '14')
            log.reset(root)
            self.assertFalse((root/'application-config-job.log.1').exists())
            self.assertEqual(log.tail(root)['events'], [])

    def test_nacos_error_kinds_are_labeled(self):
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 配置读取失败（HTTP 404）')), 'Nacos HTTP 404')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos Group 查询失败（HTTP 403）')), 'Nacos HTTP 403')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 认证失败（HTTP 401）')), 'Nacos HTTP 401')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 连接超时')), 'Nacos 连接超时')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 连接或认证失败')), 'Nacos 连接失败')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 连接、认证或响应解析失败')), 'Nacos 连接失败')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos Group 查询失败或结果不完整')), 'Nacos Group 查询失败')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 配置超过 256 KiB，未保存')), 'Nacos 响应超过 256 KiB')
        self.assertEqual(sync.log_error_kind(ValueError('Nacos 服务器端口未声明')), 'Nacos 声明无效')

    def test_nacos_target_identity_is_logged_without_secrets(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log.reset(root)
            log.append(root, 'nacos_error', appId='1411', name='dolphin-open',
                       path='prod/resources/application-prod.yml', profile='prod',
                       server='http://192.0.2.8:8848', namespace='prod-ns', group='DEFAULT_GROUP',
                       dataId='dolphin-open-prod.yaml', errorKind='Nacos 连接超时', elapsedMs=5020,
                       password='secret-password', accessToken='token-x')
            data = (root/'application-config-job.log').read_text()
            self.assertNotIn('secret-password', data)
            self.assertNotIn('token-x', data)
            event = log.tail(root)['events'][-1]
            self.assertEqual(event['event'], 'nacos_error')
            self.assertEqual(event['path'], 'prod/resources/application-prod.yml')
            self.assertEqual(event['profile'], 'prod')
            self.assertEqual(event['server'], 'http://192.0.2.8:8848')
            self.assertEqual(event['namespace'], 'prod-ns')
            self.assertEqual(event['group'], 'DEFAULT_GROUP')
            self.assertEqual(event['dataId'], 'dolphin-open-prod.yaml')
            self.assertEqual(event['errorKind'], 'Nacos 连接超时')
            self.assertEqual(event['elapsedMs'], 5020)

    def test_unreachable_csv_rows_filter_kinds_and_reset(self):
        import csv as csvmod
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log.reset_unreachable(root)
            log.append_unreachable(root, {'event':'nacos_error', 'appId':'1411', 'name':'dolphin-open',
                                          'module':'dolphin-service', 'path':'prod/resources/application-prod.yml',
                                          'profile':'prod', 'dataId':'dolphin-open-prod.yaml',
                                          'server':'http://10.5.8.1:8848', 'errorKind':'Nacos 连接超时'})
            log.append_unreachable(root, {'event':'nacos_error', 'appId':'1411', 'name':'dolphin-open',
                                          'module':'dolphin-service', 'path':'prod/resources/application-prod.yml',
                                          'profile':'prod', 'dataId':'other.yaml',
                                          'server':'http://10.5.8.1:8848', 'errorKind':'Nacos 服务器不可达'})
            log.append_unreachable(root, {'event':'nacos_error', 'appId':'1411', 'name':'x',
                                          'server':'http://10.5.8.1:8848', 'errorKind':'Nacos HTTP 404'})
            log.append_unreachable(root, {'event':'nacos_done', 'appId':'1411', 'errorKind':'Nacos 连接超时'})
            self.assertEqual((root/'nacos-unreachable.csv').stat().st_mode & 0o777, 0o600)
            with (root/'nacos-unreachable.csv').open(encoding='utf-8-sig', newline='') as source:
                rows = list(csvmod.reader(source))
            self.assertEqual(rows[0], ['应用ID', '应用名称', '模块', '配置文件', 'profile', 'Data ID', 'Nacos地址', '说明'])
            self.assertEqual(len(rows), 3)
            self.assertEqual(rows[1], ['1411', 'dolphin-open', 'dolphin-service', 'prod/resources/application-prod.yml',
                                       'prod', 'dolphin-open-prod.yaml', 'http://10.5.8.1:8848', 'Nacos 不可达（连接超时）'])
            self.assertEqual(rows[2][-1], 'Nacos 不可达（服务器此前超时，跳过）')
            # unsafe repo values cannot become spreadsheet formulas
            log.append_unreachable(root, {'event':'nacos_error', 'appId':'7', 'name':'=cmd()', 'module':'m',
                                          'path':'../etc/passwd', 'dataId':'a.yaml', 'server':'s',
                                          'errorKind':'Nacos 连接超时'})
            with (root/'nacos-unreachable.csv').open(encoding='utf-8-sig', newline='') as source:
                rows = list(csvmod.reader(source))
            self.assertEqual(rows[3][1], "'=cmd()")
            self.assertEqual(rows[3][3], '')
            log.reset(root)
            with (root/'nacos-unreachable.csv').open(encoding='utf-8-sig', newline='') as source:
                self.assertEqual(len(list(csvmod.reader(source))), 1)

    def test_service_trace_routes_unreachable_rows(self):
        import csv as csvmod
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock()
        worker.config_sync_job = {}
        with tempfile.TemporaryDirectory() as d, patch.object(service, 'DATA', Path(d)):
            worker.config_trace('file_start', appId='7')
            worker.config_trace('nacos_error', appId='7', name='orders', module='web',
                                path='prod/resources/a.yml', profile='prod', dataId='a.yaml',
                                server='10.5.8.1:8848', errorKind='Nacos 服务器不可达', elapsedMs=0)
            worker.config_trace('nacos_error', appId='7', server='s', errorKind='请求失败')
            with (Path(d)/'nacos-unreachable.csv').open(encoding='utf-8-sig', newline='') as source:
                rows = list(csvmod.reader(source))
        self.assertEqual(len(rows), 2)
        self.assertEqual(rows[1], ['7', 'orders', 'web', 'prod/resources/a.yml', 'prod',
                                   'a.yaml', '10.5.8.1:8848', 'Nacos 不可达（服务器此前超时，跳过）'])

    def test_tree_reports_started_then_completed_or_failed_without_url(self):
        client = sync.Codeup({'url':'https://codeup.aliyun.com/org/repo','codeupId':'42'}, object())
        events=[]; client.trace=lambda event, **fields: events.append((event,fields))
        with patch.object(client, 'get', return_value=[{'type':'blob','path':'resources/a.xml'}]):
            client.tree('resources')
        self.assertEqual([e[0] for e in events], ['tree_start','tree_done'])
        self.assertEqual(events[1][1]['count'],1)
        events.clear()
        with patch.object(client, 'get', side_effect=ValueError('sensitive')):
            with self.assertRaises(ValueError): client.tree('resources')
        self.assertEqual([e[0] for e in events], ['tree_start','tree_error'])
        self.assertNotIn('sensitive', str(events))
        self.assertEqual(events[-1][1]['errorKind'], '请求失败')
        self.assertEqual(sync.log_error_kind(ValueError('Codeup HTTP 403')), 'Codeup HTTP 403')

    def test_log_failure_does_not_interrupt_batch(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock()
        worker.catalog_store = object()
        worker.config_sync_job = {'status':'queued', 'results':[]}
        def run(_data, _store, _version, _apps, _repos, _access, update, activity, _previous):
            activity({'appId':'7','name':'orders','phase':'发现资源文件','completed':0,'total':0})
            activity.trace('tree_start', appId='7', path='src/main/resources', page=1)
            counts={'completed':1,'total':1,'ready':1,'partial':0,'failed':0,'skipped':0}
            update(counts, {'appId':'7','name':'orders','status':'ready'})
            return counts
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), \
             patch.object(log,'append',side_effect=OSError('disk failure')), patch.object(sync,'run',side_effect=run):
            worker._run_config_sync('v1', [], [], object())
        self.assertEqual(worker.config_sync_job['status'], 'ready')
        self.assertIn('详细日志写入失败', worker.config_sync_job['logError'])


if __name__ == '__main__': unittest.main()
