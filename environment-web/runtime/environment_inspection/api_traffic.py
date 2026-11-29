"""Attribute Kong paths and aggregate cached access logs from the data volume."""
import base64
import datetime as dt
import json
import os
import re
import sys
import tempfile
import time
import hashlib
import fcntl
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import application_check


def plain_path(value):
    return isinstance(value, str) and bool(re.fullmatch(r'/[A-Za-z0-9._~/%-]*', value)) and not value.startswith('/~')


def paths_for_gateway(matches, gateway, endpoints):
    wanted = {f'{ip}:{port}' for ip,port in endpoints}
    candidates, reasons = set(), []
    for match in matches:
        if match.get('gateway') != gateway: continue
        targets = match.get('allTargets')
        if not isinstance(targets, list) or not targets:
            reasons.append('Target 列表未知'); continue
        try:
            active = {str(t.get('target') or '') for t in targets if int(t.get('weight',100)) > 0}
        except (ValueError, TypeError, AttributeError):
            reasons.append('Target 权重未知'); continue
        matched_target = (match.get('target') or {}).get('target')
        if matched_target not in wanted or matched_target not in active:
            reasons.append('未确认应用的正权重 Target'); continue
        if not active or not active <= wanted:
            reasons.append('Upstream 包含其他或未知 Target，不能按应用统计'); continue
        routes = match.get('allRoutes')
        if not isinstance(routes, list):
            reasons.append('路由清单未知'); continue
        for item in match.get('services', []):
            service_id = (item.get('service') or {}).get('id')
            if not service_id: continue
            for route in item.get('routes', []):
                if any(route.get(k) for k in ('hosts','methods','headers','snis','sources','destinations')):
                    reasons.append('Route 含请求条件，无法仅按路径归属'); continue
                paths = route.get('paths') or []
                if not paths or any(not plain_path(p) for p in paths):
                    reasons.append('Route 路径未知或为正则'); continue
                for path in paths:
                    conflict = False
                    for other in routes:
                        if (other.get('service') or {}).get('id') == service_id: continue
                        other_paths = other.get('paths') or []
                        if not other_paths or any(not plain_path(p) or p.startswith(path) or path.startswith(p) for p in other_paths):
                            conflict = True; break
                    if conflict: reasons.append('Route 与其他服务的路径可能重叠'); continue
                    candidates.add(path)
    return sorted(candidates), sorted(set(reasons))


def shared_log_evidence(terminal, matches, gateway):
    """Two distinct, unambiguous current service paths observed in the live file."""
    import kong_log_cache as cache
    from kong_log_probe import PATTERN
    routes = next((m.get('allRoutes') for m in matches if m.get('gateway') == gateway and isinstance(m.get('allRoutes'),list)), [])
    paths = []
    for route in routes:
        service = (route.get('service') or {}).get('id')
        if not service or any(route.get(k) for k in ('hosts','methods','headers','snis','sources','destinations')): continue
        for path in route.get('paths') or []:
            if not plain_path(path): continue
            if any((other.get('service') or {}).get('id') != service and
                   (not other.get('paths') or any(not plain_path(p) or p.startswith(path) or path.startswith(p) for p in other.get('paths',[]))) for other in routes):
                continue
            paths.append((path,service))
    if len({service for _,service in paths}) < 2: return False
    inventory = cache.remote(terminal,{'op':'list'})
    live = next((e for e in inventory.get('files',[]) if e.get('name')=='access.log'),None)
    if not live or not isinstance(live.get('size'),int): return False
    found = set(); offset = 0; limit = min(live['size'], 2*1024*1024); remainder = b''
    while offset < limit:
        count = min(cache.CHUNK,limit-offset)
        request = {'op':'chunk','name':'access.log','dev':live['dev'],'ino':live['ino'],'length':live['size'],'offset':offset,'count':count,'immutable':False}
        reply = cache.remote(terminal,request); chunk = base64.b64decode(reply['data'],validate=True)
        if len(chunk)!=count or hashlib.sha256(chunk).hexdigest()!=reply.get('sha256'): raise ValueError('日志抽样校验失败')
        lines = (remainder+chunk).split(b'\n'); remainder = lines.pop()
        for line in lines:
            match = PATTERN.match(line.decode('utf-8','replace'))
            if not match: continue
            uri = match[3].split('?',1)[0]
            for prefix, service in paths:
                if uri == prefix.rstrip('/') or uri.startswith(prefix if prefix.endswith('/') else prefix+'/'):
                    found.add(service)
                    if len(found)>=2: return True
        offset += count
    return False


def collect(data, version, environment, endpoints, kong, app_id, opener=application_check.open_terminal, progress=lambda _:None, days=1):
    from kong_scan import GATEWAYS
    if type(days) is not int or days not in (1,2,3,7,14,21,30): raise ValueError('无效 API 流量分析范围')
    today = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).date()
    start_day, end_day = (today - dt.timedelta(days=days-1)).isoformat(), today.isoformat()
    data = Path(data)
    try:
        snapshot = json.loads((data/'versions'/version/'jumpserver-snapshot.json').read_text())
        inventory = json.loads((data/'versions'/version/'snapshot.json').read_text())
    except (OSError, ValueError):
        return {'results':[], 'warnings':['来源快照不可读取']}
    wanted = {(str(ip), str(port)) for ip,port in endpoints}
    for app in inventory.get('apps', []):
        if str(app.get('id')) == str(app_id): continue
        for dep in (app.get('envs') or {}).get(environment, []):
            if (str(dep.get('ip') or ''), str(dep.get('port') or app.get('port') or '')) in wanted:
                return {'results':[], 'warnings':['应用端点同时被其他部署声明，Kong 日志归属待确认']}
    results, warnings = [], [w for w in kong.get('warnings', []) if '使用 Kong 配置缓存' in str(w)]
    gateways = GATEWAYS.get(environment, [])
    if not gateways: return {'results':[], 'warnings':['此环境没有已配置的 Kong 网关']}
    for gateway in gateways:
        matches = [match for match in kong.get('matches', []) if match.get('gateway') == gateway]
        if not matches:
            incomplete = any(str(warning).startswith(gateway+' ') and '失败' in str(warning) for warning in kong.get('warnings', []))
            if incomplete: warnings.append(gateway+'：Kong 查询不完整，Target 匹配状态未知，未读取日志')
            progress(gateway+('：Kong 查询不完整，Target 匹配状态未知，不读取日志' if incomplete else '：未发现匹配应用端点的 Target，不读取日志'))
            continue
        prefixes, reasons = paths_for_gateway(matches, gateway, endpoints)
        warnings.extend(gateway+'：'+reason for reason in reasons)
        if not prefixes:
            warnings.append(gateway+'：没有可确认归属的 Kong Route，未统计日志'); progress(gateway+'：没有可确认归属的 Route，跳过日志分析'); continue
        targets = sorted({match['target']['target'] for match in matches if paths_for_gateway([match], gateway, endpoints)[0]})
        progress(gateway+'：匹配应用 Target '+', '.join(targets)+'；读取本地日志')
        assets = [a for a in snapshot.get('assets', []) if a.get('ip') == gateway]
        if len(assets) != 1:
            warnings.append(gateway+'：JumpServer 资产无法唯一定位'); continue
        parent = data/'kong-access-logs'/environment
        key = hashlib.sha256((str(assets[0].get('id'))+'\0'+gateway).encode()).hexdigest()[:32]
        persistent = parent/key
        try:
            from kong_log_scheduled_sync import cached_records
            from kong_log_probe import analyze
            if not persistent.is_dir():
                warnings.append(gateway+'：尚无定时同步的日志缓存');progress(gateway+'：本地日志缓存缺失，跳过');continue
            parent.mkdir(parents=True,exist_ok=True,mode=0o700); parent.chmod(0o700)
            lock_path = parent/(key+'.lock')
            if lock_path.is_symlink() or persistent.is_symlink():raise ValueError('网关缓存路径无效')
            analysis_root=data/'checks';analysis_root.mkdir(parents=True,exist_ok=True,mode=0o700)
            with tempfile.TemporaryDirectory(prefix='kong-analysis-',dir=analysis_root) as temporary:
                snapshots=[]
                with lock_path.open('a') as lock:
                    lock_path.chmod(0o600); fcntl.flock(lock,fcntl.LOCK_SH)
                    records, cache_warnings = cached_records(persistent, start_day=start_day, end_day=end_day)
                    for number,(source,expected) in enumerate(records):
                        target=Path(temporary)/(str(number)+('.gz' if source.name.endswith('.gz') else '.log'))
                        os.link(source,target,follow_symlinks=False);snapshots.append((target,expected))
                    fcntl.flock(lock,fcntl.LOCK_UN)
                paths=[]
                progress('%s：准备校验 %d 个缓存日志文件' % (gateway, len(snapshots)))
                for index, (path,expected) in enumerate(snapshots, 1):
                    progress('%s：校验缓存文件 %d/%d' % (gateway, index, len(snapshots)))
                    digest = hashlib.sha256(); checked = 0; last_update = time.monotonic()
                    with path.open('rb') as source:
                        for chunk in iter(lambda: source.read(1024*1024), b''):
                            digest.update(chunk); checked += len(chunk)
                            tick = time.monotonic()
                            if tick - last_update >= 20:
                                progress('%s：校验缓存文件 %d/%d，已读取 %d MiB' % (gateway, index, len(snapshots), checked // (1024*1024)))
                                last_update = tick
                    if expected and digest.hexdigest()==expected:paths.append(path)
                    else:cache_warnings.append('已登记的日志缓存校验失败')
                result = analyze(paths, prefixes, progress=lambda message: progress(gateway+'：'+message), start_day=start_day, end_day=end_day)
                progress('%s：日志分析完成，解析 %d 行' % (gateway, result['parsed']))
                schedule_state = json.loads((data/'kong-log-schedule'/'status.json').read_text()) if (data/'kong-log-schedule'/'status.json').is_file() else {}
                last_sync = (schedule_state.get('gateways',{}).get(gateway) or {}).get('lastSuccessfulAt','')
                result.update(gateway=gateway,prefixes=prefixes,targets=targets,shared=True,updatedFiles=0,cacheUpdatedAt=last_sync,requestedStartDay=start_day,requestedEndDay=end_day)
                if not last_sync: warnings.append(gateway+'：最近完整同步时间未知')
                warnings.extend(gateway+'：'+w for w in cache_warnings)
            results.append(result)
            if not result.get('files') or not result.get('parsed'): warnings.append(gateway+'：未读取到可识别的 Access Log')
            warnings.extend(gateway+'：'+w for w in result.get('warnings',[]))
        except Exception as exc:
            warnings.append(gateway+'：Kong AccessLog 缓存读取失败：'+type(exc).__name__)
            progress(gateway+'：本地日志缓存读取失败（'+type(exc).__name__+'）')
    warnings.append('请求北京时间 %s 至 %s；仅覆盖已确认路径和已读取日志；' % (start_day,end_day) + '当前 Kong 路由不证明历史路由未变化，日志时间窗口与其他入口可能不完整；多网关计数直接相加，跨网关转发可能重复')
    return {'results':results, 'warnings':warnings}
