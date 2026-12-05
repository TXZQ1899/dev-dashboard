import importlib.util
import json
import re
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec=importlib.util.spec_from_file_location('service',Path(__file__).with_name('service.py'))
s=importlib.util.module_from_spec(spec);spec.loader.exec_module(s)


class SettingsTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.data=Path(self.tmp.name)/'data';self.app=Path(self.tmp.name)/'app'
        (self.app/'lib').mkdir(parents=True)
        fixtures={'snapshot.json':{'apps':[{'id':'app'}]},'repositories.json':{'repos':[{'id':'repo'}]},
                  'jumpserver-snapshot.json':{'assets':[{'id':'server'}],'groups':[{'id':'group','assetIds':['server']}]},
                  'ecs-snapshot.json':{'instances':[{'id':'ecs'}]}}
        for name,body in fixtures.items():s.write(self.app/'lib'/name,body)
        for name,body in {'dns-snapshot.json':{'records':[]},'eip-snapshot.json':{'records':[]}}.items():s.write(self.app/'lib'/name,body)
        for name,value in [('APP',self.app),('DATA',self.data)]:
            p=patch.object(s,name,value);p.start();self.addCleanup(p.stop)
        self.service=s.Service()

    def test_managed_ips_use_matching_source_in_observation_version(self):
        source = {'resourceKey': 'key', '实例地址': 'db.example:3306', 'cloudInstanceId': 'cloud'}
        s.write(self.data/'versions'/'v1'/'dms-snapshot.json', {'instances': [
            {**source, '实例IP': '192.0.2.1'}, {**source, '实例IP': '192.0.2.1'},
            {**source, '实例IP': None}, {**source, '实例地址': 'other:3306', '实例IP': '192.0.2.2'},
            {**source, 'resourceKey': 'other', '实例IP': '192.0.2.3'},
        ]})
        rows = [{'observationVersion': 'v1', 'attributes': {'mode': 'MANAGED', 'sourceRecords': [source]}},
                {'observationVersion': '../v1', 'attributes': {'mode': 'MANAGED', 'sourceRecords': [source]}},
                {'observationVersion': 'v1', 'attributes': {}}]
        s.add_dms_instance_ips(rows)
        self.assertEqual(rows[0]['dmsIps'], ['192.0.2.1'])
        self.assertNotIn('dmsIps', rows[1])
        self.assertNotIn('dmsIps', rows[2])

    def test_runtime_snapshots_are_pinned_to_ready_versions(self):
        current = s.read(self.data/'current.json')['id']
        original = self.service.runtime_snapshot(current, 'snapshot.json')
        other = self.data/'versions'/'other'
        s.write(other/'version.json', {'id':'other', 'status':'collecting'})
        s.write(other/'snapshot.json', {'apps':[{'id':'new'}]})
        with self.assertRaises(ValueError):
            self.service.runtime_snapshot('other', 'snapshot.json')
        s.write(other/'version.json', {'id':'other', 'status':'ready'})
        s.write(self.data/'current.json', {'id':'other'})
        self.assertEqual(self.service.runtime_snapshot(current, 'snapshot.json'), original)
        self.assertEqual(json.loads(self.service.runtime_snapshot('other', 'snapshot.json'))['apps'][0]['id'], 'new')
        self.assertEqual(json.loads(self.service.runtime_snapshot(current, 'dms-snapshot.json')), s.EMPTY_DMS)
        for identifier, name in [('../other', 'snapshot.json'), (current, '../secrets/cookies.json'), (current, 'version.json')]:
            with self.assertRaises(ValueError):
                self.service.runtime_snapshot(identifier, name)

    def test_folidev_password_preserved_private_and_not_trimmed(self):
        password = ' 密码 with spaces '
        self.service.save_settings({'folidevPassword':password})
        self.assertEqual(s.credentials()['folidev']['value'], password)

        self.assertTrue(self.service.status()['folidev']['configured'])
        self.assertNotIn(password, json.dumps(self.service.status(),ensure_ascii=False))
        self.service.save_settings({'folidevPassword':''})
        self.assertEqual(s.credentials()['folidev']['value'], password)
        self.assertEqual((self.data/'secrets/cookies.json').stat().st_mode & 0o777, 0o600)
        with self.assertRaises(ValueError): self.service.save_settings({'folidevPassword':'bad\npassword'})

    def test_jvm_live_dump_requires_explicit_confirmation(self):
        for value in (None, False, 'true', 1):
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, '请确认 live'):
                self.service.start_jvm_analysis({'dumpMode': 'live', 'confirmFullGc': value})
        with self.assertRaisesRegex(ValueError, '无效堆转储模式'):
            self.service.start_jvm_analysis({'dumpMode': 'invalid'})

    def test_jvm_process_history_restores_persisted_recommendation_after_restart(self):
        start = '2026-11-20T10:00:00+08:00'
        selected = {'pid': 1423, 'startedAt': start}
        mib = 1024 ** 2
        archived = '20261125-204912-473016'
        recent_failure = '20261125-210000-000001'
        other_process = '20261125-220000-000001'
        previous_pid_owner = '20261125-203000-000001'
        report = {'status': 'complete', 'finishedAt': '2026-11-25T20:51:21+08:00', 'runtime': {
            'flags': {'InitialHeapSize': 2048 * mib, 'MaxHeapSize': 3072 * mib},
            'dumpGc': {'status': 'single_full_gc', 'before': {'heapUsedBytes': 734 * mib},
                       'after': {'heapUsedBytes': 158 * mib}},
        }}

        def save(identifier, asset, process_start, result):
            folder = self.data/'jvm'/identifier
            job = {'id': identifier, 'assetId': asset, 'pid': 1423, 'status': result['status'],
                   'sourceVersion': 'old' if identifier == archived else 'current'}
            if process_start:
                job['processStartedAt'] = process_start
            s.write(folder/'job.json', job)
            s.write(folder/'report.json', result)
            return job

        s.write(self.data/'versions'/'old'/'jumpserver-snapshot.json', {'assets': [
            {'id': 'server', 'inspection': {'processes': [selected]}},
        ]})
        report['heapSizing'] = {'ruleVersion': 1, 'xmsBytes': 2048 * mib, 'xmxBytes': 3072 * mib}
        save(archived, 'server', None, report)
        save(previous_pid_owner, 'server', '2026-11-19T10:00:00+08:00', report)
        save(recent_failure, 'server', start, {'status': 'failed'})
        s.write(self.data/'jvm'/'latest.json', save(other_process, 'other', start, report))

        for service in (self.service, s.Service()):
            with patch.object(service, 'application_process_target', return_value=('current', None, None, None, selected)):
                state = service.jvm_process_history('server', 1423)
            self.assertEqual(state['job']['id'], recent_failure)
            self.assertEqual(state['recommendation']['taskId'], archived)
            self.assertEqual(state['recommendation']['xmsBytes'], 1024 * mib)
            self.assertEqual(state['recommendation']['xmxBytes'], 1024 * mib)
            self.assertEqual(state['recommendation']['ruleVersion'], 2)
            self.assertEqual(s.read(self.data/'jvm'/archived/'report.json')['heapSizing'], report['heapSizing'])
            self.assertEqual(service.jvm_analysis_state(archived)['recommendation'], state['recommendation'])
        with patch.object(self.service, 'application_process_target', return_value=(
                'current', None, None, None, {**selected, 'startedAt': '2026-11-25T23:00:00+08:00'})):
            self.assertIsNone(self.service.jvm_process_history('server', 1423)['recommendation'])
        with patch.object(self.service, 'application_process_target', side_effect=ValueError('所选进程不在当前快照中')):
            state = self.service.jvm_process_history('server', 1423)
            self.assertTrue(state['historical'])
            self.assertEqual(state['recommendation']['taskId'], archived)

    def test_cookie_alert_persists_until_corresponding_cookie_updated(self):
        self.service.save_settings({'cookies':{'aliyun':'secret=old','devops':'secret=other'}})
        folder=self.data/'versions'/'failure'
        stamp=s.credentials()['aliyun']['updatedAt']
        report={'message':'阿里云 Cookie 已失效，请更新','failures':[{'type':'cookie_expired','credential':'aliyun','credentialUpdatedAt':stamp,'message':'阿里云 Cookie 已失效，请更新'}]}
        s.write(folder/'collection-error.json',report)
        self.service.collection_error(folder)
        self.assertIn('已失效',self.service.status()['cookies']['aliyun']['alert']['message'])
        self.assertIsNotNone(s.Service().status()['cookies']['aliyun']['alert'])
        self.service.save_settings({'cookies':{'aliyun':'','devops':'secret=new-other'}})
        self.assertIsNotNone(self.service.status()['cookies']['aliyun']['alert'])
        self.service.save_settings({'cookies':{'aliyun':'secret=new'}})
        self.assertIsNone(self.service.status()['cookies']['aliyun']['alert'])
        self.assertNotIn('secret',json.dumps(self.service.status()))
        report['failures'][0]['credentialUpdatedAt']='older-credential'
        s.write(folder/'collection-error.json',report)
        self.service.collection_error(folder)
        self.assertIsNone(self.service.status()['cookies']['aliyun']['alert'])

    def test_accesskey_is_independent_of_cookie_and_masked(self):
        with self.assertRaises(ValueError): self.service.save_settings({'aliyunAccessKey':{'mode':'accesskey'}})
        self.service.save_settings({'cookies':{'aliyun':'secret=cookie'}})
        self.service.save_settings({'aliyunAccessKey':{'mode':'cookie','accessKeyId':'LTAI1234567890abcd',
                                                       'accessKeySecret':'private-secret','organizationId':'61a9'}})
        status=self.service.status()['aliyunAccessKey']
        self.assertEqual(status['mode'],'cookie')
        self.assertTrue(status['configured'])
        self.assertEqual(status['accessKeyId'],'LTAI12****abcd')
        self.assertEqual(status['organizationId'],'61a9')
        self.assertNotIn('private-secret',json.dumps(status))
        self.assertTrue(s.aliyun_configured(s.credentials()))
        self.service.save_settings({'aliyunAccessKey':{'mode':'accesskey'}})
        self.assertEqual(self.service.status()['aliyunAccessKey']['mode'],'accesskey')
        self.assertTrue(s.aliyun_configured(s.credentials()))
        saved=s.credentials()
        saved['aliyun_accesskey_id']['value']=''
        self.assertFalse(s.aliyun_configured(saved))

    def test_accesskey_alert_clears_only_after_id_updated(self):
        self.service.save_settings({'aliyunAccessKey':{'mode':'accesskey','accessKeyId':'LTAI1234567890abcd',
                                                       'accessKeySecret':'private-secret'}})
        folder=self.data/'versions'/'failure'
        stamp=s.credentials()['aliyun_accesskey_id']['updatedAt']
        report={'message':'AccessKey 失效','failures':[{'type':'accesskey_invalid','credential':'aliyun_accesskey_id',
                'credentialUpdatedAt':stamp,'message':'阿里云 AccessKey 无效或权限不足'}]}
        s.write(folder/'collection-error.json',report)
        self.service.collection_error(folder)
        self.assertIn('AccessKey 无效',self.service.status()['aliyunAccessKey']['alert']['message'])
        self.service.save_settings({'aliyunAccessKey':{'mode':'accesskey','accessKeySecret':'new-secret'}})
        self.assertIsNotNone(self.service.status()['aliyunAccessKey']['alert'])
        self.service.save_settings({'aliyunAccessKey':{'mode':'accesskey','accessKeyId':'LTAI1234567890abcd'}})
        self.assertIsNone(self.service.status()['aliyunAccessKey']['alert'])

    def test_nginx_original_files_are_version_scoped(self):
        identifier = self.service.status()['current']['id']
        folder = self.service.version(identifier)
        name = s.hashlib.sha256(b'server').hexdigest()+'.json'
        original = {'files':[{'path':'/etc/nginx/nginx.conf','content':'private config'}]}
        s.write(folder/'nginx-configs'/name, original)
        with patch.object(s, 'validate', side_effect=AssertionError('应避免重新校验完整快照')):
            self.assertEqual(self.service.nginx_configs(identifier,'server'), original)
        self.assertNotIn('private config', json.dumps(self.service.status()))
        with self.assertRaises(ValueError):self.service.nginx_configs('../other','server')
        with self.assertRaises(ValueError):self.service.nginx_configs(identifier,'../server')
        version = s.read(folder/'version.json'); version['status'] = 'collecting'
        s.write(folder/'version.json', version)
        with self.assertRaises(ValueError): self.service.nginx_configs(identifier,'server')

    def test_page_status_keeps_version_and_cookie_alerts_without_loading_full_settings(self):
        alert = {'message': 'JumpServer Cookie 失效'}
        s.write(self.data/'cookie-alerts.json', {'jumpserver': alert})
        expected = self.service.status()
        with patch.object(s, 'credentials', side_effect=AssertionError('不应读取凭据')):
            result = self.service.page_status()
        self.assertEqual(result['current'], expected['current'])
        self.assertEqual(result['cookies']['jumpserver']['alert'], alert)
        self.assertNotIn('versions', result)
        self.assertNotIn('job', result)

    def test_seed_and_restart_preserve_current(self):
        current=s.read(self.data/'current.json')
        self.assertEqual(len(self.service.status()['versions']),1)
        self.assertEqual(s.Service().status()['current'],current)

    def application_check_fixture(self):
        self.service.save_settings({'cookies':{'jumpserver':'cookie=private'}})
        folder = self.service.version(self.service.status()['current']['id'])
        snapshot = s.read(folder/'jumpserver-snapshot.json')
        snapshot['assets'][0]['inspection'] = {'processes':[{'pid':123,'startedAt':'2026-10-15T01:00:00+00:00'}]}
        s.write(folder/'jumpserver-snapshot.json', snapshot)
        return {'asset':'server','pid':123,'environment':'TEST','duration':10}

    def test_application_check_validates_scope_and_persists_private_job(self):
        payload = self.application_check_fixture()
        for invalid in ({'pid':True}, {'pid':0}, {'pid':'123'}, {'environment':'ALL'}, {'duration':0}, {'duration':301}, {'asset':'other'}):
            with self.assertRaises(ValueError): self.service.start_application_check({**payload, **invalid})
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.start_application_check(payload)
        identifier = result['job']['id']
        self.assertEqual(self.service.application_check_state(identifier)['job']['pid'],123)
        self.assertNotIn('private',json.dumps(result))
        self.assertEqual((self.data/'checks'/identifier/'job.json').stat().st_mode & 0o777,0o600)
        with self.assertRaises(ValueError):self.service.start_application_check(payload)
        with self.assertRaises(ValueError):self.service.application_check_state('../escape')

    def test_application_check_restart_marks_interruption(self):
        payload = self.application_check_fixture()
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.start_application_check(payload)
        restarted = s.Service()
        self.assertEqual(restarted.application_check_state(result['job']['id'])['job']['status'],'failed')
        self.assertEqual(restarted.application_check_state()['job']['status'],'failed')

    def test_application_check_cancel_and_collection_conflict(self):
        payload = self.application_check_fixture()
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.start_application_check(payload)
        self.service.backend = {'port':3101}
        with self.assertRaises(ValueError):self.service.start('sync')
        self.service.cancel_application_check(result['job']['id'])
        self.assertTrue(self.service.check_cancel.is_set())

    def test_application_check_worker_failure_persists_safe_report(self):
        payload = self.application_check_fixture()
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.start_application_check(payload)
        identifier = result['job']['id']
        with patch('application_check.inspect_application', side_effect=ValueError('password=private-secret')):
            self.service.work_application_check(identifier, {'id':'server','ip':'10.0.0.1'}, {'pid':123},
                {}, {}, {}, {}, 'TEST', 10, self.service.check_cancel)
        state = self.service.application_check_state(identifier)
        self.assertEqual(state['report']['error']['code'],'CHECK_INTERNAL_ERROR')
        self.assertEqual(state['report']['error']['stage'],'worker')
        self.assertEqual(state['job']['status'],'failed')
        self.assertNotIn('private-secret',json.dumps(state))

    def test_application_check_accepts_automatic_environment(self):
        payload = self.application_check_fixture()
        payload.pop('environment')
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.start_application_check(payload)
        self.assertIsNone(result['job']['environment'])

    def test_application_check_live_progress_preserves_target_and_bounds_private_history(self):
        payload = self.application_check_fixture()
        with patch.object(s.threading.Thread, 'start'):
            identifier = self.service.start_application_check(payload)['job']['id']
        initial = self.service.application_check_state()
        self.service.update_application_check_progress(identifier, '等待目标采样', stage='sampling',
            samples=10, upstream=2, downstream=3, environment='PRODUCT', serverIp='10.0.0.1')
        for i in range(70):
            self.service.update_application_check_progress(identifier, f'对端已返回 {i} 帧', scope='peer',
                assetId='peer', serverIp='10.0.0.2', stage='sampling', samples=i)
        state = self.service.application_check_state(identifier)
        job = state['job']
        self.assertEqual(job['phase'], '等待目标采样')
        self.assertEqual(job['environment'], 'PRODUCT')
        self.assertEqual(job['progress'], {'samples':10, 'upstream':2, 'downstream':3})
        self.assertEqual(len(job['activities']), 2)
        self.assertEqual(job['activities'][1]['samples'], 69)
        self.assertEqual(len(job['events']), 60)
        self.assertEqual(job['events'][-1]['message'], '对端已返回 69 帧')
        self.assertTrue(job['updatedAt'])
        self.assertEqual(initial['job']['progress'], {})
        self.assertEqual(len(initial['job']['activities']), 1)
        self.assertEqual(s.read(self.data/'checks/latest.json'), job)
        self.assertEqual((self.data/'checks'/identifier/'job.json').stat().st_mode & 0o777, 0o600)
        self.assertNotIn('cookie=private', json.dumps(state))
        self.service.update_application_check_progress('other-job', '过期回调')
        self.assertEqual(self.service.application_check_state(identifier), state)

    def test_application_check_cancellation_keeps_activity_until_report_saved(self):
        payload = self.application_check_fixture()
        with patch.object(s.threading.Thread, 'start'):
            identifier = self.service.start_application_check(payload)['job']['id']
        def inspect(*args, progress, **kwargs):
            progress('已收到目标有效采样 5 帧', stage='sampling', samples=5, samplingStartedAt=s.now())
            self.service.cancel_application_check(identifier)
            progress('迟到的采样阶段', stage='sampling')
            self.assertEqual(self.service.application_check_state(identifier)['job']['phase'], '正在结束检查并保存已观察证据')
            return {'status':'cancelled', 'environment':'TEST'}
        with patch('application_check.inspect_application', side_effect=inspect):
            self.service.work_application_check(identifier, {'id':'server'}, {'pid':123}, {}, {}, {}, {},
                'TEST', 10, self.service.check_cancel)
        job = self.service.application_check_state(identifier)['job']
        self.assertEqual(job['status'], 'cancelled')
        self.assertEqual(job['progress']['samples'], 5)
        self.assertTrue(job['progress']['samplingFinishedAt'])
        self.assertEqual(job['activities'][0]['stage'], 'cancelled')
        self.assertEqual(job['events'][-1]['message'], '核验已取消，已保留观察证据')
        self.service.update_application_check_progress(identifier, '已结束任务的回调')
        self.assertEqual(self.service.application_check_state(identifier)['job'], job)

    def completed_check(self):
        payload = self.application_check_fixture()
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.start_application_check(payload)
        self.service.check_job['status'] = 'complete'
        identifier = result['job']['id']
        s.write(self.data/'checks'/identifier/'job.json', self.service.check_job)
        s.write(self.data/'checks'/identifier/'report.json', {'target':{'pid':123,'startTicks':'54321'}})
        return identifier

    def test_application_file_scope_rejects_ids_and_arbitrary_paths(self):
        for identifier in (None, '../escape', ''):
            with self.assertRaises(ValueError):self.service.application_file_context(identifier)
        identifier = self.completed_check()
        s.write(self.data/'checks'/identifier/'files.json', {'startTicks':'54321','files':[]})
        class Terminal:
            def close(self):pass
        with patch.object(self.service,'open_application_files',return_value=(Terminal(),{'startTicks':'54321'},None)):
            with self.assertRaisesRegex(ValueError,'文件不在'):
                self.service.application_files({'id':identifier,'action':'read','file':'/etc/passwd'})
        self.assertFalse(self.service.files_lock.locked())
        with self.assertRaises(ValueError):self.service.log_archive_file(identifier)

    def test_application_files_open_without_tcp_report_and_preserve_latest_check(self):
        payload = self.application_check_fixture()
        for invalid in ({'pid':True}, {'pid':0}, {'pid':999}, {'asset':'unknown'}):
            with self.assertRaises(ValueError):
                self.service.application_files({**payload, **invalid, 'action':'open'})
        context = self.service.application_files({**payload, 'action':'open'})
        identifier = context['id']
        self.assertIsNone(self.service.check_job)
        self.assertFalse((self.data/'checks/latest.json').exists())
        self.assertFalse((self.data/'checks'/identifier/'report.json').exists())
        self.assertEqual(self.service.application_files({**payload, 'action':'open'}), context)
        asset, process, _ = self.service.application_file_context(identifier)
        self.assertEqual((asset['id'], process['pid']), ('server', 123))
        self.assertEqual((self.data/'checks'/identifier/'context.json').stat().st_mode & 0o777, 0o600)
        restarted = s.Service()
        self.assertEqual(restarted.application_file_context(identifier)[1]['pid'], 123)
        self.assertEqual(restarted.log_archive_state(identifier), {'status':'idle'})

    def test_application_file_session_pins_live_identity_and_rejects_pid_reuse(self):
        from test_application_check import process
        payload = self.application_check_fixture()
        identifier = self.service.application_files({**payload, 'action':'open'})['id']
        class Terminal:
            closed = False
            def close(self): self.closed = True
        terminal = Terminal()
        live = process()
        with patch('application_check.open_terminal', return_value=(terminal, None)), \
             patch('application_check.probe', return_value={'processes':{123:live}, 'listeners':[]}):
            self.service.open_application_files(identifier)
        self.assertEqual(s.read(self.data/'checks'/identifier/'identity.json'), {'startTicks':'54321'})
        for changed in ({**live, 'startTicks':'99999'}, {**live, 'startedAt':'different'}):
            with patch('application_check.open_terminal', return_value=(terminal, None)), \
                 patch('application_check.probe', return_value={'processes':{123:changed}, 'listeners':[]}):
                with self.assertRaisesRegex(ValueError, '应用进程已变化'):
                    self.service.open_application_files(identifier)
            self.assertTrue(terminal.closed)

    def test_config_session_resolves_proxy_and_preserves_both_identities(self):
        from test_application_check import process
        payload = self.application_check_fixture()
        identifier = self.service.application_files({**payload, 'action':'open'})['id']
        class Terminal:
            def close(self): pass
        proxy = process(command='/usr/bin/docker-proxy -proto tcp')
        proxy.update(name='docker-proxy', exe='/usr/bin/docker-proxy')
        target = process(pid=456, command='java -Dcatalina.base=/opt/tomcat org.apache.catalina.startup.Bootstrap')
        target.update(kind='Tomcat', startTicks='77777')
        container = {'id':'a'*64, 'name':'example'}
        file = {'id':'b'*32, 'kind':'config', 'path':'/opt/tomcat/conf/server.xml', 'root':'/opt/tomcat/conf'}
        def capture(_terminal, _process, result, folder):
            folder.mkdir(parents=True)
            (folder/file['id']).write_text('<Server/>')
            result['files'][0]['snapshotName'] = file['id']
        with patch('application_check.open_terminal', return_value=(Terminal(), None)), \
             patch('application_check.probe', return_value={'processes':{123:proxy}, 'listeners':[]}), \
             patch('application_check.resolve_docker_target', return_value=(container, target)) as resolve, \
             patch('application_files.catalogue', return_value={'pid':456, 'startTicks':'77777', 'files':[file], 'warnings':[]}), \
             patch('application_files.snapshot_configs', side_effect=capture), \
             patch('application_files.collect_nacos'):
            result = self.service.application_files({'id':identifier, 'action':'list', 'kind':'config'})
            self.assertEqual(result['dockerTarget']['pid'], 456)
            self.assertEqual(result['selectedStartTicks'], '54321')
            self.assertEqual(self.service.application_files({'id':identifier, 'action':'cached', 'kind':'config'})['catalogue']['pid'], 456)
            self.assertEqual(self.service.application_files({'id':identifier, 'action':'read', 'kind':'config', 'file':file['id']})['content'], '<Server/>')
            self.assertEqual(resolve.call_count, 1)
        self.assertEqual(s.read(self.data/'checks'/identifier/'identity.json'), {'startTicks':'54321'})

    def test_config_proxy_resolution_failure_does_not_scan_proxy(self):
        from test_application_check import process
        from application_check import ProbeError
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        proxy = process(); proxy.update(name='docker-proxy', exe='/usr/bin/docker-proxy')
        class Terminal:
            def close(self): pass
        with patch('application_check.open_terminal', return_value=(Terminal(), None)), \
             patch('application_check.probe', return_value={'processes':{123:proxy}, 'listeners':[]}), \
             patch('application_check.resolve_docker_target', side_effect=ProbeError('DOCKER_TARGET_AMBIGUOUS', 'docker_target', '多个监听 PID')):
            with self.assertRaisesRegex(ValueError, '多个监听 PID'):
                self.service.open_application_files(identifier, resolve_proxy=True)

    def test_container_information_checks_snapshot_and_live_process(self):
        from test_application_check import process
        payload = self.application_check_fixture()
        folder = self.service.version(self.service.status()['current']['id'])
        snapshot = s.read(folder/'jumpserver-snapshot.json')
        cid = 'a'*64
        snapshot['assets'][0]['inspection']['docker'] = {'status':'complete', 'containers':[{'id':cid}]}
        s.write(folder/'jumpserver-snapshot.json', snapshot)
        info = {'id':cid, 'name':'orders', 'image':'orders:v1', 'imageId':'sha256:x', 'initPid':123,
                'mounts':[{'source':'/srv/orders', 'destination':'/app', 'type':'bind'}]}
        class Terminal:
            closed = False
            def close(self): self.closed = True
        terminal = Terminal()
        with patch('application_check.open_terminal', return_value=(terminal, None)), \
             patch('application_check.probe', return_value={'processes':{123:process()}}), \
             patch('container_info.inspect', return_value=info), \
             patch('container_info.browse', return_value={'entries':[]}) as browse:
            result = self.service.container_information({**payload, 'containerId':cid, 'action':'info'})
            self.assertEqual(result['image'], 'orders:v1')
            self.assertTrue(terminal.closed)
            with self.assertRaisesRegex(ValueError, '挂载已变化'):
                self.service.container_information({**payload, 'containerId':cid, 'action':'browse', 'mountIndex':0,
                    'mountSource':'/wrong', 'mountDestination':'/app'})
            browse.assert_not_called()
            self.service.container_information({**payload, 'containerId':cid, 'action':'browse', 'mountIndex':0,
                'mountSource':'/srv/orders', 'mountDestination':'/app'})
            browse.assert_called_once()
        with self.assertRaisesRegex(ValueError, '不在当前资产快照'):
            self.service.container_information({**payload, 'containerId':'b'*64, 'action':'info'})

    def test_container_information_revalidates_proxy_target(self):
        from test_application_check import process
        payload = self.application_check_fixture()
        folder = self.service.version(self.service.status()['current']['id'])
        snapshot = s.read(folder/'jumpserver-snapshot.json')
        cid = 'a'*64
        snapshot['assets'][0]['inspection']['docker'] = {'containers':[{'id':cid}]}
        s.write(folder/'jumpserver-snapshot.json', snapshot)
        proxy = process(); proxy.update(name='docker-proxy', exe='/usr/bin/docker-proxy')
        target = process(pid=456); target['startTicks'] = '777'
        class Terminal:
            def close(self): pass
        with patch('application_check.open_terminal', return_value=(Terminal(), None)), \
             patch('application_check.probe', return_value={'processes':{123:proxy}}), \
             patch('application_check.resolve_docker_target', return_value=({'id':cid}, target)), \
             patch('container_info.inspect', return_value={'id':cid, 'mounts':[]}) as inspect:
            result = self.service.container_information({**payload, 'containerId':cid, 'action':'info'})
            self.assertEqual(result['servicePid'], 456)
            self.assertEqual(inspect.call_args.args[1], target)
        with patch('application_check.open_terminal', return_value=(Terminal(), None)), \
             patch('application_check.probe', return_value={'processes':{123:proxy}}), \
             patch('application_check.resolve_docker_target', return_value=({'id':'b'*64}, target)):
            with self.assertRaisesRegex(ValueError, '容器已变化'):
                self.service.container_information({**payload, 'containerId':cid, 'action':'refresh'})

    def test_container_information_cache_persists_and_refresh_is_explicit(self):
        from test_application_check import process
        payload = self.application_check_fixture()
        folder = self.service.version(self.service.status()['current']['id'])
        snapshot = s.read(folder/'jumpserver-snapshot.json')
        cid = 'c'*64
        snapshot['assets'][0]['inspection']['docker'] = {'containers':[{'id':cid}]}
        s.write(folder/'jumpserver-snapshot.json', snapshot)
        info = {'id':cid, 'name':'orders', 'image':'orders:v1', 'imageId':'sha256:x', 'initPid':123, 'mounts':[]}
        class Terminal:
            def close(self): pass
        query = {**payload, 'containerId':cid, 'action':'info'}
        with patch('application_check.open_terminal', return_value=(Terminal(), None)), \
             patch('application_check.probe', return_value={'processes':{123:process()}}), \
             patch('container_info.inspect', return_value=info):
            first = self.service.container_information(query)
        self.assertFalse(first['cacheHit'])
        files = list((self.data/'checks'/'container-info').glob('*.json'))
        self.assertEqual(len(files), 1)
        self.assertEqual(files[0].stat().st_mode & 0o777, 0o600)
        with patch('application_check.open_terminal', side_effect=ValueError('offline')) as remote:
            second = s.Service().container_information(query)
            self.assertTrue(second['cacheHit'])
            self.assertEqual(second['observedAt'], first['observedAt'])
            remote.assert_not_called()
            with self.assertRaisesRegex(ValueError, 'offline'):
                self.service.container_information({**query, 'action':'refresh'})
            self.assertEqual(self.service.container_information(query)['image'], 'orders:v1')
        with patch('application_check.open_terminal', return_value=(Terminal(), None)), \
             patch('application_check.probe', return_value={'processes':{123:process()}}), \
             patch('container_info.inspect', return_value={**info, 'image':'orders:v2'}):
            updated = self.service.container_information({**query, 'action':'refresh'})
        self.assertFalse(updated['cacheHit'])
        self.assertEqual(self.service.container_information(query)['image'], 'orders:v2')
        snapshot['assets'][0]['inspection']['processes'][0]['startedAt'] = 'different'
        s.write(folder/'jumpserver-snapshot.json', snapshot)
        with patch('application_check.open_terminal', side_effect=ValueError('new identity')):
            with self.assertRaisesRegex(ValueError, 'new identity'):
                self.service.container_information(query)

    def test_config_and_log_catalogues_are_separate_and_bound_to_original_version(self):
        payload = self.application_check_fixture()
        identifier = self.service.application_files({**payload, 'action':'open'})['id']
        class Terminal:
            def close(self): pass
        with patch.object(self.service, 'open_application_files', return_value=(Terminal(), {'startTicks':'54321'}, None)), \
             patch('application_files.catalogue', side_effect=lambda *_args, kind: {
                 'startTicks':'54321', 'files':[{'id':kind, 'kind':kind}]}) as catalogue, \
             patch('application_files.snapshot_configs'), \
             patch('application_files.collect_nacos'), \
             patch('application_files.read_snapshot', return_value={'content':'preview'}) as read_snapshot, \
             patch('application_files.read_file', return_value={'content':'preview'}) as read_file:
            for kind in ('config', 'log'):
                result = self.service.application_files({'id':identifier, 'action':'list', 'kind':kind})
                self.assertEqual(result['files'][0]['kind'], kind)
            self.assertEqual(catalogue.call_count, 2)
            for kind in ('config', 'log'):
                self.assertEqual(self.service.application_files({'id':identifier, 'action':'read', 'kind':kind, 'file':kind}), {'content':'preview'})
            with self.assertRaisesRegex(ValueError, '文件不在'):
                self.service.application_files({'id':identifier, 'action':'read', 'kind':'config', 'file':'log'})
            self.assertEqual(read_file.call_count, 1)
            self.assertEqual(read_snapshot.call_count, 1)
        self.assertFalse(self.service.files_lock.locked())
        s.write(self.data/'current.json', {'id':'unrelated-version'})
        self.assertEqual(self.service.application_file_context(identifier)[0]['id'], 'server')

    def test_nginx_config_list_saves_snapshot_and_reads_without_second_login(self):
        import base64
        from test_application_check import process
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        master = process(command='nginx: master process /usr/sbin/nginx')
        raw = b'server { server_name example.test; }'
        file = {'path':'/etc/nginx/conf.d/site.conf','base64':base64.b64encode(raw).decode()}
        route = {'file':file['path'],'domains':['example.test'],'uri':'/','target':'http://backend'}
        class Terminal:
            def close(self): pass
        with patch.object(self.service, 'open_application_files', return_value=(Terminal(),master,None)) as remote, \
             patch('application_files.run_script', return_value='FILES_DONE'), \
             patch('application_config.nginx.collect', return_value=([file],[route],[],[],True)), \
             patch('application_files.collect_nacos') as nacos:
            result = self.service.application_files({'id':identifier,'action':'list','kind':'config'})
            self.assertEqual(result['processType'], 'NGINX')
            self.assertNotIn('_nginxContents', result)
            preview = self.service.application_files({'id':identifier,'action':'read','kind':'config','file':result['files'][0]['id']})
            self.assertEqual(preview['content'], raw.decode())
            self.assertEqual(remote.call_count, 1)
            nacos.assert_not_called()
            self.assertNotIn('server_name example.test', (self.data/'checks'/identifier/'files-config.json').read_text())

    def test_nacos_catalogue_read_uses_session_storage(self):
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        class Terminal:
            def close(self): pass
        entry = {'id':'nacos-id', 'kind':'config', 'source':'nacos', 'storageName':'a'*64+'.yaml'}
        with patch.object(self.service, 'open_application_files', return_value=(Terminal(), {'startTicks':'54321'}, None)) as remote, \
             patch('application_files.catalogue', return_value={'startTicks':'54321', 'files':[], 'warnings':[]}), \
             patch('application_files.snapshot_configs'), \
             patch('application_files.collect_nacos', side_effect=lambda _t, _p, result, _f, **_kw: result['files'].append(entry)), \
             patch('application_files.read_nacos', return_value={'content':'redacted'}) as read_nacos:
            self.service.application_files({'id':identifier, 'action':'list', 'kind':'config'})
            result = self.service.application_files({'id':identifier, 'action':'read', 'kind':'config', 'file':'nacos-id'})
            self.assertEqual(remote.call_count, 1)
        self.assertEqual(result['content'], 'redacted')
        self.assertEqual(read_nacos.call_args.args[1].name, 'nacos')
        self.assertEqual(read_nacos.call_args.args[1].parent.parent.name, 'config-snapshots')

    def test_config_snapshot_read_does_not_reconnect_and_failed_refresh_preserves_snapshot(self):
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        entry = {'id':'a'*32, 'kind':'config', 'path':'/app/config/application.yml', 'root':'/app/config'}
        class Terminal:
            def close(self): pass
        def capture(_terminal, _process, result, folder):
            folder.mkdir(parents=True)
            (folder/entry['id']).write_text('password: secret\nvalue: first')
            result['files'][0].update(snapshotName=entry['id'], snapshotObservedAt='2026-10-28T00:00:00Z')
        with patch.object(self.service, 'open_application_files', return_value=(Terminal(), {'startTicks':'54321'}, None)) as open_remote, \
             patch('application_files.catalogue', side_effect=lambda *_args, **_kw: {'startTicks':'54321','files':[entry.copy()],'warnings':[]}), \
             patch('application_files.snapshot_configs', side_effect=capture), \
             patch('application_files.collect_nacos'):
            result = self.service.application_files({'id':identifier, 'action':'list', 'kind':'config'})
            cached = self.service.application_files({'id':identifier, 'action':'cached', 'kind':'config'})
            self.assertEqual(cached['catalogue']['configSnapshotId'], result['configSnapshotId'])
            preview = self.service.application_files({'id':identifier, 'action':'read', 'kind':'config', 'file':entry['id']})
            self.assertEqual(open_remote.call_count, 1)
            self.assertIn('secret', preview['content'])
            self.assertNotIn('secret', preview['redactedContent'])
            self.assertIn('value: first', preview['content'])
            self.assertEqual(preview['observedAt'], '2026-10-28T00:00:00Z')
            with patch('application_files.snapshot_configs', side_effect=ValueError('读取失败')):
                with self.assertRaisesRegex(ValueError, '读取失败'):
                    self.service.application_files({'id':identifier, 'action':'list', 'kind':'config'})
            self.assertEqual(s.read(self.data/'checks'/identifier/'files-config.json')['configSnapshotId'], result['configSnapshotId'])
            preview = self.service.application_files({'id':identifier, 'action':'read', 'kind':'config', 'file':entry['id']})
            self.assertIn('value: first', preview['content'])
            old_snapshot = self.data/'checks'/identifier/'config-snapshots'/result['configSnapshotId']
            self.assertTrue(old_snapshot.is_dir())
            replacement = self.service.application_files({'id':identifier, 'action':'list', 'kind':'config'})
            self.assertNotEqual(replacement['configSnapshotId'], result['configSnapshotId'])
            self.assertFalse(old_snapshot.exists())

    def test_legacy_config_list_requires_refresh_without_remote_access(self):
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        s.write(self.data/'checks'/identifier/'files-config.json', {'startTicks':'54321','files':[{'id':'x','kind':'config'}]})
        with patch.object(self.service, 'open_application_files') as remote:
            self.assertIsNone(self.service.application_files({'id':identifier, 'action':'cached', 'kind':'config'})['catalogue'])
            with self.assertRaisesRegex(ValueError, '刷新配置文件'):
                self.service.application_files({'id':identifier, 'action':'read', 'kind':'config', 'file':'x'})
            remote.assert_not_called()

    def test_cached_config_requires_available_identity_bound_snapshot(self):
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        folder = self.data/'checks'/identifier
        sid, file_id = 'b'*32, 'a'*32
        snapshot = folder/'config-snapshots'/sid/'files'
        snapshot.mkdir(parents=True)
        (snapshot/file_id).write_text('content')
        s.write(folder/'identity.json', {'startTicks':'54321'})
        catalog = {'configSnapshotId':sid, 'startTicks':'54321', 'files':[{'id':file_id, 'kind':'config', 'snapshotName':file_id}]}
        with patch.object(self.service, 'open_application_files') as remote:
            s.write(folder/'files-config.json', catalog)
            self.assertEqual(self.service.application_files({'id':identifier, 'action':'cached', 'kind':'config'})['catalogue'], catalog)
            s.write(folder/'identity.json', {'startTicks':'99999'})
            self.assertIsNone(self.service.application_files({'id':identifier, 'action':'cached', 'kind':'config'})['catalogue'])
            s.write(folder/'identity.json', {'startTicks':'54321'})
            (snapshot/file_id).unlink()
            self.assertIsNone(self.service.application_files({'id':identifier, 'action':'cached', 'kind':'config'})['catalogue'])
            with self.assertRaises(ValueError): self.service.application_files({'id':identifier, 'action':'cached', 'kind':'log'})
            remote.assert_not_called()

    def test_standalone_files_and_collection_or_tcp_checks_are_mutually_exclusive(self):
        payload = self.application_check_fixture()
        identifier = self.service.application_files({**payload, 'action':'open'})['id']
        self.service.files_lock.acquire()
        try:
            with self.assertRaisesRegex(ValueError, '文件读取'):
                self.service.start_application_check(payload)
            with self.assertRaisesRegex(ValueError, '文件读取'):
                self.service.start('sync')
        finally:
            self.service.files_lock.release()
        for attribute in ('job', 'check_job'):
            setattr(self.service, attribute, {'status':'running'})
            with self.assertRaises(ValueError):
                self.service.application_files({'id':identifier, 'action':'list', 'kind':'config'})
            setattr(self.service, attribute, None)

    def test_standalone_log_archive_requires_log_catalogue_and_survives_restart(self):
        identifier = self.service.application_files({**self.application_check_fixture(), 'action':'open'})['id']
        folder = self.data/'checks'/identifier
        s.write(folder/'files-config.json', {'files':[]})
        with self.assertRaisesRegex(ValueError, '日志文件列表'):
            self.service.application_files({'id':identifier, 'action':'archive', 'group':'history'})
        s.write(folder/'files-log.json', {'files':[]})
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.application_files({'id':identifier, 'action':'archive', 'group':'history'})
        self.assertEqual(result['status'], 'running')
        self.service.application_files({'id':identifier, 'action':'cancel-archive'})
        self.assertTrue(self.service.archive_cancel.is_set())
        restarted = s.Service()
        self.assertEqual(restarted.log_archive_state(identifier)['status'], 'failed')

    def test_log_archive_survives_restart_and_blocks_conflicting_tasks(self):
        identifier = self.completed_check()
        s.write(self.data/'checks'/identifier/'files.json', {'files':[]})
        with patch.object(s.threading.Thread,'start'):
            self.service.start_log_archive(identifier)
        with self.assertRaises(ValueError):self.service.start_application_check(self.application_check_fixture())
        with self.assertRaises(ValueError):self.service.start('sync')
        self.service.application_files({'id':identifier,'action':'cancel-archive'})
        self.assertTrue(self.service.archive_cancel.is_set())
        (self.data/'checks'/identifier/'logs.part').write_bytes(b'partial')
        restarted = s.Service()
        self.assertEqual(restarted.log_archive_state(identifier)['status'],'failed')
        self.assertFalse((self.data/'checks'/identifier/'logs.part').exists())
        s.write(self.data/'checks'/identifier/'archive.json',{'status':'complete'})
        path=self.data/'checks'/identifier/'logs.tar.gz';path.write_bytes(b'archive')
        self.assertEqual(restarted.log_archive_file(identifier),path)

    def test_history_archive_scope_is_validated_persisted_and_sent_to_worker(self):
        identifier = self.completed_check()
        folder = self.data/'checks'/identifier
        s.write(folder/'files.json', {'files':[]})
        with patch.object(s.threading.Thread, 'start'):
            result = self.service.application_files({'id':identifier, 'action':'archive', 'group':'history'})
        self.assertEqual(result['logGroup'], 'history')
        self.assertEqual(s.read(folder/'archive.json')['logGroup'], 'history')
        class Terminal:
            def close(self): pass
        def pack(_terminal, _process, _roots, destination, *_args, **kwargs):
            self.assertEqual(kwargs['group'], 'history')
            destination.write_bytes(b'archive')
            return {'size':7, 'fileCount':1, 'logGroup':'history', 'cutoff':0}
        with patch.object(self.service, 'open_application_files', return_value=(Terminal(), {}, None)), \
             patch('application_files.catalogue', return_value={'roots':{'log':['/app/logs']}}), \
             patch('application_files.archive_logs', side_effect=pack):
            self.service.work_log_archive(identifier)
        self.assertEqual(self.service.log_archive_state(identifier)['status'], 'complete')
        self.assertEqual(self.service.log_archive_file(identifier).read_bytes(), b'archive')
        self.assertFalse(self.service.files_lock.locked())
        with self.assertRaisesRegex(ValueError, '无效日志打包范围'):
            self.service.application_files({'id':identifier, 'action':'archive', 'group':'bad'})

    def test_topology_generation_uses_current_version_and_persists_new_ids(self):
        current=self.service.status()['current']
        topology={'generatedAt':'2026-09-20T12:00:00+08:00','nodes':[{'id':'n'}],'edges':[{'id':'e'}],
                  'stats':{'nodeCount':1,'edgeCount':1,'ambiguousEdges':0,'unresolvedNodes':0}}
        def generate(args,**kwargs):
            root=Path(args[2]);s.write(root/'outputs/topology/topology.json',topology)
            result=s.subprocess.CompletedProcess(args,0)
            return result
        with patch.object(s.subprocess,'run',side_effect=generate):
            first=self.service.generate_topology()
            second=self.service.generate_topology()
        self.assertNotEqual(first['id'],second['id'])
        self.assertEqual(second['sourceVersion'],current['id'])
        self.assertEqual(self.service.topology_status()['id'],second['id'])
        self.assertTrue(self.service.topology_file(second['id']).is_file())
        self.assertEqual(s.read(self.data/'topology/latest.json')['id'],second['id'])
        self.assertEqual(self.service.status()['topology']['id'],second['id'])
        with self.assertRaises(ValueError):self.service.topology_file('../escape')

    def test_collection_status_and_topology_summary_do_not_read_large_files(self):
        self.topology_ready()
        version = self.service.status()['current']['id']
        self.service.job = {'id': version, 'kind': 'devops_app', 'status': 'running', 'phase': '采集'}
        original = s.read

        def read_small(path, *args):
            self.assertNotIn(path.name, ('topology.json', 'snapshot.json', 'jumpserver-snapshot.json'))
            return original(path, *args)

        with patch.object(s, 'read', side_effect=read_small):
            self.assertEqual(self.service.collection_job(version)['phase'], '采集')
            self.assertEqual(self.service.topology_status()['stats']['nodeCount'], 1)
        with self.assertRaises(ValueError):
            self.service.collection_job('../escape')

    def test_catalog_reuses_process_evidence_when_only_routes_change(self):
        import shutil
        from unittest.mock import Mock
        initial = self.service.runtime_snapshot_manifest()['version']
        original = self.data/'versions'/initial
        jump = s.read(original/'jumpserver-snapshot.json')
        jump['assets'][0]['inspection'] = {'processes':[{'pid':1}]}
        s.write(original/'jumpserver-snapshot.json', jump)
        store = Mock()
        store.import_snapshot.return_value = {'id':'run-1', 'unchanged':True}
        store.application_process_inputs.return_value = {
            'runId':'run-1', 'rows':[], 'snapshotSha256':s.hashlib.sha256((original/'snapshot.json').read_bytes()).hexdigest(),
        }
        self.service.catalog_store = store
        with patch('catalog_processes.build_process_observations', return_value={}) as build:
            self.assertEqual(self.service.catalog_sync_once()['status'], 'ready')
            for version, pid in [('route-only', 1), ('new-process', 2)]:
                folder = self.data/'versions'/version
                shutil.copytree(original, folder)
                jump['assets'][0]['inspection'].update(nginxRoutes=[{'uri':f'/{version}'}], processes=[{'pid':pid}])
                s.write(folder/'jumpserver-snapshot.json', jump)
                s.write(self.data/'current.json', {'id':version})
                self.assertEqual(self.service.catalog_sync_once()['status'], 'ready')
                self.assertEqual(self.service.catalog_process_cache['version'], version)
                self.assertEqual(build.call_count, 1 if pid == 1 else 2)

    def test_jumpserver_asset_view_has_login_evidence_without_process_or_route_data(self):
        version = self.service.runtime_snapshot_manifest()['version']
        folder = self.data/'versions'/version
        snapshot = s.read(folder/'jumpserver-snapshot.json')
        snapshot['assets'][0]['inspection'] = {'loginStatus':'can_login', 'processes':[{'pid':1}],
                                               'nginxRoutes':[{'uri':'/'}], 'configurationVersion':'archived'}
        s.write(folder/'jumpserver-snapshot.json', snapshot)
        assets = json.loads(self.service.runtime_snapshot(version, 'jumpserver-assets.json'))
        routes = json.loads(self.service.runtime_snapshot(version, 'jumpserver-routes.json'))
        self.assertEqual(assets['groups'], snapshot['groups'])
        self.assertEqual(assets['assets'][0]['inspection'], {'loginStatus':'can_login'})
        self.assertEqual(routes['assets'][0]['inspection'], {'nginxRoutes':[{'uri':'/'}], 'configurationVersion':'archived'})

    def test_nginx_export_pins_source_and_keeps_previous_files_on_retry_failure(self):
        version=s.read(self.data/'current.json')['id']
        self.assertIsNone(self.service.nginx_export_status()['result'])
        with self.assertRaisesRegex(ValueError, '激活数据版本已变化'):
            self.service.start_nginx_export('stale')
        with patch.object(s.threading, 'Thread') as thread:
            self.service.start_nginx_export(version)
            args=thread.call_args.kwargs['args']
            with self.assertRaisesRegex(ValueError, '正在生成'):
                self.service.start_nginx_export(version)

        def generate(command, **kwargs):
            self.assertEqual(Path(command[2]), self.data/'versions'/version)
            self.assertEqual(Path(command[6]), self.data/'nginx-exports'/version)
            from runtime.test_nginx_export_selection import workbook
            (Path(command[4])/'nginx-routes-full.csv').write_bytes(b'example')
            workbook(Path(command[4])/'nginx-applications.xlsx')
            return s.subprocess.CompletedProcess(command,0,stdout='{"routeRows":1}')

        with patch.object(s.subprocess,'run',side_effect=generate):
            self.service.run_nginx_export(*args)
        first=self.service.nginx_export_status()['result']
        self.assertEqual(first['sourceVersion'], version)
        for filename in s.NGINX_EXPORT_FILES:
            self.assertTrue(self.service.nginx_export_file(version,first['id'],filename).is_file())
        with self.assertRaises(ValueError):
            self.service.nginx_export_file(version,first['id'],'../current.json')
        with patch.object(s.threading, 'Thread') as thread:
            self.service.start_nginx_export(version)
            args=thread.call_args.kwargs['args']
        with patch.object(s.subprocess,'run',side_effect=s.subprocess.TimeoutExpired('node',300)):
            self.service.run_nginx_export(*args)
        state=self.service.nginx_export_status()
        self.assertEqual(state['job']['status'],'failed')
        self.assertEqual(state['result'],first)

    def topology_ready(self):
        topology={'generatedAt':'2026-09-20T12:00:00+08:00','nodes':[{'id':'n'}],'edges':[{'id':'e'}],
                  'stats':{'nodeCount':1,'edgeCount':1,'ambiguousEdges':0,'unresolvedNodes':0}}
        def generate(args,**kwargs):
            root=Path(args[2]);s.write(root/'outputs/topology/topology.json',topology)
            return s.subprocess.CompletedProcess(args,0)
        with patch.object(s.subprocess,'run',side_effect=generate):
            self.service.generate_topology()

    def test_path_query_uses_active_topology_and_forwards_options(self):
        self.topology_ready()
        payload={'query':{'kind':'domain','query':'api.example.com','to':['APPLICATION'],'environment':'TEST','maxDepth':6},
                 'resolution':{'status':'found','candidates':[],'matchedBy':['name']},'status':'resolved','paths':[],
                 'gaps':[],'reachableTypes':[]}
        calls=[];options=[]
        def run(command,**kwargs):
            calls.append(command);options.append(kwargs)
            return s.subprocess.CompletedProcess(command,0,json.dumps(payload),'')
        with patch.object(self.service,'run_topology_query',side_effect=run):
            result=self.service.path_query({'kind':['domain'],'q':[' api.example.com '],'to':['APPLICATION'],'env':['test'],'maxDepth':['6']})
        self.assertEqual(result['topology']['id'],self.service.topology_status()['id'])
        self.assertEqual(result['result'],payload)
        command=calls[0]
        self.assertEqual(command[:4],['node',str(self.app/'scripts'/'topology-path.mjs'),'domain','api.example.com'])
        self.assertIn('--json',command)
        self.assertEqual(command[command.index('--file')+1],str(self.service.topology_file(result['topology']['id'])))
        self.assertEqual(command[command.index('--to')+1],'APPLICATION')
        self.assertEqual(command[command.index('--env')+1],'TEST')
        self.assertEqual(command[command.index('--max-depth')+1],'6')
        self.assertEqual(command[command.index('--max-paths')+1],'50')
        self.assertEqual(options[0].get('cwd'),self.app)
        self.assertEqual(options[0].get('timeout'),60)

    def test_path_query_rejects_invalid_input_and_missing_topology(self):
        with self.assertRaisesRegex(ValueError,'尚未生成 Topology'):
            self.service.path_query({'kind':['domain'],'q':['api.example.com']})
        self.topology_ready()
        with patch.object(self.service,'run_topology_query') as run:
            with self.assertRaisesRegex(ValueError,'kind'): self.service.path_query({'kind':['cluster'],'q':['x']})
            with self.assertRaisesRegex(ValueError,'q 必须是'): self.service.path_query({'kind':['domain'],'q':['  ']})
            with self.assertRaisesRegex(ValueError,'节点类型'): self.service.path_query({'kind':['domain'],'q':['x'],'to':['NOPE']})
            with self.assertRaisesRegex(ValueError,'env'): self.service.path_query({'kind':['domain'],'q':['x'],'env':['STAGING']})
            with self.assertRaisesRegex(ValueError,'maxDepth'): self.service.path_query({'kind':['domain'],'q':['x'],'maxDepth':['99']})
            self.assertEqual(run.call_count,0)

    def test_path_query_surfaces_cli_failure_without_dumping_stdout(self):
        self.topology_ready()
        def run(command,**kwargs):
            return s.subprocess.CompletedProcess(command,1,'','boom: 路径查询失败')
        with patch.object(self.service,'run_topology_query',side_effect=run):
            with self.assertRaisesRegex(ValueError,'boom'):
                self.service.path_query({'kind':['host'],'q':['10.0.0.1']})

    def test_every_script_the_runtime_runs_is_shipped_into_the_image(self):
        """采集与路径查询都在容器内执行：service.py 调用的脚本不能被 .dockerignore 排除。"""
        root=Path(__file__).resolve().parent.parent
        source=(root/'runtime'/'service.py').read_text(encoding='utf-8')
        referenced=set(re.findall(r"APP/'scripts'?/?'([A-Za-z0-9._-]+\.mjs)'",source))
        self.assertTrue(referenced,'service.py 应当通过 subprocess 调用至少一个脚本')
        ignored={line.strip() for line in (root/'.dockerignore').read_text(encoding='utf-8').splitlines()
                 if line.strip() and not line.strip().startswith('#')}
        for name in sorted(referenced):
            self.assertIn(f'!scripts/{name}',ignored,f'scripts/{name} 被 .dockerignore 排除，容器内不存在')

    def test_failed_topology_generation_does_not_become_latest(self):
        with patch.object(s.subprocess,'run') as run:
            run.return_value.returncode=1
            with self.assertRaisesRegex(ValueError,'Topology 生成失败'):
                self.service.generate_topology()
        self.assertIsNone(self.service.topology_status())
        failed=[p for p in (self.data/'topology').glob('*/version.json') if s.read(p).get('status')=='failed']
        self.assertEqual(len(failed),1)

    def test_unified_cookie_migrates_and_updates_all_cloud_consumers(self):
        s.write(self.data/'secrets/cookies.json', {'codeup':{'value':'old=private','updatedAt':'yesterday'}})
        restored=s.Service()
        saved=s.read(self.data/'secrets/cookies.json')
        self.assertNotIn('codeup',saved)
        self.assertEqual(saved['aliyun']['value'],'old=private')
        restored.save_settings({'cookies':{'aliyun':'new=private'}})
        self.assertEqual(s.credentials()['aliyun']['value'],'new=private')
        self.assertNotIn('private',json.dumps(restored.status()))

    def test_waf_history_counts_existing_snapshots_without_rewriting_versions(self):
        folder = self.service.version(self.service.status()['current']['id'])
        report = s.read(folder/'version.json')
        report['counts'].pop('wafDomains', None)
        s.write(folder/'version.json', report)
        before = (folder/'version.json').read_bytes()
        s.write(folder/'waf-snapshot.json', {'available': True, 'instances': [{'id': 'a'}, {'id': 'b'}]})
        status = next(v for v in self.service.status()['versions'] if v['id'] == report['id'])
        self.assertEqual(status['counts']['wafDomains'], 2)
        self.assertEqual((folder/'version.json').read_bytes(), before)

    def test_waf_count_distinguishes_zero_missing_and_invalid(self):
        folder = self.service.version(self.service.status()['current']['id'])
        path = folder/'waf-snapshot.json'
        path.unlink(missing_ok=True)
        self.assertIsNone(s.validate(folder)['wafDomains'])
        s.write(path, {'available': True, 'instances': []})
        self.assertEqual(s.validate(folder)['wafDomains'], 0)
        path.write_text('{')
        self.assertIsNone(s.waf_domain_count(folder))

    def test_legacy_versions_have_no_fabricated_clb(self):
        folder=self.service.version(self.service.status()['current']['id'])
        (folder/'clb-snapshot.json').unlink()
        self.assertIsNone(s.validate(folder)['clb'])
        self.assertFalse(s.read(folder/'clb-snapshot.json',s.EMPTY_CLB)['available'])

    def test_legacy_versions_have_no_fabricated_dms(self):
        folder=self.service.version(self.service.status()['current']['id'])
        (folder/'dms-snapshot.json').unlink()
        self.assertIsNone(s.validate(folder)['dms'])
        self.assertFalse(s.read(folder/'dms-snapshot.json',s.EMPTY_DMS)['available'])

    def test_legacy_nat_and_invalid_rules(self):
        folder=self.service.version(self.service.status()['current']['id'])
        (folder/'nat-snapshot.json').unlink()
        self.assertIsNone(s.validate(folder)['nat'])
        s.write(folder/'nat-snapshot.json', {'available':True,'gateways':[{'id':'ngw','entries':[{'id':'fwd'}]}]})
        with self.assertRaises(ValueError): s.validate(folder)

    def test_nat_sync_preserves_other_snapshots_and_requires_fresh_nat(self):
        previous=self.service.version(self.service.status()['current']['id'])
        clb={'available':True,'collectedAt':'old','instances':[{'id':'lb'}]}
        s.write(previous/'clb-snapshot.json',clb)
        s.write(previous/'nat-snapshot.json',{'available':True,'gateways':[]})
        for success in (False,True):
            identifier='nat-success' if success else 'nat-missing'
            folder=self.data/'versions'/identifier
            s.write(folder/'version.json',{'id':identifier,'status':'collecting'})
            self.service.job={'id':identifier,'kind':'nat','status':'running'}
            def run(*args,**kwargs):
                self.assertEqual(s.read(folder/'clb-snapshot.json'),clb)
                self.assertFalse((folder/'nat-snapshot.json').exists())
                if success:s.write(folder/'nat-snapshot.json',{'available':True,'collectedAt':'new','gateways':[]})
                return type('Result',(),{'returncode':0})()
            with patch.object(s.subprocess,'run',side_effect=run),patch.object(self.service,'activate') as activate:
                self.service.work('nat',identifier)
                self.assertEqual(activate.called,success)
                self.assertEqual(self.service.job['status'],'succeeded' if success else 'failed')

    def test_clb_sync_activates_a_ready_version_without_rebuilding(self):
        previous = self.service.version(self.service.status()['current']['id'])
        s.write(previous/'clb-snapshot.json', {'available':True,'collectedAt':'old','instances':[]})
        identifier = 'clb-new'
        folder = self.data/'versions'/identifier
        s.write(folder/'version.json', {'id':identifier,'status':'collecting'})
        self.service.job = {'id':identifier,'kind':'clb','status':'running'}
        backend = {'port':3101}
        self.service.backend = backend

        def collect(*args, **kwargs):
            s.write(folder/'clb-snapshot.json', {'available':True,'collectedAt':'new','instances':[{'id':'lb'}]})
            return type('Result', (), {'returncode':0})()

        with patch.object(s.subprocess, 'run', side_effect=collect) as run, patch.object(self.service, 'launch') as launch:
            self.service.work('clb', identifier)
            run.assert_called_once()
            launch.assert_not_called()
        self.assertIs(self.service.backend, backend)
        self.assertEqual(self.service.job['status'], 'succeeded')
        self.assertEqual(self.service.runtime_snapshot_manifest()['version'], identifier)
        self.assertEqual(s.read(folder/'version.json')['counts']['clb'], 1)
        self.assertEqual(json.loads(self.service.runtime_snapshot(identifier, 'clb-snapshot.json'))['collectedAt'], 'new')
        self.service.activate(previous.name)
        self.assertEqual(self.service.runtime_snapshot_manifest()['version'], previous.name)
        self.assertEqual(json.loads(self.service.runtime_snapshot(identifier, 'clb-snapshot.json'))['collectedAt'], 'new')

    def test_cookie_not_returned_and_blank_preserves(self):
        self.service.save_settings({'cookies':{'devops':'Cookie: private=secret'}})
        self.service.save_settings({'cookies':{'devops':''}})
        self.assertNotIn('secret',json.dumps(self.service.status()))
        self.assertEqual(s.read(self.data/'secrets/cookies.json')['devops']['value'],'private=secret')
        self.assertEqual((self.data/'secrets/cookies.json').stat().st_mode & 0o777,0o600)

    def test_reject_header_injection_and_invalid_schedule(self):
        for body in [{'cookies':{'devops':'a=b\nInjected: true'}},{'schedule':{'enabled':True,'time':'27:00'}}]:
            with self.assertRaises(ValueError):self.service.save_settings(body)

    def test_missing_credentials_cannot_sync_or_schedule(self):
        self.service.backend={'port':3101}
        with self.assertRaises(ValueError):self.service.start('sync')
        with self.assertRaises(ValueError):self.service.save_settings({'schedule':{'enabled':True,'time':'18:00'}})

    def test_full_sync_and_schedule_do_not_require_local_gitlab_cookie(self):
        self.service.backend={'port':3101}
        self.service.save_settings({'cookies':{'aliyun':'a=1','devops':'d=1','jumpserver':'j=1'}})
        self.service.save_settings({'schedule':{'enabled':True,'time':'18:00'}})
        with patch.object(s.threading.Thread, 'start'):
            self.service.start('sync')
        self.assertTrue(s.read(self.data/'schedule.json')['enabled'])

    def test_retired_local_gitlab_is_ignored_without_deleting_legacy_data(self):
        saved = s.credentials()
        saved['local_gitlab'] = {'value': 'old-cookie', 'updatedAt': 'old'}
        s.write(self.data/'secrets/cookies.json', saved)
        self.service.save_settings({'cookies': {'local_gitlab': 'bad\nheader', 'aliyun': 'a=1', 'devops': 'd=1', 'jumpserver': 'j=1'}})
        self.assertEqual(s.credentials()['local_gitlab'], saved['local_gitlab'])
        self.assertNotIn('local_gitlab', self.service.status()['cookies'])
        self.assertNotIn('local_gitlab', self.service.page_status()['cookies'])
        with self.assertRaisesRegex(ValueError, '已下线'):
            self.service.start('local_gitlab')
        self.service.backend = {'port': 3101}
        with patch.object(s.threading.Thread, 'start'):
            identifier = self.service.start('sync')
        self.assertNotIn('local_gitlab', self.service.collection_inputs[identifier])

    def _failed_sync_with_retries(self, failures, retries):
        identifier='20261021-133619-271076'
        folder=self.data/'versions'/identifier;folder.mkdir(parents=True,exist_ok=True)
        s.write(folder/'collection-error.json',{'failures':[{'source':name} for name in failures]})
        self.service.job={'id':identifier,'kind':'sync','status':'failed','phase':'采集失败：'+'、'.join(failures)}
        s.write(self.data/'job.json',self.service.job)
        self.service.extra_jobs=retries
        s.write(self.data/'extra-jobs.json',self.service.extra_jobs)

    def test_recovered_retry_clears_failed_sync_notice(self):
        self._failed_sync_with_retries(['Codeup'],[{'id':'retry','kind':'codeup','status':'succeeded','phase':'同步完成，已启用新版本'}])
        self.service._reconcile_recovered_failure()
        self.assertIsNone(self.service.job)
        self.assertEqual(s.read(self.data/'job.json',{}),{})
        self.assertEqual(self.service.extra_jobs,[])
        self.assertEqual(s.read(self.data/'extra-jobs.json',[]),[])

    def test_failed_sync_kept_until_every_failed_source_recovers(self):
        self._failed_sync_with_retries(['Codeup','DMS'],[{'id':'retry','kind':'codeup','status':'succeeded'}])
        self.service._reconcile_recovered_failure()
        self.assertEqual(self.service.job['status'],'failed')
        self.assertEqual(len(self.service.extra_jobs),1)
        self.service.extra_jobs.append({'id':'retry-dms','kind':'dms','status':'succeeded'})
        self.service._reconcile_recovered_failure()
        self.assertIsNone(self.service.job)

    def test_failed_retry_keeps_failed_sync_notice(self):
        self._failed_sync_with_retries(['Codeup'],[{'id':'retry','kind':'codeup','status':'failed'}])
        self.service._reconcile_recovered_failure()
        self.assertEqual(self.service.job['status'],'failed')
        self.assertEqual(len(self.service.extra_jobs),1)

    def test_jumpserver_asset_inspect_validates_input(self):
        self.service.backend={'port':3101}
        with self.assertRaisesRegex(ValueError,'Cookie'):
            self.service.start('jumpserver_asset', asset_id='00000000-0000-0000-0000-000000000000')
        self.service.save_settings({'cookies':{'jumpserver':'cookie=private'}})
        with self.assertRaisesRegex(ValueError,'资产'):
            self.service.start('jumpserver_asset', asset_id='not-a-uuid')
        with self.assertRaisesRegex(ValueError,'资产'):
            self.service.start('jumpserver_asset', asset_id=None)

    def test_update_asset_elevation_updates_only_that_ip_entry(self):
        identifier=self.service.status()['current']['id']
        folder=self.data/'versions'/identifier
        snapshot=s.read(folder/'jumpserver-snapshot.json')
        snapshot['assets'].append({'id':'00000000-0000-0000-0000-000000000002','ip':'10.58.9.5'})
        s.write(folder/'jumpserver-snapshot.json',snapshot)
        s.write(self.data/'secrets/ip-password-map.json',
                {'10.58.9.5':{'status':'password_error'},'10.58.9.6':{'status':'password_error'}})
        self.service.update_asset_elevation('00000000-0000-0000-0000-000000000002','su','new-root-pass')
        ip_map=s.read(self.data/'secrets/ip-password-map.json')
        self.assertEqual(ip_map['10.58.9.5'],{'method':'su','password':'new-root-pass','status':'normal',
                                              'updatedAt':ip_map['10.58.9.5']['updatedAt']})
        self.assertEqual(ip_map['10.58.9.6'],{'status':'password_error'})
        self.assertEqual((self.data/'secrets/ip-password-map.json').stat().st_mode & 0o777, 0o600)
        with self.assertRaisesRegex(ValueError,'资产'):
            self.service.update_asset_elevation('00000000-0000-0000-0000-000000000003','su','pw')
        with self.assertRaisesRegex(ValueError,'资产 ID'):
            self.service.update_asset_elevation('server2','su','pw')
        for bad in ('', None, 'bad\npassword', 123):
            with self.assertRaises(ValueError): self.service.update_asset_elevation('00000000-0000-0000-0000-000000000002','su',bad)
        self.assertEqual(s.read(self.data/'secrets/ip-password-map.json')['10.58.9.5']['password'],'new-root-pass')

    def test_update_asset_elevation_records_sudo_su_without_password(self):
        identifier=self.service.status()['current']['id']
        folder=self.data/'versions'/identifier
        snapshot=s.read(folder/'jumpserver-snapshot.json')
        snapshot['assets'].append({'id':'00000000-0000-0000-0000-000000000002','ip':'10.58.9.5'})
        s.write(folder/'jumpserver-snapshot.json',snapshot)
        s.write(self.data/'secrets/ip-password-map.json',{'10.58.9.5':{'status':'password_error'}})
        self.service.update_asset_elevation('00000000-0000-0000-0000-000000000002','sudo-su')
        entry=s.read(self.data/'secrets/ip-password-map.json')['10.58.9.5']
        self.assertEqual(entry,{'method':'sudo-su','password':None,'status':'normal','updatedAt':entry['updatedAt']})
        with self.assertRaisesRegex(ValueError,'提权方式'):
            self.service.update_asset_elevation('00000000-0000-0000-0000-000000000002','sudo-i')

    def _seed_ip_login_asset(self, ip='10.58.1.74', hostname='host-74', asset_id='00000000-0000-0000-0000-000000000074', inspection=None):
        identifier=self.service.status()['current']['id']
        folder=self.data/'versions'/identifier
        snapshot=s.read(folder/'jumpserver-snapshot.json')
        asset={'id':asset_id,'ip':ip,'hostname':hostname}
        if inspection is not None: asset['inspection']=inspection
        snapshot['assets'].append(asset)
        s.write(folder/'jumpserver-snapshot.json',snapshot)

    def test_ip_login_info_returns_method_and_password_when_map_has_normal_entry(self):
        self._seed_ip_login_asset(inspection={'loginStatus':'can_login','sudoStatus':'root','checkedAt':'2026-10-13T10:00:00+08:00'})
        s.write(self.data/'secrets/ip-password-map.json',
                {'10.58.1.74':{'method':'su','password':'root-pw','status':'normal','updatedAt':'2026-10-12T18:00:00+08:00'}})
        info=self.service.ip_login_info('10.58.1.74')
        self.assertEqual(info['ip'],'10.58.1.74')
        self.assertEqual(info['hostname'],'host-74')
        self.assertEqual(info['assetId'],'00000000-0000-0000-0000-000000000074')
        self.assertEqual(info['loginStatus'],'can_login')
        self.assertEqual(info['sudoStatus'],'root')
        self.assertEqual(info['inspectionCheckedAt'],'2026-10-13T10:00:00+08:00')
        self.assertEqual(info['elevation'],{'method':'su','status':'normal','password':'root-pw',
                                            'updatedAt':'2026-10-12T18:00:00+08:00','source':'ip-password-map'})
        self.assertIn('su 提权',info['note'])

    def test_ip_login_info_hides_password_when_status_is_password_error(self):
        self._seed_ip_login_asset(ip='10.58.9.7',inspection={'loginStatus':'can_login','sudoStatus':'password_error','checkedAt':'2026-10-12T10:00:00+08:00'})
        s.write(self.data/'secrets/ip-password-map.json',
                {'10.58.9.7':{'method':'su','password':'stale-pw','status':'password_error','updatedAt':'2026-10-12T09:00:00+08:00'}})
        info=self.service.ip_login_info('10.58.9.7')
        self.assertEqual(info['elevation']['status'],'password_error')
        self.assertIsNone(info['elevation']['password'])  # never surface a stale password alongside an error marker
        self.assertIn('提权失败，仅普通用户',info['note'])

    def test_ip_login_info_reports_default_probe_chain_when_ip_not_in_map(self):
        self._seed_ip_login_asset(ip='10.58.9.8',inspection={'loginStatus':'cannot_login','reason':'连接超时','sudoStatus':None,'checkedAt':'2026-10-12T10:00:00+08:00'})
        s.write(self.data/'secrets/ip-password-map.json',{})
        info=self.service.ip_login_info('10.58.9.8')
        self.assertIsNone(info['elevation'])
        self.assertEqual(info['loginStatus'],'cannot_login')
        self.assertIsNone(info['sudoStatus'])
        self.assertIn('探测顺序',info['note'])
        self.assertIn('sudo -i',info['note'])
        self.assertIn('su -l',info['note'])

    def test_ip_login_info_handles_asset_without_inspection(self):
        # Older snapshots may have assets with no inspection field at all.
        self._seed_ip_login_asset(ip='10.58.9.9',inspection=None)
        s.write(self.data/'secrets/ip-password-map.json',
                {'10.58.9.9':{'method':'sudo-i','password':'folidev-pw','status':'normal','updatedAt':'2026-10-12T08:00:00+08:00'}})
        info=self.service.ip_login_info('10.58.9.9')
        self.assertIsNone(info['loginStatus'])
        self.assertIsNone(info['sudoStatus'])
        self.assertIsNone(info['inspectionCheckedAt'])
        self.assertEqual(info['elevation']['method'],'sudo-i')
        self.assertEqual(info['elevation']['password'],'folidev-pw')

    def test_ip_login_info_rejects_invalid_ip_format(self):
        for bad in (None, '', 'not-an-ip', '10.58.1', '10.58.1.74.5', 123, '10.58.1.74/24', '../../etc/passwd'):
            with self.assertRaisesRegex(ValueError,'IP 格式无效'):
                self.service.ip_login_info(bad)

    def test_ip_login_info_404s_when_ip_not_in_jumpserver_snapshot(self):
        # Snapshot has no asset with this IP.
        with self.assertRaisesRegex(ValueError,'未收录此 IP'):
            self.service.ip_login_info('10.99.99.99')

    def test_ip_login_info_404s_when_no_current_version(self):
        # Drop the current pointer entirely.
        (self.data/'current.json').unlink()
        with self.assertRaisesRegex(ValueError,'当前数据版本'):
            self.service.ip_login_info('10.58.1.74')

    def test_jumpserver_asset_work_passes_asset_id_to_collector(self):
        identifier='js-asset'
        folder=self.data/'versions'/identifier
        s.write(folder/'version.json',{'id':identifier,'status':'collecting'})
        self.service.job={'id':identifier,'kind':'jumpserver_asset','status':'running'}
        calls=[]
        def run(command,**kwargs):
            calls.append(command)
            return type('Result',(),{'returncode':0})()
        with patch.object(s.subprocess,'run',side_effect=run),patch.object(self.service,'activate'):
            self.service.work('jumpserver_asset',identifier,'00000000-0000-0000-0000-000000000000')
        self.assertEqual(calls[0][-2],'jumpserver_asset')
        self.assertEqual(calls[0][-1],'00000000-0000-0000-0000-000000000000')
        self.assertEqual(self.service.job['status'],'succeeded')

    def test_devops_app_inspect_validates_input(self):
        self.service.backend={'port':3101}
        with self.assertRaisesRegex(ValueError,'Cookie'):
            self.service.start('devops_app', app_id='1524')
        self.service.save_settings({'cookies':{'devops':'cookie=private'}})
        for invalid in ('abc', '', None, '123456789012345678901'):
            with self.assertRaisesRegex(ValueError,'应用 ID'):
                self.service.start('devops_app', app_id=invalid)

    def test_devops_app_work_passes_app_id_to_collector(self):
        identifier='devops-app'
        folder=self.data/'versions'/identifier
        s.write(folder/'version.json',{'id':identifier,'status':'collecting'})
        self.service.job={'id':identifier,'kind':'devops_app','status':'running'}
        calls=[]
        def run(command,**kwargs):
            calls.append(command)
            return type('Result',(),{'returncode':0})()
        with patch.object(s.subprocess,'run',side_effect=run),patch.object(self.service,'activate'):
            self.service.work('devops_app',identifier,None,None,'1524')
        self.assertEqual(calls[0][-2],'devops_app')
        self.assertEqual(calls[0][-1],'1524')
        self.assertEqual(self.service.job['status'],'succeeded')

    def test_traversal_and_failed_versions_cannot_activate(self):
        for identifier in ('../../secrets','unknown',None):
            with self.assertRaises(ValueError):self.service.version(identifier)
        s.write(self.data/'versions/failed/version.json',{'id':'failed','status':'failed'})
        with self.assertRaises(ValueError):self.service.version('failed')

    def test_concurrent_jobs_rejected(self):
        self.service.backend={'port':3101}
        self.service.job={'status':'running','kind':'switch'}
        with self.assertRaises(ValueError):self.service.start('switch',self.service.status()['current']['id'])

    def running_sync(self, sources):
        """A primary full sync in progress whose per-source states are `sources`."""
        self.service.backend={'port':3101}
        self.service.job={'id':'running-sync','kind':'sync','status':'running','startedAt':s.now(),'phase':'正在采集数据'}
        s.write(self.data/'versions/running-sync/version.json',{'id':'running-sync','createdAt':s.now(),'status':'collecting','kind':'sync'})
        s.write(self.data/'versions/running-sync/progress.json',{'phase':'并行采集','completed':0,'total':7,'sources':sources})
        self.service.save_settings({'cookies':{'aliyun':'a=1','devops':'d=1','jumpserver':'j=1','local_gitlab':'l=1'}})
        s.write(self.data/'job.json', self.service.job)

    def test_per_source_retry_allowed_only_after_its_sync_source_failed(self):
        self.running_sync({'ECS':'失败','CLB':'失败','NAT':'采集中','JumpServer':'采集中','Codeup':'等待','Local GitLab':'等待','DevOps':'完成'})
        with patch.object(s.threading.Thread,'start'):
            identifier=self.service.start('ecs')
        # The retry runs as a concurrent extra job; the primary job is untouched.
        self.assertTrue(identifier)
        self.assertEqual(self.service.job['id'],'running-sync')
        self.assertEqual(s.read(self.data/'job.json')['id'],'running-sync')
        self.assertEqual(len(self.service.extra_jobs),1)
        self.assertEqual(self.service.extra_jobs[0]['kind'],'ecs')
        self.assertEqual(self.service.extra_jobs[0]['status'],'running')
        self.assertEqual(s.read(self.data/'extra-jobs.json')[0]['kind'],'ecs')

    def test_per_source_retry_rejected_while_source_collecting_or_waiting(self):
        self.running_sync({'ECS':'采集中','CLB':'等待','NAT':'失败','JumpServer':'采集中','Codeup':'失败','Local GitLab':'等待','DevOps':'失败'})
        # Only a source whose own collection already FAILED may be retried.
        for kind in ('ecs','clb','local_gitlab'):
            with self.assertRaises(ValueError):self.service.start(kind)
        self.assertEqual(self.service.extra_jobs,[])

    def test_per_source_retry_rejected_while_another_extra_runs(self):
        self.running_sync({'ECS':'失败','NAT':'失败'})
        with patch.object(s.threading.Thread,'start'):
            self.service.start('ecs')
        # A second concurrent retry would share the same base version; reject it.
        with self.assertRaises(ValueError):self.service.start('nat')
        self.assertEqual(len(self.service.extra_jobs),1)

    def test_per_source_retry_rejected_on_single_source_main(self):
        self.service.backend={'port':3101}
        self.service.job={'id':'jg','kind':'jumpserver','status':'running','startedAt':s.now()}
        self.service.save_settings({'cookies':{'aliyun':'a=1'}})
        # A running single-source job never unlocks another source.
        with self.assertRaises(ValueError):self.service.start('ecs')

    def test_extra_job_updates_extra_jobs_not_main_job(self):
        self.running_sync({'ECS':'失败'})
        with patch.object(s.threading.Thread,'start'):
            self.service.start('ecs')
        record=self.service.extra_jobs[0]
        self.service.job={'id':'running-sync','kind':'sync','status':'running','phase':'PRIMARY'}
        s.write(self.data/'job.json', self.service.job)
        self.service._set_job(record, phase='EXTRA')
        self.assertEqual(s.read(self.data/'extra-jobs.json')[0]['phase'],'EXTRA')
        self.assertEqual(s.read(self.data/'job.json')['phase'],'PRIMARY')

    def test_extra_job_status_view_exposes_own_progress_and_log(self):
        record={'id':'extra-1','kind':'ecs','status':'running','startedAt':s.now(),'phase':'任务准备中'}
        s.write(self.data/'versions/extra-1/version.json',{'id':'extra-1','createdAt':s.now(),'status':'collecting','kind':'ecs'})
        s.write(self.data/'versions/extra-1/progress.json',{'phase':'正在采集 ECS','completed':1,'total':2})
        s.write(self.data/'versions/extra-1/collection.log','hello-extra-log')
        self.service.extra_jobs=[record]
        view=self.service._job_view(dict(record))
        self.assertEqual(view['phase'],'正在采集 ECS')
        self.assertEqual(view['progress']['total'],2)
        self.assertIn('hello-extra-log',view['logTail'])
        self.assertEqual(self.service.status()['extraJobs'][0]['id'],'extra-1')

    def test_restart_marks_running_extra_job_failed(self):
        s.write(self.data/'extra-jobs.json',[{'id':'extra-x','kind':'ecs','status':'running','startedAt':s.now()}])
        s.write(self.data/'versions/extra-x/version.json',{'id':'extra-x','status':'collecting','createdAt':s.now()})
        restored=s.Service()
        self.assertEqual(restored.extra_jobs[0]['status'],'failed')
        self.assertEqual(s.read(self.data/'versions/extra-x/version.json')['status'],'failed')

    def test_any_running_covers_extra_jobs(self):
        # The scheduler and conflict checks must treat a concurrent retry as a
        # blocking task even when the primary job has already finished.
        self.service.job={'status':'succeeded'}
        self.service.extra_jobs=[{'id':'e','kind':'ecs','status':'running'}]
        self.assertTrue(self.service._any_running())
        self.service.extra_jobs=[{'id':'e','kind':'ecs','status':'succeeded'}]
        self.assertFalse(self.service._any_running())

    def test_sync_and_switch_blocked_while_extra_runs(self):
        self.service.backend={'port':3101}
        self.service.job={'status':'succeeded'}
        self.service.extra_jobs=[{'id':'e','kind':'ecs','status':'running'}]
        with self.assertRaises(ValueError):self.service.start('sync')
        with self.assertRaises(ValueError):self.service.start('switch',self.service.status()['current']['id'])

    def test_source_states_label_mapping(self):
        self.running_sync({'ECS':'失败','CLB':'采集中','NAT':'等待','JumpServer':'采集中','Codeup':'失败','Local GitLab':'等待','DevOps':'完成'})
        states=self.service._source_states()
        self.assertTrue(states['ecs']['retryable'])
        self.assertTrue(states['codeup']['retryable'])
        self.assertTrue(states['clb']['busy'])
        self.assertFalse(states['clb']['retryable'])
        self.assertFalse(states['devops']['retryable'])
        self.assertNotIn('local_gitlab', states)

    def test_incomplete_group_coverage_rejected(self):
        s.write(self.app/'lib/jumpserver-snapshot.json',{'assets':[{'id':'server'}],'groups':[{'id':'g','assetIds':[]}]})
        with self.assertRaises(ValueError):s.validate(self.app/'lib')

    def test_pointer_write_failure_preserves_the_active_version(self):
        current = s.read(self.data/'current.json')
        folder = self.data/'versions'/'new'
        report = {'id':'new', 'status':'collecting'}
        s.write(folder/'version.json', report)
        original_write = s.write

        def write(path, value):
            if path == self.data/'current.json':
                raise OSError('simulated write failure')
            original_write(path, value)

        with patch.object(s, 'write', side_effect=write), self.assertRaises(OSError):
            self.service.activate('new', counts={'applications':1})
        self.assertEqual(s.read(self.data/'current.json'), current)
        self.assertEqual(s.read(folder/'version.json'), report)

    def test_restart_marks_interrupted_sync_failed(self):
        s.write(self.data/'job.json',{'id':'interrupted','status':'running','kind':'sync'})
        s.write(self.data/'versions/interrupted/version.json',{'id':'interrupted','status':'collecting','createdAt':s.now()})
        restored=s.Service()
        self.assertEqual(restored.job['status'],'failed')
        self.assertEqual(s.read(self.data/'versions/interrupted/version.json')['status'],'failed')

    def test_invalid_snapshot_never_becomes_current(self):
        current = s.read(self.data/'current.json')
        folder = self.data/'versions'/'corrupt'
        s.write(folder/'version.json', {'id':'corrupt', 'status':'ready'})
        with self.assertRaises(ValueError):
            self.service.activate('corrupt')
        self.assertEqual(s.read(self.data/'current.json'), current)

    def test_credentials_can_be_saved_while_a_job_is_running(self):
        # A failed or long sync must not block updating an expired Cookie:
        # collection snapshots credentials at start, so in-flight jobs are unaffected.
        self.service.backend={'port':3101}
        self.service.job={'id':'running-job','status':'running','kind':'sync','phase':'正在采集数据'}
        self.service.save_settings({'cookies':{'aliyun':'session=token-value'}})
        saved=s.credentials()
        self.assertEqual(saved['aliyun']['value'],'session=token-value')
        self.assertNotIn('token-value',json.dumps(self.service.status()))
        # Sync and switch still reject a concurrent job; only config saving is allowed.
        with self.assertRaises(ValueError):self.service.start('switch',self.service.status()['current']['id'])

    def test_running_job_exposes_every_source_and_slot_state(self):
        # JumpServer's counter used to overwrite job['progress'], hiding the other
        # sources and every slot. All seven states and three slots must survive.
        folder=self.data/'versions'/'running-sync'
        s.write(folder/'version.json',{'id':'running-sync','createdAt':s.now(),'status':'collecting','kind':'sync'})
        sources={'ECS':'完成','CLB':'完成','NAT':'采集中','JumpServer':'采集中','Codeup':'等待','Local GitLab':'等待','DevOps':'等待'}
        s.write(folder/'progress.json',{'phase':'并行采集：NAT、JumpServer','completed':2,'total':7,'sources':sources,
                'slots':{'1':{'source':'JumpServer','status':'采集中'},'2':{'source':'NAT','status':'采集中'},'3':{'source':None,'status':'空闲'}}})
        s.write(folder/'server-progress.json',{'phase':'正在通过 JumpServer 检查服务器、进程与 Nginx','completed':5,'total':421})
        (folder/'slots').mkdir(parents=True,exist_ok=True)
        (folder/'slots'/'1.log').write_text('JumpServer line')
        (folder/'slots'/'2.log').write_text('NAT line')
        self.service.backend={'port':3101}
        self.service.job={'id':'running-sync','status':'running','kind':'sync','phase':'正在采集数据'}
        status=self.service.status()
        progress=status['job']['progress']
        self.assertEqual(progress['sources'],sources)
        self.assertEqual(len(progress['slots']),3)
        self.assertEqual(progress['jumpServer']['completed'],5)
        self.assertEqual(status['job']['slotLogs'],{'1':'JumpServer line','2':'NAT line'})
        # Without a source list the JumpServer phase is still shown.
        self.service.job['phase']='正在采集数据'
        self.assertEqual(self.service.status()['job']['progress']['sources'],sources)

    def test_single_source_sync_exposes_log_tail_and_progress(self):
        # status() used to only read collection.log / progress.json for sync,
        # local_gitlab, jumpserver and jumpserver_asset, so a standalone DevOps
        # (or Codeup / ECS / CLB / NAT) sync hid the log panel even while running.
        for kind,phase in [('devops','正在独立采集 DevOps 应用、环境和发布记录'),
                            ('codeup','正在独立采集 Codeup 代码组和仓库'),
                            ('ecs','正在独立采集阿里云 ECS 实例')]:
            folder=self.data/'versions'/f'running-{kind}'
            s.write(folder/'version.json',{'id':f'running-{kind}','createdAt':s.now(),'status':'collecting','kind':kind})
            s.write(folder/'progress.json',{'phase':phase})
            (folder/'collection.log').write_text(f'{kind} collection line')
            self.service.backend={'port':3101}
            self.service.job={'id':f'running-{kind}','status':'running','kind':kind,'phase':'正在采集数据'}
            status=self.service.status()
            self.assertEqual(status['job']['logTail'],'{kind} collection line'.format(kind=kind),
                             f'{kind} logTail must be exposed so the Settings log panel renders')
            self.assertEqual(status['job']['progress']['phase'],phase)

    def test_switch_job_does_not_look_for_collection_log(self):
        # switch re-activates an already-ready version and writes no collection.log;
        # status() must not raise trying to read per-source files for it.
        self.service.backend={'port':3101}
        self.service.job={'id':'switch-job','status':'running','kind':'switch','phase':'正在切换版本'}
        status=self.service.status()
        self.assertNotIn('logTail',status['job'])
        self.assertNotIn('progress',status['job'])

    def test_failed_job_exposes_structured_failures_and_log(self):
        # A failed collection job must surface collection-error.json failures
        # and the full collection.log so the user can see which source failed
        # and why — not just a generic "采集失败" phase string.
        folder=self.data/'versions'/'failed-sync'
        s.write(folder/'version.json',{'id':'failed-sync','createdAt':s.now(),
              'status':'failed','kind':'sync','error':'采集失败：ECS：…；当前版本未改变'})
        (folder/'collection.log').write_text('ECS: connection refused\nCLB: timeout\n')
        s.write(folder/'collection-error.json',{'type':'ExportError',
              'message':'ECS：…；CLB：…',
              'failures':[
                  {'source':'ECS','type':'ConnectionError','message':'ECS：连接被拒绝'},
                  {'source':'CLB','type':'HTTPError','credential':'aliyun','message':'CLB：请求超时'},
              ]})
        self.service.backend={'port':3101}
        self.service.job={'id':'failed-sync','status':'failed','kind':'sync',
                          'phase':'采集失败：ECS：…；当前版本未改变','finishedAt':s.now()}
        status=self.service.status()
        # logTail must be populated for failed jobs so the log panel renders.
        self.assertIn('connection refused',status['job']['logTail'])
        # failures array must be forwarded verbatim from collection-error.json.
        self.assertEqual(len(status['job']['failures']),2)
        self.assertEqual(status['job']['failures'][0]['source'],'ECS')
        self.assertEqual(status['job']['failures'][1]['credential'],'aliyun')
        # switch jobs must still be exempt from this path.
        self.service.job={'id':'switch-job','status':'failed','kind':'switch','phase':'切换失败'}
        status=self.service.status()
        self.assertNotIn('failures',status['job'])

    def test_startup_cannot_race_activation(self):
        with self.assertRaisesRegex(ValueError,'恢复'):
            self.service.start('switch',self.service.status()['current']['id'])


if __name__=='__main__':unittest.main()
