"""One-shot, volume-backed watcher for a Kong access-log rotation.

The worker runs inside envscope-local and uses the existing JumpServer session.
It never changes the gateway and never saves credentials in its state.
"""
import argparse
import base64
from contextlib import redirect_stdout
import datetime as dt
import fcntl
import gzip
import hashlib
import io
import ipaddress
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import sys
import tempfile
import time

sys.path.insert(0, '/app/runtime')
sys.path.insert(0, '/app/runtime/environment_inspection')
import application_check

DATA = Path(os.environ.get('ENVSCOPE_DATA', '/data'))
WATCH = DATA/'checks'/'kong-rotation-watch'
CHUNK = 262144
RATE = 262144  # Raw bytes per second, an upper limit rather than a target.
CHECKPOINT = 8*1024*1024
ARCHIVE = re.compile(r'access\.log-\d{8}\.gz\Z')


def timestamp():
    return dt.datetime.now().astimezone().isoformat(timespec='seconds')


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    fd, tmp = tempfile.mkstemp(prefix='.state-', dir=path.parent)
    try:
        with os.fdopen(fd, 'w', encoding='utf8') as stream:
            json.dump(value, stream, ensure_ascii=False); stream.flush(); os.fsync(stream.fileno())
        os.replace(tmp, path); os.chmod(path, 0o600)
    finally:
        if os.path.exists(tmp): os.unlink(tmp)


def update(path, state, **values):
    state.update(values, updatedAt=timestamp()); save(path, state)


def metadata(entry):
    return {key:entry[key] for key in ('name','dev','ino','size','mtimeNs')}


def rotation_candidate(baseline, entries):
    current = next((entry for entry in entries if entry.get('name') == 'access.log'), None)
    if not current or (current['dev'],current['ino']) == tuple(baseline['activeIdentity']): return None
    old = baseline['archives']
    candidates = [entry for entry in entries if ARCHIVE.fullmatch(entry.get('name','')) and
                  entry['name'] not in old and entry['mtimeNs'] >= baseline['activeMtimeNs']]
    return metadata(max(candidates, key=lambda item:item['mtimeNs'])) if candidates else None


def low_priority_remote(terminal, request):
    """Limit remote work to a file listing or a single bounded read."""
    script = Path('/app/runtime/environment_inspection/kong_log_remote.py').read_bytes()
    encoded = base64.b64encode(script).decode()
    payload = base64.b64encode(json.dumps(request).encode()).decode()
    code = 'import base64;exec(compile(base64.b64decode('+repr(encoded)+'),"<kong-file>","exec"))'
    command = 'ionice -c 3 nice -n 19 python3 -c '+shlex.quote(code)+' '+shlex.quote(payload)
    rc, output = terminal.run(command, timeout=180)
    frames = [line.split('\t',1)[1] for line in output.splitlines() if line.startswith('ENVSCOPE_KONG_FILE\t')]
    if rc or len(frames) != 1: raise RuntimeError('网关日志读取失败')
    return json.loads(frames[0])


def gzip_running(terminal):
    code = "import os; print(sum(1 for p in os.listdir('/proc') if p.isdigit() and read(p)))"
    helper = "def read(p):\n try:\n  return open('/proc/'+p+'/comm').read().strip() in ('gzip','pigz')\n except OSError:\n  return False\n"
    program = base64.b64encode((helper+code).encode()).decode()
    command = 'ionice -c 3 nice -n 19 python3 -c '+shlex.quote('import base64;exec(base64.b64decode('+repr(program)+'))')
    rc, output = terminal.run(command, timeout=30)
    lines = [line.strip() for line in output.splitlines() if re.fullmatch(r'\d+',line.strip())]
    if rc or len(lines) != 1: raise RuntimeError('无法确认压缩进程状态')
    return int(lines[0]) > 0


def connect(ip, data=None):
    root = Path(data) if data is not None else DATA
    current = json.loads((root/'current.json').read_text())['id']
    snapshot = json.loads((root/'versions'/current/'jumpserver-snapshot.json').read_text())
    assets = [a for a in snapshot.get('assets',[]) if a.get('ip') == ip]
    if len(assets) != 1: raise ValueError('JumpServer 资产无法唯一定位')
    saved = json.loads((root/'secrets'/'cookies.json').read_text())
    mapping_path = root/'secrets'/'ip-password-map.json'
    mapping = json.loads(mapping_path.read_text()) if mapping_path.exists() else {}
    with redirect_stdout(io.StringIO()): terminal, elevation = application_check.open_terminal(assets[0],saved,mapping)
    if elevation not in ('root','password','passwordless'):
        terminal.close(); raise PermissionError('无法取得读取网关日志的权限')
    return terminal, assets[0]['id']


def entries(terminal):
    listing = low_priority_remote(terminal, {'op':'list'})
    if listing.get('errors'): raise OSError('部分日志文件无法读取')
    files = listing.get('files')
    if not isinstance(files,list): raise ValueError('日志清单无效')
    return files


def wait_until_next_hour():
    now = time.time()
    time.sleep(max(1, 3600-(now % 3600)))


def file_digest(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda:stream.read(1024*1024),b''): digest.update(block)
    return digest.hexdigest()


def download(terminal, candidate, workdir, statepath, state):
    part = workdir/(candidate['name']+'.part')
    size = candidate['size']
    if shutil.disk_usage(workdir).free < max(0,size-(part.stat().st_size if part.exists() else 0))+128*1024*1024:
        raise OSError('数据卷可用空间不足')
    offset = int(state.get('downloadedBytes',0))
    actual = part.stat().st_size if part.exists() else 0
    if actual < offset: raise ValueError('断点文件不完整')
    if actual > offset:
        with part.open('r+b') as f: f.truncate(offset)
    if offset and file_digest(part) != state.get('prefixSha256'):
        raise ValueError('断点文件摘要不一致')
    digest = hashlib.sha256()
    if offset:
        with part.open('rb') as f:
            for block in iter(lambda:f.read(1024*1024),b''): digest.update(block)
    request = {'op':'chunk','name':candidate['name'],'dev':candidate['dev'],'ino':candidate['ino'],
               'length':size,'immutable':True}
    last_checkpoint = offset
    with part.open('ab') as target:
        os.chmod(part,0o600)
        while offset < size:
            began = time.monotonic(); count = min(CHUNK,size-offset)
            reply = low_priority_remote(terminal,{**request,'offset':offset,'count':count})
            block = base64.b64decode(reply['data'],validate=True)
            if len(block)!=count or hashlib.sha256(block).hexdigest()!=reply.get('sha256'):
                raise ValueError('传输分块校验失败')
            target.write(block); digest.update(block); offset += count
            if offset-last_checkpoint >= CHECKPOINT or offset == size:
                target.flush(); os.fsync(target.fileno())
                update(statepath,state,status='downloading',downloadedBytes=offset,totalBytes=size,prefixSha256=digest.hexdigest())
                last_checkpoint = offset
            time.sleep(max(0,count/RATE-(time.monotonic()-began)))
    found = next((metadata(item) for item in entries(terminal) if item['name']==candidate['name']),None)
    if found != candidate: raise ValueError('归档在传输期间发生变化')
    return part,digest.hexdigest()


def publish(part, candidate, digest, asset_id, statepath, state):
    update(statepath,state,status='validating',message='在容器内验证 gzip 完整性')
    with gzip.open(part,'rb') as source:
        while source.read(1024*1024): pass
    root = DATA/'kong-access-logs'/'PRODUCT'; root.mkdir(parents=True,exist_ok=True,mode=0o700); root.chmod(0o700)
    key = hashlib.sha256((str(asset_id)+'\0'+state['gateway']).encode()).hexdigest()[:32]
    lockpath = root/(key+'.lock')
    with lockpath.open('a') as lock:
        lockpath.chmod(0o600); fcntl.flock(lock,fcntl.LOCK_EX)
        folder = root/key; folder.mkdir(exist_ok=True,mode=0o700); folder.chmod(0o700)
        target = folder/candidate['name']
        manifest_path = folder/'manifest.json'
        try: manifest = json.loads(manifest_path.read_text())
        except FileNotFoundError: manifest = {}
        if target.exists():
            if file_digest(target) != digest: raise ValueError('缓存中存在同名不同内容的归档')
            part.unlink()
        else:
            os.replace(part,target); os.chmod(target,0o600)
        manifest[candidate['name']] = {'identity':{key:candidate[key] for key in ('dev','ino','size','mtimeNs')},'size':candidate['size'],'sha256':digest}
        save(manifest_path,manifest)
    update(statepath,state,status='completed',message='归档已下载并通过 gzip 校验',cachePath=str(target),sha256=digest,completedAt=timestamp())


def run(statepath):
    state = json.loads(statepath.read_text()); workdir = statepath.parent
    try: os.nice(10)
    except OSError: pass
    while True:
        terminal = None
        try:
            terminal, asset_id = connect(state['gateway'])
            if state.get('assetId') and state['assetId'] != asset_id: raise ValueError('网关资产身份已改变')
            files = entries(terminal)
            if 'baseline' not in state:
                active = next((x for x in files if x.get('name')=='access.log'),None)
                if not active: raise ValueError('未找到活动日志')
                baseline = {'activeIdentity':[active['dev'],active['ino']],
                            'activeMtimeNs':active['mtimeNs'],
                            'archives':[x['name'] for x in files if ARCHIVE.fullmatch(x.get('name',''))],
                            'startedNs':time.time_ns()}
                update(statepath,state,status='waiting',assetId=asset_id,baseline=baseline,message='每小时检查轮转，等待活动日志切换',lastCheckedAt=timestamp())
            if state.get('candidate'):
                candidate = state['candidate']
                existing = next((metadata(x) for x in files if x.get('name')==candidate['name']),None)
                if existing != candidate: raise ValueError('待下载归档已变化')
                update(statepath,state,status='downloading',message='限速下载已确认稳定的归档')
                part,digest = download(terminal,candidate,workdir,statepath,state)
                terminal.close(); terminal = None
                publish(part,candidate,digest,asset_id,statepath,state)
                return
            candidate = rotation_candidate(state['baseline'],files)
            update(statepath,state,status='waiting',lastCheckedAt=timestamp(),message='已检查，等待日志轮转')
            if candidate and not gzip_running(terminal):
                update(statepath,state,status='verifying',message='发现新归档，等待 2 分钟确认压缩结束',candidateName=candidate['name'])
                terminal.close(); terminal = None
                time.sleep(120)
                terminal, again = connect(state['gateway'])
                if again != asset_id: raise ValueError('网关资产身份已改变')
                after = next((metadata(x) for x in entries(terminal) if x.get('name')==candidate['name']),None)
                if after == candidate and not gzip_running(terminal) and candidate['size'] > 0:
                    update(statepath,state,status='downloading',candidate=candidate,downloadedBytes=0,totalBytes=candidate['size'],message='归档稳定，开始限速下载')
                    part,digest = download(terminal,candidate,workdir,statepath,state)
                    terminal.close(); terminal = None
                    publish(part,candidate,digest,asset_id,statepath,state)
                    return
                update(statepath,state,status='waiting',message='归档仍在压缩或发生变化，等待下次检查')
        except ValueError as exc:
            update(statepath,state,status='failed',message=str(exc),finishedAt=timestamp()); return
        except Exception as exc:
            update(statepath,state,status='retrying',message='检查或传输失败：'+type(exc).__name__+'；稍后重试')
        finally:
            if terminal: terminal.close()
        if state.get('candidate'): time.sleep(300)
        else: wait_until_next_hour()


def main():
    parser=argparse.ArgumentParser();parser.add_argument('--state',required=True);args=parser.parse_args()
    path=Path(args.state).resolve()
    if path.parent.parent != WATCH.resolve() or path.name != 'state.json': raise ValueError('无效任务路径')
    state = json.loads(path.read_text())
    gateway = str(ipaddress.ip_address(state['gateway']))
    lockpath = WATCH/('gateway-'+gateway.replace('.','-').replace(':','-')+'.lock')
    with lockpath.open('a') as lock:
        lockpath.chmod(0o600)
        try: fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            update(path,state,status='failed',message='该网关已有轮转监测任务',finishedAt=timestamp()); return
        update(path,state,pid=os.getpid(),processStartedAt=timestamp())
        run(path)


if __name__ == '__main__': main()
