import json
import tempfile
import unittest
import threading
from pathlib import Path
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlsplit
import application_config_sync as sync

ROOT = b'<project><modules><module>service</module><module>web</module></modules></project>'
SERVICE = b'<project><build><finalName>orders</finalName></build></project>'
WEB = b'<project><packaging>war</packaging><build><finalName>orders</finalName></build></project>'
BOOTSTRAP = b'''spring:\n  application:\n    name: orders\n  profiles:\n    active: test\n---\nspring:\n  profiles: test\n  cloud:\n    nacos:\n      config:\n        server-addr: 192.0.2.1:8848\n        namespace: test-ns\n        file-extension: yaml\n---\nspring:\n  profiles: prod\n  cloud:\n    nacos:\n      config:\n        server-addr: 192.0.2.2:8848\n        namespace: prod-ns\n        file-extension: yaml\n'''
SAVED_ACCESS = {
    'aliyun_accesskey_id': {'value': 'test-key'},
    'aliyun_accesskey_secret': {'value': 'test-secret'},
    'codeup_organization_id': {'value': 'org'},
}
ACCESS = object()


class Client:
    def __init__(self, repo, access): pass
    def raw(self, path):
        return {'pom.xml':ROOT, 'service/pom.xml':SERVICE, 'web/pom.xml':WEB,
                'web/src/main/resources/bootstrap.yml':BOOTSTRAP,
                'web/src/main/resources/application-test.yml':b'key: value'}[path]
    def tree(self, path):
        return [{'type':'blob','path':path+'/bootstrap.yml'}, {'type':'blob','path':path+'/application-test.yml'}]

class ConfigSyncTest(unittest.TestCase):
    def test_war_match_profiles_and_paths(self):
        calls=[]
        def fetch(config):
            calls.append((config['dataId'], config['address'], config['namespace']))
            if config['dataId'] in ('orders', 'orders.yaml'): raise ValueError('Nacos 配置读取失败（HTTP 404）')
            return b'password: secret'
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client), patch.object(sync.nacos,'fetch',side_effect=fetch):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
            self.assertEqual(result['module'],'web')
            self.assertTrue((Path(d)/'test/resources/application-test.yml').is_file())
            self.assertTrue((Path(d)/'other/resources/bootstrap.yml').is_file())
            self.assertEqual({(x[0],x[1]) for x in calls if x[0].endswith(('-test.yaml','-prod.yaml'))}, {('orders-test.yaml','192.0.2.1:8848'),('orders-prod.yaml','192.0.2.2:8848')})
            self.assertEqual(result['status'],'ready')
            self.assertEqual(len(result['missingCandidates']),4)
            for file in Path(d).rglob('*'):
                if file.is_file(): self.assertEqual(file.stat().st_mode & 0o777,0o600)

    def test_nacos_trace_events_include_target_identity(self):
        events=[]
        def progress(*args): pass
        progress.trace=lambda event, **kwargs: events.append((event,kwargs))
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client), \
             patch.object(sync.nacos,'fetch',side_effect=ValueError('Nacos 配置读取失败（HTTP 404）')):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d), progress)
        started=[e for e in events if e[0]=='nacos_start']
        errors=[e for e in events if e[0]=='nacos_error']
        self.assertTrue(started and errors)
        self.assertEqual(dict(started[0][1]), {'path':'web/src/main/resources/bootstrap.yml', 'profile':'prod',
                                               'server':'192.0.2.2:8848', 'namespace':'prod-ns',
                                               'group':'DEFAULT_GROUP', 'dataId':'orders', 'module':'web'})
        first=dict(errors[0][1])
        self.assertEqual(first, {'path':'web/src/main/resources/bootstrap.yml', 'profile':'prod',
                                 'server':'192.0.2.2:8848', 'namespace':'prod-ns',
                                 'group':'DEFAULT_GROUP', 'dataId':'orders', 'module':'web',
                                 'errorKind':'Nacos HTTP 404', 'elapsedMs':first['elapsedMs']})

    def test_nacos_timeout_marks_server_unreachable_for_later_candidates(self):
        events=[]
        def progress(*args): pass
        progress.trace=lambda event, **kwargs: events.append((event,kwargs))
        fetches=[]
        def fetch(config):
            fetches.append(config['dataId'])
            raise ValueError('Nacos 连接超时')
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client), patch.object(sync.nacos,'fetch',side_effect=fetch):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d), progress)
        # one timeout per distinct Nacos server, no repeated dials within the run
        self.assertEqual(len(fetches),2)
        skipped=[e for e in events if e[0]=='nacos_error' and e[1].get('errorKind')=='Nacos 服务器不可达']
        timed_out=[e for e in events if e[0]=='nacos_error' and e[1].get('errorKind')=='Nacos 连接超时']
        self.assertEqual(len(timed_out),2)
        self.assertEqual(len(skipped),4)
        self.assertEqual({e[1]['server'] for e in skipped}, {'192.0.2.1:8848','192.0.2.2:8848'})
        self.assertTrue(any('此前连接超时，本次跳过' in w for w in result['warnings']))
        # sharing the set carries the skip across runs and branches without re-dialing
        events.clear()
        shared=set()
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client), patch.object(sync.nacos,'fetch',side_effect=fetch):
            sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d), progress, unreachable=shared)
            self.assertEqual(len(fetches),4)
            sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d), progress, unreachable=shared)
        self.assertEqual(len(fetches),4)

    def test_all_inferred_nacos_candidates_missing_is_noted_not_partial(self):
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client), \
             patch.object(sync.nacos,'fetch',side_effect=ValueError('Nacos 配置读取失败（HTTP 404）')):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
            self.assertEqual(result['status'],'ready')
            self.assertEqual(result['warnings'],[])
            self.assertEqual([n for n in result['notes'] if 'HTTP 404' in n],
                             ['Nacos prod：orders、orders.yaml、orders-prod.yaml 未找到配置（HTTP 404），该配置在此 Nacos 上不存在，已跳过',
                              'Nacos test：orders、orders.yaml、orders-test.yaml 未找到配置（HTTP 404），该配置在此 Nacos 上不存在，已跳过'])

    def test_explicit_missing_nacos_identity_is_noted_not_partial(self):
        class ExplicitClient(Client):
            def raw(self, path):
                if path.endswith('bootstrap.yml'):
                    return b'nacos:\n  config:\n    server-addr: 192.0.2.1:8848\n    data-id: explicit.yaml\n'
                return super().raw(path)
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',ExplicitClient), \
             patch.object(sync.nacos,'fetch',side_effect=ValueError('Nacos 配置读取失败（HTTP 404）')):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
            self.assertEqual(result['status'],'ready')
            self.assertEqual(result['warnings'],[])
            self.assertTrue(any('explicit.yaml' in n and 'HTTP 404' in n for n in result['notes']))
            self.assertTrue(any(x['dataId']=='explicit.yaml' and x.get('declared') for x in result['missingCandidates']))

    def test_explicit_spring_data_id_uses_matching_profile(self):
        class NamedClient(Client):
            def raw(self, path):
                if path.endswith('bootstrap.yml'):
                    return BOOTSTRAP.replace(b'        file-extension: yaml', b'        data-id: common-${spring.profiles.active:test}.yaml\n        file-extension: yaml')
                return super().raw(path)
        calls=[]
        def fetch(config):
            calls.append((config['dataId'],config['address']))
            return b'value: ok'
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',NamedClient), patch.object(sync.nacos,'fetch',side_effect=fetch):
            sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
        self.assertIn(('common-test.yaml','192.0.2.1:8848'),calls)
        self.assertIn(('common-prod.yaml','192.0.2.2:8848'),calls)
        self.assertNotIn(('common-test.yaml','192.0.2.2:8848'),calls)

    def test_shared_dataids_are_explicit_and_profile_scoped(self):
        class SharedClient(Client):
            def raw(self, path):
                if path.endswith('bootstrap.yml'):
                    return BOOTSTRAP.replace(b'        file-extension: yaml', b'        group: APP_GROUP\n        shared-dataids: common-${spring.profiles.active:test}.properties\n        refreshable-dataids: common-${spring.profiles.active:test}.properties,not-declared.properties\n        file-extension: yaml')
                return super().raw(path)
        calls=[]
        def fetch(config):
            calls.append((config['dataId'],config['address'],config['group']))
            if not config['dataId'].startswith('common-'):
                raise ValueError('Nacos 配置读取失败（HTTP 404）')
            return b'value: ok'
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',SharedClient), patch.object(sync.nacos,'fetch',side_effect=fetch):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
        self.assertEqual(result['status'],'ready')
        self.assertIn(('common-test.properties','192.0.2.1:8848','DEFAULT_GROUP'),calls)
        self.assertIn(('common-prod.properties','192.0.2.2:8848','DEFAULT_GROUP'),calls)
        self.assertFalse(any(c[0]=='not-declared.properties' for c in calls))

    def test_yaml_extension_configs_are_fetched_as_explicit_declarations(self):
        class ExtensionClient(Client):
            def raw(self, path):
                if path.endswith('bootstrap.yml'):
                    return BOOTSTRAP.replace(b'        file-extension: yaml',
                        b'        file-extension: yaml\n        extension-configs:\n          - data-id: common-${spring.profiles.active}.yaml\n            refresh: true')
                return super().raw(path)
        calls=[]
        def fetch(config):
            calls.append((config['dataId'],config['address'],config['group']))
            if not config['dataId'].startswith('common-'): raise ValueError('Nacos 配置读取失败（HTTP 404）')
            return b'value: ok'
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',ExtensionClient), patch.object(sync.nacos,'fetch',side_effect=fetch):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
        self.assertIn(('common-test.yaml','192.0.2.1:8848','DEFAULT_GROUP'),calls)
        self.assertIn(('common-prod.yaml','192.0.2.2:8848','DEFAULT_GROUP'),calls)
        self.assertNotIn(('common-test.yaml','192.0.2.2:8848','DEFAULT_GROUP'),calls)
        self.assertEqual(result['status'],'ready')
        self.assertFalse(any(x['dataId'].startswith('common-') for x in result['missingCandidates']))

    def test_missing_yaml_extension_config_is_reported_as_note(self):
        class MissingClient(Client):
            def raw(self, path):
                if path.endswith('bootstrap.yml'):
                    return BOOTSTRAP.replace(b'        file-extension: yaml',
                        b'        file-extension: yaml\n        extension-configs:\n          - data-id: common-${spring.profiles.active}.yaml')
                return super().raw(path)
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',MissingClient), \
             patch.object(sync.nacos,'fetch',side_effect=ValueError('Nacos 配置读取失败（HTTP 404）')):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
        self.assertEqual(result['status'],'ready')
        self.assertEqual(result['warnings'],[])
        self.assertTrue(any('common-test.yaml' in n and 'HTTP 404' in n for n in result['notes']))
        self.assertEqual({x['dataId'] for x in result['missingCandidates']},
                         {'orders','orders.yaml','orders-test.yaml','orders-prod.yaml','common-test.yaml','common-prod.yaml'})


        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params): return [{'native_key_json':'{"appId":"7"}'}]
        app={'id':'7','name':'orders','appType':'app','repository':'https://codeup.aliyun.com/org/repo.git'}
        activity=[]
        def simulate(app, repo, access, output, progress, cache, **source):
            progress('下载仓库配置', 2, 5)
            return {'status':'ready'}
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'sync_one', side_effect=simulate):
            sync.run(Path(d), Store(), 'v1', [app], [{'url':app['repository']}], ACCESS, lambda *args: None, activity.append)
        self.assertEqual(activity[-1], {'appId':'7','name':'orders','phase':'下载仓库配置','completed':2,'total':5})

    def test_resume_retains_completed_and_processes_only_remaining(self):
        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params):
                return [{'native_key_json':'{"appId":"7"}'},{'native_key_json':'{"appId":"8"}'}]
        apps=[{'id':'7','name':'done','appType':'app','repository':'https://codeup.aliyun.com/org/repo.git'},
              {'id':'8','name':'front','appType':'node'}]
        old=[{'appId':'7','name':'done','status':'ready'}]; updates=[]
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'sync_one', side_effect=AssertionError('must not repeat completed')):
            counts=sync.run(Path(d),Store(),'v1',apps,[], ACCESS,lambda c,r: updates.append(r),previous_results=old)
        self.assertEqual(counts,{'total':2,'completed':2,'ready':1,'partial':0,'failed':0,'skipped':1})
        self.assertEqual([r['appId'] for r in updates], ['8'])

    def test_single_run_processes_only_requested_app_and_keeps_previous_on_failure(self):
        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params): return [{'native_key_json':'{"appId":"7"}'}, {'native_key_json':'{"appId":"8"}'}]
        apps=[{'id':str(i),'name':'app'+str(i),'appType':'app','repository':'https://codeup.aliyun.com/org/repo.git'} for i in (7,8)]
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'sync_one', side_effect=ValueError('读取失败')) as call:
            target=Path(d)/'application-config/app7-7/other'
            target.mkdir(parents=True); (target/'existing.yml').write_text('old')
            results=[]
            counts=sync.run(Path(d),Store(),'v1',apps,[{'url':apps[0]['repository']}], ACCESS,lambda c,r: results.append(r),app_ids=['7'])
            self.assertEqual((counts['total'],counts['failed']), (1,1))
            self.assertEqual([x['appId'] for x in results], ['7'])
            self.assertEqual(call.call_args.args[0]['id'], '7')
            self.assertEqual((target/'existing.yml').read_text(), 'old')

    def test_repository_cache_is_bounded_and_expires(self):
        cache = sync.RepositoryCache(limit=5, ttl=10)
        with patch.object(sync.time, 'monotonic', return_value=100):
            cache.put('first', b'123')
            cache.put('second', b'45')
            self.assertEqual(cache.get('first'), b'123')
            cache.put('third', b'67')
            self.assertIsNone(cache.get('second'))
        with patch.object(sync.time, 'monotonic', return_value=111):
            self.assertIsNone(cache.get('first'))

    def test_ambiguous_match_not_guessed(self):
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client):
            with self.assertRaisesRegex(ValueError,'无法唯一定位'):
                sync.sync_one({'id':'1','name':'orders','appType':'app'}, {}, ACCESS, Path(d))

    def test_directory_name_fallback_downloads_nested_resources(self):
        class Modules:
            def __init__(self, repo, access): pass
            def raw(self, path):
                return {'pom.xml': b'<project><packaging>pom</packaging><modules><module>tims-middle-producer</module><module>other</module></modules></project>',
                        'tims-middle-producer/pom.xml': b'<project><artifactId>producer</artifactId></project>',
                        'other/pom.xml': b'<project><artifactId>other</artifactId></project>',
                        'tims-middle-producer/src/main/resources/config/application-test.yml': b'key: value'}[path]
            def tree(self, path):
                return {'tims-middle-producer/src/main/resources': [{'type':'tree','path':path+'/config'}],
                        'tims-middle-producer/src/main/resources/config': [{'type':'blob','path':path+'/application-test.yml'}]}[path]
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'Codeup', Modules):
            result = sync.sync_one({'id':'1','name':'tims-middle-producer（废弃）','appType':'app'}, {}, ACCESS, Path(d))
            self.assertEqual(result['module'], 'tims-middle-producer')
            self.assertIn('deprecated suffix', result['moduleMatchBasis'])
            self.assertTrue((Path(d)/'test/resources/config/application-test.yml').is_file())

    def test_mapper_xml_is_excluded_but_mybatis_configuration_is_saved(self):
        class MapperClient:
            def __init__(self, repo, access): self.reads = []; self.trees = []
            def raw(self, path):
                self.reads.append(path)
                return {'pom.xml':b'<project><build><finalName>orders</finalName></build></project>',
                        'src/main/resources/mybatis-config.xml':b'<configuration><mappers/></configuration>',
                        'src/main/resources/queries.xml':b'<?xml version="1.0"?><mapper namespace="example.User"><select id="a"/></mapper>'}[path]
            def tree(self, path):
                self.trees.append(path)
                if path == 'src/main/resources':
                    return [{'type':'tree','path':path+'/mapper'}, {'type':'tree','path':path+'/mybatis'},
                            *[{'type':'blob','path':path+'/'+name} for name in ('UserMapper.xml','mybatis-config.xml','queries.xml')]]
                if path == 'src/main/resources/mybatis':
                    return [{'type':'tree','path':path+'/mappers'}]
                return [{'type':'blob','path':path+'/User.xml'}]
        client = MapperClient({}, '')
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'Codeup', return_value=client):
            result = sync.sync_one({'id':'1','name':'orders','appType':'app'}, {}, ACCESS, Path(d))
            self.assertEqual([f['path'] for f in result['files']], ['src/main/resources/mybatis-config.xml'])
            self.assertNotIn('src/main/resources/mapper/User.xml', client.reads)
            self.assertNotIn('src/main/resources/UserMapper.xml', client.reads)
            self.assertNotIn('src/main/resources/mapper', client.trees)
            self.assertNotIn('src/main/resources/mybatis/mappers', client.trees)
            self.assertTrue((Path(d)/'other/resources/mybatis-config.xml').exists())
            self.assertFalse((Path(d)/'other/resources/queries.xml').exists())

    def test_mapper_resource_root_is_skipped_but_module_named_mapper_is_not(self):
        class Client:
            def __init__(self, *args): self.trees = []
            def tree(self, path):
                self.trees.append(path)
                if path.endswith('/mybatis/mappers'): raise AssertionError('must not enumerate mapper resource root')
                return [{'type':'blob','path':path+'/mybatis-config.xml'}]
            def raw(self, path): return b'<configuration/>'
        client=Client()
        rules=[('mapper/src/main/resources/mybatis/mappers',['**/*'],[],False), ('mapper/src/main/resources',['**/*'],[],False)]
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',return_value=client), \
             patch.object(sync,'maven_modules',return_value=[('mapper','jar','finalName')]), patch.object(sync,'resource_rules',return_value=rules):
            result=sync.sync_one({'id':'1','name':'orders','appType':'app'}, {}, ACCESS, Path(d))
        self.assertEqual(client.trees,['mapper/src/main/resources'])
        self.assertEqual(len(result['files']),1)

    def test_static_and_template_directories_are_never_enumerated(self):
        class Client:
            def __init__(self): self.trees=[]; self.reads=[]
            def tree(self, path):
                self.trees.append(path)
                if path == 'static/src/main/resources':
                    return [{'type':'tree','path':path+'/'+name} for name in ('static','Template','templates','static-assets','config')] + [
                        {'type':'blob','path':path+'/static/nested/unexpected.xml'}]
                if path.endswith(('/static-assets','/config')):
                    return [{'type':'blob','path':path+'/application.yml'}]
                raise AssertionError('must not enumerate an excluded directory: '+path)
            def raw(self, path): self.reads.append(path); return b'key: value'
        client=Client(); events=[]
        def progress(*args): pass
        progress.trace=lambda event, **kwargs: events.append((event,kwargs))
        rules=[('static/src/main/resources/templates',['**/*'],[],False), ('static/src/main/resources',['**/*'],[],False)]
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',return_value=client), \
             patch.object(sync,'maven_modules',return_value=[('static','jar','finalName')]), patch.object(sync,'resource_rules',return_value=rules):
            result=sync.sync_one({'id':'1','name':'orders','appType':'app'}, {}, ACCESS, Path(d), progress)
        self.assertEqual(set(client.trees), {'static/src/main/resources','static/src/main/resources/static-assets','static/src/main/resources/config'})
        self.assertEqual(len(result['files']),2)
        self.assertFalse(any('/static/nested/' in path for path in client.reads))
        self.assertEqual(sum(event == 'resource_skip' for event, _ in events),4)

    def test_directory_fallback_requires_uniqueness_and_yields_to_final_name(self):
        class Modules:
            def __init__(self, final=False): self.final = final
            def raw(self, path):
                if path == 'pom.xml':
                    return b'<project><modules><module>a/orders</module><module>b/orders</module><module>chosen</module></modules></project>'
                if path == 'chosen/pom.xml' and self.final:
                    return b'<project><build><finalName>orders</finalName></build></project>'
                return b'<project/>'
        candidates = sync.maven_modules(Modules(), 'orders')
        self.assertEqual({x[0] for x in candidates}, {'a/orders', 'b/orders'})
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'Codeup', return_value=Modules()):
            with self.assertRaisesRegex(ValueError, '无法唯一定位'):
                sync.sync_one({'id':'1','name':'orders','appType':'app'}, {}, ACCESS, Path(d))
        self.assertEqual(sync.maven_modules(Modules(True), 'orders'), [('chosen', 'jar', 'finalName')])

    def test_non_deployable_aggregator_does_not_mask_unique_jar(self):
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',Client), \
             patch.object(sync,'maven_modules',return_value=[('.', 'pom', 'finalName'), ('web','jar','finalName')]), \
             patch.object(sync.nacos,'fetch',return_value=b'config'):
            result=sync.sync_one({'id':'1','name':'orders','appType':'app'}, {}, ACCESS, Path(d))
            self.assertEqual(result['module'],'web')

    def test_explicit_artifact_exec_name_is_supported(self):
        class ExecClient:
            def __init__(self, final_name): self.final_name = final_name
            def raw(self, path):
                return ('<project><artifactId>orders</artifactId><build><finalName>'+
                        self.final_name+'</finalName></build></project>').encode()
        matches = sync.maven_modules(ExecClient('${project.artifactId}-exec'), 'orders')
        self.assertEqual(matches, [('.', 'jar', 'explicit finalName matches application + -exec')])
        self.assertEqual(sync.maven_modules(ExecClient('${project.artifactId}'), 'orders'), [('.', 'jar', 'finalName resolves to artifactId')])
        self.assertEqual(sync.maven_modules(ExecClient('${unknown}-exec'), 'orders'), [])
        class DifferentArtifact:
            def raw(self, path): return b'<project><artifactId>host</artifactId><build><finalName>orders-exec</finalName></build></project>'
        self.assertEqual(sync.maven_modules(DifferentArtifact(), 'orders'), [('.', 'jar', 'explicit finalName matches application + -exec')])
        class ParentArtifact:
            def raw(self, path): return b'<project><parent><artifactId>orders</artifactId></parent><artifactId>host</artifactId><build><finalName>app-${parent.artifactId}-exec</finalName></build></project>'
        self.assertEqual(sync.maven_modules(ParentArtifact(), 'app-orders'), [('.', 'jar', 'explicit finalName matches application + -exec')])

    def test_sync_matches_each_environment_in_its_branch(self):
        import json
        import sys
        url = 'https://codeup.aliyun.com/org/ncrm'
        test_url = 'https://codeup.aliyun.com/org/ncrm-test'
        app = {'id':'1882', 'name':'fcrm-job', 'appType':'jar', 'repository':url, 'branch':'master-job',
               'productionVersion':{'status':'found', 'code':'20260723-210022-1882-master-job-builder'},
               'envs':{'TEST':[{'deploy':'t', 'branch':'release/test', 'repository':test_url+'.git'}],
                       'PRODUCT':[{'deploy':'p', 'branch':'master', 'branchSource':sync.CONVENTION_BRANCH}]}}

        class BranchClient:
            def __init__(self, repo, access, cache=None):
                self.repo = repo['url']

            def raw(self, path):
                assert self.repo == {'master-job':url, 'release/test':test_url}[self.branch]
                name = {'master-job':'fcrm', 'release/test':'test-module'}[self.branch]
                files = {
                    'pom.xml': f'<project><modules><module>{name}</module></modules></project>',
                    f'{name}/pom.xml': '<project><artifactId>fcrm</artifactId><build><finalName>fcrm-job-exec</finalName></build></project>',
                    f'{name}/src/main/resources/bootstrap.yml': f'service.address: {self.branch.replace("/", "-")}.example:8080',
                    f'{name}/src/main/resources/application-test.yml': 'example: test',
                    f'{name}/src/main/resources/application-prod.yml': 'example: prod',
                }
                return files[path].encode()

            def tree(self, path):
                return [{'type':'blob', 'path':path+'/'+file}
                        for file in ('bootstrap.yml', 'application-test.yml', 'application-prod.yml')]

        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'Codeup', BranchClient), \
             patch.object(sync, 'catalog_app_ids', return_value=['1882']), \
             patch.object(sync.nacos, 'fetch', side_effect=AssertionError('no Nacos declaration')):
            outcomes = []
            data = Path(d)
            sync.run(data, None, 'v1', [app], [{'url':url}, {'url':test_url}], ACCESS, lambda _, result: outcomes.append(result))
            result, = outcomes
            self.assertEqual(result['status'], 'ready')
            self.assertEqual({env:(source['branch'], source['module']) for env, source in result['environmentSources'].items()},
                             {'TEST':('release/test','test-module'), 'PRODUCT':('master-job','fcrm')})
            manifest = data/'application-config'/'fcrm-job-1882'/'other'/'manifest.json'
            saved = json.loads(manifest.read_text())
            self.assertEqual(len({entry['file'] for entry in saved['files']}), 4)
            sys.path.insert(0, str(Path(sync.__file__).parent/'environment_inspection'))
            self.addCleanup(sys.path.remove, sys.path[0])
            from config_bridge import scan
            for env, profile, branch in [('TEST','test','release-test'), ('PRODUCT','prod','master-job')]:
                inspected = scan(data, '1882', env, {profile})
                self.assertEqual([item['host'] for item in inspected['components']], [branch+'.example'])
                self.assertTrue(all('application-' not in entry['file'] or f'application-{profile}' in entry['file']
                                    for entry in inspected['files']))
            self.assertEqual(scan(data, '1882', 'SIMULATION', set())['files'], [])

    def test_unconfirmed_production_branch_and_conflicting_test_branches_are_skipped(self):
        repo = 'https://codeup.aliyun.com/org/ncrm'
        app = {'id':'1882', 'repository':repo, 'branch':'master-job',
               'productionVersion':{'status':'found', 'code':'20260723-210022-1882-unconfirmed-builder'},
               'envs':{'TEST':[{'deploy':'t1','branch':'test-one'},{'deploy':'t2','branch':'test-two'}],
                       'PRODUCT':[{'deploy':'p','branch':'master','branchSource':sync.CONVENTION_BRANCH}]}}
        sources, warnings = sync.configuration_sources(app)
        self.assertEqual(sources, {})
        self.assertIn('TEST 部署仓库或分支存在冲突', warnings[0])
        self.assertIn('PRODUCT 未能确认部署分支', warnings[1])

    def test_simulation_branch_from_app_version_is_accepted(self):
        repo = 'https://codeup.aliyun.com/org/ncrm'
        app = {'id':'1380', 'repository':repo, 'branch':'master',
               'envs':{'SIMULATION':[{'deploy':'s','branch':'master','branchSource':'仿真发布默认分支 appVersion'}],
                       'PRODUCT':[{'deploy':'p','branch':'master','branchSource':sync.CONVENTION_BRANCH}]}}
        sources, warnings = sync.configuration_sources(app)
        self.assertEqual(warnings, ['PRODUCT 未能确认部署分支，未同步该环境'])
        self.assertEqual(set(sources), {(repo, 'master')})
        self.assertEqual(sources[(repo, 'master')], {'SIMULATION': '部署实例分支'})

    def test_codeup_signs_public_file_apis_for_the_selected_branch(self):
        blob = '键: 值\r\n'
        rows = [{'path': 'fcrm/pom.xml', 'type': 'blob'}]
        responses = [
            {'success': True, 'result': {'content': blob, 'size': len(blob.encode())}},
            {'success': True, 'result': rows},
        ]
        send = Mock(side_effect=[(200, json.dumps(value).encode()) for value in responses])
        with patch.object(sync, 'codeup_http', send):
            access = sync.CodeupAccess('test-key', 'test-secret', 'org')
        client = sync.Codeup({'url': 'https://codeup.aliyun.com/org/ncrm', 'codeupId': '42'}, access,
                             sync.RepositoryCache())
        client.branch = 'release/test'
        self.assertEqual(client.raw('fcrm/pom.xml'), blob.encode())
        self.assertEqual(client.raw('fcrm/pom.xml'), blob.encode())
        self.assertEqual(client.tree('fcrm'), rows)
        self.assertEqual(send.call_count, 2)
        for call, action, endpoint, expected in (
            (send.call_args_list[0], 'GetFileBlobs', 'blobs', {'ref': ['release/test'], 'filePath': ['fcrm/pom.xml']}),
            (send.call_args_list[1], 'ListRepositoryTree', 'tree', {'refName': ['release/test'], 'path': ['fcrm'], 'type': ['DIRECT']}),
        ):
            method, url, headers, _, _ = call.args
            self.assertEqual(method, 'GET')
            self.assertEqual(urlsplit(url).hostname, sync.CODEUP_HOST)
            self.assertEqual(urlsplit(url).path, '/repository/42/files/' + endpoint)
            self.assertEqual(parse_qs(urlsplit(url).query), {'organizationId': ['org'], **expected})
            self.assertEqual(headers['x-acs-action'], action)
            self.assertTrue(headers['Authorization'].startswith('ACS3-HMAC-SHA256 Credential=test-key,'))
            self.assertNotIn(ACCESS, {header.lower() for header in headers})

    def test_paths_and_host_are_restricted(self):
        for path in ('../x', '/etc/passwd', 'a/../b', 'a\\b'):
            with self.assertRaises(ValueError): sync.safe_relative(path)
        with self.assertRaises(ValueError): sync.Codeup({'url':'https://example.com/repo','codeupId':'1'},'secret')
        self.assertEqual(sync.group_for('application-test_uk.yml'),'other')
        self.assertEqual(sync.group_for('test/application.yml'),'test')
        self.assertTrue(sync.ant_match('bootstrap.yml', '**/*'))
        self.assertTrue(sync.ant_match('a/b/bootstrap.yml', '**/*'))
        self.assertFalse(sync.ant_match('a/private.yml', '**/public*.yml'))

    def test_declared_maven_resource_directories_and_filters(self):
        class MavenResources:
            def raw(self, path):
                return b'<project><build><resources><resource><directory>src</directory><includes><include>**/*.properties</include></includes><excludes><exclude>**/private.properties</exclude></excludes></resource></resources></build></project>'
        rules=sync.resource_rules(MavenResources(),'web')
        self.assertEqual(rules,[('web/src',['**/*.properties'],['**/private.properties'],False)])
        self.assertTrue(sync.ant_match('prod/application.properties',rules[0][1][0]))
        self.assertTrue(sync.ant_match('private.properties',rules[0][2][0]))

    def test_non_java_is_skipped_without_directory_or_network(self):
        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params): return [{'native_key_json':'{"appId":"7"}'}]
        results=[]
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',side_effect=AssertionError('unexpected network')):
            counts=sync.run(Path(d), Store(), 'v1', [{'id':'7','name':'front','appType':'node'}], [], ACCESS, lambda c,r: results.append(r))
            self.assertEqual(counts['skipped'],1)
            self.assertEqual(results[0]['status'],'skipped')
            self.assertFalse((Path(d)/'application-config/front-7').exists())

    def test_repository_forbidden_is_skipped_but_not_found_is_failure(self):
        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params): return [{'native_key_json':'{"appId":"7"}'}]
        app={'id':'7','name':'orders','appType':'app','repository':'https://codeup.aliyun.com/org/repo.git'}
        repo={'url':app['repository']}
        for error, status in ((sync.CodeupPermissionDenied('无权限'),'skipped'),(ValueError('未找到或不可见'),'failed')):
            results=[]
            with tempfile.TemporaryDirectory() as d, patch.object(sync,'sync_one',side_effect=error):
                counts=sync.run(Path(d), Store(), 'v1', [app], [repo], ACCESS, lambda c,r: results.append(r))
            self.assertEqual(results[0]['status'],status)
            self.assertEqual(counts[status],1)
        results=[]
        denied_repo = {**repo, 'access': '暂无权限访问', 'inCodeup': False}
        with tempfile.TemporaryDirectory() as d, patch.object(sync, 'sync_one',
                side_effect=sync.CodeupPermissionDenied('当前 AccessKey 无权访问')) as fetch:
            counts = sync.run(Path(d), Store(), 'v1', [app], [denied_repo], ACCESS, lambda c, r: results.append(r))
            fetch.assert_called_once()
        self.assertEqual(counts['skipped'], 1)
        self.assertEqual(results[0]['skipReason'], 'REPOSITORY_FORBIDDEN')

    def test_properties_rejects_continuation(self):
        self.assertIn('spring.application.name: orders', sync.properties_as_yaml('spring.application.name=orders'))
        with self.assertRaises(ValueError): sync.properties_as_yaml('nacos.config.server-addr=value\\\ncontinued')

    def test_properties_indexed_nacos_extensions_are_profile_specific(self):
        def content(address, namespace):
            return ('nacos.config.server-addr='+address+'\n'
                    'nacos.config.namespace='+namespace+'\n'
                    'nacos.config.data-id=app.properties\n'
                    'nacos.config.group=DEFAULT_GROUP\n'
                    'nacos.config.ext-config[0].data-id=extra.properties\n'
                    'nacos.config.ext-config[0].auto-refresh=true\n'
                    'nacos.config.ext-config[1].data-id=other.properties\n'
                    'nacos.config.ext-config[1].group=OTHER\n').encode()
        class PropertiesClient(Client):
            def tree(self, path):
                return [{'type':'blob','path':path+'/application-test.properties'}, {'type':'blob','path':path+'/application-prod.properties'}]
            def raw(self, path):
                if path.endswith('application-test.properties'): return content('192.0.2.1:8848','test-ns')
                if path.endswith('application-prod.properties'): return content('192.0.2.2:8848','prod-ns')
                return super().raw(path)
        calls=[]
        def fetch(config):
            calls.append((config['address'],config['namespace'],config['group'],config['dataId']))
            return b'value: ok'
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',PropertiesClient), patch.object(sync.nacos,'fetch',side_effect=fetch):
            result=sync.sync_one({'id':'1','name':'orders','appType':'war8'}, {}, ACCESS, Path(d))
        self.assertEqual(result['status'],'ready')
        self.assertIn(('192.0.2.1:8848','test-ns','DEFAULT_GROUP','extra.properties'), calls)
        self.assertIn(('192.0.2.2:8848','prod-ns','OTHER','other.properties'), calls)
        self.assertIn(('192.0.2.2:8848','prod-ns','DEFAULT_GROUP','app.properties'), calls)

    def test_local_placeholders_never_cross_profiles_or_resolve_duplicates(self):
        text = '''spring:\n  profiles: test\n  cloud:\n    nacos:\n      config:\n        server-addr: ${mc.nacos.server-addr}\nmc:\n  nacos:\n    server-addr: test.example:8848\n---\nspring:\n  profiles: prod\n  cloud:\n    nacos:\n      config:\n        server-addr: ${mc.nacos.server-addr}\nmc:\n  nacos:\n    server-addr: prod.example:8848\n'''
        result = sync.resolve_local_placeholders(text)
        docs = result.split('\n---\n')
        self.assertIn('server-addr: test.example:8848', docs[0])
        self.assertNotIn('prod.example', docs[0])
        self.assertIn('server-addr: prod.example:8848', docs[1])
        duplicate = text.replace('    server-addr: test.example:8848', '    server-addr: test.example:8848\n    server-addr: other.example:8848')
        self.assertIn('${mc.nacos.server-addr}', sync.resolve_local_placeholders(duplicate).split('\n---\n')[0])

    def test_access_key_and_organization_errors_stop_the_task(self):
        for status, code in ((401, 'InvalidAccessKeyId.NotFound'),
                             (403, 'Forbidden.UserNotInCurrentOrganization'),
                             (200, 'SignatureDoesNotMatch')):
            with self.subTest(code=code), patch.object(sync, 'codeup_http',
                    return_value=(status, json.dumps({
                        'success': False, 'errorCode': code, 'errorMessage': 'not-logged',
                    }).encode())):
                access = sync.CodeupAccess('test-key', 'test-secret', 'org')
                client = sync.Codeup({'url': 'https://codeup.aliyun.com/org/repo.git', 'codeupId': '1'}, access)
                with self.assertRaisesRegex(sync.CodeupAuthenticationError, 'AccessKey 鉴权失败') as error:
                    sync.maven_modules(client, 'orders')
                self.assertNotIn('not-logged', str(error.exception))

    def test_missing_id_resolves_the_exact_repository_path(self):
        repo = {'url': 'https://codeup.aliyun.com/org/group/repo.git', 'codeupId': ''}
        for status, code, error in (
            (403, 'SYSTEM_FORBIDDEN_ERROR', '当前 AccessKey 无权访问'),
            (404, 'SYSTEM_NOT_FOUND_ERROR', '未找到该仓库，或当前账号无法查看'),
        ):
            with patch.object(sync, 'codeup_http', return_value=(status, json.dumps({'errorCode': code}).encode())):
                with self.assertRaisesRegex(ValueError, error):
                    sync.Codeup(repo, sync.CodeupAccess('test-key', 'test-secret', 'org'))
        access = Mock()
        access.call.return_value = {'success': True, 'repository': {'id': 42, 'httpUrlToRepository': repo['url']}}
        self.assertEqual(sync.Codeup(repo, access).id, '42')
        access.call.assert_called_once_with('GetRepository', '/repository/get', {'identity': 'org/group/repo'})
        access.call.return_value['repository']['httpUrlToRepository'] = 'https://codeup.aliyun.com/org/other/repo.git'
        with self.assertRaisesRegex(ValueError, '仓库身份无法唯一确认'):
            sync.Codeup(repo, access)

    def test_root_pom_read_error_preserves_cause(self):
        class MissingClient:
            def raw(self, path): raise ValueError('Codeup HTTP 403')
        with self.assertRaisesRegex(ValueError, '根 POM 读取失败：Codeup HTTP 403'):
            sync.maven_modules(MissingClient(), 'orders')

    def test_repository_without_root_pom_discovers_nested_modules(self):
        class NoRoot:
            def raw(self, path):
                if path == 'pom.xml': raise ValueError('Codeup HTTP 404')
                return b'<project><packaging>war</packaging><build><finalName>orders</finalName></build></project>'
            def tree(self, path):
                return {'':[{'path':'web','type':'tree'}, {'path':'src','type':'tree'}],
                        'web':[{'path':'web/pom.xml','type':'blob'}]}[path]
        self.assertEqual(sync.maven_modules(NoRoot(), 'orders'), [('web','war','finalName')])

    def test_direct_tree_ignores_submodules_and_rejects_duplicate_paths(self):
        access = Mock()
        client = sync.Codeup({'url': 'https://codeup.aliyun.com/org/repo.git', 'codeupId': '1'}, access)
        rows = [{'path': f'config/{i}.yml', 'type': 'blob'} for i in range(149)]
        access.call.return_value = {'success': True, 'result': [*rows, {'path': 'config/module', 'type': 'commit'}]}
        self.assertEqual(client.tree('config'), rows)
        access.call.assert_called_once()
        access.call.return_value['result'].append(rows[0])
        with self.assertRaisesRegex(ValueError, '文件树路径异常或重复'):
            client.tree('config')

    def test_incomplete_blob_is_rejected(self):
        access = Mock()
        access.call.return_value = {'success': True, 'result': {'content': 'abc', 'size': 4}}
        client = sync.Codeup({'url': 'https://codeup.aliyun.com/org/repo.git', 'codeupId': '1'}, access)
        with self.assertRaisesRegex(ValueError, '文件内容大小与元数据不符'):
            client.raw('application.yml')

    def test_service_uses_existing_access_key_independent_of_collection_mode(self):
        import service
        worker = service.Service.__new__(service.Service)
        saved = {**SAVED_ACCESS, 'aliyun_auth_mode': {'value': 'cookie'}}
        with patch.object(service, 'credentials', return_value=saved), patch.object(sync, 'CodeupAccess') as access:
            self.assertIs(worker.config_sync_access(), access.return_value)
            access.assert_called_once_with('test-key', 'test-secret', 'org')
        with patch.object(service, 'credentials', return_value={'aliyun': {'value': 'valid-cookie'}}):
            with self.assertRaisesRegex(ValueError, 'AccessKey 和云效企业 ID'):
                worker.config_sync_access()

    def test_job_reports_all_failed_and_authentication_failure(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock()
        worker.catalog_store = object()
        with tempfile.TemporaryDirectory() as d, patch.object(service, 'DATA', Path(d)):
            worker.config_sync_job = {'status':'running', 'results':[]}
            with patch.object(sync, 'run', return_value={'ready':0,'partial':0,'failed':2}):
                worker._run_config_sync('v1', [], [], ACCESS)
            self.assertEqual(worker.config_sync_job['status'], 'failed')
            worker.config_sync_job = {'status':'running', 'results':[]}
            with patch.object(sync, 'run', side_effect=sync.CodeupAuthenticationError('需要检查 AccessKey')):
                worker._run_config_sync('v1', [], [], ACCESS)
            self.assertEqual(worker.config_sync_job['status'], 'failed')
            self.assertEqual(worker.config_sync_job['error'], '需要检查 AccessKey')

    def test_resume_service_retains_prior_results_and_selective_retry(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock(); worker.catalog_store = object()
        worker.catalog_context = lambda: ('v1', b'{"apps":[]}')
        worker.config_sync_job = {'status':'failed','version':'v1','startedAt':'before',
            'progress':{'total':3}, 'results':[{'appId':'7','status':'ready'},{'appId':'8','status':'partial'}]}
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), \
             patch.object(service,'credentials',return_value=SAVED_ACCESS), \
             patch.object(sync,'catalog_app_ids',return_value=['7','8','9']), \
             patch.object(service.threading,'Thread') as thread:
            service.write(Path(d)/'versions/v1/repositories.json', {'repos':[]})
            result=worker.start_config_sync({'resume':True,'retryAppIds':['8']})['job']
            self.assertEqual([r['appId'] for r in result['results']],['7'])
            self.assertEqual(result['progress']['completed'],1)
            self.assertEqual(result['progress']['total'],3)
            thread.return_value.start.assert_called_once()

    def test_single_refresh_is_scoped_and_excludes_concurrent_batch(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock(); worker.catalog_store = object()
        worker.catalog_context = lambda: ('v1', b'{"apps":[{"id":"7","name":"orders"}]}')
        worker.config_sync_job = {'status':'ready', 'results':[{'appId':'old'}]}
        worker.config_single_job = {'status':'idle'}
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), \
             patch.object(service,'credentials',return_value=SAVED_ACCESS), \
             patch.object(sync,'catalog_app_ids',return_value=['7','8']), \
             patch.object(service.threading,'Thread') as thread:
            service.write(Path(d)/'versions/v1/repositories.json', {'repos':[]})
            job = worker.start_single_config_sync({'appId':'7'})['job']
            self.assertEqual((job['appId'], job['status']), ('7','queued'))
            self.assertEqual(worker.config_sync_job['results'], [{'appId':'old'}])
            self.assertEqual(thread.call_args.kwargs['args'][0], '7')
            with self.assertRaisesRegex(ValueError, '同步正在进行'): worker.start_config_sync()
            with self.assertRaisesRegex(ValueError, '同步正在进行'): worker.start_single_config_sync({'appId':'7'})

    def test_single_runner_preserves_batch_job_and_reports_failure(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock(); worker.catalog_store = object()
        worker.config_single_job = {'status':'queued','appId':'7'}
        worker.config_sync_job = {'status':'partial','results':[{'appId':'8'}]}
        def run(*args, **kwargs):
            self.assertEqual(kwargs['app_ids'], ['7'])
            args[6]({}, {'appId':'7','status':'failed','error':'仓库不可见'})
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), patch.object(sync,'run',side_effect=run):
            worker._run_single_config_sync('7','v1',[],[],ACCESS)
            self.assertEqual(worker.config_single_job['status'], 'failed')
            self.assertEqual(worker.config_single_job['result']['error'], '仓库不可见')
            self.assertEqual(worker.config_sync_job['results'], [{'appId':'8'}])

    def test_retry_keeps_ready_and_excluded_retries_other_results_and_pending(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock(); worker.catalog_store = object()
        worker.catalog_context = lambda: ('v1', b'{"apps":[]}')
        worker.config_sync_job = {'status':'failed','version':'v1','startedAt':'before',
            'scopeAppIds':['1','2','3','4','5','6'], 'progress':{'total':6,'completed':5}, 'results':[
                {'appId':'1','name':'ready','status':'ready','snapshotVersion':'old'},
                {'appId':'2','name':'partial','status':'partial','warnings':['warning']},
                {'appId':'3','name':'failed','status':'failed','error':'unavailable'},
                {'appId':'4','name':'skipped','status':'skipped','reason':'non-java'},
                {'appId':'5','name':'excluded','status':'failed','error':'仅支持 Codeup HTTPS 仓库'}]}
        worker.config_single_job = {'status':'idle'}
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), \
             patch.object(service,'credentials',return_value=SAVED_ACCESS), \
             patch.object(sync,'catalog_app_ids',return_value=['1','2','3','4','5','6']), \
             patch.object(service.threading,'Thread') as thread:
            service.write(Path(d)/'versions/v1/repositories.json', {'repos':[]})
            service.write(Path(d)/'application-config-exclusions.json', {'schemaVersion':1,'applications':[{'appId':'5'}]})
            job = worker.start_config_sync({'retryFailed':True})['job']
            self.assertEqual([(r['appId'],r['status']) for r in job['results']], [('1','ready'),('5','skipped')])
            self.assertEqual(job['results'][0]['snapshotVersion'],'old')
            self.assertEqual(job['results'][1]['skipReason'],'USER_EXCLUDED')
            self.assertEqual(job['scopeAppIds'],['1','2','3','4','5','6'])
            self.assertEqual((job['progress']['total'],job['progress']['completed']), (6,2))
            self.assertEqual(thread.call_args.kwargs['args'][-1], ['5'])

    def test_batch_skips_excluded_and_retries_partial_failed_skipped_and_pending(self):
        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params):
                return [{'native_key_json':'{"appId":"'+str(i)+'"}'} for i in range(1,7)]
        apps=[{'id':str(i),'name':'app'+str(i),'appType':'app','repository':'https://codeup.aliyun.com/org/repo.git'} for i in range(1,7)]
        old=[{'appId':'1','name':'app1','status':'ready'}]
        calls=[]; results=[]
        def sync_one(app, repo, access, output, progress, cache, **source):
            calls.append(app['id']); return {'appId':app['id'],'name':app['name'],'status':'ready'}
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'sync_one',side_effect=sync_one):
            counts=sync.run(Path(d),Store(),'v1',apps,[{'url':apps[0]['repository']}], ACCESS,lambda c,r:results.append(r),
                            previous_results=old, scope_ids=['1','2','3','4','5','6'], excluded_ids=['5'])
        self.assertEqual(calls,['2','3','4','6'])
        self.assertEqual([r['appId'] for r in results if r['status']=='skipped'], ['5'])
        self.assertEqual((counts['completed'],counts['ready'],counts['skipped']), (6,5,1))

    def test_retry_completed_task_can_use_new_snapshot_without_repeating_ready(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock(); worker.catalog_store = object(); worker.config_single_job = {'status':'idle'}
        worker.catalog_context = lambda: ('v2', b'{"apps":[]}')
        worker.config_sync_job = {'status':'partial','version':'v1','progress':{'total':3,'completed':3},'results':[
            {'appId':'1','name':'ready','status':'ready','snapshotVersion':'v1'},
            {'appId':'2','name':'partial','status':'partial'}, {'appId':'3','name':'skipped','status':'skipped'}]}
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), \
             patch.object(service,'credentials',return_value=SAVED_ACCESS), patch.object(service.threading,'Thread'):
            service.write(Path(d)/'versions/v2/repositories.json',{'repos':[]})
            job=worker.start_config_sync({'retryFailed':True})['job']
            self.assertEqual(job['version'],'v2')
            self.assertEqual([(r['appId'],r['snapshotVersion']) for r in job['results']],[('1','v1')])
            self.assertEqual(job['scopeAppIds'],['1','2','3'])

    def test_retry_interrupted_task_rejects_unknown_old_scope_after_snapshot_change(self):
        import service
        worker = service.Service.__new__(service.Service)
        worker.lock = threading.RLock(); worker.catalog_store = object(); worker.config_single_job = {'status':'idle'}
        worker.catalog_context = lambda: ('v2', b'{"apps":[]}')
        worker.config_sync_job = {'status':'failed','version':'v1','progress':{'total':2,'completed':1},'results':[{'appId':'1','status':'ready'}]}
        with tempfile.TemporaryDirectory() as d, patch.object(service,'DATA',Path(d)), patch.object(service,'credentials',return_value=SAVED_ACCESS):
            service.write(Path(d)/'versions/v2/repositories.json',{'repos':[]})
            with self.assertRaisesRegex(ValueError,'未记录完整范围'): worker.start_config_sync({'retryFailed':True})

    def test_full_sync_exclusion_skips_before_reading_repository(self):
        class Store:
            source_key='source'
            def connection(self):
                class Context:
                    def __enter__(self): return None
                    def __exit__(self, *args): pass
                return Context()
            def execute(self, conn, sql, params): return [{'native_key_json':'{"appId":"7"}'}]
        results=[]
        with tempfile.TemporaryDirectory() as d, patch.object(sync,'Codeup',side_effect=AssertionError('unexpected network')):
            counts=sync.run(Path(d),Store(),'v1',[{'id':'7','name':'app','appType':'app'}],[],ACCESS,lambda c,r:results.append(r),excluded_ids=['7'])
        self.assertEqual(counts['skipped'],1)
        self.assertEqual(results[0]['skipReason'],'USER_EXCLUDED')

if __name__ == '__main__': unittest.main()
