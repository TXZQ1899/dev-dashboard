"""Read known environment-scoped Kong Admin APIs; retain failed coverage."""
import json
import io
import fcntl
import os
from contextlib import redirect_stdout, contextmanager, nullcontext
from pathlib import Path
import sys
import tempfile
import time
from datetime import datetime, timezone
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlsplit
from urllib.request import urlopen

# Kept in step with lib/topology/request/kong.ts; no gateway is inferred.
GATEWAYS = {'PRODUCT':['10.179.4.220', '10.179.4.73', '10.58.16.5', '10.58.6.145'], 'TEST':['10.179.2.144'], 'SIMULATION':[]}
VIA_JUMPSERVER = {'10.58.16.5', '10.58.6.145'}


def error_kind(exc):
    if isinstance(exc, HTTPError): return f'HTTP {exc.code}'
    reason = getattr(exc, 'reason', exc)
    if isinstance(reason, TimeoutError): return '连接超时'
    return type(reason).__name__ if isinstance(reason, BaseException) else type(exc).__name__


def scan_gateway(host, opener, wanted, result, progress=lambda _:None):
    base = f'http://{host}:8001'
    def pages(path):
        seen, rows = set(), []
        while path:
            parsed = urlsplit(path)
            if parsed.scheme or parsed.netloc or not path.startswith('/') or path.startswith('//') or path in seen or len(seen) >= 100:
                raise ValueError('无效或超限的分页链接')
            seen.add(path)
            for attempt in range(3):
                try:
                    with opener(base+path, timeout=10) as response: body=json.load(response)
                    break
                except HTTPError as exc:
                    exc.close()
                    if (exc.code != 429 and exc.code < 500) or attempt == 2: raise
                    time.sleep(0.5 * (2 ** attempt))
                except (URLError,TimeoutError,ConnectionError,OSError):
                    if attempt == 2: raise
                    time.sleep(0.5 * (2 ** attempt))
            if not isinstance(body,dict) or not isinstance(body.get('data'),list):raise ValueError('无效响应')
            rows.extend(body['data']);path=body.get('next')
        return rows
    try:upstreams=pages('/upstreams?size=100')
    except Exception as exc:
        result['warnings'].append(f'{host} Upstream 列表查询失败：{error_kind(exc)}');return
    result['partial'] += 1
    complete=True
    progress('%s：读取到 %d 个 Upstream，开始查询 Service 和 Route' % (host, len(upstreams)))
    def optional_pages(path,label):
        nonlocal complete
        try:return pages(path)
        except Exception as exc:
            complete=False;result['warnings'].append(f'{host} {label} 查询失败：{error_kind(exc)}');return []
    services=optional_pages('/services?size=100','Service 列表')
    routes=optional_pages('/routes?size=100','Route 列表')
    all_targets = {}
    for index, upstream in enumerate(upstreams, 1):
        if index == 1 or index % 10 == 0 or index == len(upstreams):
            progress('%s：查询 Upstream Target %d/%d' % (host, index, len(upstreams)))
        try: targets=pages('/upstreams/'+quote(str(upstream['id']),safe='')+'/targets?size=100')
        except Exception as exc:
            complete=False;result['warnings'].append(f'{host} Upstream {upstream.get("name", "未知")} 的 Target 查询失败：{error_kind(exc)}');continue
        all_targets[str(upstream['id'])] = targets
    config = {'upstreams':upstreams, 'services':services, 'routes':routes, 'targets':all_targets}
    match_config(host, wanted, result, config)
    if complete:
        result['queried']+=1
        result['partial']-=1
    return config if complete else None


def match_config(host, wanted, result, config):
    routes, services = config['routes'], config['services']
    for upstream in config['upstreams']:
        targets = config['targets'].get(str(upstream['id']), [])
        for target in targets:
            if target.get('target') not in wanted: continue
            related = [s for s in services if s.get('host') == upstream.get('name')]
            result['matches'].append({'gateway':host,'upstream':upstream,'target':target,'allTargets':targets,'allRoutes':routes,
                'services':[{'service':service,'routes':[r for r in routes if (r.get('service') or {}).get('id')==service.get('id')]} for service in related]})


def cache_path(environment, host):
    if environment not in GATEWAYS or host not in GATEWAYS[environment]: raise ValueError('网关不在已配置范围')
    return Path(os.environ.get('ENVSCOPE_DATA','/data'))/'kong-admin-cache'/environment/(host+'.json')


@contextmanager
def cache_lock(environment, host):
    path = cache_path(environment, host)
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    path.parent.chmod(0o700)
    fd = os.open(str(path) + '.lock', os.O_CREAT | os.O_RDWR, 0o600)
    with os.fdopen(fd, 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield

def read_cache(environment, host):
    try:
        data = json.loads(cache_path(environment,host).read_text())
        config = data['config']
        if data.get('schemaVersion') != 1 or data.get('gateway') != host or data.get('environment') != environment or not data.get('observedAt'): return None
        if not all(isinstance(config.get(k),list) for k in ('upstreams','services','routes')) or not isinstance(config.get('targets'),dict): return None
        if any(str(u.get('id')) not in config['targets'] or not isinstance(config['targets'][str(u.get('id'))],list) for u in config['upstreams']): return None
        return data
    except (OSError, ValueError, KeyError, TypeError, AttributeError): return None


def save_cache(environment, host, config):
    # Only fields used by matching and conservative traffic attribution are retained.
    def project(row, fields): return {key:row[key] for key in fields if key in row}
    config = {'upstreams':[project(x,('id','name')) for x in config['upstreams']],
        'services':[project(x,('id','name','host')) for x in config['services']],
        'routes':[{**project(x,('id','name','paths')), 'service': {'id':(x.get('service') or {}).get('id')}, **{k:bool(x.get(k)) for k in ('hosts','methods','headers','snis','sources','destinations')}} for x in config['routes']],
        'targets':{key:[project(x,('target','weight')) for x in value] for key,value in config['targets'].items()}}
    path=cache_path(environment,host); path.parent.mkdir(parents=True,exist_ok=True,mode=0o700); path.parent.chmod(0o700)
    data={'schemaVersion':1,'gateway':host,'environment':environment,'observedAt':datetime.now(timezone.utc).isoformat(),'config':config}
    fd, temp = tempfile.mkstemp(prefix='.kong-',dir=path.parent)
    try:
        with os.fdopen(fd,'w') as out: json.dump(data,out,ensure_ascii=False)
        os.chmod(temp,0o600); os.replace(temp,path)
    finally:
        if os.path.exists(temp): os.unlink(temp)
    return data


def scan_kong(environment, endpoints, opener=urlopen, progress=lambda _:None, *, force_refresh=False, only_host=None, use_cache=None):
    wanted = {f'{ip}:{port}' for ip, port in endpoints}
    result = {'matches':[], 'queried':0, 'queriedHosts':[], 'partial':0, 'warnings':[]}
    if not wanted and not force_refresh:
        result['warnings'].append('应用端点不可用')
        return result
    if not GATEWAYS.get(environment):
        result['warnings'].append('此环境的 Kong Admin 未配置')
        return result
    if only_host and only_host not in GATEWAYS[environment]: raise ValueError('网关不在已配置范围')
    if use_cache is None: use_cache = opener is urlopen
    for host in ([only_host] if only_host else GATEWAYS[environment]):
        with cache_lock(environment, host) if use_cache else nullcontext():
            cached = read_cache(environment,host) if use_cache and not force_refresh else None
            if cached:
                match_config(host,wanted,result,cached['config']); result['queried'] += 1
                result['queriedHosts'].append(host)
                result['warnings'].append(f'{host} 使用 Kong 配置缓存（观察时间 {cached["observedAt"]}），配置可能已变化')
                progress(f'{host}：使用 Kong 配置缓存，观察时间 {cached["observedAt"]}')
                continue
            progress('%s：开始查询 Kong Admin' % host)
            terminal = None
            gateway_opener = opener
            if host in VIA_JUMPSERVER and opener is urlopen:
                try:
                    from application_check import open_terminal
                    from kong_admin_via_jumpserver import asset_for_gateway, request
                    from service import credentials, read
                    data=Path(os.environ.get('ENVSCOPE_DATA','/data'))
                    version=os.environ.get('ENVSCOPE_INSPECTION_VERSION') or read(data/'current.json',{}).get('id','')
                    asset=asset_for_gateway(data,host,version)
                    with redirect_stdout(sys.stderr): terminal,_=open_terminal(asset,credentials(),read(data/'secrets/ip-password-map.json',{}))
                    def gateway_opener(url, timeout):
                        parsed=urlsplit(url); path=parsed.path+('?' + parsed.query if parsed.query else '')
                        with redirect_stdout(sys.stderr): result=request(terminal,path)
                        if 'error' in result: raise OSError('网关本机 Admin 查询失败')
                        return io.BytesIO(json.dumps(result['data']).encode())
                except Exception as exc:
                    if terminal:terminal.close()
                    result['warnings'].append(f'{host} JumpServer 查询失败：{type(exc).__name__}')
                    progress('%s：JumpServer 查询失败（%s）' % (host, type(exc).__name__))
                    continue
            try:
                queried_before = result['queried']
                before = len(result['matches']); warnings_before = len(result['warnings'])
                config = scan_gateway(host,gateway_opener,wanted,result,progress)
                if config is not None and use_cache:
                    cached = save_cache(environment,host,config)
                    progress(f'{host}：已保存配置缓存，观察时间 {cached["observedAt"]}')
                progress('%s：查询结束%s，匹配 %d 条 Target' % (host, '（存在查询失败）' if len(result['warnings']) > warnings_before else '', len(result['matches']) - before))
                if config is not None:
                    result['queriedHosts'].append(host)
            except Exception as exc:
                result['queried'] = queried_before
                result['warnings'].append(f'{host} 查询失败：{type(exc).__name__}')
                progress('%s：查询失败（%s）' % (host, type(exc).__name__))
            finally:
                if terminal:terminal.close()
    result['warnings'].append('仅按字面 IP:端口匹配；未核验 Target 健康状态')
    return result
