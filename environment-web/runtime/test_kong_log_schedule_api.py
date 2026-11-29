import io
import json
from pathlib import Path
import tempfile
import types
import unittest
from unittest.mock import Mock
import service
from kong_log_scheduled_sync import Scheduler


class ScheduleApiTests(unittest.TestCase):
    def test_get_and_save_settings(self):
        with tempfile.TemporaryDirectory() as folder:
            scheduler=Scheduler(Path(folder));handler=object.__new__(service.Handler)
            handler.allowed_host=lambda:True
            handler.server=types.SimpleNamespace(service=types.SimpleNamespace(kong_log_scheduler=scheduler))
            handler.json=Mock(return_value=None);handler.path='/api/settings/kong-log-schedule'
            handler.do_GET();status,body=handler.json.call_args.args
            self.assertEqual(status,200);self.assertEqual(len(body['gateways']),4)
            payload=json.dumps({'enabled':False,'retentionMonths':1,'rateBytesPerSecond':65536}).encode()
            handler.headers={'Host':'localhost','Origin':'http://localhost','Content-Type':'application/json','Content-Length':str(len(payload))}
            handler.rfile=io.BytesIO(payload);handler.do_POST();status,body=handler.json.call_args.args
            self.assertEqual(status,200);self.assertFalse(body['config']['enabled']);self.assertEqual(body['config']['retentionMonths'],1)

    def test_file_actions_require_same_origin_and_dispatch(self):
        scheduler=Mock();scheduler.delete_files.return_value={'deleted':['daily:one']};scheduler.remote_directory.return_value={'files':[]}
        handler=object.__new__(service.Handler);handler.allowed_host=lambda:True
        handler.server=types.SimpleNamespace(service=types.SimpleNamespace(kong_log_scheduler=scheduler));handler.json=Mock()
        payload=json.dumps({'ip':'10.179.4.220','files':[{'key':'daily:one','version':'v'}]}).encode()
        handler.headers={'Host':'localhost','Origin':'http://evil','Content-Type':'application/json','Content-Length':str(len(payload))}
        handler.rfile=io.BytesIO(payload);handler.path='/api/settings/kong-log-schedule/delete-files';handler.do_POST()
        self.assertEqual(handler.json.call_args.args[0],403);scheduler.delete_files.assert_not_called()
        handler.headers['Origin']='http://localhost';handler.rfile=io.BytesIO(payload);handler.do_POST()
        self.assertEqual(handler.json.call_args.args[0],200);scheduler.delete_files.assert_called_once_with('10.179.4.220',[{'key':'daily:one','version':'v'}])
        handler.path='/api/settings/kong-log-schedule/remote-directory';handler.rfile=io.BytesIO(payload);handler.do_POST()
        scheduler.remote_directory.assert_called_once_with('10.179.4.220')

if __name__=='__main__':unittest.main()
