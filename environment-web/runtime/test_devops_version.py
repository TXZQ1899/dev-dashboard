import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from daily_collection import collect_application, collect_devops, collect_production_version
from export_devops import ExportError


def version(id, stamp, online=1, code=None):
    return {'id': id, 'appId': 1905, 'createTime': stamp,
            'isOnline': online, 'appVersionCode': code or str(id)}


class FakeClient:
    def __init__(self, pages):
        self.pages, self.calls = pages, []

    def get(self, path, params, **kwargs):
        self.calls.append((path, params))
        return self.pages[params['page.pn'] - 1]


class ProductionVersionTests(unittest.TestCase):
    def test_paginates_and_selects_newest_online(self):
        client = FakeClient([
            {'content': [version(1, 100), version(2, 300, online=None)], 'totalElements': 3},
            {'content': [version(3, 200, online=True, code='latest')], 'totalElements': 3},
        ])
        self.assertEqual(collect_production_version(client, 1905),
                         {'status': 'found', 'code': 'latest', 'id': '3', 'createTime': 200})
        self.assertEqual(client.calls, [
            ('/theone-web/ops/app/version/list', {'search.appId_eq': 1905, 'page.size': 80, 'page.pn': page})
            for page in (1, 2)
        ])

    def test_no_online_record(self):
        for rows in ([], [version(1, 1, None), version(2, 2, False), version(3, 3, 0)]):
            with self.subTest(rows=rows):
                result = collect_production_version(FakeClient([{'content': rows, 'totalElements': len(rows)}]), 1905)
                self.assertEqual(result, {'status': 'not_found', 'code': '', 'id': '', 'createTime': None})

    def test_incomplete_duplicate_and_conflicting_records_fail(self):
        pages = [
            [{'content': [], 'totalElements': 1}],
            [{'content': [version(1, 1)], 'totalElements': 2}, {'content': [version(1, 1)], 'totalElements': 2}],
            [{'content': [version(1, 1), version(2, 1)], 'totalElements': 2}],
            [{'content': [version(1, 1)], 'totalElements': 2}, {'content': [], 'totalElements': 3}],
            [{'content': [{**version(1, 1), 'appId': 1906}], 'totalElements': 1}],
            [{'content': [version(1, None)], 'totalElements': 1}],
            [{'content': [version(1, 1, '0')], 'totalElements': 1}],
        ]
        for case in pages:
            with self.subTest(case=case), self.assertRaises(ExportError):
                collect_production_version(FakeClient(case), 1905)

    def test_queries_once_for_multiple_production_instances(self):
        class Client:
            def __init__(self, *args, **kwargs): self.calls = []
            def get(self, path, params, **kwargs):
                self.calls.append((path, params))
                if path.endswith('/version/list'):
                    return {'content': [version(1, 100)], 'totalElements': 1}
                return {'deployList': [{'ip': '10.0.0.1'}, {'ip': '10.0.0.2'}]} if params['envtype'] == 'PRODUCT' else None
        client = Client()
        with patch('daily_collection.RuntimeClient', return_value=client):
            result = collect_application({'id': 1905}, 'cookie', delay=0)
        self.assertEqual(result['productionVersion']['code'], '1')
        self.assertEqual(sum(path.endswith('/version/list') for path, _ in client.calls), 1)

    def test_no_production_deployment_skips_version_lookup(self):
        class Client:
            def get(self, path, params, **kwargs):
                self_path = '/theone-web/ops/app/list/app'
                if path != self_path: raise AssertionError(path)
                return None
        with patch('daily_collection.RuntimeClient', return_value=Client()):
            result = collect_application({'id': 1905}, 'cookie', delay=0)
        self.assertEqual(result['productionVersion']['status'], 'no_deployment')

    def test_simulation_branch_from_app_version_once_for_all_instances(self):
        class Client:
            def __init__(self): self.calls = []
            def get(self, path, params, **kwargs):
                self.calls.append((path, params))
                if path.endswith('/list/app'):
                    if params['envtype'] != 'SIMULATION': return None
                    return {'deployList': [{'ip': '10.0.0.1'}, {'ip': '10.0.0.2'}]}
                if path.endswith('/appVersion'): return 'release-1.2'
                raise AssertionError(path)
        client = Client()
        with patch('daily_collection.RuntimeClient', return_value=client):
            result = collect_application({'id': 1905, 'defaultContrVersionType': 'git'}, 'cookie', delay=0)
        rows = result['envs']['SIMULATION']
        self.assertEqual([row['branch'] for row in rows], ['release-1.2', 'release-1.2'])
        self.assertEqual({row['branchSource'] for row in rows}, {'仿真发布默认分支 appVersion'})
        self.assertEqual(sum(path.endswith('/appVersion') for path, _ in client.calls), 1)

    def test_simulation_non_git_repo_has_no_branch(self):
        class Client:
            def get(self, path, params, **kwargs):
                if path.endswith('/list/app'):
                    return {'deployList': [{'ip': '10.0.0.1'}]} if params['envtype'] == 'SIMULATION' else None
                raise AssertionError(path)
        with patch('daily_collection.RuntimeClient', return_value=Client()):
            result = collect_application({'id': 1905, 'defaultContrVersionType': 'svn'}, 'cookie', delay=0)
        row, = result['envs']['SIMULATION']
        self.assertEqual(row['branch'], '')
        self.assertEqual(row['branchSource'], '非 Git 代码库，仿真无分支')

    def test_simulation_invalid_branch_response_fails(self):
        class Client:
            def get(self, path, params, **kwargs):
                if path.endswith('/list/app'):
                    return {'deployList': [{'ip': '10.0.0.1'}]} if params['envtype'] == 'SIMULATION' else None
                if path.endswith('/appVersion'): return '  '
                raise AssertionError(path)
        with patch('daily_collection.RuntimeClient', return_value=Client()):
            with self.assertRaises(ExportError):
                collect_application({'id': 1905, 'defaultContrVersionType': 'git'}, 'cookie', delay=0)

    def test_replaces_checkpoint_without_production_version(self):
        app = {'id': 1905}
        refreshed = {'id': '1905', 'csvRows': [], 'productionVersion': {'status': 'found'}}
        with tempfile.TemporaryDirectory() as path:
            folder = Path(path)
            checkpoints = folder / 'applications'
            checkpoints.mkdir()
            checkpoint = checkpoints / '1905.json'
            checkpoint.write_text(json.dumps({'id': '1905', 'complete': True, 'csvRows': []}))
            with patch('daily_collection.read_cookie', return_value='test'), \
                    patch('daily_collection.fetch_apps', return_value=[app]), \
                    patch('daily_collection.collect_application', return_value=refreshed) as collect:
                first = collect_devops(folder, workers=1)
                resumed = collect_devops(folder, workers=1)
            collect.assert_called_once_with(app, 'test')
            self.assertEqual(first['apps'], resumed['apps'])
            self.assertEqual(json.loads(checkpoint.read_text())['productionVersion'], refreshed['productionVersion'])


if __name__ == '__main__':
    unittest.main()
