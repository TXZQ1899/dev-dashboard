"""Bounded, resumable Kong AccessLog synchronisation for the settings scheduler."""
import base64
import datetime as dt
import fcntl
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import threading
import time
from zoneinfo import ZoneInfo

import kong_log_segments as segments
import kong_rotation_watch as watch

TZ = ZoneInfo('Asia/Shanghai')
GATEWAYS = ('10.179.4.220','10.179.4.73','10.58.16.5','10.58.6.145')
CHUNK = 262144
ARCHIVE = re.compile(r'access\.log(?:-\d{8}(?:\.gz)?|\.\d+(?:\.gz)?|\.gz)\Z')


class SyncPaused(Exception):
    pass


def check_cancelled(event):
    if event is not None and event.is_set():raise SyncPaused('任务已停用，已保留断点')


def read(path, default):
    try: return json.loads(Path(path).read_text(encoding='utf8'))
    except FileNotFoundError: return default


def identity(entry):
    return {k:entry[k] for k in ('dev','ino','size','mtimeNs')}


def archive_date(entry):
    """Use the dated rotation name, or mtime when no date is present."""
    name=entry.get('name','')
    match=re.fullmatch(r'access\.log[-.](\d{8})(?:\.gz)?',name)
    if match:
        try:return dt.datetime.strptime(match.group(1),'%Y%m%d').date()
        except ValueError:return None
    stamp=entry.get('mtimeNs')
    if type(stamp) is not int or stamp<=0:return None
    try:return dt.datetime.fromtimestamp(stamp/1_000_000_000,TZ).date()
    except (OverflowError,OSError,ValueError):return None


def digest_file(path):
    h=hashlib.sha256()
    with open(path,'rb') as f:
        for data in iter(lambda:f.read(1024*1024),b''): h.update(data)
    return h.hexdigest()


def checkpoint(path, name, ident, offset, final_sha=None):
    count=min(CHUNK,offset);start=offset-count
    with Path(path).open('rb') as f:f.seek(start);tail=f.read(count)
    if len(tail)!=count:raise ValueError('断点文件不完整')
    result={'name':name,'identity':ident,'offset':offset,'tailOffset':start,'tailSha256':hashlib.sha256(tail).hexdigest()}
    if final_sha:result['finalSha256']=final_sha
    return result


def verify_checkpoint(path, saved):
    offset=saved.get('offset');start=saved.get('tailOffset')
    if not isinstance(offset,int) or not isinstance(start,int) or start<0 or start>offset or offset-start>CHUNK:return False
    with Path(path).open('rb') as f:f.seek(start);tail=f.read(offset-start)
    return len(tail)==offset-start and hashlib.sha256(tail).hexdigest()==saved.get('tailSha256')


def key_for(asset, ip):
    return hashlib.sha256((str(asset)+'\0'+ip).encode()).hexdigest()[:32]


def file_version(paths):
    values=[]
    for path in paths:
        path=Path(path)
        if path.is_symlink() or not path.is_file():raise ValueError('文件不存在或路径无效')
        st=path.stat();values.append([st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns])
    return hashlib.sha256(json.dumps(values,separators=(',',':')).encode()).hexdigest()


def one_shot_pending(data, ip):
    """Never race a user-started rotation watcher, including after restart."""
    root=Path(data)/'checks'/'kong-rotation-watch'
    for path in root.glob('*/state.json') if root.is_dir() else []:
        try: state=read(path,{})
        except (OSError,ValueError):
            if path.parent.name.startswith(ip.replace('.','-')+'-'):return True
            continue
        if state.get('gateway')==ip and state.get('status') not in ('completed','cancelled'):
            return True
    return False


def _safe_remote(remote, terminal, request):
    reply=remote(terminal,request)
    block=base64.b64decode(reply['data'],validate=True)
    if len(block)!=request['count'] or hashlib.sha256(block).hexdigest()!=reply.get('sha256'):
        raise ValueError('远端分块校验失败')
    return block


def check_priority_tools(terminal):
    rc,_=terminal.run('command -v ionice >/dev/null 2>&1 && command -v nice >/dev/null 2>&1',timeout=20)
    if rc:raise ValueError('网关缺少 ionice 或 nice，未开始下载')


def transfer_slice(terminal, entry, folder, work, manifest, *, remote=watch.low_priority_remote,
                   max_bytes=8*1024*1024, rate=262144, progress=lambda *_:None, cancel=None):
    """Transfer one source in a resumable slice, publishing only a full snapshot."""
    check_cancelled(cancel);folder,work=Path(folder),Path(work)
    if folder.is_symlink() or work.is_symlink() or work.parent.is_symlink(): raise ValueError('同步目录无效')
    work.mkdir(parents=True,exist_ok=True,mode=0o700)
    name=entry['name']; live=name=='access.log'
    if not live and not ARCHIVE.fullmatch(name): raise ValueError('日志名称无效')
    ident=identity(entry); tag=hashlib.sha256(name.encode()).hexdigest()[:24]
    part=work/(tag+'.part'); info=work/(tag+'.json')
    old=manifest.get(name) or {}; target=folder/name
    if part.is_symlink() or info.is_symlink() or target.is_symlink():raise ValueError('日志路径不能是符号链接')
    saved=read(info,{})
    if not live and old.get('identity')==ident and target.is_file() and target.stat().st_size==ident['size']:
        if digest_file(target)==old.get('sha256'): return {'complete':True,'reused':True,'bytes':0}
    if saved:
        previous=saved.get('identity') or {}
        same=(previous==ident) if not live else ((previous.get('dev'),previous.get('ino'))==(ident['dev'],ident['ino']) and ident['size']>=previous.get('size',0))
        if not same:
            # Preserve uncertain bytes; a replacement must not be merged with them.
            raise ValueError('传输中的日志身份发生变化，需核查')
        ident=previous
        pos=saved.get('offset',0)
        final_sha=saved.get('finalSha256') or saved.get('sha256')
        if not part.exists() and target.is_file() and pos==ident['size'] and target.stat().st_size==pos and digest_file(target)==final_sha:
            # Recovery after the data rename but before the manifest commit.
            manifest[name]={'identity':ident,'size':pos,'sha256':final_sha,'continuity':'INFERRED' if live else 'VERIFIED'}
            segments.atomic_json(folder/'manifest.json',manifest);info.unlink(missing_ok=True)
            return {'complete':True,'reused':True,'bytes':0}
        if not isinstance(pos,int) or pos<0 or not part.is_file() or part.stat().st_size<pos: raise ValueError('断点文件不完整')
        if part.stat().st_size>pos:
            with part.open('r+b') as f: f.truncate(pos)
        if not (verify_checkpoint(part,saved) if 'tailSha256' in saved else digest_file(part)==saved.get('sha256')): raise ValueError('断点摘要不一致')
    else:
        pos=0
        if part.exists(): raise ValueError('存在未登记的断点文件')
        if live and target.is_file() and old.get('identity'):
            prev=old['identity']
            if (prev.get('dev'),prev.get('ino'))!=(ident['dev'],ident['ino']) or target.stat().st_size>ident['size']:
                raise ValueError('活动日志已轮转，等待归档衔接')
            pos=target.stat().st_size
            if digest_file(target)!=old.get('sha256'): raise ValueError('活动日志缓存校验失败')
            if pos:
                count=min(65536,pos); offset=pos-count
                request={'op':'chunk','name':name,'dev':ident['dev'],'ino':ident['ino'],'length':ident['size'],'offset':offset,'count':count,'immutable':False}
                with target.open('rb') as f: f.seek(offset); tail=f.read(count)
                if _safe_remote(remote,terminal,request)!=tail: raise ValueError('活动日志连续性待核查')
            if pos==ident['size']: return {'complete':True,'reused':True,'bytes':0}
            if shutil.disk_usage(work).free < pos+segments.MIN_FREE: raise OSError('数据卷空间不足')
            shutil.copyfile(target,part); os.chmod(part,0o600)
        else:
            part.touch(mode=0o600,exist_ok=False)
        saved=checkpoint(part,name,ident,pos);segments.atomic_json(info,saved)
    if shutil.disk_usage(work).free < min(max_bytes,ident['size']-pos)+segments.MIN_FREE: raise OSError('数据卷空间不足')
    written=0
    with part.open('ab') as out:
        while pos<ident['size'] and written<max_bytes:
            check_cancelled(cancel)
            count=min(CHUNK,ident['size']-pos,max_bytes-written); begin=time.monotonic()
            request={'op':'chunk','name':name,'dev':ident['dev'],'ino':ident['ino'],'length':ident['size'],'offset':pos,'count':count,'immutable':not live}
            block=_safe_remote(remote,terminal,request); out.write(block);pos+=count;written+=count
            out.flush();os.fsync(out.fileno());segments.atomic_json(info,checkpoint(part,name,ident,pos))
            progress(name,pos,ident['size'])
            time.sleep(max(0,count/rate-(time.monotonic()-begin)))
    if pos<ident['size']: return {'complete':False,'bytes':written,'offset':pos,'size':ident['size']}
    check_cancelled(cancel)
    listing=remote(terminal,{'op':'list'}); current=next((x for x in listing.get('files',[]) if x.get('name')==name),None)
    if not current or ((not live and identity(current)!=ident) or (live and ((current['dev'],current['ino'])!=(ident['dev'],ident['ino']) or current['size']<ident['size']))):
        raise ValueError('同步期间文件发生轮转或改变')
    digest=digest_file(part)
    segments.atomic_json(info,checkpoint(part,name,ident,pos,final_sha=digest))
    os.replace(part,target);os.chmod(target,0o600)
    manifest[name]={'identity':ident,'size':ident['size'],'sha256':digest,
                    'continuity':'INFERRED' if live else 'VERIFIED'}
    segments.atomic_json(folder/'manifest.json',manifest);info.unlink(missing_ok=True)
    return {'complete':True,'reused':False,'bytes':written}


def retire_live(folder, manifest):
    """Quarantine a previous live generation until a verified archive covers it."""
    folder=Path(folder); record=manifest.get('access.log'); source=folder/'access.log'
    if not record: return
    if not source.is_file() or source.is_symlink(): raise ValueError('旧活动日志缺失，无法核查轮转')
    if digest_file(source)!=record.get('sha256'): raise ValueError('旧活动日志校验失败')
    pending=folder/'pending'
    if pending.is_symlink():raise ValueError('轮转待核查目录无效')
    pending.mkdir(exist_ok=True,mode=0o700)
    target=pending/(record['sha256']+'.log')
    if target.exists(): raise ValueError('旧活动日志待核查记录已存在')
    os.replace(source,target)
    segments.atomic_json(pending/(record['sha256']+'.json'),{'sha256':record['sha256'],'size':record['size'],'identity':record['identity']})
    manifest.pop('access.log');segments.atomic_json(folder/'manifest.json',manifest)


def archive_covers_prefix(archive, pending):
    pending=Path(pending); target_size=pending.stat().st_size
    if not target_size: return False
    expected=digest_file(pending);digest=hashlib.sha256();remaining=target_size
    opener=gzip.open if str(archive).endswith('.gz') else open
    with opener(archive,'rb') as source:
        while remaining:
            data=source.read(min(1024*1024,remaining))
            if not data:return False
            digest.update(data);remaining-=len(data)
    return digest.hexdigest()==expected


def prepare_archive(folder, name, record, cutoff=None, cancel=None):
    """Perform expensive decompression outside the gateway cache lock."""
    check_cancelled(cancel);folder=Path(folder);source=folder/name
    if not ARCHIVE.fullmatch(name) or not source.is_file() or source.is_symlink():raise ValueError('归档不可用')
    st=source.stat();fingerprint=(st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns)
    digest=digest_file(source);check_cancelled(cancel)
    if digest!=record.get('sha256'):raise ValueError('归档摘要不一致')
    matched=[];pending=folder/'pending'
    if pending.is_symlink():raise ValueError('轮转待核查目录无效')
    if pending.is_dir():
        for meta in pending.glob('*.json'):
            item=read(meta,{})
            if not re.fullmatch(r'[a-f0-9]{64}',str(item.get('sha256',''))):continue
            path=pending/(item['sha256']+'.log')
            if path.is_file() and not path.is_symlink() and archive_covers_prefix(source,path):matched.append(item['sha256'])
    output=folder/'daily';index=folder/'daily-index.json';value=read(index,{'version':1,'sources':{}})
    staging=None;counts={};hashes={};content_sha=None
    try:
        if digest not in value['sources']:
            staging,counts,content_sha=segments.split_archive(source,output,cutoff=cutoff,check=lambda:check_cancelled(cancel))
            hashes={day:digest_file(staging/(day+'.gz')) for day in counts}
        end=source.stat()
        if (end.st_dev,end.st_ino,end.st_size,end.st_mtime_ns)!=fingerprint:raise ValueError('归档在分片期间发生变化')
        return {'name':name,'digest':digest,'identity':record['identity'],'fingerprint':fingerprint,'cutoff':cutoff,
                'staging':staging,'counts':counts,'hashes':hashes,'contentSha256':content_sha,'matched':matched}
    except Exception:
        if staging and staging.exists():shutil.rmtree(staging,ignore_errors=True)
        raise


def publish_archive(folder, prepared):
    """Commit prepared shards while the caller holds the gateway lock."""
    folder=Path(folder);name=prepared['name'];digest=prepared['digest'];source=folder/name
    manifest=read(folder/'manifest.json',{});record=manifest.get(name) or {}
    if record.get('sha256')!=digest or record.get('identity')!=prepared['identity']:raise ValueError('归档记录已变化')
    if (folder/'pending').is_symlink():raise ValueError('轮转待核查目录无效')
    st=source.stat()
    if (st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns)!=prepared['fingerprint']:raise ValueError('归档文件已变化')
    output=folder/'daily';index=folder/'daily-index.json';value=read(index,{'version':1,'sources':{}})
    staging=prepared['staging']
    canonical=next((key for key,item in value['sources'].items() if prepared.get('contentSha256') and item.get('contentSha256')==prepared['contentSha256']),digest)
    if canonical not in value['sources']:
        if not staging or not staging.is_dir():raise ValueError('分片暂存不存在')
        final=output/digest
        if final.exists():
            if final.is_symlink() or not final.is_dir():raise ValueError('分片目录无效')
            shutil.rmtree(final)
        os.replace(staging,final)
        segments.fsync_dir(output)
        value['sources'][digest]={'sourceName':name,'days':sorted(prepared['counts']),'counts':prepared['counts'],'sha256':prepared['hashes'],'contentSha256':prepared.get('contentSha256')}
    elif staging and staging.exists():shutil.rmtree(staging,ignore_errors=True)
    entry=value['sources'][canonical]
    for day in entry.get('days',[]):
        if not segments.DAY.fullmatch(day):raise ValueError('归档分片日期无效')
        shard=output/canonical/(day+'.gz')
        if not shard.is_file() or shard.is_symlink() or digest_file(shard)!=entry.get('sha256',{}).get(day):raise ValueError('归档分片校验失败，原文件已保留')
    identities=entry.setdefault('sourceRecords',[]);source_record={'name':name,'identity':record['identity']}
    if source_record not in identities:identities.append(source_record)
    segments.atomic_json(index,value)
    manifest.pop(name);segments.atomic_json(folder/'manifest.json',manifest);source.unlink();segments.fsync_dir(folder)
    removed=0
    for digest in prepared['matched']:
        pending=folder/'pending'/(digest+'.log');meta=folder/'pending'/(digest+'.json')
        if pending.is_file() and not pending.is_symlink() and digest_file(pending)==digest:
            pending.unlink();meta.unlink(missing_ok=True);removed+=1
    return removed


def segment_archive(folder, name, manifest, cutoff=None):
    prepared=prepare_archive(folder,name,manifest[name],cutoff)
    try:return publish_archive(folder,prepared)
    finally:
        staging=prepared.get('staging')
        if staging and staging.exists():shutil.rmtree(staging,ignore_errors=True)


def indexed_archive(index, entry):
    for value in index.get('sources',{}).values():
        records=value.get('sourceRecords') or [{'name':value.get('sourceName'),'identity':value.get('sourceIdentity')}]
        for record in records:
            if record.get('name')==entry['name']:
                if record.get('identity') is None: return False  # Incomplete index commit; keep and revalidate the raw archive.
                if record.get('identity')==identity(entry): return True
                raise ValueError('历史归档身份已变化，需人工核查')
    return False


def cached_records(folder, start_day=None, end_day=None):
    """Describe committed files without holding the lock during full reads."""
    folder=Path(folder)
    if folder.is_symlink():raise ValueError('网关缓存目录无效')
    manifest=read(folder/'manifest.json',{});index=read(folder/'daily-index.json',{'sources':{}})
    records=[]; warnings=[]; day_counts={}
    for digest,item in index.get('sources',{}).items():
        if not re.fullmatch(r'[a-f0-9]{64}',digest): warnings.append('分片索引无效');continue
        for day in item.get('days',[]):
            if not segments.DAY.fullmatch(day): warnings.append('分片日期无效');continue
            if start_day and day < start_day or end_day and day > end_day: continue
            day_counts[day]=day_counts.get(day,0)+1
            path=folder/'daily'/digest/(day+'.gz')
            if not (folder/'daily').is_symlink() and not (folder/'daily'/digest).is_symlink() and path.is_file() and not path.is_symlink(): records.append((path,item.get('sha256',{}).get(day)))
            else: warnings.append('已登记的日志分片缺失或校验失败')
    for name,record in manifest.items():
        if name!='access.log' and not ARCHIVE.fullmatch(name): continue
        if name!='access.log' and (record.get('sha256') in index.get('sources',{}) or any(
            any(r.get('name')==name and r.get('identity')==record.get('identity') for r in item.get('sourceRecords',[]))
            for item in index.get('sources',{}).values())): continue
        if start_day and name != 'access.log':
            warnings.append('存在尚未按日分片的归档，未计入所选时间范围')
            continue
        path=folder/name
        if path.is_file() and not path.is_symlink(): records.append((path,record.get('sha256')))
        else: warnings.append('已登记的日志缓存缺失或校验失败')
        if name=='access.log' and record.get('continuity')=='INFERRED':warnings.append('活动日志连续性尚待归档核验')
    if (folder/'pending').is_dir() and any((folder/'pending').glob('*.json')):
        warnings.append('轮转日志衔接尚未确认，旧活动日志未计入')
    if any(n>1 for n in day_counts.values()):warnings.append('多个归档包含同一日期，未核实行级重叠')
    return records,warnings


def read_cached_paths(folder):
    records,warnings=cached_records(folder);paths=[]
    for path,expected in records:
        if expected and digest_file(path)==expected:paths.append(path)
        else:warnings.append('已登记的日志缓存校验失败')
    return paths,warnings


def active_exceeds_retention(folder, months, today):
    """Do not silently delete an active generation that has not rotated."""
    path=Path(folder)/'access.log'
    if not path.is_file():return False
    with path.open('rb') as source:line=source.readline(1024*1024+1)
    match=segments.STAMP.match(line)
    if not match:return False
    try:day=dt.datetime.strptime(match[1].decode('ascii'),'%d/%b/%Y:%H:%M:%S %z').astimezone(TZ).date()
    except (ValueError,UnicodeError):return False
    return day < segments.subtract_months(today,months)


def quarantine_partial(work, folder):
    """Preserve an interrupted active generation for later archive matching."""
    work,folder=Path(work),Path(folder);tag=hashlib.sha256(b'access.log').hexdigest()[:24]
    info=work/(tag+'.json');part=work/(tag+'.part')
    if not info.exists() and not part.exists(): return
    item=read(info,{})
    if not part.is_file() or part.is_symlink() or not isinstance(item.get('offset'),int): raise ValueError('旧活动日志断点不完整')
    offset=item['offset']
    if part.stat().st_size < offset: raise ValueError('旧活动日志断点不完整')
    if part.stat().st_size > offset:
        with part.open('r+b') as f:f.truncate(offset)
    if not (verify_checkpoint(part,item) if 'tailSha256' in item else digest_file(part)==item.get('sha256')):raise ValueError('旧活动日志断点校验失败')
    digest=digest_file(part)
    pending=folder/'pending'
    if pending.is_symlink():raise ValueError('轮转待核查目录无效')
    pending.mkdir(exist_ok=True,mode=0o700)
    target=pending/(digest+'.log');meta=pending/(digest+'.json')
    if target.exists():
        if digest_file(target)!=digest:raise ValueError('旧活动日志待核查文件冲突')
        part.unlink()
    else:os.replace(part,target);os.chmod(target,0o600)
    segments.atomic_json(meta,{'sha256':digest,'size':offset,'identity':item.get('identity',{})})
    info.unlink()


class Scheduler:
    """Container-owned periodic coordinator; all state is on the data volume."""
    def __init__(self,data):
        self.data=Path(data);self.root=self.data/'kong-log-schedule';self.root.mkdir(parents=True,exist_ok=True,mode=0o700);self.root.chmod(0o700)
        self.lock=threading.RLock();self.slots=threading.Semaphore(1);self.threads={};self.local_threads={};self.wake=threading.Event();self.cancel=threading.Event()
        self.asset_version=None;self.asset_map={}
        self.config_path=self.root/'config.json';self.status_path=self.root/'status.json';self.registry_path=self.root/'registry.json'
        default={'enabled':False,'intervalMinutes':30,'minuteOffset':20,'retentionMonths':2,'rateBytesPerSecond':262144}
        config_error='';status_error=''
        try:
            raw=read(self.config_path,None)
            self.config=self._validate_config(raw) if raw is not None else default
        except (OSError,ValueError,TypeError):
            self.config={**default,'enabled':False};config_error='同步设置损坏，已停用，请重新保存设置'
        try:
            self.status=read(self.status_path,{'gateways':{},'history':[],'lastSlot':None})
            if not isinstance(self.status,dict) or not isinstance(self.status.get('gateways',{}),dict) or not isinstance(self.status.get('history',[]),list) or any(not isinstance(item,dict) for item in self.status.get('gateways',{}).values()) or any(not isinstance(item,dict) for item in self.status.get('history',[])):raise ValueError('状态格式无效')
        except (OSError,ValueError,TypeError):
            self.status={'gateways':{},'history':[],'lastSlot':None};self.config['enabled']=False
            status_error='同步状态损坏，已停用，需人工核查数据卷'
        self.config_error=bool(config_error);self.state_error=bool(status_error)
        if config_error or status_error:self.status['schedulerError']='；'.join(x for x in (config_error,status_error) if x)
        self.status['lastSlot']=None  # One coalesced catch-up after a restart.
        for item in self.status.get('gateways',{}).values():
            if item.get('status')=='running':item.update(status='interrupted',message='容器重启，同步将从断点恢复',backlog=True)
            if item.get('segmentStatus')=='running':item.update(segmentStatus='interrupted',segmentError='容器重启，归档处理将重新开始',backlog=True)
        if not status_error:segments.atomic_json(self.status_path,self.status)

    @staticmethod
    def _validate_config(payload):
        if not isinstance(payload,dict):raise ValueError('设置格式无效')
        enabled=payload.get('enabled');months=payload.get('retentionMonths');rate=payload.get('rateBytesPerSecond')
        if not isinstance(enabled,bool) or type(months) is not int or months not in (1,2) or type(rate) is not int or not 32768<=rate<=1048576:
            raise ValueError('设置无效：保留 1 或 2 个月，速率为 32 KiB/s 至 1 MiB/s')
        return {'enabled':enabled,'intervalMinutes':30,'minuteOffset':20,'retentionMonths':months,'rateBytesPerSecond':rate}

    def settings(self, payload):
        config=self._validate_config(payload)
        with self.lock:
            if self.state_error and config['enabled']:raise ValueError('同步状态损坏，请先人工核查数据卷')
            was_enabled=self.config.get('enabled',False)
            segments.atomic_json(self.config_path,config)
            self.config=config
            if was_enabled and not config['enabled']:self.cancel.set()
            if config['enabled'] and not was_enabled:
                self.cancel=threading.Event();self.status['lastSlot']=None
            self.config_error=False
            if not self.state_error:
                self.status['schedulerError']='';segments.atomic_json(self.status_path,self.status)
        self.wake.set()
        return self.view()

    def _record(self,ip,**changes):
        with self.lock:
            item=self.status.setdefault('gateways',{}).setdefault(ip,{})
            item.update(changes,updatedAt=dt.datetime.now(TZ).isoformat(timespec='seconds'))
            segments.atomic_json(self.status_path,self.status)

    def _cache_folder(self,ip):
        current=read(self.data/'current.json',{}).get('id')
        if not isinstance(current,str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}',current):raise ValueError('当前来源版本无效')
        with self.lock:
            if self.asset_version!=current:
                snap=read(self.data/'versions'/current/'jumpserver-snapshot.json',{})
                if not isinstance(snap.get('assets'),list):raise ValueError('JumpServer 快照不可用')
                grouped={}
                for item in snap['assets']:grouped.setdefault(item.get('ip'),[]).append(item)
                self.asset_map=grouped;self.asset_version=current
            assets=self.asset_map.get(ip,[])
        if len(assets)!=1 or not assets[0].get('id'):raise ValueError('JumpServer 资产无法唯一确认')
        return self.data/'kong-access-logs'/'PRODUCT'/key_for(assets[0]['id'],ip),assets[0]['id']

    def view(self):
        with self.lock:
            config=dict(self.config);status=json.loads(json.dumps(self.status))
        result=[]
        for ip in GATEWAYS:
            item={'ip':ip,**status.get('gateways',{}).get(ip,{})};files=[]
            watcher_root=self.data/'checks'/'kong-rotation-watch'
            for state_path in sorted(watcher_root.glob('*/state.json')) if watcher_root.is_dir() else []:
                try: watch_state=read(state_path,{})
                except (OSError,ValueError):continue
                if watch_state.get('gateway')==ip and watch_state.get('status') not in ('completed','cancelled'):
                    item['oneShot']={k:watch_state.get(k) for k in ('status','message','downloadedBytes','totalBytes','updatedAt','candidateName')}
                    break
            try:
                folder,_=self._cache_folder(ip);manifest=read(folder/'manifest.json',{});index=read(folder/'daily-index.json',{'sources':{}})
                for name,record in manifest.items():
                    if name=='access.log' or ARCHIVE.fullmatch(name):
                        p=folder/name
                        files.append({'name':name,'kind':'active' if name=='access.log' else 'archive','size':p.stat().st_size if p.is_file() else None,'status':'available' if p.is_file() else 'missing','key':('active:' if name=='access.log' else 'archive:')+name})
                for digest,entry in index.get('sources',{}).items():
                    if not re.fullmatch(r'[a-f0-9]{64}',digest):continue
                    for day in entry.get('days',[]):
                        if not segments.DAY.fullmatch(day):continue
                        p=folder/'daily'/digest/(day+'.gz')
                        try: expiry=segments.expiry_date(dt.date.fromisoformat(day),config['retentionMonths']).isoformat()
                        except ValueError:expiry=None
                        files.append({'name':day+'.gz','source':entry.get('sourceName',''),'kind':'daily','day':day,'retentionUntil':expiry,'size':p.stat().st_size if p.is_file() else None,'status':'available' if p.is_file() else 'missing','key':'daily:'+digest+':'+day})
                pending=folder/'pending'
                if pending.is_dir():
                    for p in pending.glob('*.json'):
                        if re.fullmatch(r'[a-f0-9]{64}',p.stem):files.append({'name':'旧活动日志 '+p.stem[:12],'kind':'pending','size':read(p,{}).get('size'),'status':'unresolved','key':'pending:'+p.stem})
                work=self.root/'work'/folder.name
                if work.is_dir():
                    for p in work.glob('*.json'):
                        checkpoint=read(p,{})
                        if re.fullmatch(r'[a-f0-9]{24}',p.stem):files.append({'name':checkpoint.get('name','未知文件'),'kind':'transfer','size':checkpoint.get('offset',0),'status':'partial','key':'transfer:'+p.stem})
                for row in files:
                    try:row['version']=file_version(self._file_paths(folder,row['key']))
                    except (OSError,ValueError):row['key']=None
            except (OSError,ValueError,TypeError): item.setdefault('message','缓存清单不可用')
            item['files']=files;item['bytes']=sum(x.get('size') or 0 for x in files);result.append(item)
        now=dt.datetime.now(TZ);minute=now.replace(second=0,microsecond=0)
        while minute<=now or minute.minute not in (20,50):minute+=dt.timedelta(minutes=1)
        return {'config':config,'gateways':result,'history':status.get('history',[])[-50:],'schedulerError':status.get('schedulerError',''),'nextRunAt':minute.isoformat() if config['enabled'] else None}

    def _file_paths(self,folder,key):
        folder=Path(folder);parts=key.split(':') if isinstance(key,str) else []
        if folder.is_symlink() or folder.parent.is_symlink() or folder.parent.parent.is_symlink():raise ValueError('缓存目录无效')
        if len(parts)==2 and parts[0] in ('active','archive'):
            name=parts[1]
            if (parts[0]=='active' and name=='access.log') or (parts[0]=='archive' and ARCHIVE.fullmatch(name)):return [folder/name]
        if len(parts)==3 and parts[0]=='daily' and re.fullmatch(r'[a-f0-9]{64}',parts[1]) and segments.DAY.fullmatch(parts[2]):
            root=folder/'daily';parent=root/parts[1]
            if root.is_symlink() or parent.is_symlink():raise ValueError('分片目录无效')
            return [parent/(parts[2]+'.gz')]
        if len(parts)==2 and parts[0]=='pending' and re.fullmatch(r'[a-f0-9]{64}',parts[1]):
            root=folder/'pending'
            if root.is_symlink():raise ValueError('待核查目录无效')
            return [root/(parts[1]+'.log'),root/(parts[1]+'.json')]
        if len(parts)==2 and parts[0]=='transfer' and re.fullmatch(r'[a-f0-9]{24}',parts[1]):
            root=self.root/'work'/folder.name
            if root.is_symlink() or root.parent.is_symlink():raise ValueError('断点目录无效')
            return [root/(parts[1]+'.part'),root/(parts[1]+'.json')]
        raise ValueError('文件标识无效')

    def remote_directory(self,ip):
        if ip not in GATEWAYS:raise ValueError('网关未授权')
        _,asset=self._cache_folder(ip)
        if not self.slots.acquire(blocking=False):raise ValueError('网关同步正在进行，请稍后查看')
        terminal=None
        try:
            terminal,actual=watch.connect(ip,self.data)
            if actual!=asset:raise ValueError('网关资产身份已改变')
            check_priority_tools(terminal)
            result=watch.low_priority_remote(terminal,{'op':'directory'})
            if not isinstance(result.get('files'),list):raise ValueError('远端目录结果无效')
            return {'ip':ip,'observedAt':dt.datetime.now(TZ).isoformat(timespec='seconds'),**result}
        finally:
            try:
                if terminal:terminal.close()
            finally:self.slots.release()

    def delete_files(self,ip,selected):
        if ip not in GATEWAYS or not isinstance(selected,list) or not 1<=len(selected)<=100:raise ValueError('文件选择无效')
        folder,asset=self._cache_folder(ip);self._bind_gateway(ip,asset)
        if not folder.is_dir() or folder.is_symlink() or folder.parent.is_symlink() or folder.parent.parent.is_symlink():raise ValueError('缓存目录不可用')
        lockpath=folder.parent/(folder.name+'.lock');watch_lock=self.data/'checks'/'kong-rotation-watch'/('gateway-'+ip.replace('.','-')+'.lock')
        if lockpath.is_symlink() or watch_lock.is_symlink():raise ValueError('锁路径无效')
        watch_lock.parent.mkdir(parents=True,exist_ok=True,mode=0o700)
        with watch_lock.open('a') as one,lockpath.open('a') as lock:
            try:
                fcntl.flock(one,fcntl.LOCK_EX|fcntl.LOCK_NB);fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            except BlockingIOError:raise ValueError('该网关正在同步，暂不能删除')
            with self.lock:
                worker=self.local_threads.get(ip)
                if worker and worker.is_alive():raise ValueError('归档正在处理，暂不能删除')
                current={x.get('key'):x for x in next(x for x in self.view()['gateways'] if x['ip']==ip)['files'] if x.get('key')}
                victims=[];seen=set()
                for choice in selected:
                    if not isinstance(choice,dict):raise ValueError('文件选择无效')
                    key=choice.get('key');version=choice.get('version')
                    if not isinstance(key,str) or key in seen or key not in current or version!=current[key].get('version'):raise ValueError('文件已变化或不可用，请刷新列表')
                    paths=self._file_paths(folder,key)
                    if file_version(paths)!=version:raise ValueError('文件已变化，请刷新列表')
                    seen.add(key);victims.append((key,paths))
                manifest=read(folder/'manifest.json',{});index=read(folder/'daily-index.json',{'version':1,'sources':{}})
                removed=[]
                for key,paths in victims:
                    parts=key.split(':')
                    try:
                        for path in paths:path.unlink()
                        if parts[0] in ('active','archive'):
                            manifest.pop(parts[1],None);segments.atomic_json(folder/'manifest.json',manifest)
                        elif parts[0]=='daily':
                            item=index['sources'][parts[1]];day=parts[2]
                            item['days']=[d for d in item['days'] if d!=day];item.get('counts',{}).pop(day,None);item.get('sha256',{}).pop(day,None)
                            segments.atomic_json(folder/'daily-index.json',index)
                        for parent in {p.parent for p in paths}:segments.fsync_dir(parent)
                        removed.append(key)
                    except (OSError,KeyError,ValueError) as exc:
                        return {'deleted':removed,'error':'部分删除未完成，请刷新核查：'+type(exc).__name__}
                return {'deleted':removed}

    def _bind_gateway(self,ip,asset):
        with self.lock:
            registry=read(self.registry_path,{})
            if ip in registry and registry[ip]!=str(asset):raise ValueError('网关资产身份变化，需人工核查历史缓存')
            if ip not in registry:
                registry[ip]=str(asset);segments.atomic_json(self.registry_path,registry)

    def tick(self, stamp=None):
        stamp=stamp or dt.datetime.now(TZ);slot=int((stamp.timestamp()-20*60)//1800)
        with self.lock:
            if self.state_error or self.config_error or not self.config.get('enabled'):return
            due=self.status.get('lastSlot')!=slot
            if due:self.status['lastSlot']=slot;segments.atomic_json(self.status_path,self.status)
            for ip in GATEWAYS:
                item=self.status.setdefault('gateways',{}).setdefault(ip,{})
                if due and item.get('segmentStatus')=='failed':item['segmentStatus']='retry_ready'
                if not due and not item.get('backlog'):continue
                if self.threads.get(ip) and self.threads[ip].is_alive():
                    if due:item['rerun']=True;segments.atomic_json(self.status_path,self.status)
                    continue
                thread=threading.Thread(target=self._run_gateway,args=(ip,self.cancel),daemon=True,name='kong-log-'+ip)
                self.threads[ip]=thread;thread.start()

    def loop(self):
        while True:
            try:
                self.tick()
                with self.lock:
                    if self.status.get('schedulerError') and not self.state_error and not self.config_error:
                        self.status['schedulerError']='';segments.atomic_json(self.status_path,self.status)
            except Exception as exc:
                with self.lock:
                    self.status['schedulerError']='调度失败：'+type(exc).__name__
                    try:segments.atomic_json(self.status_path,self.status)
                    except OSError:pass
            self.wake.wait(30);self.wake.clear()

    def _start_segmentation(self,ip,folder,name,record,cutoff):
        with self.lock:
            existing=self.local_threads.get(ip)
            if existing and existing.is_alive():return False
            item=self.status.setdefault('gateways',{}).setdefault(ip,{})
            if item.get('segmentStatus')=='failed' and item.get('segmentFile')==name:return False
            thread=threading.Thread(target=self._segment_worker,args=(ip,folder,name,dict(record),cutoff,self.cancel),daemon=True,name='kong-log-split-'+ip)
            self.local_threads[ip]=thread
            self._record(ip,segmentStatus='running',segmentFile=name,segmentError='')
            thread.start();return True

    def _segment_note(self,ip):
        with self.lock:item=self.status.get('gateways',{}).get(ip,{})
        return '归档分片失败，等待下次重试' if item.get('segmentStatus')=='failed' else '归档正在容器内处理'

    def _segment_worker(self,ip,folder,name,record,cutoff,cancel=None):
        prepared=None
        try:
            output=Path(folder)/'daily'
            if output.is_dir() and not output.is_symlink():
                for stale in output.glob('.split-*'):
                    if stale.is_dir() and not stale.is_symlink():shutil.rmtree(stale)
            prepared=prepare_archive(folder,name,record,cutoff,cancel=cancel)
            check_cancelled(cancel)
            lockpath=Path(folder).parent/(Path(folder).name+'.lock')
            if lockpath.is_symlink():raise ValueError('网关锁路径无效')
            with lockpath.open('a') as lock:
                fcntl.flock(lock,fcntl.LOCK_EX)
                with self.lock:
                    if not self.config.get('enabled'):
                        raise ValueError('任务已停用，保留原始归档')
                    current_cutoff=segments.subtract_months(dt.datetime.now(TZ).date(),self.config['retentionMonths']).isoformat()
                    if prepared.get('cutoff') and current_cutoff < prepared['cutoff']:
                        raise ValueError('保留期已延长，需重新处理归档')
                    publish_archive(folder,prepared)
                    cleanup=segments.cleanup_segments(Path(folder)/'daily',Path(folder)/'daily-index.json',dt.datetime.now(TZ).date(),self.config['retentionMonths'])
            self._record(ip,segmentStatus='complete',segmentFile=name,segmentError='',backlog=True,
                         segmentDeletedFiles=cleanup['files'],segmentDeletedBytes=cleanup['bytes'])
        except SyncPaused:
            self._record(ip,segmentStatus='interrupted',segmentFile=name,segmentError='任务已停用，保留原始归档',backlog=True)
        except Exception as exc:
            self._record(ip,segmentStatus='failed',segmentFile=name,segmentError='本地分片失败：'+type(exc).__name__)
        finally:
            if prepared:
                staging=prepared.get('staging')
                if staging and staging.exists():shutil.rmtree(staging,ignore_errors=True)

    def _run_gateway(self,ip,cancel=None):
        started=dt.datetime.now(TZ).isoformat(timespec='seconds')
        self._record(ip,status='running',startedAt=started,message='等待同步资源',backlog=False)
        try:
            with self.slots:
                if not self.config.get('enabled') or (cancel and cancel.is_set()):
                    self._record(ip,status='idle',message='任务已停用');return
                result=self.sync_gateway(ip,cancel=cancel)
            finished=dt.datetime.now(TZ).isoformat(timespec='seconds')
            with self.lock:
                item=self.status['gateways'][ip]
                backlog=result['backlog'] or item.get('backlog',False) or item.pop('rerun',False)
            changes={'status':'partial' if result['warnings'] or backlog else 'complete','finishedAt':finished,
                     'message':'；'.join(result['warnings']) if result['warnings'] else '等待续传' if backlog else '同步完成',
                     'backlog':backlog,'bytesTransferred':result['bytes'],'deletedFiles':result['deleted']['files'],'deletedBytes':result['deleted']['bytes']}
            if not result['warnings'] and not backlog:changes['lastSuccessfulAt']=finished
            self._record(ip,**changes)
        except SyncPaused:
            self._record(ip,status='idle',finishedAt=dt.datetime.now(TZ).isoformat(timespec='seconds'),message='任务已停用，已保留断点',backlog=True)
        except Exception as exc:
            self._record(ip,status='failed',finishedAt=dt.datetime.now(TZ).isoformat(timespec='seconds'),message='同步失败：'+str(exc)[:180],backlog=False)
        finally:
            with self.lock:
                item={k:v for k,v in self.status.get('gateways',{}).get(ip,{}).items() if k!='archiveSeen'};self.status.setdefault('history',[]).append({'ip':ip,**item})
                self.status['history']=self.status['history'][-200:];segments.atomic_json(self.status_path,self.status)

    def sync_gateway(self,ip,cancel=None):
        check_cancelled(cancel)
        if ip not in GATEWAYS:raise ValueError('网关未授权')
        if one_shot_pending(self.data,ip):return {'warnings':['一次性轮转任务尚未完成，等待其完成或人工核查'],'backlog':False,'bytes':0,'deleted':{'files':0,'bytes':0}}
        folder,asset=self._cache_folder(ip);self._bind_gateway(ip,asset);parent=folder.parent
        if parent.is_symlink() or parent.parent.is_symlink():raise ValueError('网关缓存目录无效')
        parent.mkdir(parents=True,exist_ok=True,mode=0o700);parent.chmod(0o700)
        lockpath=parent/(folder.name+'.lock');work=self.root/'work'/folder.name
        if lockpath.is_symlink():raise ValueError('网关锁路径无效')
        if work.is_symlink() or work.parent.is_symlink():raise ValueError('同步工作目录无效')
        work.mkdir(parents=True,exist_ok=True,mode=0o700);work.chmod(0o700)
        terminal=None;warnings=[];transferred=0;backlog=False;deleted={'files':0,'bytes':0}
        with lockpath.open('a') as lock:
            lockpath.chmod(0o600)
            try:fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            except BlockingIOError:return {'warnings':['网关缓存正在使用，等待下次重试'],'backlog':True,'bytes':0,'deleted':deleted}
            if folder.is_symlink():raise ValueError('网关缓存目录无效')
            folder.mkdir(parents=True,exist_ok=True,mode=0o700);folder.chmod(0o700)
            try:
                check_cancelled(cancel)
                manifest=read(folder/'manifest.json',{});index=read(folder/'daily-index.json',{'sources':{}})
                if (folder/'daily-index.json').exists():
                    with self.lock:
                        check_cancelled(cancel)
                        deleted=segments.cleanup_segments(folder/'daily',folder/'daily-index.json',dt.datetime.now(TZ).date(),self.config['retentionMonths'])
                    warnings.extend(deleted.get('warnings',[]));index=read(folder/'daily-index.json',{'sources':{}})
                terminal,actual_asset=watch.connect(ip,self.data)
                check_cancelled(cancel)
                if actual_asset!=asset:raise ValueError('网关资产身份已改变')
                check_priority_tools(terminal)
                listing=watch.entries(terminal);live=next((x for x in listing if x.get('name')=='access.log'),None)
                if not live:raise ValueError('未发现活动日志')
                old=manifest.get('access.log');oldid=(old or {}).get('identity') or {}
                tag=hashlib.sha256(b'access.log').hexdigest()[:24];part_info=read(work/(tag+'.json'),{})
                part_id=part_info.get('identity') or {}
                if part_id and ((part_id.get('dev'),part_id.get('ino'))!=(live['dev'],live['ino']) or part_id.get('size',0)>live['size']):quarantine_partial(work,folder)
                if old and ((oldid.get('dev'),oldid.get('ino'))!=(live['dev'],live['ino']) or old.get('size',0)>live['size']):retire_live(folder,manifest)
                live_day=archive_date(live);live_cutoff=segments.subtract_months(dt.datetime.now(TZ).date(),self.config['retentionMonths'])
                if live_day is None:
                    warnings.append('活动日志修改时间无法确认，未同步')
                elif live_day<live_cutoff:
                    warnings.append('活动日志修改时间超过保留期，未同步')
                elif ip=='10.58.16.5' and not manifest.get('access.log') and not (work/(tag+'.json')).exists() and live['size']>1024**3:
                    warnings.append('活动日志超过 1 GiB，等待轮转后归档同步以降低线上负载')
                else:
                    self._record(ip,phase='同步活动日志')
                    try:
                        result=transfer_slice(terminal,live,folder,work,manifest,remote=watch.low_priority_remote,rate=self.config['rateBytesPerSecond'],progress=lambda n,p,t:self._record(ip,phase='同步活动日志',file=n,offset=p,totalBytes=t),cancel=cancel)
                    except ValueError as exc:
                        if str(exc)!='活动日志连续性待核查':raise
                        quarantine_partial(work,folder);retire_live(folder,manifest)
                        warnings.append('活动日志内容变化，旧代次等待归档核验')
                        result=transfer_slice(terminal,live,folder,work,manifest,remote=watch.low_priority_remote,rate=self.config['rateBytesPerSecond'],progress=lambda n,p,t:self._record(ip,phase='同步活动日志',file=n,offset=p,totalBytes=t),cancel=cancel)
                    transferred+=result['bytes']
                    if not result['complete']:
                        backlog=True
                        with self.lock:streak=self.status['gateways'].get(ip,{}).get('activeSlices',0)+1
                        self._record(ip,activeSlices=streak)
                        if streak<3:return {'warnings':warnings,'backlog':backlog,'bytes':transferred,'deleted':deleted}
                    else:self._record(ip,activeSlices=0)
                if active_exceeds_retention(folder,self.config['retentionMonths'],dt.datetime.now(TZ).date()):
                    warnings.append('活动日志包含超过保留期的记录；等待轮转后分片清理')
                candidates=sorted((x for x in listing if ARCHIVE.fullmatch(x.get('name',''))),key=lambda x:x['name'],reverse=True)
                with self.lock:observations=dict(self.status.setdefault('gateways',{}).setdefault(ip,{}).get('archiveSeen',{}))
                for entry in candidates:
                    check_cancelled(cancel)
                    record=manifest.get(entry['name'])
                    if indexed_archive(index,entry):
                        if record and (folder/entry['name']).is_file():
                            cutoff=segments.subtract_months(dt.datetime.now(TZ).date(),self.config['retentionMonths']).isoformat()
                            self._start_segmentation(ip,folder,entry['name'],record,cutoff);warnings.append(self._segment_note(ip));break
                        continue
                    if record and record.get('identity')==identity(entry) and (folder/entry['name']).is_file():
                        cutoff=segments.subtract_months(dt.datetime.now(TZ).date(),self.config['retentionMonths']).isoformat()
                        self._start_segmentation(ip,folder,entry['name'],record,cutoff);warnings.append(self._segment_note(ip));break
                    day=archive_date(entry);cutoff=segments.subtract_months(dt.datetime.now(TZ).date(),self.config['retentionMonths'])
                    if day is None:
                        warnings.append('归档日期无法确认，未同步');continue
                    if day<cutoff:continue
                    observed=observations.get(entry['name']);stamp=time.time()
                    if not observed or observed.get('identity')!=identity(entry):
                        observations[entry['name']]={'identity':identity(entry),'at':stamp};self._record(ip,archiveSeen=observations)
                        warnings.append('发现新归档，等待稳定');backlog=True;continue
                    if stamp-observed.get('at',stamp)<120:
                        warnings.append('归档稳定性检查中');backlog=True;continue
                    if watch.gzip_running(terminal):warnings.append('网关存在压缩进程，暂缓归档下载');backlog=True;break
                    self._record(ip,phase='同步归档',file=entry['name'])
                    result=transfer_slice(terminal,entry,folder,work,manifest,remote=watch.low_priority_remote,rate=self.config['rateBytesPerSecond'],progress=lambda n,p,t:self._record(ip,phase='同步归档',file=n,offset=p,totalBytes=t),cancel=cancel)
                    self._record(ip,activeSlices=0)
                    transferred+=result['bytes'];backlog=True
                    if result['complete']:
                        cutoff=segments.subtract_months(dt.datetime.now(TZ).date(),self.config['retentionMonths']).isoformat()
                        self._start_segmentation(ip,folder,entry['name'],manifest[entry['name']],cutoff)
                        warnings.append(self._segment_note(ip))
                    break
                if (folder/'pending').is_dir() and any((folder/'pending').glob('*.json')):warnings.append('旧活动日志与归档的衔接尚未确认')
                return {'warnings':warnings,'backlog':backlog,'bytes':transferred,'deleted':deleted}
            finally:
                if terminal:terminal.close()
                fcntl.flock(lock,fcntl.LOCK_UN)
