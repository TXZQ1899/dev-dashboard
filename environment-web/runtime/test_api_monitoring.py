import json
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch
from runtime import service

class MonitoringEnvironmentTest(unittest.TestCase):
    def test_version_and_endpoint_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = root / 'versions' / 'v1'
            folder.mkdir(parents=True)
            (root / 'current.json').write_text(json.dumps({'id': 'v1'}))
            (folder / 'version.json').write_text(json.dumps({'status': 'ready'}))
            (folder / 'snapshot.json').write_text(json.dumps({'apps': [
                {'id': '1489', 'port': '80', 'envs': {'PRODUCT': [{'ip': '10.0.0.1', 'port': '81'}, {'ip': '10.0.0.2', 'port': ''}], 'TEST': [{'ip': '10.0.0.1', 'port': '81'}, {'ip': 'bad', 'port': '80'}]}},
            ]}))
            instance = service.Service.__new__(service.Service)
            instance.lock = threading.RLock()
            instance.nginx_export_job = None
            with patch.object(service, 'DATA', root):
                result = instance.nginx_export_environments('v1')
                self.assertEqual(result['sourceVersion'], 'v1')
                self.assertEqual(len(result['deployments']), 3)
                self.assertIn({'ip': '10.0.0.2', 'port': 80, 'appId': '1489', 'environment': 'PRODUCT'}, result['deployments'])
                with self.assertRaises(ValueError):
                    instance.nginx_export_environments('v2')

if __name__ == '__main__':
    unittest.main()
