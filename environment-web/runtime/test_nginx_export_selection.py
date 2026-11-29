import json
import tempfile
import threading
from unittest.mock import patch
import unittest
import zipfile
from pathlib import Path
from runtime.nginx_export_selection import BACKEND_HEADERS, FRONTEND_HEADERS, select_export


def workbook(path):
    def sheet(headers):
        cells = ''.join('<c r="%s1"><is><t>%s</t></is></c>' % (chr(65+i), name) for i, name in enumerate(sorted(headers)))
        return '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row>'+cells+'</row></sheetData></worksheet>'
    with zipfile.ZipFile(path, 'w') as book:
        book.writestr('xl/worksheets/sheet1.xml', sheet(BACKEND_HEADERS))
        book.writestr('xl/worksheets/sheet2.xml', sheet(FRONTEND_HEADERS))


class SelectionTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.data = Path(self.tmp.name)
        for version, date in [('old','2026-11-25'), ('recent','2026-11-26'), ('current','2026-11-27'), ('future','2026-11-28')]:
            folder = self.data/'versions'/version; folder.mkdir(parents=True)
            (folder/'version.json').write_text(json.dumps({'status':'ready','createdAt':date+'T00:00:00+08:00'}))
            for name in ('snapshot.json','jumpserver-snapshot.json'): (folder/name).write_text('{}')

    def export(self, version):
        parent = self.data/'nginx-exports'/version; identifier = 'export-'+'a'*32
        folder = parent/identifier; folder.mkdir(parents=True)
        manifest = {'id':identifier, 'sourceVersion':version, 'generatedAt':'time'}
        for path in (parent/'latest.json', folder/'manifest.json'): path.write_text(json.dumps(manifest))
        (folder/'nginx-routes-full.csv').write_text('csv')
        workbook(folder/'nginx-applications.xlsx')
        return folder

    def test_selects_newest_usable_prior_and_prefers_current(self):
        self.export('old'); recent = self.export('recent'); self.export('future')
        self.assertEqual(select_export(self.data,'current')['sourceVersion'], 'recent')
        (recent/'nginx-applications.xlsx').write_text('corrupt')
        self.assertEqual(select_export(self.data,'current')['sourceVersion'], 'old')
        self.export('current')
        self.assertEqual(select_export(self.data,'current')['sourceVersion'], 'current')
        self.assertEqual(select_export(self.data,'old')['sourceVersion'], 'old')
        self.assertIsNone(select_export(self.data,'missing'))

    def test_structured_export_filters_labels_and_uses_export_version(self):
        from runtime import service
        from runtime.nginx_export_selection import monitoring_rows
        folder = self.export('recent')
        (self.data/'current.json').write_text(json.dumps({'id':'current'}))
        snapshot = {'apps': [{'id':'1', 'port':80,
                             'envs':{'PRODUCT':[{'ip':'192.0.2.1'}, {'ip':'192.0.2.2'}]}}]}
        (self.data/'versions'/'recent'/'snapshot.json').write_text(json.dumps(snapshot))
        (self.data/'versions'/'recent'/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[]}))
        (folder/'api-monitoring.json').write_text(json.dumps({
            'schemaVersion':1, 'sourceVersion':'recent',
            'backend':[{'服务IP+端口':'192.0.2.1:80'}], 'frontend':[],
        }))
        instance = service.Service.__new__(service.Service)
        instance.lock = threading.RLock()
        instance.nginx_export_job = None
        with patch.object(service, 'DATA', self.data):
            result = instance.api_monitoring_data()
        self.assertEqual(result['sourceVersion'], 'current')
        self.assertEqual(result['result']['sourceVersion'], 'recent')
        self.assertEqual([row['ip'] for row in result['deployments']], ['192.0.2.1'])
        self.assertEqual(monitoring_rows(folder, 'recent')['backend'][0]['服务IP+端口'], '192.0.2.1:80')

    def test_service_uses_fallback_snapshot_and_rejects_other_versions(self):
        from runtime import service
        self.export('old'); self.export('recent')
        (self.data/'current.json').write_text(json.dumps({'id':'current'}))
        snapshot = {'apps':[{'id':'1', 'port':80, 'envs':{'PRODUCT':[{'ip':'192.0.2.1'}]}}]}
        (self.data/'versions'/'recent'/'snapshot.json').write_text(json.dumps(snapshot))
        (self.data/'versions'/'recent'/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[]}))
        instance = service.Service.__new__(service.Service)
        instance.lock = threading.RLock(); instance.nginx_export_job = None
        with patch.object(service, 'DATA', self.data):
            status = instance.nginx_export_status()
            self.assertEqual(status['sourceVersion'], 'current')
            self.assertEqual(status['result']['sourceVersion'], 'recent')
            self.assertIn('/recent/', status['result']['downloads']['nginx-applications.xlsx'])
            result = instance.nginx_export_environments('recent')
            self.assertEqual(result['deployments'][0]['environment'], 'PRODUCT')
            self.assertEqual(instance.nginx_export_processes('recent')['sourceVersion'], 'recent')
            with self.assertRaises(ValueError): instance.nginx_export_environments('old')
