"""Synchronize Kong logs to the data volume without remote-side aggregation."""
import base64
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import time

CHUNK = 524288
NAME = re.compile(r'access\.log(?:[-.]\d{8}(?:\.gz)?|\.\d+(?:\.gz)?|\.gz)?$')


def sha_file(path, length=None):
    sha = hashlib.sha256()
    with open(path,'rb') as source:
        left = length
        while left is None or left > 0:
            part = source.read(CHUNK if left is None else min(CHUNK,left))
            if not part: break
            sha.update(part)
            if left is not None: left -= len(part)
    if left not in (None,0): raise ValueError('缓存文件长度不完整')
    return sha.hexdigest()


def remote(terminal, request):
    script = base64.b64encode((Path(__file__).parent/'kong_log_remote.py').read_bytes()).decode()
    payload = base64.b64encode(json.dumps(request).encode()).decode()
    import shlex
    code = 'import base64;exec(compile(base64.b64decode('+repr(script)+'),"<kong-file>","exec"))'
    rc, output = terminal.run('python3 -c '+shlex.quote(code)+' '+shlex.quote(payload), timeout=180)
    frames = [s.split('\t',1)[1] for s in output.splitlines() if s.startswith('ENVSCOPE_KONG_FILE\t')]
    if rc or len(frames)!=1: raise ValueError('远端日志读取失败')
    return json.loads(frames[0])


def sync_file(terminal, entry, cached, folder, progress=lambda _:None):
    name = entry['name']; size = entry['size']; immutable = name != 'access.log'
    path = folder/name
    identity = {k:entry[k] for k in ('dev','ino','size','mtimeNs')}
    if immutable and cached and cached.get('identity') == identity and path.is_file() and path.stat().st_size == size:
        if sha_file(path) == cached.get('sha256'): return {'identity':identity,'sha256':cached['sha256']}, False
    request = {'name':name,'dev':entry['dev'],'ino':entry['ino'],'immutable':immutable}
    offset = 0; oldsha = None
    if not immutable and cached and path.is_file() and path.stat().st_size == cached.get('size'):
        old = cached.get('identity') or {}
        if old.get('dev') == entry['dev'] and old.get('ino') == entry['ino'] and cached['size'] <= size:
            offset = cached['size']
            oldsha = sha_file(path)
            if oldsha != cached.get('sha256') or remote(terminal, {**request,'op':'digest','length':offset}).get('sha256') != oldsha:
                offset = 0
            elif offset == size:
                return {'identity':identity,'size':size,'sha256':oldsha}, False
    if shutil.disk_usage(folder).free < size+16*1024*1024:
        raise OSError('数据卷空间不足')
    fd, tmp = tempfile.mkstemp(prefix='.sync-',dir=folder)
    try:
        with os.fdopen(fd,'wb') as target:
            if offset:
                with path.open('rb') as old: shutil.copyfileobj(old,target,CHUNK)
            pos = offset
            while pos < size:
                count = min(CHUNK,size-pos)
                reply = remote(terminal,{**request,'op':'chunk','offset':pos,'count':count,'length':size})
                block = base64.b64decode(reply['data'],validate=True)
                if len(block)!=count or hashlib.sha256(block).hexdigest()!=reply.get('sha256'):
                    raise ValueError('日志分块校验失败')
                target.write(block); pos += count
                if pos//(8*1024*1024) != (pos-count)//(8*1024*1024): progress('Kong 日志同步 %s：%d/%d 字节' % (name,pos,size))
            target.flush(); os.fsync(target.fileno())
        digest = sha_file(tmp)
        if remote(terminal,{**request,'op':'digest','length':size}).get('sha256') != digest:
            raise ValueError('日志完整性校验失败')
        if immutable:
            listing = remote(terminal,{'op':'list'})
            latest = next((x for x in listing['files'] if x['name']==name),None)
            if not latest or {k:latest[k] for k in identity} != identity: raise ValueError('历史归档发生变化')
        os.replace(tmp,path); os.chmod(path,0o600)
        return {'identity':identity,'size':size,'sha256':digest}, True
    finally:
        if os.path.exists(tmp): os.unlink(tmp)


def cached_archives(folder, exclude=()):
    folder = Path(folder)
    try: manifest = json.loads((folder/'manifest.json').read_text())
    except (OSError,ValueError): return [], []
    paths, warnings = [], []
    for name, item in sorted(manifest.items()):
        if not NAME.fullmatch(name) or name == 'access.log' or name in exclude: continue
        path = folder/name
        try:
            if path.is_file() and not path.is_symlink() and sha_file(path)==item.get('sha256'): paths.append(path)
            else: warnings.append('历史缓存校验失败：'+name)
        except (OSError, ValueError, TypeError, AttributeError): warnings.append('历史缓存校验失败：'+name)
    return paths, warnings


def synchronize(terminal, folder, progress=lambda _:None):
    folder = Path(folder); folder.mkdir(parents=True,exist_ok=True,mode=0o700); folder.chmod(0o700)
    # The caller holds the per-gateway lock; discard interrupted private staging files.
    for pattern in ('.sync-*','.manifest-*'):
        for stale in folder.glob(pattern):
            if stale.is_file() and not stale.is_symlink(): stale.unlink()
    manifest_path = folder/'manifest.json'
    try: manifest = json.loads(manifest_path.read_text())
    except (OSError,ValueError): manifest = {}
    inventory = remote(terminal, {'op':'list'})
    warnings = []
    if inventory.get('errors'): warnings.append('部分网关日志文件无法读取')
    entries = inventory.get('files',[])
    if not isinstance(entries,list) or len(entries)>10000 or any(not isinstance(e,dict) or not NAME.fullmatch(str(e.get('name',''))) or any(not isinstance(e.get(k),int) or e[k] < 0 for k in ('dev','ino','size','mtimeNs')) for e in entries):
        raise ValueError('网关日志清单无效')
    if len({e['name'] for e in entries}) != len(entries): raise ValueError('网关日志清单存在重复')
    names = {e['name'] for e in entries}
    # A stale active file must not overlap a newly rotated archive.
    selected, cache_warnings = cached_archives(folder,names)
    warnings.extend(cache_warnings)
    changed = 0
    entries.sort(key=lambda e: (e['name'] != 'access.log', e['name']),reverse=False)
    for entry in entries:
        try:
            record, updated = sync_file(terminal,entry,manifest.get(entry['name']),folder,progress)
            manifest[entry['name']] = record; changed += int(updated); selected.append(folder/entry['name'])
            fd, tmp = tempfile.mkstemp(prefix='.manifest-',dir=folder)
            try:
                with os.fdopen(fd,'w',encoding='utf-8') as handle:
                    json.dump(manifest,handle,ensure_ascii=False); handle.flush(); os.fsync(handle.fileno())
                os.replace(tmp,manifest_path); os.chmod(manifest_path,0o600)
            finally:
                if os.path.exists(tmp): os.unlink(tmp)
        except (OSError, ValueError, KeyError, TypeError) as exc:
            warnings.append('日志同步失败 %s：%s' % (entry.get('name','未知'),type(exc).__name__))
    return selected, warnings, changed
