import base64
import hashlib
import gzip
import json
from pathlib import Path
import tempfile
import threading
import unittest
import datetime as dt
import subprocess
import sys
import time
from unittest.mock import patch, Mock
import kong_log_scheduled_sync as sync


class TransferTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name);self.folder=self.root/'cache';self.folder.mkdir();self.work=self.root/'work'
        self.now_ns=time.time_ns()
        self.files={'access.log':b'abcdefghij'}
        self.entry={'name':'access.log','dev':1,'ino':2,'size':10,'mtimeNs':100}
        self.requests=[]
    def remote(self,terminal,request):
        self.requests.append(request)
        if request['op']=='list':return {'files':[self.entry],'errors':0}
        b=self.files[request['name']][request['offset']:request['offset']+request['count']]
        return {'data':base64.b64encode(b).decode(),'sha256':hashlib.sha256(b).hexdigest()}
    def test_slices_resume_and_increment(self):
        manifest={}
        with patch.object(sync.time,'sleep'):
            result=sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote,max_bytes=4)
            self.assertFalse(result['complete']);self.assertFalse((self.folder/'access.log').exists())
            result=sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote,max_bytes=20)
            self.assertTrue(result['complete']);self.assertEqual((self.folder/'access.log').read_bytes(),b'abcdefghij')
            self.files['access.log']+=b'klm';self.entry={**self.entry,'size':13,'mtimeNs':101};self.requests=[]
            result=sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote,max_bytes=20)
            self.assertTrue(result['complete']);self.assertEqual((self.folder/'access.log').read_bytes(),b'abcdefghijklm')
            chunks=[r for r in self.requests if r['op']=='chunk'];self.assertEqual(chunks[-1]['offset'],10)

    def test_stop_preserves_checkpoint_and_resume(self):
        cancel=threading.Event();manifest={}
        with patch.object(sync,'CHUNK',4),patch.object(sync.time,'sleep'):
            with self.assertRaises(sync.SyncPaused):
                sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote,cancel=cancel,progress=lambda *_:cancel.set())
            self.assertFalse((self.folder/'access.log').exists())
            self.assertEqual(next(self.work.glob('*.part')).read_bytes(),b'abcd')
            cancel.clear();result=sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote,cancel=cancel)
        self.assertTrue(result['complete']);self.assertEqual((self.folder/'access.log').read_bytes(),b'abcdefghij')
    def test_rotation_never_appends_new_file_to_old(self):
        manifest={'access.log':{'identity':{'dev':1,'ino':2,'size':3,'mtimeNs':1},'sha256':hashlib.sha256(b'old').hexdigest()}}
        (self.folder/'access.log').write_bytes(b'old')
        with self.assertRaisesRegex(ValueError,'轮转'):
            sync.transfer_slice(None,{**self.entry,'ino':3},self.folder,self.work,manifest,remote=self.remote)
        self.assertEqual((self.folder/'access.log').read_bytes(),b'old')

    def test_interrupted_transfer_does_not_merge_replaced_source(self):
        manifest={}
        with patch.object(sync.time,'sleep'):
            self.assertFalse(sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote,max_bytes=4)['complete'])
            with self.assertRaisesRegex(ValueError,'身份发生变化'):
                sync.transfer_slice(None,{**self.entry,'ino':99},self.folder,self.work,manifest,remote=self.remote,max_bytes=4)
        self.assertFalse((self.folder/'access.log').exists())
        self.assertEqual(next(self.work.glob('*.part')).read_bytes(),b'abcd')

    def test_low_disk_space_keeps_existing_cache(self):
        with patch.object(sync.shutil,'disk_usage',return_value=Mock(free=0)):
            with self.assertRaisesRegex(OSError,'空间不足'):
                sync.transfer_slice(None,self.entry,self.folder,self.work,{},remote=self.remote)
        self.assertFalse((self.folder/'access.log').exists())

    def test_archive_confirms_live_prefix_before_daily_shards_replace_it(self):
        line=b'192.0.2.1 - - [26/Nov/2026:12:00:00 +0800] "GET /x HTTP/1.1" 200 1 "-" "a"\n'
        sha=hashlib.sha256(line).hexdigest(); (self.folder/'access.log').write_bytes(line)
        manifest={'access.log':{'identity':{'dev':1,'ino':2,'size':len(line),'mtimeNs':1},'size':len(line),'sha256':sha}}
        sync.retire_live(self.folder,manifest)
        self.assertFalse((self.folder/'access.log').exists())
        name='access.log-20261127.gz'; raw=gzip.compress(line+line); (self.folder/name).write_bytes(raw)
        manifest[name]={'identity':{'dev':1,'ino':3,'size':len(raw),'mtimeNs':3},'sha256':hashlib.sha256(raw).hexdigest()}
        (self.folder/'manifest.json').write_text(json.dumps(manifest))
        self.assertEqual(sync.segment_archive(self.folder,name,manifest),1)
        paths,warnings=sync.read_cached_paths(self.folder)
        self.assertEqual(warnings,[]);self.assertEqual(len(paths),1)
        self.assertEqual(gzip.decompress(paths[0].read_bytes()),line+line)
        self.assertFalse((self.folder/name).exists())

    def test_unmatched_old_generation_is_retained_and_reported(self):
        old=b'old log\n'; sha=hashlib.sha256(old).hexdigest();(self.folder/'access.log').write_bytes(old)
        manifest={'access.log':{'identity':{'dev':1,'ino':2,'size':len(old),'mtimeNs':1},'size':len(old),'sha256':sha}}
        sync.retire_live(self.folder,manifest)
        self.assertTrue((self.folder/'pending'/(sha+'.log')).exists())
        self.assertTrue(sync.read_cached_paths(self.folder)[1])

    def test_scheduler_configuration_and_one_shot_handoff(self):
        scheduler=sync.Scheduler(self.root)
        self.assertEqual(len(scheduler.view()['gateways']),4)
        self.assertFalse(scheduler.view()['config']['enabled'])
        with self.assertRaises(ValueError):scheduler.settings({'enabled':True,'retentionMonths':3,'rateBytesPerSecond':262144})
        scheduler.settings({'enabled':False,'retentionMonths':1,'rateBytesPerSecond':65536})
        self.assertFalse(scheduler.view()['config']['enabled'])
        p=self.root/'checks'/'kong-rotation-watch'/'old'/'state.json';p.parent.mkdir(parents=True)
        p.write_text(json.dumps({'gateway':'10.58.16.5','status':'downloading'}))
        self.assertTrue(sync.one_shot_pending(self.root,'10.58.16.5'))
        p.write_text(json.dumps({'gateway':'10.58.16.5','status':'completed'}))
        self.assertFalse(sync.one_shot_pending(self.root,'10.58.16.5'))
        scheduler._bind_gateway('10.179.4.73','asset-a')
        scheduler._bind_gateway('10.179.4.73','asset-a')
        with self.assertRaisesRegex(ValueError,'资产身份变化'):scheduler._bind_gateway('10.179.4.73','asset-b')

    def test_end_to_end_live_then_stable_archive_and_cleanup(self):
        ip='10.179.4.220';version='v1';snap=self.root/'versions'/version;snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':version}))
        (snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        now=dt.datetime.now(sync.TZ);stamp=now.strftime('%d/%b/%Y:%H:%M:%S %z')
        line=('192.0.2.1 - - ['+stamp+'] "GET /x HTTP/1.1" 200 1 "-" "a"\n').encode()
        raw=gzip.compress(line);name='access.log-20261127.gz'
        files={'access.log':line,name:raw}
        entries=[{'name':'access.log','dev':1,'ino':2,'size':len(line),'mtimeNs':self.now_ns},
                 {'name':name,'dev':1,'ino':3,'size':len(raw),'mtimeNs':101}]
        def remote(terminal,request):
            if request['op']=='list':return {'files':entries,'errors':0}
            data=files[request['name']][request['offset']:request['offset']+request['count']]
            return {'data':base64.b64encode(data).decode(),'sha256':hashlib.sha256(data).hexdigest()}
        scheduler=sync.Scheduler(self.root);scheduler.config['enabled']=True;terminal=Mock()
        with patch.object(sync,'check_priority_tools'),patch.object(sync.watch,'connect',return_value=(terminal,'asset')),patch.object(sync.watch,'entries',return_value=entries),patch.object(sync.watch,'gzip_running',return_value=False),patch.object(sync.watch,'low_priority_remote',side_effect=remote),patch.object(sync.time,'sleep'):
            first=scheduler.sync_gateway(ip);self.assertTrue(first['backlog'])
            scheduler.status['gateways'][ip]['archiveSeen'][name]['at']-=121
            second=scheduler.sync_gateway(ip);self.assertTrue(second['backlog'])
            scheduler.local_threads[ip].join(timeout=5)
        folder=self.root/'kong-access-logs'/'PRODUCT'/sync.key_for('asset',ip)
        paths,warnings=sync.read_cached_paths(folder)
        self.assertEqual(warnings,['活动日志连续性尚待归档核验'])
        self.assertEqual(len(paths),2)

    def test_rotation_waits_for_archive_and_does_not_double_count(self):
        ip='10.179.4.220';version='v1';snap=self.root/'versions'/version;snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':version}))
        (snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        stamp=dt.datetime.now(sync.TZ).strftime('%d/%b/%Y:%H:%M:%S %z')
        old=('192.0.2.1 - - ['+stamp+'] "GET /old HTTP/1.1" 200 1 "-" "a"\n').encode()
        new=('192.0.2.1 - - ['+stamp+'] "GET /new HTTP/1.1" 200 1 "-" "a"\n').encode()
        name='access.log-20261127.gz';archived=gzip.compress(old+old)
        folder=self.root/'kong-access-logs'/'PRODUCT'/sync.key_for('asset',ip);folder.mkdir(parents=True)
        (folder/'access.log').write_bytes(old)
        (folder/'manifest.json').write_text(json.dumps({'access.log':{'identity':{'dev':1,'ino':2,'size':len(old),'mtimeNs':10},'size':len(old),'sha256':hashlib.sha256(old).hexdigest()}}))
        entries=[{'name':'access.log','dev':1,'ino':4,'size':len(new),'mtimeNs':self.now_ns},{'name':name,'dev':1,'ino':5,'size':len(archived),'mtimeNs':21}]
        files={'access.log':new,name:archived}
        def remote(terminal,request):
            if request['op']=='list':return {'files':entries,'errors':0}
            data=files[request['name']][request['offset']:request['offset']+request['count']]
            return {'data':base64.b64encode(data).decode(),'sha256':hashlib.sha256(data).hexdigest()}
        scheduler=sync.Scheduler(self.root);scheduler.config['enabled']=True
        with patch.object(sync,'check_priority_tools'),patch.object(sync.watch,'connect',return_value=(Mock(),'asset')),patch.object(sync.watch,'entries',return_value=entries),patch.object(sync.watch,'gzip_running',return_value=False),patch.object(sync.watch,'low_priority_remote',side_effect=remote),patch.object(sync.time,'sleep'):
            scheduler.sync_gateway(ip)
            self.assertTrue(list((folder/'pending').glob('*.json')))
            scheduler.status['gateways'][ip]['archiveSeen'][name]['at']-=121
            scheduler.sync_gateway(ip)
            scheduler.local_threads[ip].join(timeout=5)
        paths,warnings=sync.read_cached_paths(folder)
        self.assertFalse(list((folder/'pending').glob('*.json')))
        self.assertEqual(len(paths),2)
        content=b''.join(gzip.decompress(p.read_bytes()) if p.suffix=='.gz' else p.read_bytes() for p in paths)
        self.assertEqual(content.count(b'/old'),2);self.assertEqual(content.count(b'/new'),1)

    def test_same_inode_rewritten_live_is_quarantined_before_restart(self):
        ip='10.179.4.220';version='v1';snap=self.root/'versions'/version;snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':version}))
        (snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        folder=self.root/'kong-access-logs'/'PRODUCT'/sync.key_for('asset',ip);folder.mkdir(parents=True)
        old=b'old';(folder/'access.log').write_bytes(old)
        (folder/'manifest.json').write_text(json.dumps({'access.log':{'identity':{'dev':1,'ino':2,'size':3,'mtimeNs':10},'size':3,'sha256':hashlib.sha256(old).hexdigest()}}))
        data=b'new contents';entry={'name':'access.log','dev':1,'ino':2,'size':len(data),'mtimeNs':self.now_ns}
        def remote(terminal,request):
            if request['op']=='list':return {'files':[entry],'errors':0}
            part=data[request['offset']:request['offset']+request['count']]
            return {'data':base64.b64encode(part).decode(),'sha256':hashlib.sha256(part).hexdigest()}
        scheduler=sync.Scheduler(self.root)
        with patch.object(sync,'check_priority_tools'),patch.object(sync.watch,'connect',return_value=(Mock(),'asset')),patch.object(sync.watch,'entries',return_value=[entry]),patch.object(sync.watch,'low_priority_remote',side_effect=remote),patch.object(sync.time,'sleep'):
            result=scheduler.sync_gateway(ip)
        self.assertEqual((folder/'access.log').read_bytes(),data)
        self.assertTrue(any('旧代次等待归档' in x for x in result['warnings']))
        self.assertEqual(next((folder/'pending').glob('*.log')).read_bytes(),old)

    def test_bad_archive_is_preserved(self):
        name='access.log-20261127.gz';data=b'not-gzip';(self.folder/name).write_bytes(data)
        manifest={name:{'identity':{'dev':1,'ino':1,'size':len(data),'mtimeNs':1},'sha256':hashlib.sha256(data).hexdigest()}}
        with self.assertRaises((OSError,ValueError)):sync.segment_archive(self.folder,name,manifest)
        self.assertTrue((self.folder/name).exists());self.assertIn(name,manifest)

    def test_identical_archive_names_share_one_daily_representation(self):
        content=b'192.0.2.1 - - [26/Nov/2026:12:00:00 +0800] "GET /x HTTP/1.1" 200 1 "-" "a"\n'
        manifest={}
        entries=[]
        for inode,name in enumerate(('access.log-20261126.gz','access.log.1.gz'),1):
            raw=gzip.compress(content,mtime=inode)
            (self.folder/name).write_bytes(raw)
            entry={'name':name,'dev':1,'ino':inode,'size':len(raw),'mtimeNs':inode};entries.append(entry)
            manifest[name]={'identity':sync.identity(entry),'sha256':hashlib.sha256(raw).hexdigest()}
            (self.folder/'manifest.json').write_text(json.dumps(manifest))
            sync.segment_archive(self.folder,name,manifest)
            manifest=json.loads((self.folder/'manifest.json').read_text())
        index=json.loads((self.folder/'daily-index.json').read_text())
        self.assertTrue(all(sync.indexed_archive(index,e) for e in entries))
        self.assertEqual(len(sync.read_cached_paths(self.folder)[0]),1)

    def test_resync_same_archive_keeps_daily_files_and_rejects_changed_identity(self):
        name='access.log-20261127.gz'
        line=b'192.0.2.1 - - [26/Nov/2026:12:00:00 +0800] "GET /x HTTP/1.1" 200 1 "-" "a"\n'
        raw=gzip.compress(line); (self.folder/name).write_bytes(raw)
        entry={'name':name,'dev':1,'ino':3,'size':len(raw),'mtimeNs':3}
        manifest={name:{'identity':sync.identity(entry),'sha256':hashlib.sha256(raw).hexdigest()}}
        (self.folder/'manifest.json').write_text(json.dumps(manifest))
        sync.segment_archive(self.folder,name,manifest)
        index=json.loads((self.folder/'daily-index.json').read_text())
        paths,_=sync.cached_records(self.folder); original=paths[0][0].read_bytes()
        self.assertTrue(sync.indexed_archive(index,entry))
        with self.assertRaisesRegex(ValueError,'身份已变化'): sync.indexed_archive(index,{**entry,'ino':4})
        self.assertEqual(paths[0][0].read_bytes(),original)

    def test_recover_after_atomic_data_rename_before_manifest_update(self):
        data=b'abcdefghij';digest=hashlib.sha256(data).hexdigest();self.work.mkdir()
        (self.folder/'access.log').write_bytes(data)
        tag=hashlib.sha256(b'access.log').hexdigest()[:24]
        (self.work/(tag+'.json')).write_text(json.dumps({'name':'access.log','identity':{'dev':1,'ino':2,'size':10,'mtimeNs':100},'offset':10,'sha256':digest}))
        manifest={}
        with patch.object(sync.time,'sleep'):
            result=sync.transfer_slice(None,self.entry,self.folder,self.work,manifest,remote=self.remote)
        self.assertTrue(result['reused']);self.assertEqual(manifest['access.log']['sha256'],digest)
        self.assertFalse((self.work/(tag+'.json')).exists())

    def test_scheduler_coalesces_missed_slots_and_running_work(self):
        scheduler=sync.Scheduler(self.root)
        scheduler.config['enabled']=True
        made=[]
        class FakeThread:
            def __init__(self,*args,**kwargs):self.alive=False;made.append(self)
            def start(self):self.alive=True
            def is_alive(self):return self.alive
        with patch.object(sync.threading,'Thread',FakeThread):
            scheduler.tick(dt.datetime(2026,11,26,23,50,tzinfo=sync.TZ))
            self.assertEqual(len(made),4)
            scheduler.tick(dt.datetime(2026,11,26,23,55,tzinfo=sync.TZ))
            self.assertEqual(len(made),4)
            scheduler.tick(dt.datetime(2026,11,27,0,20,tzinfo=sync.TZ))
            self.assertEqual(len(made),4)
        self.assertTrue(all(scheduler.status['gateways'][ip]['rerun'] for ip in sync.GATEWAYS))

    def test_scheduler_starts_only_after_manual_enable_and_remembers_setting(self):
        scheduler=sync.Scheduler(self.root)
        with patch.object(sync.threading,'Thread') as thread:
            scheduler.tick(dt.datetime(2026,11,26,23,50,tzinfo=sync.TZ))
            thread.assert_not_called()
        scheduler.settings({'enabled':True,'retentionMonths':2,'rateBytesPerSecond':262144})
        self.assertTrue(sync.Scheduler(self.root).view()['config']['enabled'])

    def test_disable_cancels_running_generation_and_reenable_wakes(self):
        scheduler=sync.Scheduler(self.root);payload={'enabled':True,'retentionMonths':2,'rateBytesPerSecond':262144}
        scheduler.settings(payload);old=scheduler.cancel;self.assertTrue(scheduler.wake.is_set())
        scheduler.status['lastSlot']=123;scheduler.wake.clear();scheduler.settings({**payload,'enabled':False})
        self.assertTrue(old.is_set());self.assertTrue(scheduler.wake.is_set())
        scheduler.wake.clear();scheduler.settings(payload)
        self.assertIsNot(old,scheduler.cancel);self.assertFalse(scheduler.cancel.is_set());self.assertIsNone(scheduler.status['lastSlot']);self.assertTrue(scheduler.wake.is_set())
        with self.assertRaises(sync.SyncPaused):sync.check_cancelled(old)

    def test_archive_age_uses_filename_then_mtime(self):
        recent=int(dt.datetime(2026,11,27,12,tzinfo=sync.TZ).timestamp()*1e9)
        self.assertEqual(sync.archive_date({'name':'access.log-20260926.gz','mtimeNs':recent}),dt.date(2026,9,26))
        self.assertEqual(sync.archive_date({'name':'access.log.1.gz','mtimeNs':recent}),dt.date(2026,11,27))
        self.assertIsNone(sync.archive_date({'name':'access.log-20261399.gz','mtimeNs':recent}))
        self.assertIsNone(sync.archive_date({'name':'access.log','mtimeNs':0}))

    def test_old_files_are_not_downloaded(self):
        ip='10.179.4.220';snap=self.root/'versions'/'v1';snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':'v1'}));(snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        old=int(dt.datetime(2020,1,1,tzinfo=sync.TZ).timestamp()*1e9)
        entries=[{'name':'access.log','dev':1,'ino':2,'size':9,'mtimeNs':old}, {'name':'access.log-20200101.gz','dev':1,'ino':3,'size':9,'mtimeNs':old}]
        scheduler=sync.Scheduler(self.root);scheduler.config['enabled']=True
        with patch.object(sync,'check_priority_tools'),patch.object(sync.watch,'connect',return_value=(Mock(),'asset')),patch.object(sync.watch,'entries',return_value=entries),patch.object(sync.watch,'low_priority_remote') as remote:
            result=scheduler.sync_gateway(ip)
        remote.assert_not_called();self.assertIn('超过保留期',result['warnings'][0])

    def test_manual_delete_updates_index_and_rejects_stale_or_forged_selection(self):
        ip='10.179.4.220';snap=self.root/'versions'/'v1';snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':'v1'}))
        (snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        folder=self.root/'kong-access-logs'/'PRODUCT'/sync.key_for('asset',ip);digest='a'*64
        daily=folder/'daily'/digest;daily.mkdir(parents=True);path=daily/'2026-11-26.gz';path.write_bytes(b'original')
        ident={'dev':1,'ino':1,'size':1,'mtimeNs':1}
        (folder/'daily-index.json').write_text(json.dumps({'version':1,'sources':{digest:{'sourceName':'access.log-20261127.gz','sourceIdentity':ident,'days':['2026-11-26'],'counts':{'2026-11-26':1},'sha256':{'2026-11-26':'x'}}}}))
        scheduler=sync.Scheduler(self.root)
        item=next(x for x in scheduler.view()['gateways'] if x['ip']==ip)['files'][0]
        selected=[{'key':item['key'],'version':item['version']}]
        path.write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError,'变化'):scheduler.delete_files(ip,selected)
        with self.assertRaises(ValueError):scheduler.delete_files(ip,[{'key':'archive:../../etc/passwd','version':'x'}])
        item=next(x for x in scheduler.view()['gateways'] if x['ip']==ip)['files'][0]
        result=scheduler.delete_files(ip,[{'key':item['key'],'version':item['version']}])
        self.assertEqual(len(result['deleted']),1);self.assertFalse(path.exists())
        index=json.loads((folder/'daily-index.json').read_text());self.assertEqual(index['sources'][digest]['days'],[])
        self.assertTrue(sync.indexed_archive(index,{'name':'access.log-20261127.gz',**ident}))

    def test_remote_directory_is_read_only_and_closes_terminal(self):
        ip='10.179.4.220';snap=self.root/'versions'/'v1';snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':'v1'}))
        (snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        scheduler=sync.Scheduler(self.root);terminal=Mock()
        with patch.object(sync.watch,'connect',return_value=(terminal,'asset')),patch.object(sync,'check_priority_tools'),patch.object(sync.watch,'low_priority_remote',return_value={'path':'/usr/local/kong/logs','files':[{'name':'access.log'}],'total':1,'errors':0,'truncated':False}) as remote:
            result=scheduler.remote_directory(ip)
        self.assertEqual(result['files'][0]['name'],'access.log');remote.assert_called_once_with(terminal,{'op':'directory'});terminal.close.assert_called_once()
        with self.assertRaises(ValueError):scheduler.remote_directory('127.0.0.1')

    def test_remote_directory_script_lists_entries_without_following_links(self):
        script=Path(__file__).parent/'environment_inspection'/'kong_log_remote.py'
        root=self.root/'logs';root.mkdir();(root/'access.log').write_bytes(b'hello');(root/'other').mkdir()
        (root/'link').symlink_to(root/'access.log')
        fixture=script.read_text().replace("root = '/usr/local/kong/logs'",'root = '+repr(str(root)))
        request=base64.b64encode(json.dumps({'op':'directory'}).encode()).decode()
        proc=subprocess.run([sys.executable,'-c',fixture,request],capture_output=True,text=True,check=True)
        result=json.loads(proc.stdout.split('\t',1)[1]);files={entry['name']:entry for entry in result['files']}
        self.assertEqual(files['access.log']['size'],5);self.assertEqual(files['other']['kind'],'directory');self.assertEqual(files['link']['kind'],'symlink')

    def test_delete_is_blocked_while_gateway_sync_holds_lock(self):
        import fcntl
        ip='10.179.4.220';snap=self.root/'versions'/'v1';snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':'v1'}));(snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        folder=self.root/'kong-access-logs'/'PRODUCT'/sync.key_for('asset',ip);folder.mkdir(parents=True)
        (folder/'access.log').write_bytes(b'hello');(folder/'manifest.json').write_text(json.dumps({'access.log':{}}))
        scheduler=sync.Scheduler(self.root);item=next(x for x in scheduler.view()['gateways'] if x['ip']==ip)['files'][0]
        with (folder.parent/(folder.name+'.lock')).open('a') as lock:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            with self.assertRaisesRegex(ValueError,'正在同步'):scheduler.delete_files(ip,[{'key':item['key'],'version':item['version']}])
        self.assertTrue((folder/'access.log').exists())

    def test_restart_marks_running_work_and_partition_for_resume(self):
        root=self.root/'kong-log-schedule';root.mkdir()
        (root/'status.json').write_text(json.dumps({'lastSlot':123,'history':[], 'gateways':{'10.179.4.220':{'status':'running','segmentStatus':'running'}}}))
        scheduler=sync.Scheduler(self.root)
        item=scheduler.status['gateways']['10.179.4.220']
        self.assertEqual(item['status'],'interrupted');self.assertEqual(item['segmentStatus'],'interrupted')
        self.assertTrue(item['backlog']);self.assertIsNone(scheduler.status['lastSlot'])

    def test_corrupt_configuration_and_state_fail_closed(self):
        root=self.root/'kong-log-schedule';root.mkdir()
        (root/'config.json').write_text(json.dumps({'enabled':True,'retentionMonths':-1,'rateBytesPerSecond':262144}))
        scheduler=sync.Scheduler(self.root)
        self.assertFalse(scheduler.config['enabled']);self.assertTrue(scheduler.config_error)
        scheduler.settings({'enabled':True,'retentionMonths':2,'rateBytesPerSecond':262144})
        self.assertFalse(scheduler.config_error)
        (root/'status.json').write_text('{broken')
        scheduler=sync.Scheduler(self.root)
        self.assertTrue(scheduler.state_error);self.assertFalse(scheduler.config['enabled'])
        with self.assertRaisesRegex(ValueError,'状态损坏'):scheduler.settings({'enabled':True,'retentionMonths':2,'rateBytesPerSecond':262144})
        self.assertEqual((root/'status.json').read_text(),'{broken')

    def test_unfinished_one_shot_blocks_only_its_gateway(self):
        p=self.root/'checks'/'kong-rotation-watch'/'job'/'state.json';p.parent.mkdir(parents=True)
        p.write_text(json.dumps({'gateway':'10.58.16.5','status':'downloading'}))
        scheduler=sync.Scheduler(self.root)
        result=scheduler.sync_gateway('10.58.16.5')
        self.assertIn('一次性轮转任务尚未完成',result['warnings'][0])

    def test_large_local_segmentation_does_not_block_next_live_sync(self):
        ip='10.179.4.220';version='v1';snap=self.root/'versions'/version;snap.mkdir(parents=True)
        (self.root/'current.json').write_text(json.dumps({'id':version}))
        (snap/'jumpserver-snapshot.json').write_text(json.dumps({'assets':[{'id':'asset','ip':ip}]}))
        folder=self.root/'kong-access-logs'/'PRODUCT'/sync.key_for('asset',ip);folder.mkdir(parents=True)
        name='access.log-20261127.gz';archive=gzip.compress(b'archive');(folder/name).write_bytes(archive)
        entry={'name':name,'dev':1,'ino':4,'size':len(archive),'mtimeNs':1}
        manifest={name:{'identity':sync.identity(entry),'sha256':hashlib.sha256(archive).hexdigest()}}
        (folder/'manifest.json').write_text(json.dumps(manifest))
        live={'name':'access.log','dev':1,'ino':2,'size':3,'mtimeNs':self.now_ns};data={'access.log':b'one',name:archive}
        def remote(terminal,request):
            if request['op']=='list':return {'files':[live,entry],'errors':0}
            part=data[request['name']][request['offset']:request['offset']+request['count']]
            return {'data':base64.b64encode(part).decode(),'sha256':hashlib.sha256(part).hexdigest()}
        started=threading.Event();release=threading.Event()
        def slow_prepare(*args,**kwargs):
            started.set();release.wait(5);raise ValueError('fixture stop')
        scheduler=sync.Scheduler(self.root)
        with patch.object(sync,'check_priority_tools'),patch.object(sync.watch,'connect',return_value=(Mock(),'asset')),patch.object(sync.watch,'entries',side_effect=lambda _:[live,entry]),patch.object(sync.watch,'low_priority_remote',side_effect=remote),patch.object(sync,'prepare_archive',side_effect=slow_prepare),patch.object(sync.time,'sleep'):
            scheduler.sync_gateway(ip);self.assertTrue(started.wait(1))
            data['access.log']=b'onetwo';live['size']=6;live['mtimeNs']=self.now_ns+1
            scheduler.sync_gateway(ip)
            self.assertEqual((folder/'access.log').read_bytes(),b'onetwo')
            release.set();scheduler.local_threads[ip].join(5)

    def test_increasing_retention_during_partition_keeps_raw_archive(self):
        scheduler=sync.Scheduler(self.root);scheduler.config['enabled']=True;scheduler.config['retentionMonths']=2
        old_cutoff=sync.segments.subtract_months(dt.datetime.now(sync.TZ).date(),1).isoformat()
        source=self.folder/'access.log-20261127.gz';source.write_bytes(b'raw')
        with patch.object(sync,'prepare_archive',return_value={'cutoff':old_cutoff,'staging':None}),patch.object(sync,'publish_archive') as publish:
            scheduler._segment_worker('10.179.4.220',self.folder,source.name,{},old_cutoff)
        publish.assert_not_called();self.assertTrue(source.exists())
        self.assertEqual(scheduler.status['gateways']['10.179.4.220']['segmentStatus'],'failed')

    def test_disabling_during_partition_keeps_raw_archive(self):
        scheduler=sync.Scheduler(self.root);scheduler.config['enabled']=False
        source=self.folder/'access.log-20261127.gz';source.write_bytes(b'raw')
        with patch.object(sync,'prepare_archive',return_value={'cutoff':None,'staging':None}),patch.object(sync,'publish_archive') as publish:
            scheduler._segment_worker('10.179.4.220',self.folder,source.name,{},None)
        publish.assert_not_called();self.assertTrue(source.exists())

    def test_missing_priority_tools_stops_sync(self):
        terminal=Mock();terminal.run.return_value=(1,'')
        with self.assertRaisesRegex(ValueError,'ionice'):
            sync.check_priority_tools(terminal)

if __name__=='__main__':unittest.main()
