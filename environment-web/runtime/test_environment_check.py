import io, json, os, subprocess, sys, tempfile, threading, unittest, zipfile
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import Mock, patch
import service as s

class EnvironmentCheckTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.data = Path(self.tmp.name); p = patch.object(s, 'DATA', self.data); p.start(); self.addCleanup(p.stop)
        self.service = object.__new__(s.Service)
        self.service.lock = threading.RLock(); self.service.environment_check_job = None; self.service.check_job = None
        self.service.files_lock = threading.Lock(); self.service.archive_job = None; self.service.job = None; self.service.extra_jobs = []
        self.source = 'ready-1'; folder = self.data/'versions'/self.source
        self.process = {'pid':123, 'startedAt':'2026-01-01T00:00:00Z', 'command':'java -jar sample.jar'}
        self.asset = {'id':'asset-1', 'ip':'192.0.2.1', 'inspection':{'processes':[self.process]}}
        s.write(folder/'snapshot.json', {'apps':[]}); s.write(folder/'jumpserver-snapshot.json', {'assets':[self.asset]})
        self.payload = {'unitId':'12345678-1234-1234-1234-123456789012', 'environment':'PRODUCT', 'items':['Nginx','配置引用','Kong网关','API 流量','DNS','进程与 JVM','日志采集与分析','应用配置与关联组件','Dubbo','TCP 检查'], 'tcpDuration':300, 'tcpNodeIds':['i1','i2']}
        self.service.catalog_query = Mock(return_value={'unitType':'APPLICATION', 'unitName':'sample', 'appId':'1', 'activeSnapshot':{'version':self.source, 'matchesCatalog':True}, 'instances':[
            {'id':'i1', 'ip':'192.0.2.1', 'processObservation':{'status':'MATCHED', 'pid':123, 'startedAt':self.process['startedAt']}},
            {'id':'i2', 'ip':'192.0.2.2', 'processObservation':{'status':'NOT_FOUND', 'reason':'无进程'}}]})
        self.service.catalog_store = Mock()
        self.service.catalog_store.read.return_value = self.service.catalog_query.return_value

    def start(self):
        with patch.object(s.threading.Thread, 'start'): return self.service.start_environment_check(self.payload)['job']

    def test_scope_progress_and_report_persistence(self):
        job = self.start(); self.assertEqual([i['status'] for i in job['nodes']], ['pending', 'unresolved']); self.assertEqual(len(job['items']), 12)
        self.assertEqual(self.start()['id'], job['id'])
        targets = s.read(self.data/'checks'/job['id']/'inspection-targets.json')
        self.assertEqual(targets[0]['pid'], 123); self.assertIsNone(targets[1]['pid'])
        folder = self.data/'checks'/job['id']/'inspection'; folder.mkdir(); (folder/'巡检结果.xlsx').write_bytes(b'fixture')
        s.write(folder/'inspection-status.json', {'status':[['TCP 192.0.2.2','UNKNOWN','无进程']]})
        events = [{'event':'stage','name':'Kong网关'}, {'event':'log','message':'开始检查'}, {'event':'stage_end','name':'Kong网关','rows':[['Kong网关','PARTIAL','缺失网关']]}, {'event':'node','instanceId':'i1','status':'complete'}, {'event':'stage','name':'生成 Excel 报告'}]
        child = Mock(stdout=io.StringIO(''.join(json.dumps(e)+'\n' for e in events))); child.wait.return_value = 0
        with patch.object(s.subprocess, 'Popen', return_value=child): self.service.work_environment_check(job['id'])
        state = self.service.environment_check_state(job['id'])
        self.assertEqual(state['job']['status'], 'partial'); self.assertEqual(state['job']['items'][2]['status'], 'partial')
        self.assertTrue(state['reportReady'])
        path, _ = self.service.environment_check_report(job['id'])
        self.assertEqual(path.read_bytes(), b'fixture')
        self.service.environment_check_job['finishedAt'] = '2026-12-07T12:22:34+00:00'
        self.service.save_environment_check()
        _, disposition = self.service.environment_check_report(job['id'])
        self.assertIn('filename="sample-2026-12-07-20-22-34.xlsx"', disposition)
        self.service.environment_check_job['appName'] = '电子/合同'
        self.service.save_environment_check()
        _, disposition = self.service.environment_check_report(job['id'])
        self.assertIn("filename*=UTF-8''%E7%94%B5%E5%AD%90_%E5%90%88%E5%90%8C-2026-12-07-20-22-34.xlsx", disposition)
        self.assertEqual(state['job']['events'][0]['message'], '开始检查')
        self.assertEqual(state['job']['nodes'][0]['status'], 'complete')
        self.assertEqual((self.data/'checks'/job['id']/'inspection-targets.json').stat().st_mode & 0o777, 0o600)

    def test_selection_validation_and_tcp_node_scope(self):
        for patch_payload in ({'items':[]}, {'items':['bogus']}, {'tcpDuration':45}, {'tcpNodeIds':['missing']}, {'tcpNodeIds':[]}, {'apiTrafficDays':4}, {'apiTrafficDays':True}):
            with self.assertRaises(ValueError): self.service.start_environment_check({**self.payload, **patch_payload})
        with patch.object(s.threading.Thread, 'start'):
            job = self.service.start_environment_check({**self.payload, 'items':['TCP 检查'], 'tcpDuration':30, 'tcpNodeIds':['i1']})['job']
        self.assertEqual(job['nodes'][1]['status'], 'skipped')
        self.assertEqual(job['nodes'][1]['reason'], '未选择 TCP 巡检')
        self.assertEqual(job['items'][0]['status'], 'skipped')
        self.assertEqual([x['instanceId'] for x in s.read(self.data/'checks'/job['id']/'tcp-targets.json')], ['i1'])
        self.service.environment_check_job['status'] = 'complete'
        with patch.object(s.threading.Thread, 'start'):
            job = self.service.start_environment_check({**self.payload, 'items':['DNS']})['job']
        self.assertEqual(job['tcpNodeIds'], [])
        self.assertEqual(s.read(self.data/'checks'/job['id']/'tcp-targets.json'), [])

    def test_history_is_scoped_paginated_and_retains_legacy_results(self):
        unit = self.payload['unitId']
        def put(identifier, environment='PRODUCT', unit_id=unit, **extra):
            job = {'id':identifier, 'unitId':unit_id, 'environment':environment, 'status':'complete', 'startedAt':identifier, 'sourceVersion':'v1', 'items':[{'name':'DNS','status':'complete'}, {'name':'TCP 检查','status':'skipped'}, {'name':'生成 Excel 报告','status':'complete'}], **extra}
            s.write(self.data/'checks'/identifier/'environment-job.json', job)
        put('20261101-100000-000001'); put('20261102-100000-000001'); put('20261103-100000-000001', environment='TEST')
        put('20261104-100000-000001', unit_id='aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa')
        put('20261105-100000-000001', status='failed', selectedItems=['Nginx'])
        report=self.data/'checks'/'20261102-100000-000001'/'inspection'; report.mkdir(); (report/'巡检结果.xlsx').write_bytes(b'fixture'); s.write(report/'inspection-status.json', {})
        bad=self.data/'checks'/'20261106-100000-000001'; bad.mkdir(); (bad/'environment-job.json').write_text('{invalid')
        first=self.service.environment_check_history(unit,'PRODUCT',limit=2)
        self.assertEqual([j['id'] for j in first['jobs']], ['20261105-100000-000001','20261102-100000-000001'])
        self.assertEqual(first['jobs'][1]['selectedItems'], ['DNS']); self.assertTrue(first['jobs'][1]['reportReady'])
        second=self.service.environment_check_history(unit,'PRODUCT',before=first['nextCursor'],limit=2)
        self.assertEqual([j['id'] for j in second['jobs']], ['20261101-100000-000001']); self.assertIsNone(second['nextCursor'])
        with self.assertRaises(ValueError): self.service.environment_check_history(unit,'PRODUCT',before='../bad')
        with self.assertRaises(ValueError): self.service.environment_check_history(unit,'WRONG')

    def test_active_check_restores_only_matching_scope_without_service_lock(self):
        job = self.start()
        self.assertIsNone(self.service.active_environment_check(self.payload['unitId'], 'TEST')['job'])
        self.assertIsNone(self.service.active_environment_check('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', 'PRODUCT')['job'])
        with self.assertRaises(ValueError):
            self.service.start_environment_check({**self.payload, 'environment':'TEST'})
        result = []
        with self.service.lock:
            thread = threading.Thread(target=lambda: result.append(self.service.active_environment_check(**{'unit_id':self.payload['unitId'], 'environment':'PRODUCT'})))
            thread.start(); thread.join(timeout=1)
            self.assertFalse(thread.is_alive())
        self.assertEqual(result[0]['job']['id'], job['id'])
        self.service.environment_check_job['status'] = 'partial'; self.service.save_environment_check()
        self.assertIsNone(self.service.active_environment_check(self.payload['unitId'], 'PRODUCT')['job'])

    def test_finished_history_uses_current_completion_rules(self):
        nginx = ['Nginx','PARTIAL','已分析：Nginx 服务器 62 台，828 个配置文件；匹配 Location 0 个']
        kong = ['Kong网关','PARTIAL','查询 2 个网关（192.0.2.10, 192.0.2.11），匹配 16 条 upstream target']
        dubbo = ['Dubbo','UNKNOWN','非Dubbo 服务']
        for identifier, rows, expected in (
            ('20261207-204430-571574', [nginx, kong, dubbo], 'complete'),
            ('20261207-205051-315539', [nginx, kong, ['Dubbo','UNKNOWN','应用配置目录缺少快照清单']], 'partial'),
            ('20261207-205110-571575', [nginx, [*kong[:2], kong[2]+'；第三个网关查询失败'], dubbo], 'partial'),
        ):
            folder = self.data/'checks'/identifier
            report = folder/'inspection'; report.mkdir(parents=True)
            (report/'巡检结果.xlsx').write_bytes(b'original')
            s.write(report/'inspection-status.json', {'status':rows})
            s.write(folder/'environment-job.json', {
                'id':identifier, 'unitId':self.payload['unitId'], 'environment':'PRODUCT', 'status':'partial', 'results':rows,
                'items':[{'name':r[0],'status':r[1].lower(),'details':[r]} for r in rows] + [
                    {'name':'TCP 检查','status':'skipped'}, {'name':'生成 Excel 报告','status':'complete'}],
            })
            task = self.service.environment_check_state(identifier)['job']
            self.assertEqual(task['status'], expected)
            self.assertEqual(task['items'][0]['status'], 'complete')
            self.assertEqual(s.read(folder/'environment-job.json')['status'], 'partial')
        history = self.service.environment_check_history(self.payload['unitId'], 'PRODUCT')
        self.assertEqual([j['status'] for j in history['jobs']], ['partial', 'partial', 'complete'])

    def test_shared_pid_not_reused_and_conflicts_block(self):
        rows = self.service.catalog_query.return_value['instances']; rows[1] = {**rows[0], 'id':'i2'}
        self.assertEqual([i['status'] for i in self.start()['nodes']], ['unresolved', 'unresolved'])
        with self.assertRaises(ValueError): self.service.start_application_check({'pid':123})
        with self.assertRaises(ValueError): self.service.environment_check_state('../bad')

    def test_process_identity_must_match_snapshot(self):
        self.service.catalog_query.return_value['instances'][0]['processObservation']['startedAt'] = 'changed'
        self.assertEqual(self.start()['nodes'][0]['status'], 'unresolved')

    def test_runner_generates_excel_with_unknown_evidence(self):
        folder = self.data/'versions'/self.source
        s.write(folder/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'SIMULATION':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        s.write(folder/'jumpserver-snapshot.json', {'assets':[]}); targets = self.data/'targets.json'
        s.write(targets, [{'ip':'192.0.2.1','assetId':'missing','pid':123,'startedAt':'time','ports':[9090]}]); output = self.data/'report'; runtime = Path(__file__).parent
        env = dict(os.environ, ENVSCOPE_DATA=str(self.data), PYTHONPATH=str(runtime))
        result = subprocess.run([sys.executable, str(runtime/'environment_inspection'/'run.py'), '--app-id','1', '--environment','SIMULATION','--version',self.source,'--targets',str(targets),'--output',str(output)], env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        stages = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertIn('TCP 检查', [event.get('name') for event in stages])
        self.assertTrue(any(row[0].startswith('TCP ') and row[1] == 'UNKNOWN' for row in s.read(output/'inspection-status.json')['status']))
        with zipfile.ZipFile(output/'巡检结果.xlsx') as book:
            self.assertIn('检查状态', book.read('xl/workbook.xml').decode())
            sheets = ''.join(book.read(name).decode() for name in book.namelist() if name.startswith('xl/worksheets/'))
            self.assertIn('9090', sheets); self.assertIn('JumpServer 进程监听观察', sheets)

    def test_runner_only_runs_selected_tcp_node_and_duration(self):
        folder = self.data/'versions'/self.source
        s.write(folder/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'PRODUCT':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        target = self.data/'selected.json'; s.write(target, [{'instanceId':'i1','ip':'192.0.2.1','assetId':None,'pid':None,'reason':'未确认'}])
        output = self.data/'selected-report'; runtime = Path(__file__).parent
        env = dict(os.environ, ENVSCOPE_DATA=str(self.data), PYTHONPATH=str(runtime))
        result = subprocess.run([sys.executable, str(runtime/'environment_inspection'/'run.py'), '--app-id','1', '--environment','PRODUCT','--version',self.source,'--targets',str(target),'--tcp-targets',str(target),'--tcp-duration','30','--items',json.dumps(['TCP 检查']),'--output',str(output)], env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        stages = [json.loads(line).get('name') for line in result.stdout.splitlines() if json.loads(line).get('event') == 'stage']
        self.assertEqual(stages, ['TCP 检查', '生成 Excel 报告'])
        rows = s.read(output/'inspection-status.json')['status']
        self.assertTrue(any(row[0] == 'Nginx' and row[1] == 'SKIPPED' for row in rows))
        self.assertFalse((output/'raw_logs').exists())

    def test_runner_reports_missing_config_manifest_and_finishes_dubbo_stage(self):
        folder = self.data/'versions'/self.source
        s.write(folder/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'PRODUCT':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        (self.data/'application-config'/'demo-1'/'other').mkdir(parents=True)
        targets = self.data/'targets.json'
        s.write(targets, [])
        runtime = Path(__file__).parent
        config_label = '应用配置与关联组件'
        for items in ([config_label, 'Dubbo'], ['Dubbo']):
            with self.subTest(items=items):
                output = self.data/f'report-{len(items)}'
                result = subprocess.run(
                    [sys.executable, str(runtime/'environment_inspection'/'run.py'), '--app-id', '1',
                     '--environment', 'PRODUCT', '--version', self.source, '--targets', str(targets),
                     '--items', json.dumps(items), '--output', str(output)],
                    env=dict(os.environ, ENVSCOPE_DATA=str(self.data), PYTHONPATH=str(runtime)),
                    capture_output=True, text=True, timeout=30)
                self.assertEqual(result.returncode, 0, result.stderr)
                events = [json.loads(line) for line in result.stdout.splitlines()]
                ended = {e['name']: e['rows'] for e in events if e['event'] == 'stage_end'}
                self.assertEqual(list(ended), items)
                rows = {r[0]: r[1:] for r in s.read(output/'inspection-status.json')['status']}
                if config_label in items:
                    self.assertEqual(rows[config_label][0], 'UNKNOWN')
                    self.assertIn('缺少快照清单', rows[config_label][1])
                else:
                    self.assertEqual(rows[config_label][0], 'SKIPPED')
                self.assertEqual(rows['Dubbo'][0], 'UNKNOWN')
                self.assertIn('未确认 Dubbo ZooKeeper 注册中心地址', rows['Dubbo'][1])
                self.assertEqual(ended['Dubbo'][0][1:], rows['Dubbo'])
                self.assertTrue((output/'巡检结果.xlsx').is_file())
                self.assertFalse((output/'app_configs').exists())

    def test_runner_isolates_config_export_and_dubbo_query_failures(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import run
        folder = self.data/'versions'/self.source
        s.write(folder/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'PRODUCT':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        targets = self.data/'targets.json'
        s.write(targets, [])
        manifest = self.data/'application-config'/'demo-1'/'other'/'manifest.json'
        s.write(manifest, {'appId':'1','snapshotVersion':self.source,'files':[]})
        config_file = manifest.parent.parent/'prod'/'repository'/'dubbo.xml'
        config_file.parent.mkdir(parents=True)
        config_file.write_text('''<dubbo:registry
          address="zookeeper://192.0.2.1:2181"/>
        <!-- <dubbo:service id="commentedOut"/> -->
        <dubbo:service id="demoProvider" interface="example.Api"/>
        <dubbo:reference id="demoConsumer" interface="example.Peer"/>
        ''')

        for export_failure in (True, False):
            with self.subTest(export_failure=export_failure):
                output = self.data/('report-export' if export_failure else 'report-registry')
                argv = ['run.py', '--app-id', '1', '--environment', 'PRODUCT', '--version', self.source,
                        '--targets', str(targets), '--items', json.dumps(['应用配置与关联组件', 'Dubbo']),
                        '--output', str(output)]
                registry = {'status':'PARTIAL', 'rows':[{'role':'PROVIDER'}], 'warnings':[]}
                failure = subprocess.CalledProcessError(7, ['private-command'], stderr=b'private-stderr')
                with patch.object(sys, 'argv', argv), patch.dict(os.environ, {'ENVSCOPE_DATA':str(self.data), 'PYTHONPATH':str(runtime)}), \
                     patch.object(run.os, 'umask'), \
                     patch.object(run, 'inspect_dubbo', return_value=registry, side_effect=None if export_failure else failure) as inspect, \
                     patch.object(run, 'export_config_summary', wraps=run.export_config_summary, side_effect=OSError if export_failure else None), \
                     redirect_stdout(io.StringIO()) as progress:
                    self.assertEqual(run.main(), 0)
                inspect.assert_called_once()
                self.assertTrue(any(c.get('registryProtocol') == 'zookeeper' for c in inspect.call_args.args[3]['components']))
                rows = [r for r in s.read(output/'inspection-status.json')['status'] if r[0] in ('应用配置与关联组件', 'Dubbo')]
                self.assertEqual(len(rows), 2)
                self.assertEqual(rows[0][1], 'PARTIAL')
                self.assertEqual(rows[1][1], 'PARTIAL' if export_failure else 'FAILED')
                self.assertIn('脱敏摘要保存失败' if export_failure else '子进程退出码 7', rows[0 if export_failure else 1][2])
                self.assertTrue(rows[1][2].startswith('Dubbo Provider demoProvider；Dubbo Consumer demoConsumer；注册中心 192.0.2.1:2181'))
                self.assertNotIn('private-stderr', progress.getvalue())

    def test_dubbo_classifies_explicit_roles_and_registries(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        from config_bridge import scan
        from run import dubbo_summary
        root = self.data/'application-config'/'demo-1'
        s.write(root/'other'/'manifest.json', {'appId':'1','files':[]})
        config = root/'prod'/'application.yml'
        config.parent.mkdir()
        for content, expected in (
            ('dubbo.registry.address=nacos://registry.example:8848', '非Dubbo 服务'),
            ('dubbo.provider.name=demo', '非Dubbo 服务'),
            ('dubbo:\n  registry:\n    address: nacos://registry.example:8848\n  provider:\n    name: demo\n',
             'Dubbo Provider demo；注册中心 registry.example:8848'),
            ('dubbo.registry.address=${REGISTRY}\ndubbo.consumer.name=peer',
             'Dubbo Consumer peer；注册中心 地址未解析'),
        ):
            with self.subTest(content=content):
                config.write_text(content)
                self.assertEqual(dubbo_summary(scan(self.data, '1', 'PRODUCT', set())), expected)

    def test_non_dubbo_finishes_without_registry_query(self):
        runtime = Path(__file__).parent
        folder = self.data/'versions'/self.source
        s.write(folder/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'PRODUCT':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        config = self.data/'application-config'/'demo-1'
        s.write(config/'other'/'manifest.json', {'appId':'1','files':[]})
        (config/'prod').mkdir()
        (config/'prod'/'application.properties').write_text('dubbo.registry.address=zookeeper://invalid.example:2181')
        targets, output = self.data/'targets.json', self.data/'report'
        s.write(targets, [])
        result = subprocess.run(
            [sys.executable, str(runtime/'environment_inspection'/'run.py'), '--app-id','1', '--environment','PRODUCT',
             '--version',self.source,'--targets',str(targets),'--output',str(output),'--items','["Dubbo"]'],
            env=dict(os.environ, ENVSCOPE_DATA=str(self.data), PYTHONPATH=str(runtime)), capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        events = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertIn({'event':'stage_end','name':'Dubbo','rows':[['Dubbo','COMPLETE','非Dubbo 服务']]}, events)
        self.assertIn({'event':'log','message':'Dubbo 检查状态：非Dubbo 服务'}, events)
        self.assertNotIn('开始 Dubbo 注册关系检查', result.stdout)
        self.assertEqual(s.read(output/'inspection-status.json')['status'][0], ['Dubbo','COMPLETE','非Dubbo 服务'])

    def test_xxl_declarations_are_classified_and_summarized(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        from config_bridge import scan
        from run import xxl_summary, NON_XXL
        root = self.data/'application-config'/'demo-1'
        s.write(root/'other'/'manifest.json', {'appId':'1','files':[]})
        config = root/'prod'/'application.properties'
        config.parent.mkdir()
        admin = 'http://admin.example:8080/xxl-job-admin'
        full = '调度中心 '+admin+'；执行器 AppName demo-executor；执行器端口 9999'
        cases = (
            ('xxl.job.admin.addresses='+admin+'\nxxl.job.executor.appname=demo-executor\nxxl.job.executor.port=9999', full),
            ('xxl:\n  job:\n    admin:\n      addresses: '+admin+'\n    executor:\n      appname: demo-executor\n      port: 9999\n', full),
            ('xxl.job.admin.addresses=${XXL_ADMIN}\nxxl.job.executor.appname=demo-executor', '调度中心 地址未解析；执行器 AppName demo-executor'),
            ('spring.datasource.url=jdbc:mysql://db.example:3306/demo', NON_XXL),
        )
        for content, expected in cases:
            with self.subTest(content=content.splitlines()[0]):
                config.write_text(content)
                self.assertEqual(xxl_summary(scan(self.data, '1', 'PRODUCT', set())), expected)
        config.write_text('<bean class="com.xxl.job.core.executor.impl.XxlJobSpringExecutor">\n'
                          '  <property name="adminAddresses" value="'+admin+'"/>\n'
                          '  <property name="appname" value="demo-executor"/>\n'
                          '  <property name="port" value="9999"/>\n'
                          '</bean>\n')
        scanned = scan(self.data, '1', 'PRODUCT', set())
        self.assertEqual(xxl_summary(scanned), full)
        self.assertTrue(all(e['role'] in ('ADMIN', 'EXECUTOR') and e['file'] and e['line'] for e in scanned['xxlJobEvidence']))
        config.write_text('xxl.job.admin.addresses='+admin+'\n')
        scanned = scan(self.data, '1', 'PRODUCT', set())
        self.assertTrue(any(c.get('kind') == 'XXL-Job 调度中心' for c in scanned['components']))

    def test_xxl_job_stage_reports_declarations_and_non_xxl(self):
        runtime = Path(__file__).parent
        folder = self.data/'versions'/self.source
        s.write(folder/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'PRODUCT':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        config = self.data/'application-config'/'demo-1'
        s.write(config/'other'/'manifest.json', {'appId':'1','files':[]})
        (config/'prod').mkdir()
        targets, output = self.data/'targets.json', self.data/'report'
        s.write(targets, [])
        admin = 'http://admin.example:8080/xxl-job-admin'
        for content, expected in (
            ('xxl.job.admin.addresses='+admin+'\nxxl.job.executor.appname=demo-executor',
             ['XXL-Job 任务定义', 'COMPLETE', '调度中心 '+admin+'；执行器 AppName demo-executor；生效状态未核实']),
            ('spring.datasource.url=jdbc:mysql://db.example:3306/demo', ['XXL-Job 任务定义', 'COMPLETE', '非XXL-Job 应用']),
        ):
            with self.subTest(note=expected[2]):
                (config/'prod'/'application.properties').write_text(content)
                result = subprocess.run(
                    [sys.executable, str(runtime/'environment_inspection'/'run.py'), '--app-id','1', '--environment','PRODUCT',
                     '--version',self.source,'--targets',str(targets),'--output',str(output),'--items','["XXL-Job 任务定义"]'],
                    env=dict(os.environ, ENVSCOPE_DATA=str(self.data), PYTHONPATH=str(runtime)), capture_output=True, text=True, timeout=30)
                self.assertEqual(result.returncode, 0, result.stderr)
                events = [json.loads(line) for line in result.stdout.splitlines()]
                stages = [e.get('name') for e in events if e.get('event') == 'stage']
                self.assertEqual(stages, ['XXL-Job 任务定义', '生成 Excel 报告'])
                self.assertIn({'event':'stage_end','name':'XXL-Job 任务定义','rows':[expected]}, events)
                self.assertEqual(s.read(output/'inspection-status.json')['status'][0], expected)
                with zipfile.ZipFile(output/'巡检结果.xlsx') as book:
                    workbook_xml = book.read('xl/workbook.xml').decode()
                self.assertEqual('XXL-Job任务定义' in workbook_xml, expected[2] != '非XXL-Job 应用')

    def test_tcp_runs_each_of_four_nodes_for_300_seconds(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import tcp_run
        assets, targets = [], []
        for n in range(1, 5):
            process = {**self.process, 'pid':100+n}
            asset = {'id':f'asset-{n}', 'ip':f'192.0.2.{n}', 'inspection':{'processes':[process]}}
            assets.append(asset)
            targets.append({'instanceId':f'i{n}', 'ip':asset['ip'], 'assetId':asset['id'], 'pid':process['pid'], 'startedAt':process['startedAt']})
        folder = self.data/'versions'/self.source
        s.write(folder/'jumpserver-snapshot.json', {'assets':assets})
        s.write(self.data/'secrets'/'cookies.json', {'jumpserver':{'value':'private'}})
        target_path = self.data/'targets.json'; s.write(target_path, targets)
        env = {'ENVSCOPE_DATA':str(self.data), 'ENVSCOPE_INSPECTION_VERSION':self.source, 'ENVSCOPE_INSPECTION_TARGETS':str(target_path)}
        def inspect(asset, process, apps, assets, saved, ip_map, environment, duration, progress):
            progress('等待采样'); progress('收到采样'); progress('等待采样'); progress('收到采样')
            if process['pid'] == 103: raise ValueError('private')
            return {'status':'complete', 'target':{'serverIp':asset['ip'], 'pid':process['pid']}, 'environment':environment, 'coverage':{'requestedSeconds':duration}}
        events = io.StringIO(); progress_events = []
        with patch.dict(os.environ, env), patch.object(tcp_run, 'inspect_application', side_effect=inspect) as check, redirect_stdout(events):
            paths, errors = tcp_run.collect('1', 'PRODUCT', self.data/'tcp', progress_events.append)
        self.assertEqual(sum('PID 101：等待采样' in item for item in progress_events), 1)
        self.assertEqual(sum('PID 101：收到采样' in item for item in progress_events), 1)
        self.assertEqual(check.call_count, 4)
        self.assertTrue(all(call.args[7] == 300 for call in check.call_args_list))
        self.assertEqual(len(paths), 3); self.assertEqual(errors, [('192.0.2.3','TCP 检查失败：ValueError')])
        self.assertNotIn('private', str(errors))
        self.assertEqual([event['status'] for event in map(json.loads, events.getvalue().splitlines()) if event['instanceId'] == 'i3'], ['running', 'failed'])

    def test_tcp_selected_targets_use_requested_duration(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import tcp_run
        target = {'instanceId':'i1', 'ip':'192.0.2.1', 'assetId':'asset-1', 'pid':123, 'startedAt':self.process['startedAt']}
        target_path = self.data/'selected.json'; s.write(target_path, [target])
        s.write(self.data/'secrets'/'cookies.json', {})
        env = {'ENVSCOPE_DATA':str(self.data), 'ENVSCOPE_INSPECTION_VERSION':self.source, 'ENVSCOPE_INSPECTION_TARGETS':str(target_path)}
        with patch.dict(os.environ, env), patch.object(tcp_run, 'inspect_application', return_value={'status':'complete'}) as check, redirect_stdout(io.StringIO()):
            tcp_run.collect('1', 'PRODUCT', self.data/'tcp', lambda _: None, 30, target_path)
        self.assertEqual(check.call_count, 1)
        self.assertEqual(check.call_args.args[7], 30)

    def test_kong_uses_configured_environment_and_retains_failed_gateway(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_scan
        def request(url, timeout):
            if 'bad:' in url: raise OSError('unavailable')
            if '/upstreams?' in url: rows = [{'id':'u', 'name':'upstream'}]
            elif '/services?' in url: rows = [{'id':'s', 'name':'svc', 'host':'upstream'}]
            elif '/routes?' in url: rows = [{'name':'route', 'service':{'id':'s'}}]
            else: rows = [{'target':'192.0.2.1:8080'}]
            class Response:
                def __enter__(self): return io.BytesIO(json.dumps({'data':rows, 'next':None}).encode())
                def __exit__(self, *args): pass
            return Response()
        events = []
        with patch.dict(kong_scan.GATEWAYS, {'TEST':['good','bad']}):
            result = kong_scan.scan_kong('TEST', [('192.0.2.1','8080')], request, progress=events.append)
        self.assertTrue(any('good：开始查询' in event for event in events))
        self.assertTrue(any('Target 1/1' in event for event in events))
        self.assertTrue(any('bad：查询结束' in event for event in events))
        self.assertEqual(result['queried'], 1)
        self.assertEqual(result['queriedHosts'], ['good'])
        self.assertEqual(result['matches'][0]['services'][0]['routes'][0]['name'], 'route')
        self.assertTrue(any('bad' in warning for warning in result['warnings']))

    def test_nginx_and_kong_status_present_completion_and_retain_failures(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import run
        snap = {'endpoints':[('192.0.2.1','8080')], 'nginxServersScanned':64, 'nginxFilesScanned':823,
                'nginxErrors':[], 'nginxWarnings':['存在 Nginx 配置采集不完整的资产'],
                'apiMonitor':{'available':True, 'rows':[]}}
        self.assertEqual(run.nginx_status(snap, []), ['Nginx','COMPLETE','已分析：Nginx 服务器 64 台，823 个配置文件；匹配 Location 0 个'])
        self.assertEqual(run.nginx_status({**snap, 'nginxErrors':['读取失败']}, [])[1], 'PARTIAL')
        self.assertEqual(run.nginx_status({**snap, 'apiMonitor':{'available':False,'rows':[],'warning':'导出缺失'}}, [])[1], 'UNKNOWN')
        kong = {'queried':2,'queriedHosts':['192.0.2.10','192.0.2.11'],'matches':[{}, {}, {}, {}],
                'warnings':['仅按字面 IP:端口匹配；未核验 Target 健康状态']}
        note = '查询 2 个网关（192.0.2.10, 192.0.2.11），匹配 4 条 upstream target'
        self.assertEqual(run.kong_status(kong), ['Kong网关','COMPLETE',note])
        self.assertEqual(run.kong_status({**kong,'warnings':['192.0.2.10 使用 Kong 配置缓存（观察时间 now），配置可能已变化']}), ['Kong网关','COMPLETE',note])
        self.assertEqual(run.kong_status({**kong,'warnings':['网关查询失败：URLError']})[1], 'PARTIAL')
        self.assertEqual(run.kong_status({'queried':0,'queriedHosts':[],'matches':[],'warnings':['查询失败']})[1], 'UNKNOWN')

    def test_kong_preserves_matches_when_other_target_requests_fail(self):
        from urllib.error import URLError
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_scan
        attempts = {}
        def request(url, timeout):
            path = url.split('good:8001', 1)[1]
            attempts[path] = attempts.get(path, 0) + 1
            if '/bad/targets' in path: raise URLError('temporary network issue')
            if '/ok/targets' in path and attempts[path] == 1: raise URLError('temporary network issue')
            if path.startswith('/upstreams?'): rows = [{'id':'bad','name':'other'}, {'id':'ok','name':'equity'}]
            elif path.startswith('/services?'): rows = [{'id':'s','host':'equity'}]
            elif path.startswith('/routes?'): rows = [{'service':{'id':'s'}}]
            else: rows = [{'target':'192.0.2.1:8080'}]
            return io.BytesIO(json.dumps({'data':rows,'next':None}).encode())
        with patch.dict(kong_scan.GATEWAYS, {'TEST':['good']}), patch.object(kong_scan.time, 'sleep'):
            result = kong_scan.scan_kong('TEST', [('192.0.2.1','8080')], request)
        self.assertEqual(result['queried'], 0)
        self.assertEqual(result['matches'][0]['upstream']['name'], 'equity')
        self.assertEqual(attempts['/upstreams/bad/targets?size=100'], 3)
        self.assertEqual(attempts['/upstreams/ok/targets?size=100'], 2)
        self.assertTrue(any('other' in warning and 'URLError' in warning for warning in result['warnings']))

    def test_api_traffic_window_selects_daily_files_and_filters_live_lines(self):
        import datetime, hashlib, gzip
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection')); self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_log_scheduled_sync as sync, kong_log_probe
        folder = self.data/'cache'; folder.mkdir(); day = datetime.date(2026,11,27)
        def line(date): return ('192.0.2.1 - - ['+date.strftime('%d/%b/%Y')+':12:00:00 +0800] "GET /one/x HTTP/1.1" 200 1 "-" "a"\n').encode()
        current = line(day); prior = line(day-datetime.timedelta(days=1)); old = line(day-datetime.timedelta(days=2))
        (folder/'access.log').write_bytes(current+prior)
        digest='a'*64; shard=folder/'daily'/digest; shard.mkdir(parents=True)
        for n, raw in [(1,prior),(2,old)]:
            (shard/((day-datetime.timedelta(days=n)).isoformat()+'.gz')).write_bytes(gzip.compress(raw))
        days = [(day-datetime.timedelta(days=n)).isoformat() for n in (1,2)]
        s.write(folder/'daily-index.json', {'sources':{digest:{'days':days,'sha256':{x:'verified-later' for x in days}}}})
        s.write(folder/'manifest.json', {'access.log':{'sha256':'live'},'access.log-20261127.gz':{'sha256':'archive'}})
        records,warnings=sync.cached_records(folder,start_day=day.isoformat(),end_day=day.isoformat())
        self.assertEqual([p.name for p,_ in records],['access.log'])
        self.assertTrue(any('未计入' in warning for warning in warnings))
        report=kong_log_probe.analyze([folder/'access.log'],['/one'],start_day=day.isoformat(),end_day=day.isoformat())
        self.assertEqual(report['requests'],1)
        records,_=sync.cached_records(folder,start_day=days[0],end_day=day.isoformat())
        self.assertEqual({p.name for p,_ in records},{'access.log',days[0]+'.gz'})

    def test_kong_cache_refresh_requires_matching_catalog_node(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection')); self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_scan
        unit = self.payload['unitId']
        self.service.catalog_store = Mock()
        self.service.catalog_store.read.side_effect = [
            {'unitType':'MIDDLEWARE','unitName':'Kong_cluster_1','instances':[{'ip':'10.179.2.144'}]},
            {'units':[{'id':unit,'appType':'Kong'}]},
        ]
        self.assertEqual(self.service.kong_cache_scope(unit), ('TEST','10.179.2.144'))
        self.service.catalog_store.read.side_effect = [
            {'unitType':'MIDDLEWARE','unitName':'other','instances':[{'ip':'10.179.2.144'}]}, {'units':[]},
        ]
        with self.assertRaises(ValueError): self.service.kong_cache_scope(unit)

    def test_kong_config_view_checks_instance_scope_and_returns_cached_fields(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection')); self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_scan
        unit = self.payload['unitId']
        self.service.catalog_store = Mock()
        self.service.catalog_store.read.side_effect = lambda **kw: ({'unitType':'MIDDLEWARE','unitName':'Kong','instances':[{'ip':'10.179.2.144'},{'ip':'10.58.16.5'}]} if 'unit_id' in kw else {'units':[{'id':unit,'appType':'Kong'}]})
        cached = {'observedAt':'2026-11-29T10:00:00Z','config':{'services':[], 'routes':[], 'upstreams':[], 'targets':{}}}
        with patch.object(kong_scan, 'read_cache', return_value=cached) as read_cache:
            result = self.service.kong_config_view(unit, '10.58.16.5')
            self.assertEqual(result['environment'], 'PRODUCT')
            self.assertEqual(result['config'], cached['config'])
            read_cache.assert_called_once_with('PRODUCT', '10.58.16.5')
            with self.assertRaises(ValueError): self.service.kong_config_view(unit, '10.58.6.145')
            with self.assertRaises(ValueError): self.service.kong_config_view(unit, '')
        with patch.object(kong_scan, 'read_cache', return_value=None):
            self.assertIsNone(self.service.kong_config_view(unit, '10.179.2.144')['config'])

    def test_kong_cache_reuses_complete_data_and_preserves_on_failed_refresh(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection')); self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_scan
        calls = []
        def request(url, timeout):
            calls.append(url)
            if '/upstreams?' in url: rows = [{'id':'u', 'name':'up'}]
            elif '/services?' in url: rows = [{'id':'s','host':'up','name':'svc','password':'secret'}]
            elif '/routes?' in url: rows = [{'id':'r','service':{'id':'s'},'paths':['/api']}]
            else: rows = [{'target':'192.0.2.1:8080','weight':100}]
            return io.BytesIO(json.dumps({'data':rows,'next':None}).encode())
        with patch.dict(kong_scan.GATEWAYS, {'TEST':['gateway']}), patch.dict(os.environ, {'ENVSCOPE_DATA':str(self.data)}):
            first = kong_scan.scan_kong('TEST',[('192.0.2.1','8080')],request,use_cache=True)
            path = kong_scan.cache_path('TEST','gateway'); original = path.read_text()
            self.assertNotIn('secret', original); self.assertEqual(path.stat().st_mode & 0o777, 0o600)
            calls.clear()
            second = kong_scan.scan_kong('TEST',[('192.0.2.1','8080')],request,use_cache=True)
            self.assertEqual(calls, []); self.assertEqual(second['matches'][0]['services'][0]['service']['name'],'svc')
            self.assertTrue(any('缓存' in w and '可能已变化' in w for w in second['warnings']))
            def failure(url,timeout): raise OSError('unavailable')
            failed = kong_scan.scan_kong('TEST',[],failure,force_refresh=True,only_host='gateway',use_cache=True)
            self.assertEqual(failed['queried'],0); self.assertEqual(path.read_text(),original)
            self.assertEqual(first['queried'],1)

    def test_kong_private_admin_uses_jumpserver_and_closes_terminal(self):
        runtime=Path(__file__).parent;sys.path.insert(0,str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove,str(runtime/'environment_inspection'))
        import kong_scan, kong_admin_via_jumpserver, application_check
        terminal=Mock()
        def request(term,path):
            if path.startswith('/upstreams?'):rows=[{'id':'u','name':'upstream'}]
            elif path.startswith('/services?'):rows=[{'id':'s','host':'upstream'}]
            elif path.startswith('/routes?'):rows=[{'service':{'id':'s'}}]
            else:rows=[{'target':'192.0.2.1:8080'}]
            return {'data':{'data':rows,'next':None}}
        with patch.dict(kong_scan.GATEWAYS,{'TEST':['10.58.16.5']}),patch.dict(os.environ,{'ENVSCOPE_INSPECTION_VERSION':'v1','ENVSCOPE_DATA':str(self.data)}),patch.object(kong_admin_via_jumpserver,'asset_for_gateway',return_value={'id':'a'}),patch.object(kong_admin_via_jumpserver,'request',side_effect=request),patch.object(application_check,'open_terminal',return_value=(terminal,'root')),patch.object(s,'credentials',return_value={}),patch.object(s,'read',return_value={}):
            result=kong_scan.scan_kong('TEST',[('192.0.2.1','8080')])
        self.assertEqual(result['queried'],1);self.assertEqual(len(result['matches']),1);terminal.close.assert_called_once()

    def test_live_bridge_keeps_elevation_diagnostics_out_of_json_events(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import live_scan
        terminal = Mock()
        terminal.run.return_value = (0, '-bash: rintf: command not found\nENVSCOPE_INSPECTION_RESULT\t{"observedAt":"now","listenerStatus":"complete","processes":[]}')
        def opener(*args):
            print('elevation diagnostic')
            return terminal, 'password_error'
        def load(path):
            if str(path).endswith('jumpserver-snapshot.json'): return {'assets':[{'id':'a','ip':'192.0.2.1'}]}
            if str(path) == 'targets': return [{'ip':'192.0.2.1','assetId':'a','pid':123,'startedAt':'time'}]
            return {}
        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.object(sys, 'argv', ['live_scan.py','192.0.2.1','sample','v1','encoded']), patch.dict(os.environ, {'ENVSCOPE_INSPECTION_TARGETS':'targets'}), patch.object(live_scan, 'load', side_effect=load), patch.object(live_scan.application_check, 'open_terminal', side_effect=opener), redirect_stdout(stdout), patch.object(sys, 'stderr', stderr):
            live_scan.main()
        self.assertEqual(json.loads(stdout.getvalue())['event'], 'host')
        self.assertIn('elevation diagnostic', stderr.getvalue())
        terminal.close.assert_called_once()
        with self.assertRaises(ValueError): live_scan.parse_probe_output('no result')
        with self.assertRaises(ValueError): live_scan.parse_probe_output('ENVSCOPE_INSPECTION_RESULT\t{}\nENVSCOPE_INSPECTION_RESULT\t{}')

    def test_nginx_scans_downloaded_files_for_partial_and_complete_assets(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import snapshot_scan
        folder = self.data/'versions'/self.source
        assets = [{'id':'a', 'ip':'192.0.2.10', 'inspection':{'nginxStatus':'partial'}},
                  {'id':'b', 'ip':'192.0.2.11', 'inspection':{'nginxStatus':'complete'}}]
        for n, asset in enumerate(assets):
            group = self.data/'download_config'/'Nginx'/str(n)
            s.write(group/'manifest.json', {'ip':asset['ip']})
            (group/'files').mkdir()
            (group/'files'/'nginx.conf').write_text('http { server { location /api { proxy_pass http://192.0.2.1:8080; } } }')
        rows, errors, warnings, files, servers = snapshot_scan.scan_nginx(self.data, folder, {'assets':assets}, {('192.0.2.1','8080')})
        self.assertEqual((files, servers), (2, 2))
        self.assertEqual(len([r for r in rows if r['evidence'] == '解析路由']), 2)
        self.assertEqual(len([r for r in rows if r.get('locationMatched')]), 2)
        self.assertFalse(errors)

    def test_uncollected_logs_are_not_reported_as_no_access_log(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import run
        state, note = run.log_status([], 0, [], True, ['提权未成功'])
        self.assertEqual(state, 'UNKNOWN')
        self.assertIn('未确认', note)
        self.assertIn('提权未成功', note)
        self.assertEqual(run.short_status(['当前进程 192.0.2.1','UNKNOWN','无法确认目标进程；提权未成功'], None, None, None, {} )[2], '无法确认目标进程；提权未成功')

    def test_process_identity_failure_is_not_misreported_as_log_failure(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import live_scan
        terminal = Mock()
        result = {'observedAt':'now', 'listenerStatus':'failed', 'processes':[{'pid':123, 'startTicks':'1', 'command':'java', 'jvmArgs':[], 'stdoutPaths':[]}]}
        terminal.run.return_value = (0, 'ENVSCOPE_INSPECTION_RESULT\t'+json.dumps(result))
        def load(path):
            if str(path).endswith('jumpserver-snapshot.json'): return {'assets':[{'id':'a','ip':'192.0.2.1'}]}
            if str(path) == 'targets': return [{'ip':'192.0.2.1','assetId':'a','pid':123,'startedAt':'time'}]
            return {}
        stdout = io.StringIO()
        with patch.object(sys, 'argv', ['live_scan.py','192.0.2.1','sample','v1','encoded']), patch.dict(os.environ, {'ENVSCOPE_INSPECTION_TARGETS':'targets'}), patch.object(live_scan, 'load', side_effect=load), patch.object(live_scan.application_check, 'open_terminal', return_value=(terminal,'password_error')), patch.object(live_scan.application_check, 'probe', side_effect=PermissionError()), redirect_stdout(stdout):
            live_scan.main()
        events = [json.loads(line) for line in stdout.getvalue().splitlines()]
        self.assertEqual([e['event'] for e in events], ['host','warning'])
        self.assertIn('目标进程身份核验失败', events[1]['message'])

    def test_kong_log_attribution_requires_exclusive_endpoints_and_unambiguous_routes(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import api_traffic
        route = {'service':{'id':'s'}, 'paths':['/equity/']}
        match = {'gateway':'gw', 'target':{'target':'192.0.2.1:8080','weight':100}, 'allTargets':[{'target':'192.0.2.1:8080','weight':100}],
                 'allRoutes':[route], 'services':[{'service':{'id':'s'},'routes':[route]}]}
        wanted = [('192.0.2.1','8080')]
        self.assertEqual(api_traffic.paths_for_gateway([match], 'gw', wanted)[0], ['/equity/'])
        self.assertEqual(api_traffic.paths_for_gateway([{**match, 'target':{'target':'192.0.2.2:8080'}}], 'gw', wanted)[0], [])
        self.assertEqual(api_traffic.paths_for_gateway([{**match, 'allTargets':[{'target':'192.0.2.1:8080','weight':0}]}], 'gw', wanted)[0], [])
        shared = {**match, 'allTargets':match['allTargets']+[{'target':'192.0.2.1:8877','weight':100}]}
        self.assertEqual(api_traffic.paths_for_gateway([shared], 'gw', wanted)[0], [])
        other = {'service':{'id':'other'}, 'paths':['/equity/admin/']}
        self.assertEqual(api_traffic.paths_for_gateway([{**match,'allRoutes':[route,other]}], 'gw', wanted)[0], [])
        self.assertEqual(api_traffic.paths_for_gateway([{**match,'allRoutes':[route,{'service':{'id':'other'},'paths':['~/.*']}]}], 'gw', wanted)[0], [])
        weighted = {**match, 'allTargets':match['allTargets']+[{'target':'192.0.2.1:8877','weight':0}]}
        self.assertEqual(api_traffic.paths_for_gateway([weighted], 'gw', wanted)[0], ['/equity/'])

    def test_collected_nginx_routes_include_partial_servers_without_downloads(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import snapshot_scan
        route = {'instance':'/proc/123/exe','file':'/etc/nginx.conf','uri':'/x', 'backends':[{'host':'192.0.2.1','port':'8080'}]}
        transit = {'instance':'/proc/9/exe','file':'/etc/nginx/public.conf','uri':'^~ /x/', 'backends':[{'host':'inner.example.com','port':'80','resolution':'hostname'}]}
        snapshot = {'assets':[{'id':'a','ip':'192.0.2.10','inspection':{'nginxStatus':'partial','configurationCount':2,'nginxRoutes':[route]}},
                              {'id':'b','ip':'192.0.2.20','inspection':{'nginxStatus':'complete','configurationCount':1,'nginxRoutes':[transit]}}]}
        rows, warnings, files, servers, instances, locations = snapshot_scan.scan_collected_nginx(snapshot, {('192.0.2.1','8080')})
        self.assertEqual((len(rows),files,servers,instances),(1,3,2,2))
        self.assertTrue(warnings)
        self.assertEqual({(r['serverIp'],r['file'],r['uri']) for r in locations},
                         {('192.0.2.10','/etc/nginx.conf','/x'), ('192.0.2.20','/etc/nginx/public.conf','^~ /x/')})

    def test_nginx_matches_drop_export_rows_covered_by_snapshot_locations(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import run as inspection_run
        direct = {'serverIp':'10.0.0.1','instance':'/proc/1/exe','file':'/etc/nginx/conf.d/a.conf','uri':'^~ /app/',
                  'domains':['a.example.com'],'target':'http://app_servers','backends':[{'host':'192.0.2.1','port':'8080'}],
                  'matchedEndpoints':[['192.0.2.1','8080']],'source':'JumpServer 快照','evidence':'快照解析路由'}
        snap = {'nginx':[direct],
                'nginxLocations':[{'serverIp':'10.0.0.1','instance':'/proc/1/exe','file':'/etc/nginx/conf.d/a.conf','uri':'^~ /app/'},
                                  {'serverIp':'10.0.0.2','instance':'','file':'/etc/nginx/conf.d/b.conf','uri':'^~ /app/'}],
                'apiMonitor':{'available':True,'fallback':True,'sourceVersion':'old','generatedAt':'now','rows':[
                    {'Nginx服务器IP':'10.0.0.1','Nginx实例':'/proc/1/exe','配置文件':'/etc/nginx/conf.d/a.conf','URI':'^~ /app/','域名':'a.example.com','服务IP+端口':'192.0.2.1:8080'},
                    {'Nginx服务器IP':'10.0.0.1','Nginx实例':'/proc/1/exe','配置文件':'/etc/nginx/conf.d/a.conf','URI':'^~ /app/','域名':'b.example.com','服务IP+端口':'192.0.2.2:8080'},
                    {'Nginx服务器IP':'10.0.0.2','Nginx实例':'','配置文件':'/etc/nginx/conf.d/b.conf','URI':'^~ /app/','域名':'c.example.com','服务IP+端口':'192.0.2.1:8080'},
                    {'Nginx服务器IP':'10.0.0.3','Nginx实例':'','配置文件':'/etc/nginx/conf.d/c.conf','URI':'^~ /app/','域名':'d.example.com','服务IP+端口':'192.0.2.1:8080'}]}}
        rows, hidden = inspection_run.nginx_matches(snap)
        # Rows on servers already parsed by the snapshot are dropped (duplicate + domain transit);
        # only the snapshot-uncovered server keeps its export row.
        self.assertEqual(hidden, 3)
        self.assertEqual(len(rows), 2)
        self.assertEqual([r['evidence'] for r in rows], ['快照解析路由', '旧版导出匹配当前端点'])
        self.assertEqual(rows[1]['serverIp'], '10.0.0.3')
        self.assertEqual(rows[1]['matchedEndpoints'], ['192.0.2.1:8080'])

    def test_api_evidence_uses_same_version_and_exact_endpoint(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import api_evidence
        folder = self.data/'nginx-exports'/self.source
        identifier = 'export-'+'a'*32
        manifest = {'id':identifier,'sourceVersion':self.source,'generatedAt':'now'}
        s.write(folder/'latest.json', manifest)
        (folder/identifier).mkdir()
        s.write(folder/identifier/'manifest.json', manifest)
        s.write(self.data/'versions'/self.source/'version.json', {'status':'ready','createdAt':'2026-11-27T00:00:00+08:00'})
        (folder/identifier/'nginx-routes-full.csv').write_text('csv')
        xml = '''<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
          <row><c r="A1"><is><t>应用ID</t></is></c><c r="B1"><is><t>服务IP+端口</t></is></c><c r="C1"><is><t>应用匹配说明</t></is></c><c r="D1"><is><t>Nginx服务器IP</t></is></c><c r="E1"><is><t>URI</t></is></c><c r="F1"><is><t>域名</t></is></c><c r="G1"><is><t>后端URL</t></is></c><c r="H1"><is><t>应用名</t></is></c><c r="I1"><is><t>Kong Admin</t></is></c></row>
          <row><c r="A2"><is><t>1</t></is></c><c r="B2"><is><t>192.0.2.1:8080</t></is></c><c r="C2"><is><t>进程匹配成功</t></is></c><c r="E2"><is><t>/api/</t></is></c></row>
          <row><c r="A3"><is><t>2</t></is></c><c r="B3"><is><t>192.0.2.1:8080</t></is></c><c r="C3"><is><t>进程匹配成功</t></is></c></row>
        </sheetData></worksheet>'''
        from runtime.test_nginx_export_selection import FRONTEND_HEADERS
        front = '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row>' + ''.join('<c r="%s1"><is><t>%s</t></is></c>' % (chr(65+i), name) for i,name in enumerate(sorted(FRONTEND_HEADERS))) + '</row></sheetData></worksheet>'
        with zipfile.ZipFile(folder/identifier/'nginx-applications.xlsx', 'w') as book:
            book.writestr('xl/worksheets/sheet1.xml',xml); book.writestr('xl/worksheets/sheet2.xml',front)
        result = api_evidence.read_backend(self.data,self.source,'1',[('192.0.2.1','8080')],{'assets':[]})
        self.assertTrue(result['available']); self.assertEqual(len(result['rows']),1)
        self.assertEqual(result['rows'][0]['URI'],'/api/')
        self.assertFalse(api_evidence.read_backend(self.data,'other','1',[('192.0.2.1','8080')],{'assets':[]})['available'])
        # A newer inspection may use the previous export, but only for its exact current endpoints.
        newer = self.data/'versions'/'newer'
        s.write(newer/'version.json', {'status':'ready','createdAt':'2026-11-28T00:00:00+08:00'})
        fallback = api_evidence.read_backend(self.data,'newer','1',[('192.0.2.1','8080')],{'assets':[]})
        self.assertTrue(fallback['fallback']); self.assertEqual(fallback['sourceVersion'], self.source)
        self.assertEqual(len(fallback['rows']), 1)
        self.assertFalse(api_evidence.read_backend(self.data,'newer','1',[('192.0.2.1','9999')],{'assets':[]})['rows'])
        s.write(newer/'snapshot.json', {'apps':[{'id':'1','name':'demo','envs':{'PRODUCT':[{'ip':'192.0.2.1','port':'8080'}]}}]})
        s.write(newer/'jumpserver-snapshot.json', {'assets':[{'ip':'192.0.2.10','inspection':{'processes':[{'kind':'Nginx'}],'configurationCount':1}}]})
        targets, output = self.data/'targets.json', self.data/'report'
        s.write(targets, [])
        result = subprocess.run(
            [sys.executable, str(runtime/'environment_inspection'/'run.py'), '--app-id','1', '--environment','PRODUCT',
             '--version','newer','--targets',str(targets),'--output',str(output),'--items','["Nginx"]'],
            env=dict(os.environ, ENVSCOPE_DATA=str(self.data), PYTHONPATH=str(runtime)), capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        report_status = s.read(output/'inspection-status.json')
        self.assertEqual(report_status['appName'], 'demo')
        row = report_status['status'][0]
        self.assertEqual(row, ['Nginx','COMPLETE','已分析：Nginx 服务器 1 台，1 个配置文件；匹配 Location 1 个'])
        with zipfile.ZipFile(output/'巡检结果.xlsx') as report:
            workbook = report.read('xl/workbook.xml').decode()
            sheet_id = workbook.split('<sheet name="Nginx" sheetId="', 1)[1].split('"', 1)[0]
            sheet = report.read(f'xl/worksheets/sheet{sheet_id}.xml').decode()
            self.assertEqual(sheet.count('<row '), 2)
            self.assertIn('/api/', sheet)
            self.assertIn('192.0.2.1:8080', sheet)
            self.assertIn(f'API 监测导出 {self.source}', sheet)


    def test_kong_log_aggregator_counts_only_path_boundary_and_hides_query(self):
        import datetime
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_log_probe
        stamp = datetime.datetime.now(datetime.timezone.utc).strftime('%d/%b/%Y:%H:%M:%S %z')
        def line(method, uri): return ('192.0.2.1 - - ['+stamp+'] "'+method+' '+uri+' HTTP/1.1" 200 10 "https://example.test/path" "agent"\n').encode()
        raw = line('GET','/equity/users/123?secret=value')+line('OPTIONS','/equity/users')+line('GET','/equity-other')
        path = self.data/'access.log'; path.write_bytes(raw)
        report = kong_log_probe.analyze([path], ['/equity'])
        self.assertEqual(report['requests'],2)
        self.assertEqual(report['methods']['OPTIONS'],1)
        self.assertEqual(report['files'],1)
        self.assertIn('/equity/users/{id}',dict(report['topApis']))
        self.assertNotIn('secret',json.dumps(report))

    def test_kong_cache_reuses_archives_and_validates_incremental_live_file(self):
        import base64, hashlib
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_log_cache as cache
        content = {'access.log':b'live1\n', 'access.log-20261125.gz':b'archive'}
        info = {'access.log':(1,10,1), 'access.log-20261125.gz':(1,11,2)}
        calls = []
        def remote(terminal, request):
            calls.append(request)
            def entry(name):
                dev,ino,mtime = info[name]
                return {'name':name,'dev':dev,'ino':ino,'size':len(content[name]),'mtimeNs':mtime}
            if request['op']=='list': return {'files':[entry(name) for name in content], 'errors':0}
            data = content[request['name']]
            if request['op']=='digest': return {'sha256':hashlib.sha256(data[:request['length']]).hexdigest()}
            part = data[request['offset']:request['offset']+request['count']]
            return {'data':base64.b64encode(part).decode(),'sha256':hashlib.sha256(part).hexdigest()}
        folder=self.data/'cache'
        with patch.object(cache,'remote',side_effect=remote):
            paths, warnings, updated = cache.synchronize(None,folder)
            self.assertEqual((len(paths),warnings,updated),(2,[],2))
            content['access.log'] += b'live2\n'; info['access.log']=(1,10,3); calls.clear()
            paths, warnings, updated = cache.synchronize(None,folder)
        self.assertEqual((len(paths),warnings,updated),(2,[],1))
        self.assertEqual((folder/'access.log').read_bytes(),b'live1\nlive2\n')
        chunks = [c for c in calls if c['op']=='chunk']
        self.assertEqual([(c['name'],c['offset']) for c in chunks],[('access.log',6)])
        self.assertEqual((folder/'access.log').stat().st_mode & 0o777,0o600)
        content['access.log'] += b'changed\n'
        def unstable(terminal, request):
            result = remote(terminal,request)
            if request['op']=='digest' and request['length']==len(content['access.log']): return {'sha256':'0'*64}
            return result
        with patch.object(cache,'remote',side_effect=unstable):
            paths, warnings, updated = cache.synchronize(None,folder)
        self.assertTrue(any('access.log' in warning for warning in warnings))
        self.assertNotIn(folder/'access.log',paths)
        self.assertEqual((folder/'access.log').read_bytes(),b'live1\nlive2\n')
        del content['access.log-20261125.gz']
        with patch.object(cache,'remote',side_effect=remote):
            paths, warnings, updated = cache.synchronize(None,folder)
        self.assertIn(folder/'access.log-20261125.gz',paths)
        self.assertEqual((folder/'access.log-20261125.gz').read_bytes(),b'archive')

    def test_kong_cache_rejects_untrusted_remote_file_names(self):
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import kong_log_cache as cache
        bad = {'name':'../secret','dev':1,'ino':1,'size':1,'mtimeNs':1}
        with patch.object(cache,'remote',return_value={'files':[bad],'errors':0}):
            with self.assertRaises(ValueError): cache.synchronize(None,self.data/'cache')

    def test_shared_log_requires_two_distinct_unambiguous_service_paths(self):
        import base64, hashlib
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import api_traffic, kong_log_cache
        route1={'service':{'id':'s1'},'paths':['/one/']}
        route2={'service':{'id':'s2'},'paths':['/two/']}
        log = (b'192.0.2.1 - - [25/Nov/2026:12:00:00 +0800] "GET /one/x HTTP/1.1" 200 1 "-" "a"\n'
               b'192.0.2.1 - - [25/Nov/2026:12:00:00 +0800] "GET /two/y HTTP/1.1" 200 1 "-" "a"\n')
        def remote(terminal, request):
            if request['op']=='list': return {'files':[{'name':'access.log','size':len(log),'dev':1,'ino':2}]}
            return {'data':base64.b64encode(log).decode(),'sha256':hashlib.sha256(log).hexdigest()}
        with patch.object(kong_log_cache,'remote',side_effect=remote):
            self.assertTrue(api_traffic.shared_log_evidence(None,[{'gateway':'g','allRoutes':[route1,route2]}],'g'))
            self.assertFalse(api_traffic.shared_log_evidence(None,[{'gateway':'g','allRoutes':[route1]}],'g'))

    def test_only_matching_gateway_caches_are_read(self):
        import datetime, hashlib
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import api_traffic, kong_scan, kong_log_scheduled_sync
        gateways = ['192.0.2.'+str(i) for i in range(10, 14)]
        assets = [{'id':'a'+str(i), 'ip':ip} for i, ip in enumerate(gateways)]
        s.write(self.data/'versions'/self.source/'jumpserver-snapshot.json', {'assets':assets})
        s.write(self.data/'versions'/self.source/'snapshot.json', {'apps':[{'id':'1','envs':{}}]})
        route = {'service':{'id':'s'},'paths':['/one/']}
        target = {'target':'192.0.2.1:8080', 'weight':100}
        matches = [{'gateway':ip, 'target':target, 'allTargets':[target], 'allRoutes':[route],
                    'services':[{'service':{'id':'s'},'routes':[route]}]} for ip in gateways[:2]]
        stamp = datetime.datetime.now(datetime.timezone.utc).strftime('%d/%b/%Y:%H:%M:%S %z')
        raw = ('192.0.2.1 - - ['+stamp+'] "GET /one/x HTTP/1.1" 200 1 "-" "a"\n').encode()
        folders = []
        for asset in assets:
            key = hashlib.sha256((asset['id']+'\0'+asset['ip']).encode()).hexdigest()[:32]
            folder = self.data/'kong-access-logs'/'TEST'/key; folder.mkdir(parents=True); folders.append(folder)
            (folder/'access.log').write_bytes(raw)
            s.write(folder/'manifest.json', {'access.log':{'sha256':hashlib.sha256(raw).hexdigest()}})
        with patch.dict(kong_scan.GATEWAYS, {'TEST':gateways}), patch.object(kong_log_scheduled_sync,'cached_records', wraps=kong_log_scheduled_sync.cached_records) as read_cache:
            result = api_traffic.collect(self.data,self.source,'TEST',[('192.0.2.1','8080')], {'matches':matches,'warnings':[]}, '1')
        self.assertEqual([row['gateway'] for row in result['results']], gateways[:2])
        self.assertEqual([call.args[0] for call in read_cache.call_args_list], folders[:2])

    def test_traffic_inspection_uses_cache_without_remote_download(self):
        import datetime, hashlib
        runtime = Path(__file__).parent
        sys.path.insert(0, str(runtime/'environment_inspection'))
        self.addCleanup(sys.path.remove, str(runtime/'environment_inspection'))
        import api_traffic, kong_scan, kong_log_probe, fcntl
        s.write(self.data/'versions'/self.source/'jumpserver-snapshot.json', {'assets':[{'id':'a','ip':'192.0.2.10'}]})
        s.write(self.data/'versions'/self.source/'snapshot.json', {'apps':[{'id':'1','envs':{}}]})
        s.write(self.data/'secrets'/'cookies.json', {})
        route={'service':{'id':'s'},'paths':['/one/']}
        kong={'matches':[{'gateway':'192.0.2.10','target':{'target':'192.0.2.1:8080'},'allTargets':[{'target':'192.0.2.1:8080'}],
              'allRoutes':[route], 'services':[{'service':{'id':'s'},'routes':[route]}]}]}
        stamp = datetime.datetime.now(datetime.timezone.utc).strftime('%d/%b/%Y:%H:%M:%S %z')
        key=hashlib.sha256(b'a\0' + b'192.0.2.10').hexdigest()[:32]
        folder=self.data/'kong-access-logs'/'TEST'/key;folder.mkdir(parents=True)
        raw=('192.0.2.1 - - ['+stamp+'] "GET /one/x HTTP/1.1" 200 1 "-" "a"\n').encode()
        (folder/'access.log').write_bytes(raw);s.write(folder/'manifest.json',{'access.log':{'sha256':hashlib.sha256(raw).hexdigest()}})
        analyze=kong_log_probe.analyze
        def unlocked(paths,prefixes,progress=None,**kwargs):
            with (folder.parent/(key+'.lock')).open('a') as lock:
                fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
                return analyze(paths,prefixes,progress=progress,**kwargs)
        events=[]
        with patch.dict(kong_scan.GATEWAYS,{'TEST':['192.0.2.10','192.0.2.11']}),patch.object(kong_log_probe,'analyze',side_effect=unlocked):
            result=api_traffic.collect(self.data,self.source,'TEST',[('192.0.2.1','8080')],kong,'1',opener=Mock(side_effect=AssertionError('network')),progress=events.append)
        self.assertTrue(any('校验缓存文件' in event for event in events))
        self.assertTrue(any('分析日志文件' in event for event in events))
        self.assertTrue(any('日志分析完成' in event for event in events))
        self.assertTrue(any('192.0.2.11：未发现匹配' in event for event in events))
        self.assertEqual(result['results'][0]['targets'], ['192.0.2.1:8080'])
        self.assertEqual(len(result['results']), 1)
        self.assertEqual(result['results'][0]['requests'],1)
        self.assertTrue((folder/'access.log').exists())

if __name__ == '__main__': unittest.main()
