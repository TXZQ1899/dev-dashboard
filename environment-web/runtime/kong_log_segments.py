"""Split verified Kong archives by event day before retention is applied."""
import datetime as dt
from collections import OrderedDict
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
from zoneinfo import ZoneInfo

TZ = ZoneInfo('Asia/Shanghai')
STAMP = re.compile(rb'^\S+\s+\S+\s+\S+\s+\[([^]]+)\]')
DAY = re.compile(r'\d{4}-\d{2}-\d{2}\Z')
MIN_FREE = 1024*1024*1024


def fsync_dir(path):
    fd=os.open(path,os.O_RDONLY)
    try:os.fsync(fd)
    finally:os.close(fd)


def atomic_json(path, value):
    path = Path(path); path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    fd, name = tempfile.mkstemp(prefix='.index-',dir=path.parent)
    try:
        with os.fdopen(fd,'w',encoding='utf8') as stream:
            json.dump(value,stream,ensure_ascii=False); stream.flush(); os.fsync(stream.fileno())
        os.replace(name,path); os.chmod(path,0o600); fsync_dir(path.parent)
    finally:
        if os.path.exists(name): os.unlink(name)


def subtract_months(day, months):
    import calendar
    n = day.year * 12 + day.month - 1 - months
    year, month0 = divmod(n,12); month = month0+1
    return dt.date(year,month,min(day.day,calendar.monthrange(year,month)[1]))


def expiry_date(day, months):
    candidate=day
    while not day < subtract_months(candidate,months): candidate+=dt.timedelta(days=1)
    return candidate


def split_archive(source, output, *, max_days=7300, cutoff=None, check=lambda:None):
    """Return immutable staged daily segments; reject any unparseable line.

    No source is removed here. The caller commits its index before removing it.
    """
    source, output = Path(source), Path(output)
    if output.is_symlink(): raise ValueError('分片目录不能是符号链接')
    output.mkdir(parents=True,exist_ok=True,mode=0o700); output.chmod(0o700)
    staging = Path(tempfile.mkdtemp(prefix='.split-',dir=output)); writers = OrderedDict(); counts = {}; seen = set(); parsed = 0; checked_bytes = 0; content_hash=hashlib.sha256()
    try:
        opener = gzip.open if source.name.endswith('.gz') else open
        with opener(source,'rb') as stream:
            while True:
                if parsed % 1024 == 0:check()
                raw = stream.readline(1024*1024+1)
                if not raw: break
                checked_bytes += len(raw)
                if checked_bytes >= 128*1024*1024:
                    if shutil.disk_usage(staging).free < MIN_FREE:raise OSError('数据卷剩余空间不足')
                    checked_bytes=0
                if len(raw)>1024*1024 or not raw.endswith(b'\n'): raise ValueError('日志行不完整或超过上限')
                content_hash.update(raw)
                found = STAMP.match(raw)
                if not found: raise ValueError('日志时间格式无法解析')
                try: day=dt.datetime.strptime(found[1].decode('ascii'),'%d/%b/%Y:%H:%M:%S %z').astimezone(TZ).date().isoformat()
                except (ValueError,UnicodeError): raise ValueError('日志时间格式无法解析')
                parsed += 1; seen.add(day)
                if len(seen)>max_days: raise ValueError('日志跨越日期超出上限')
                if cutoff and day < cutoff: continue
                if day not in writers:
                    if len(writers)>=16: writers.popitem(last=False)[1].close()
                    name=staging/(day+'.gz'); writers[day]=gzip.open(name,'ab'); os.chmod(name,0o600); counts.setdefault(day,0)
                writers.move_to_end(day)
                writers[day].write(raw); counts[day]+=1
        for writer in writers.values(): writer.close()
        writers.clear()
        if not parsed: raise ValueError('归档为空')
        for day in counts:
            with (staging/(day+'.gz')).open('rb') as f:os.fsync(f.fileno())
        fsync_dir(staging)
        return staging, counts, content_hash.hexdigest()
    except Exception:
        for writer in writers.values(): writer.close()
        shutil.rmtree(staging,ignore_errors=True)
        raise


def commit_segments(source, output, index_path, source_digest, cutoff=None):
    source, output, index_path = Path(source), Path(output), Path(index_path)
    if not re.fullmatch(r'[0-9a-f]{64}',source_digest): raise ValueError('无效摘要')
    try: index=json.loads(index_path.read_text())
    except FileNotFoundError: index={'version':1,'sources':{}}
    if source_digest in index['sources']: return index['sources'][source_digest]
    staging, counts, content_sha = split_archive(source,output,cutoff=cutoff)
    final=output/source_digest
    try:
        if final.exists():
            if final.is_symlink() or not final.is_dir(): raise ValueError('分片目录无效')
            # Only an unindexed derived directory can be present here. The
            # verified source is still available for deterministic rebuilding.
            shutil.rmtree(final)
        hashes={}
        for day in counts:
            h=hashlib.sha256()
            with (staging/(day+'.gz')).open('rb') as f:
                for block in iter(lambda:f.read(1024*1024),b''):h.update(block)
            hashes[day]=h.hexdigest()
        os.replace(staging,final)
        fsync_dir(output)
        item={'sourceName':source.name,'days':sorted(counts),'counts':counts,'sha256':hashes,'contentSha256':content_sha}
        index['sources'][source_digest]=item
        atomic_json(index_path,index)
        return item
    finally:
        if staging.exists(): shutil.rmtree(staging,ignore_errors=True)


def cleanup_segments(output, index_path, today, months):
    """Remove only indexed, completed daily segments older than cutoff."""
    if type(months) is not int or months not in (1,2):raise ValueError('日志保留期无效')
    output,index_path=Path(output),Path(index_path)
    if output.is_symlink(): raise ValueError('分片目录不能是符号链接')
    try: index=json.loads(index_path.read_text())
    except FileNotFoundError: return {'files':0,'bytes':0,'warnings':[]}
    cutoff=subtract_months(today,months).isoformat(); victims=[]; missing=[]; warnings=[]
    for digest,item in index.get('sources',{}).items():
        if not re.fullmatch(r'[0-9a-f]{64}',digest): continue
        if (output/digest).is_symlink():
            warnings.append('分片目录无效，未删除');continue
        for day in item.get('days',[]):
            if DAY.fullmatch(day) and day < cutoff:
                try:dt.date.fromisoformat(day)
                except ValueError:warnings.append('分片日期无效，未删除');continue
                p=output/digest/(day+'.gz')
                if p.is_file() and not p.is_symlink():
                    h=hashlib.sha256()
                    with p.open('rb') as f:
                        for block in iter(lambda:f.read(1024*1024),b''):h.update(block)
                    if h.hexdigest()==item.get('sha256',{}).get(day): victims.append((digest,day,p,p.stat().st_size))
                    else: warnings.append('过期分片校验失败，未删除')
                elif not p.exists() and not p.is_symlink():
                    # An interrupted delete can leave the index behind.
                    missing.append((digest,day));warnings.append('过期分片缺失，已修复索引')
                else: warnings.append('过期分片缺失或路径无效，未删除')
    # Delete files first. A crash may leave a stale index, which readers must
    # treat as missing; it can never make an unverified file look complete.
    total=0; removed=0
    for digest,day,path,size in victims:
        try: path.unlink(); fsync_dir(path.parent); total+=size; removed+=1
        except FileNotFoundError: pass
        item=index['sources'][digest];item['days']=[x for x in item['days'] if x!=day];item.get('counts',{}).pop(day,None);item.get('sha256',{}).pop(day,None)
    for digest,day in missing:
        item=index['sources'][digest];item['days']=[x for x in item['days'] if x!=day];item.get('counts',{}).pop(day,None);item.get('sha256',{}).pop(day,None)
    atomic_json(index_path,index)
    return {'files':removed,'bytes':total,'warnings':sorted(set(warnings))}
