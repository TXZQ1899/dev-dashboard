#!/usr/bin/env python3
"""Partial serial inspection runner; incomplete checks are explicitly reported."""
import argparse
import base64
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile
import uuid
from pathlib import Path
from urllib.parse import urlsplit
from xml.sax.saxutils import escape
from analyze_logs import analyze
from dependencies import collect_config, export_config_summary, inspect_dubbo, tcp_display_rows, unlisted_urls
from tcp_run import collect as collect_tcp

HERE = Path(__file__).resolve().parent
NON_DUBBO = '非Dubbo 服务'
NON_XXL = '非XXL-Job 应用'
STAGE_LABELS = {
    'Nginx 与配置引用': ['Nginx', '配置引用'], 'Kong网关': ['Kong网关'], 'API 流量': ['API 流量'], 'DNS': ['DNS'],
    '进程与 JVM、日志分析': ['当前进程 ', '应用日志 '],
    '应用配置与关联组件': ['应用配置与关联组件'], 'Dubbo': ['Dubbo'], 'XXL-Job 任务定义': ['XXL-Job 任务定义'],
    'TCP 检查': ['TCP '], '生成 Excel 报告': [],
}
_stage = None
_status = []


def log(message):
    print(json.dumps({'event':'log', 'message':message}, ensure_ascii=False), flush=True)

def stage(name):
    global _stage
    if _stage:
        labels = STAGE_LABELS[_stage]
        rows = [r for r in _status[1:] if any(r[0] == label or label.endswith(' ') and r[0].startswith(label) for label in labels)]
        print(json.dumps({'event':'stage_end', 'name':_stage, 'rows':rows}, ensure_ascii=False), flush=True)
    _stage = name
    print(json.dumps({'event':'stage', 'name':name}, ensure_ascii=False), flush=True)


def cell(value):
    if isinstance(value, (dict, list, tuple)):
        value = json.dumps(value, ensure_ascii=False)
    value = re.sub(r'[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]', '', str('' if value is None else value))
    # Excel's maximum text length per cell.
    return '<c t="inlineStr"><is><t xml:space="preserve">%s</t></is></c>' % escape(value[:32767])


def workbook(path, sheets):
    names = list(sheets)
    types = '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' + ''.join('<Override PartName="/xl/worksheets/sheet%d.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>' % (i+1) for i in range(len(names))) + '</Types>'
    wb = '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>' + ''.join('<sheet name="%s" sheetId="%d" r:id="rId%d"/>' % (escape(name, {'"': '&quot;'}), i+1, i+1) for i, name in enumerate(names)) + '</sheets></workbook>'
    rels = '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' + ''.join('<Relationship Id="rId%d" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet%d.xml"/>' % (i+1, i+1) for i in range(len(names))) + '</Relationships>'
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('[Content_Types].xml', types)
        z.writestr('_rels/.rels', '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
        z.writestr('xl/workbook.xml', wb)
        z.writestr('xl/_rels/workbook.xml.rels', rels)
        for index, rows in enumerate(sheets.values(), 1):
            body = ''.join('<row r="%d">%s</row>' % (n, ''.join(cell(v) for v in row)) for n, row in enumerate(rows, 1))
            z.writestr('xl/worksheets/sheet%d.xml' % index, '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>' + body + '</sheetData></worksheet>')


def collect_host(ip, name, version, directory):
    encoded = base64.b64encode((HERE/'remote_probe.py').read_bytes()).decode('ascii')
    command = [sys.executable, str(HERE/'live_scan.py'), ip, name, version, encoded]
    processes, archives, issues = [], [], []
    output = None; target = None; expected = ''; digest = None; announced = 0; count = 0; observed = None
    if True:
        child = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
        try:
            for line in child.stdout:
                event = json.loads(line)
                kind = event.get('event')
                if kind == 'host':
                    observed = event.get('observedAt')
                    if event.get('elevation') not in ('root', 'passwordless', 'password'):
                        issues.append('提权未成功，当前账号可能无法读取目标进程及日志')
                    log('%s 已登录，发现 %s 个进程候选' % (ip, event.get('count')))
                    if not event.get('count'): issues.append('未发现应用进程，不能证明未运行')
                    if event.get('listenerStatus') != 'complete': issues.append('监听端口查询失败')
                elif kind == 'process': processes.append(event['process'])
                elif kind == 'warning' or kind == 'error':
                    issues.append(event.get('message', '未知错误')); log('%s：%s' % (ip, issues[-1]))
                elif kind == 'scopes': log('%s PID %s：发现 %d 个日志范围' % (ip, event['pid'], len(event['scopes'])))
                elif kind == 'archive_start':
                    if output: raise ValueError('重复的归档开始事件')
                    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
                    directory.chmod(0o700)
                    target = directory / ('%s-%s-%s.tar.gz' % (ip, event['pid'], uuid.uuid4().hex[:8]))
                    output = target.open('xb'); expected = event['sha256']; digest = hashlib.sha256(); announced = event['size']; count = 0
                    if event.get('tarStatus'): issues.append('日志打包时文件仍在变化')
                    log('%s PID %s：开始传输 %d 个日志文件（压缩后 %d 字节）' % (ip, event['pid'], event['fileCount'], announced))
                elif kind == 'archive_chunk':
                    if not output: raise ValueError('归档分块没有开始事件')
                    data = base64.b64decode(event['data'], validate=True); count += len(data)
                    if count > announced: raise ValueError('归档长度超出声明')
                    output.write(data); digest.update(data)
                    log('%s：日志传输 %d/%d 字节' % (ip, count, announced))
                elif kind == 'archive_end':
                    if not output or count != announced or digest.hexdigest() != expected or event.get('sha256') != expected: raise ValueError('归档完整性校验失败')
                    output.close(); output = None; archives.append(target); target = None
            rc = child.wait()
            if rc: issues.append('JumpServer 桥接进程失败（退出码 %s）' % rc)
            if output: issues.append('日志归档传输未完成')
        except Exception:
            child.kill(); child.wait(); raise
        finally:
            if output: output.close()
            if target: target.unlink(missing_ok=True)
    return processes, archives, issues, observed


def log_status(archives, analyzed, analysis_errors, no_access, issues):
    errors = list(analysis_errors)
    if any('日志采集失败' in x or '归档传输未完成' in x or '打包时文件仍在变化' in x for x in issues):
        errors.append('部分日志采集或传输不完整')
    state = 'UNKNOWN' if not archives or not analyzed else 'PARTIAL' if errors else 'COMPLETE'
    if not archives or not analyzed:
        note = '未采集到可分析的日志，ACCESS LOG 状态未确认'
        if issues: note += '；' + '；'.join(dict.fromkeys(issues))
    else:
        note = ('已采集日志中未识别标准 ACCESS LOG；' if no_access else '') + '仅覆盖已发现日志' + ('；' + '；'.join(errors) if errors else '')
    return state, note


def kong_rows(kong):
    rows = [['网关', 'Service Name', 'Route Name', 'Upstream Name', 'Target IP + 端口']]
    for match in kong.get('matches', []):
        upstream = match.get('upstream', {}).get('name', '')
        target = match.get('target', {}).get('target', '')
        services = match.get('services') or []
        if not services:
            rows.append([match.get('gateway', ''), '', '', upstream, target])
        for service in services:
            name = service.get('service', {}).get('name') or ''
            routes = service.get('routes') or []
            if not routes: rows.append([match.get('gateway', ''), name, '', upstream, target])
            for route in routes: rows.append([match.get('gateway', ''), name, route.get('name') or '', upstream, target])
    return rows


def nginx_location_key(row):
    domains = row.get('domains') or []
    if isinstance(domains, str):
        domains = re.split(r'[,\s]+', domains)
    return (row.get('serverIp') or '', row.get('instance') or '', row.get('file') or '',
            row.get('uri') or '', tuple(sorted(set(filter(None, domains)))))


def nginx_matches(snap):
    """Merge snapshot-parsed routes with export rows; export rows for a location the
    snapshot already parsed are dropped: they either duplicate the direct evidence or
    reach the endpoint only through domain transit, so node changes never touch them."""
    api = snap['apiMonitor']
    parsed = {(r.get('serverIp') or '', r.get('instance') or '', r.get('file') or '', r.get('uri') or '')
              for r in snap.get('nginxLocations', [])}
    exported = {}
    hidden = 0
    for row in api['rows']:
        match = {
            'serverIp': row.get('Nginx服务器IP', ''), 'instance': row.get('Nginx实例', ''),
            'file': row.get('配置文件', ''), 'uri': row.get('URI', ''), 'domains': row.get('域名', ''),
            'checkedAt': api.get('generatedAt', ''),
            'source': 'API 监测导出 ' + (api.get('sourceVersion') or ''),
            'evidence': '旧版导出匹配当前端点' if api.get('fallback') else '导出匹配当前端点',
            'matchedEndpoints': [],
        }
        if nginx_location_key(match)[:4] in parsed:
            hidden += 1
            continue
        grouped = exported.setdefault(nginx_location_key(match), match)
        endpoint = row.get('服务IP+端口', '').strip()
        if endpoint and endpoint not in grouped['matchedEndpoints']:
            grouped['matchedEndpoints'].append(endpoint)
    return snap['nginx'] + list(exported.values()), hidden


def nginx_status(snap, matches):
    api = snap['apiMonitor']
    locations = {nginx_location_key(r) for r in matches if r.get('uri')}
    count = str(len(locations)) if matches or api['available'] else '未知'
    if not snap['endpoints'] or (not matches and (not snap['nginxServersScanned'] or not api['available'])):
        state = 'UNKNOWN'
    elif not snap['nginxServersScanned'] or not api['available'] or snap['nginxErrors']:
        state = 'PARTIAL'
    else:
        state = 'COMPLETE'
    note = '已分析：Nginx 服务器 %d 台，%d 个配置文件；匹配 Location %s 个' % (snap['nginxServersScanned'], snap['nginxFilesScanned'], count)
    if not api['available']: note += '；'+api['warning']
    if snap['nginxErrors']: note += '；'+'；'.join(snap['nginxErrors'][:5])
    return ['Nginx', state, note]


def kong_status(kong):
    informational = '仅按字面 IP:端口匹配；未核验 Target 健康状态'
    errors = [w for w in kong['warnings'] if w != informational and ' 使用 Kong 配置缓存（' not in w]
    state = 'UNKNOWN' if not kong['queried'] and not kong['matches'] else 'PARTIAL' if errors else 'COMPLETE'
    hosts = ', '.join(kong['queriedHosts'])
    note = '查询 %d 个网关%s，匹配 %d 条 upstream target' % (
        kong['queried'], f'（{hosts}）' if hosts else '', len(kong['matches']))
    if errors: note += '；'+'；'.join(errors)
    return ['Kong网关', state, note]


def short_status(row, snap, kong, dns, processes):
    label, state, detail = row
    if label in ('Nginx', '配置引用', 'Kong网关') or label.startswith(('当前进程 ', '应用日志 ')):
        return row
    if state not in ('COMPLETE', 'PARTIAL'):
        return row
    if label == 'Nginx' and snap:
        parts = []
        for endpoint in snap['endpoints']:
            matches = [r for r in snap['nginx'] if list(endpoint) in [list(e) for e in r.get('matchedEndpoints', [])]]
            routes = [r for r in matches if r.get('evidence') == '解析路由']
            hosts = {r.get('serverIp') for r in routes if r.get('serverIp')}
            prefix = '%s:%s ' % tuple(endpoint)
            if routes and not hosts: part = '匹配路由，Nginx 服务器 IP 未知'
            elif routes: part = '被 %d 个 Nginx 代理' % len(hosts) + ('（部分服务器 IP 未知）' if any(not r.get('serverIp') for r in routes) else '')
            elif matches: part = '发现配置引用，代理关系待确认'
            else: part = '未发现被 Nginx 代理'
            parts.append(prefix+part)
        summary = '；'.join(parts) or '无可匹配的应用端点'
    elif label == '配置引用' and snap:
        refs = [r for r in snap['references'] if str(r.get('appId','')) != str(snap['appId'])]
        ids = {str(r['appId']) for r in refs if r.get('appId')}
        summary = '被 %d 个其他应用引用' % len(ids) if ids else '未发现被其他应用直接引用'
        if any(not r.get('appId') for r in refs): summary += '；部分应用身份未知'
    elif label == 'Kong' and kong is not None:
        summary = '匹配 Kong Target（网关见详情）' if kong.get('matches') else '未发现被 Kong 网关管理'
    elif label == 'DNS' and dns is not None: summary = '匹配 %d 条 DNS 记录' % len(dns.get('records', []))
    elif label.startswith('当前进程 '):
        found = processes.get(label[len('当前进程 '):], [])
        summary = '匹配进程 PID：'+', '.join(str(p['pid']) for p in found) if found else '未匹配进程'
    elif label.startswith('应用日志 '):
        summary = '无 ACCESS LOG' if '无 ACCESS LOG' in detail else '有 ACCESS LOG'
        if state == 'PARTIAL': summary += '；分析不完整'
    else: return row
    if state == 'PARTIAL' and not label.startswith('应用日志 '): summary += '；检查不完整'
    return [label, state, summary]


def component_system_counts(config):
    components = set()
    unresolved = 0
    for item in config.get('components', []):
        host = str(item.get('host') or '').strip().rstrip('.').lower()
        try: port = int(item.get('port'))
        except (TypeError, ValueError): port = 0
        if host and 0 < port <= 65535 and item.get('confidence') != 'UNKNOWN': components.add((host, port))
        else: unresolved += 1
    systems = set()
    for item in unlisted_urls(config.get('urls', []), config.get('components', [])):
        try:
            value = urlsplit(item.get('url') or '')
            port = value.port or {'http':80, 'https':443}.get(value.scheme.lower())
            if value.hostname and port: systems.add((value.hostname.rstrip('.').lower(), port))
        except ValueError: continue
    return len(components), len(systems), unresolved


def endpoint_counts(report):
    result, missing = {}, 0
    for direction in ('upstream', 'downstream'):
        endpoints = set()
        for flow in report.get(direction, []):
            peer = flow.get('peer') or {}
            ip, port = peer.get('ip'), peer.get('port')
            if ip and isinstance(port, int) and not isinstance(port, bool) and 0 < port <= 65535:
                endpoints.add((ip, port))
            else: missing += 1
        result[direction] = len(endpoints)
    return result, missing


def dubbo_summary(config):
    if not config.get('files'):
        return None
    evidence = config.get('dubboEvidence', [])
    registries = [r for r in config.get('components', []) if r.get('kind') == 'Dubbo 注册中心']
    roles = []
    for role, label in (('PROVIDER', 'Dubbo Provider'), ('CONSUMER', 'Dubbo Consumer')):
        declarations = [r for r in evidence if r.get('role') == role]
        if declarations:
            names = list(dict.fromkeys(r['name'] for r in declarations if r.get('name')))
            roles.append(f'{label} {", ".join(names) or "名称未声明"}')
    if not roles or (not registries and not any(r.get('role') == 'REGISTRY' for r in evidence)):
        return NON_DUBBO
    addresses = []
    for registry in registries:
        host, port = registry.get('host'), registry.get('port')
        if host and port and registry.get('confidence') != 'UNKNOWN':
            address = f'[{host}]:{port}' if ':' in host else f'{host}:{port}'
            if address not in addresses:
                addresses.append(address)
    return '；'.join([*roles, '注册中心 '+(', '.join(addresses) or '地址未解析')])


def xxl_summary(config):
    if not config.get('files'):
        return None
    evidence = [e for e in config.get('xxlJobEvidence', []) if e.get('value')]
    if not evidence:
        return NON_XXL
    parts = []
    admins = [e['value'] for e in evidence if e.get('role') == 'ADMIN']
    if admins:
        resolved = [a for a in admins if '${' not in a]
        parts.append('调度中心 ' + (', '.join(resolved) if resolved else '地址未解析'))
    else:
        parts.append('调度中心 地址未声明')
    appnames = [e['value'] for e in evidence if e.get('role') == 'EXECUTOR' and e.get('name') == 'appname']
    if appnames:
        parts.append('执行器 AppName ' + ', '.join(dict.fromkeys(appnames)))
    ports = [e['value'] for e in evidence if e.get('role') == 'EXECUTOR' and e.get('name') == 'port']
    if ports:
        parts.append('执行器端口 ' + ', '.join(dict.fromkeys(ports)))
    return '；'.join(parts)


def requested_status(row, config, reports):
    label, state, _ = row
    if label == '应用配置与关联组件' and state in ('COMPLETE', 'PARTIAL') and config and config.get('files'):
        count, systems, unresolved = component_system_counts(config)
        note = '识别 %d 个关联组件，%d 个关联系统' % (count, systems)
        if unresolved: note += '；%d 条地址未解析' % unresolved
        if config['warnings']: note += '；' + '；'.join(config['warnings'])
        return [label, state, note]
    if label.startswith('TCP '):
        report = reports.get(label[4:])
        if not report or report.get('status') not in ('complete', 'partial'): return row
        counts, missing = endpoint_counts(report)
        note = '识别上游 %d 个，下游 %d 个' % (counts['upstream'], counts['downstream'])
        warnings = report.get('warnings') or []
        if any('超过 100' in str(w) or '超过100' in str(w) for w in warnings): note += '（采样达到上限，结果不完整）'
        elif report.get('status') == 'partial': note += '（部分信息未确认）'
        if missing: note += '；%d 条连接缺少 IP 或端口' % missing
        return [label, 'PARTIAL' if report.get('status') == 'partial' else 'COMPLETE', note]
    return row


def stage_failure(message, exc):
    if isinstance(exc, subprocess.CalledProcessError):
        return f'{message}（子进程退出码 {exc.returncode}）'
    if isinstance(exc, subprocess.TimeoutExpired):
        return f'{message}（子进程超时）'
    return f'{message}（{type(exc).__name__}）'


def main():
    global _stage, _status
    parser = argparse.ArgumentParser(description='缩容巡检（开发中，未完成的检查会标记 UNKNOWN）')
    parser.add_argument('--app-id', required=True)
    parser.add_argument('--environment', choices=['PRODUCT', 'TEST', 'SIMULATION'], default='PRODUCT')
    parser.add_argument('--output', type=Path, required=True, help='结果目录')
    parser.add_argument('--version', required=True)
    parser.add_argument('--targets', type=Path, required=True)
    parser.add_argument('--tcp-reports', type=Path, help='复用指定目录中已完成的 300 秒检测报告；不指定时执行实时检测')
    parser.add_argument('--items', help='JSON 数组，指定巡检项目')
    parser.add_argument('--tcp-targets', type=Path)
    parser.add_argument('--tcp-duration', type=int, choices=[30, 60, 120, 300], default=300)
    parser.add_argument('--api-traffic-days', type=int, choices=[1,2,3,7,14,21,30], default=1)
    args = parser.parse_args()
    selected = set(json.loads(args.items)) if args.items else {'Nginx','配置引用','Kong网关','API 流量','DNS','进程与 JVM','日志采集与分析','应用配置与关联组件','Dubbo','XXL-Job 任务定义','TCP 检查'}
    os.environ['ENVSCOPE_INSPECTION_LOGS'] = '1' if '日志采集与分析' in selected else '0'
    os.umask(0o077)
    os.environ['ENVSCOPE_INSPECTION_VERSION'] = args.version
    os.environ['ENVSCOPE_INSPECTION_TARGETS'] = str(args.targets)
    args.output.mkdir(parents=True, exist_ok=True, mode=0o700)
    status = [['检查', '状态', '说明']]
    _stage = None
    _status = status
    sheets = {}
    if selected & {'Nginx', '配置引用'}: stage('Nginx 与配置引用')
    log('开始读取应用部署、Nginx 和配置快照')
    try:
        result = subprocess.run([sys.executable, str(HERE/'snapshot_scan.py'), args.app_id, args.environment], stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True)
        snap = json.loads(result.stdout)
        log('快照 %s；端点 %d；Nginx 路由 %d；配置引用 %d' % (snap['version'], len(snap['endpoints']), len(snap['nginx']), len(snap['references'])))
        sheets['部署端点'] = [['服务器IP', '端口', '来源']] + [[r['ip'], r['port'], r['sources']] for r in snap['endpointSources']]
        nginx, nginx_hidden = nginx_matches(snap)
        sheets['Nginx'] = [['服务器IP', '配置文件', 'URI', '域名', '目标', '后端', '命中端点', 'location', '片段置信度', '来源时间', '来源', '证据', 'Nginx实例']] + [[r.get(k, '') for k in ('serverIp', 'file', 'uri', 'domains', 'target', 'backends', 'matchedEndpoints', 'snippet', 'snippetStatus', 'checkedAt', 'source', 'evidence', 'instance')] for r in nginx]
        sheets['API监测入口'] = [['Nginx服务器IP','Nginx实例','配置文件','域名','URI','服务IP+端口','应用ID','应用匹配说明','链路状态','链路置信度']] + [[r.get(k,'') for k in ('Nginx服务器IP','Nginx实例','配置文件','域名','URI','服务IP+端口','应用ID','应用匹配说明','链路状态','链路置信度')] for r in snap['apiMonitor']['rows']]
        sheets['配置引用'] = [['应用ID', '应用名', '配置文件', '行号', '配置项', '命中端点', '配置分组']] + [[r.get(k, '') for k in ('appId', 'appName', 'file', 'line', 'content', 'matchedEndpoints', 'group')] for r in snap['references']]
        api_monitor = snap['apiMonitor']
        sheets['Nginx核查限制'] = [['类型','说明'], ['API 监测导出来源版本',api_monitor.get('sourceVersion') or '未知'], ['API 监测导出时间',api_monitor.get('generatedAt') or '未知'], ['版本限制','旧版导出与当前端点匹配，可能已过期' if api_monitor.get('fallback') else '使用同版本导出'], ['匹配范围','清单未匹配不代表无流量']] + [['采集限制',w] for w in snap['nginxWarnings']] + [['读取错误',e] for e in snap['nginxErrors']]
        if nginx_hidden: sheets['Nginx核查限制'].append(['去重说明', '隐藏 %d 条旧版导出行：当前快照已解析同一 location，调整节点以快照解析路由为准（含域名中转来源）' % nginx_hidden])
        if any(not r.get('应用ID','').strip() for r in api_monitor['rows']): sheets['Nginx核查限制'].append(['应用身份','包含应用身份待确认的端点候选'])
        if 'Nginx' in selected: status.append(nginx_status(snap, nginx))
        refs = [r for r in snap['references'] if str(r.get('appId','')) != str(snap['appId'])]
        ref_count = len({str(r['appId']) for r in refs if r.get('appId')})
        config_state = 'UNKNOWN' if not snap['endpoints'] or not snap['configFilesScanned'] else 'PARTIAL' if snap['configErrors'] or any(not r.get('appId') for r in refs) else 'COMPLETE'
        config_note = '完成配置文件核查，%d 个应用显示引用该服务（扫描 %d 个文件）' % (ref_count, snap['configFilesScanned'])
        if config_state != 'COMPLETE': config_note = '配置文件核查未完成，已识别 %d 个应用显示引用该服务（扫描 %d 个文件）' % (ref_count, snap['configFilesScanned'])
        if any(not r.get('appId') for r in refs): config_note += '；部分引用的应用身份未知'
        if snap['configErrors']: config_note += '；' + '；'.join(snap['configErrors'][:5])
        if '配置引用' in selected: status.append(['配置引用', config_state, config_note])
        for warning in snap['warnings']:
            status.append(['部署端点', 'UNKNOWN', warning])
    except (subprocess.CalledProcessError, OSError, ValueError) as exc:
        log('快照扫描失败：' + type(exc).__name__)
        status.extend([[name, 'FAILED', type(exc).__name__] for name in ('Nginx', '配置引用') if name in selected])
    if selected & {'Kong网关', 'API 流量'}:
        stage('Kong网关')
        log('开始 Kong Admin 查询')
        if 'snap' in locals():
            try:
                from kong_scan import scan_kong
                kong = scan_kong(args.environment, snap['endpoints'], progress=log)
                sheets['Kong'] = kong_rows(kong)
                sheets['Kong核查限制'] = [['类型','说明']] + [['查询限制',w] for w in kong['warnings']]
                if any(not r.get('services') or not any(s.get('routes') for s in r.get('services', [])) for r in kong['matches']):
                    sheets['Kong核查限制'].append(['关联限制','部分匹配 Target 未关联到 Service 或 Route'])
                if 'Kong网关' in selected: status.append(kong_status(kong))
                log('Kong 命中 %d 条 target' % len(kong['matches']))
            except Exception as exc:
                if 'Kong网关' in selected: status.append(['Kong网关', 'FAILED', type(exc).__name__])
                log('Kong 查询失败：' + type(exc).__name__)
        else:
            if 'Kong网关' in selected: status.append(['Kong网关', 'UNKNOWN', '应用端点不可用'])
    if 'API 流量' in selected:
        stage('API 流量')
        log('核对 API 监测入口；从容器数据卷读取 Kong 日志缓存并分析归属')
        if 'snap' in locals() and 'kong' in locals():
            try:
                from api_traffic import collect as collect_api_traffic
                traffic = collect_api_traffic(Path(os.environ.get('ENVSCOPE_DATA','/data')), snap['version'], args.environment, snap['endpoints'], kong, snap['appId'], progress=log, days=args.api_traffic_days)
                sheets['Kong流量'] = [['网关','请求开始日期（北京时间）','请求结束日期（北京时间）','最早日志 UTC','最晚日志 UTC','已读取文件数','可解析日志行','匹配请求数（含OPTIONS）','最近完整同步时间','OPTIONS','按日（北京时间）','按小时（北京时间）','HTTP方法','状态码','路径首段（模块候选）','热门API（不含查询参数）','Referer域名','Route路径','限制']]
                for result in traffic['results']:
                    sheets['Kong流量'].append([result.get(k,'') for k in ('gateway','requestedStartDay','requestedEndDay','start','end','files','parsed','requests','cacheUpdatedAt')]+[result.get('methods',{}).get('OPTIONS',0)]+[result.get(k,'') for k in ('days','hours','methods','statusCodes','modules','topApis','referers','prefixes','warnings')])
                observed = [r for r in traffic['results'] if r.get('files') and r.get('parsed')]
                count = sum(r.get('requests',0) for r in observed)
                options = sum(r.get('methods',{}).get('OPTIONS',0) for r in observed)
                note = '北京时间近 %d 天（含今天）；API 监测入口匹配 %%s 条；' % args.api_traffic_days % (len(snap['apiMonitor']['rows']) if snap['apiMonitor']['available'] else '未知')
                if observed: note += 'Kong %d 台已读卷内日志（%s），已读取记录匹配 %d 次（含 OPTIONS %d 次）；具体时间范围见报告' % (len(observed), '；'.join(r['gateway']+' Target '+', '.join(r.get('targets', [])) for r in observed), count,options)
                else: note += 'Kong 流量未确认'
                note += '；'+'；'.join(traffic['warnings'])
                status.append(['API 流量','PARTIAL' if observed else 'UNKNOWN',note])
            except Exception as exc:
                status.append(['API 流量','UNKNOWN','Kong 流量分析未完成：'+type(exc).__name__])
        else: status.append(['API 流量','UNKNOWN','应用端点或 Kong 查询不可用'])
    if 'DNS' in selected:
        stage('DNS')
        log('开始 DNS 记录检查')
        if 'snap' in locals():
            try:
                names = [name for row in snap['nginx'] if row.get('evidence') == '解析路由' for name in row.get('domains',[])]
                if 'kong' in locals():
                    names.extend(host for row in kong['matches'] for service in row.get('services',[]) for route in service.get('routes',[]) for host in (route.get('hosts') or []))
                query = base64.b64encode(json.dumps({'names':names,'ips':snap['hosts']},ensure_ascii=False).encode()).decode()
                p = subprocess.run([sys.executable, str(HERE/'dns_scan.py'), snap['version'], query],stdout=subprocess.PIPE,stderr=subprocess.PIPE,check=True)
                dns = json.loads(p.stdout)
                sheets['DNS'] = [['域名','解析方式','解析记录','记录状态','线路','来源','租户','公网/内网','观察时间','匹配依据']] + [[r.get(k,'') for k in ('name','type','value','status','line','source','tenant','visibility','observedAt','reason')] for r in dns['records']]
                name_note = '入口域名 %d 个' % len(set(names)) if names else '未发现明确入口域名，仅按服务器 IP 查询'
                status.append(['DNS','PARTIAL' if dns['warnings'] else 'COMPLETE','来源：%s；%s；匹配 %d 条；%s' % (','.join(dns['sources']),name_note,len(dns['records']),'; '.join(dns['warnings']))])
                log('DNS 匹配 %d 条记录' % len(dns['records']))
            except (subprocess.SubprocessError, OSError, ValueError) as exc:
                status.append(['DNS','FAILED',type(exc).__name__]); log('DNS 检查失败：'+type(exc).__name__)
        else: status.append(['DNS','UNKNOWN','应用端点不可用'])
    processes_by_ip = {}
    if selected & {'进程与 JVM', '日志采集与分析'}: stage('进程与 JVM、日志分析')
    processes_sheet = [['服务器IP','PID','启动时间','运行天数','JVM 内存参数（Xms / Xmx）','RSS (MiB)','RSS / 启动参数 Xmx (%)','命令详情（脱敏）','工作目录','工作目录状态','应用目录候选及实际存在状态','监听端口']]
    processes_by_ip = {}
    files_sheet = [['服务器IP','归档/日志文件','总行数','识别访问日志行数','一周内行数','错误']]
    apis_sheet = [['服务器IP','方法','URI（不含查询参数）','状态码','访问次数','访问方 IP 集合']]
    hours_sheet = [['服务器IP','时间区间（小时）','访问次数']]
    errors_sheet = [['服务器IP','时间区间（小时）','日志级别','条数']]
    if 'snap' in locals() and selected & {'进程与 JVM', '日志采集与分析'}:
        for ip in snap['hosts']:
            log('开始通过 JumpServer 检查 '+ip)
            try:
                processes, archives, issues, observed = collect_host(ip, snap['appName'], snap['version'], args.output/'raw_logs')
                processes_by_ip[ip] = processes
                for p in processes:
                    processes_sheet.append([ip]+[p.get(k,'') for k in ('pid','startedAt','days','jvmArgs','rssMiB','rssXmxPercent','command','cwd','cwdStatus','directories','listeners')])
                if not processes: issues.append('未发现可确认的应用进程')
                if '日志采集与分析' in selected and not archives: issues.append('未采集到日志归档')
                process_note = '已核验 %d 个进程；目录存在性已实查，业务归属仍为推断' % len(processes) if processes else '无法确认目标进程；不能据此判断进程不存在'
                if issues: process_note += '；' + '；'.join(dict.fromkeys(issues))
                if '进程与 JVM' in selected: status.append(['当前进程 '+ip, 'PARTIAL' if processes and issues else 'COMPLETE' if processes else 'UNKNOWN', process_note])
                analyzed = 0; analysis_errors = []; no_access = True
                for archive in archives:
                    log('%s：本地分析 %s' % (ip, archive.name))
                    end = dt.datetime.fromisoformat(observed) if observed else dt.datetime.now().astimezone(); result = analyze(archive, end-dt.timedelta(days=7), end)
                    for f in result['files']: files_sheet.append([ip]+[f.get(k,'') for k in ('file','lines','parsed','inWindow','error')])
                    for a in result['apis']: apis_sheet.append([ip]+[a[k] for k in ('method','uri','status','count','clients')])
                    for h in result['hours']: hours_sheet.append([ip,h['hour'],h['count']])
                    for e in result['errors']: errors_sheet.append([ip,e['hour'],e['level'],e['count']])
                    analyzed += len(result['files'])
                    if any(f['parsed'] for f in result['files']): no_access = False
                    analysis_errors.extend(f['error'] for f in result['files'] if f['error'])
                    analysis_errors.extend(w for w in result['warnings'] if not w.startswith('未识别标准 Apache/Nginx access'))
                    if result['hours']:
                        peak = max(h['count'] for h in result['hours'])
                        status.append(['API峰值 '+ip, 'OBSERVED', '每小时最高 %d 次：%s' % (peak, ', '.join(h['hour'] for h in result['hours'] if h['count'] == peak))])
                    issues.extend(result['warnings']); issues.extend(f['error'] for f in result['files'] if f['error'])
                log_state, note = log_status(archives, analyzed, analysis_errors, no_access, issues)
                if '日志采集与分析' in selected: status.append(['应用日志 '+ip, log_state, note])
            except (OSError, ValueError, subprocess.SubprocessError) as exc:
                status.extend([[label+ip,'FAILED',type(exc).__name__] for name, label in [('进程与 JVM','当前进程 '),('日志采集与分析','应用日志 ')] if name in selected])
                log(ip+' 实时采集失败：'+type(exc).__name__)
    sheets.update({'当前进程':processes_sheet, '日志文件':files_sheet, 'API访问':apis_sheet, '访问时段':hours_sheet, '异常时段':errors_sheet})
    config = None
    config_error = ''
    if selected & {'应用配置与关联组件', 'Dubbo', 'XXL-Job 任务定义'}:
        if '应用配置与关联组件' in selected:
            stage('应用配置与关联组件')
            log('开始分析当前环境的已保存应用配置')
        elif 'Dubbo' in selected:
            stage('Dubbo')
            log('读取当前环境的配置快照以识别 Dubbo 注册中心')
        else:
            stage('XXL-Job 任务定义')
            log('读取当前环境的配置快照以识别 XXL-Job 配置声明')
        try:
            config = collect_config(args.app_id, args.environment, processes_by_ip)
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            config_error = stage_failure('应用配置快照读取失败', exc)
    if '应用配置与关联组件' in selected:
        if config_error:
            status.append(['应用配置与关联组件', 'FAILED', config_error])
            log(config_error)
        elif not config['files']:
            status.append(['应用配置与关联组件', 'UNKNOWN', '；'.join(config['warnings'])])
        else:
            export_note = '已导出脱敏摘要'
            try:
                export_config_summary(config, args.output/'app_configs')
            except (OSError, ValueError) as exc:
                export_note = stage_failure('配置脱敏摘要保存失败', exc)
                config['warnings'].append(export_note)
            sheets['关联组件'] = [['组件类型','主机/IP','端口','协议','配置文件','配置键','行号','来源','端点声明置信度','证据及范围']] + [[c.get(k,'') for k in ('kind','host','port','protocol','file','key','line','source','confidence','scope')] for c in config['components']]
            urls = unlisted_urls(config['urls'], config['components'])
            sheets['引用URL'] = [['URL（不含认证信息及查询参数）','配置文件','行号','来源','证据及范围']] + [[u.get(k,'') for k in ('url','file','line','source','scope')] for u in urls]
            state = 'PARTIAL' if config['warnings'] else 'COMPLETE'
            status.append(['应用配置与关联组件', state, '配置快照 %s；分析 %d 个文件；%s；识别 %d 个端点，引用 URL %d 条；生效状态未核实；%s' % (config['snapshotVersion'], len(config['files']), export_note, len(config['components']), len(urls), '；'.join(config['warnings']))])
            log('已分析 %d 个配置文件，识别 %d 个端点和 %d 个非重复 URL' % (len(config['files']), len(config['components']), len(urls)))
    if 'Dubbo' in selected:
        if '应用配置与关联组件' in selected:
            stage('Dubbo')
        if 'snap' not in locals():
            status.append(['Dubbo', 'UNKNOWN', '部署快照不可用，无法核对 Dubbo 注册关系'])
        else:
            evidence = config if config is not None else {'warnings': [config_error]}
            summary = dubbo_summary(evidence)
            try:
                if summary == NON_DUBBO:
                    dubbo = {'status':'COMPLETE', 'rows':[], 'warnings':evidence.get('warnings', [])}
                    detail = '已检查所选环境的应用配置，未发起注册中心查询'
                else:
                    if summary:
                        log('开始 Dubbo 注册关系检查')
                    dubbo = inspect_dubbo(args.app_id, args.environment, snap, evidence, processes_by_ip)
                    detail = '匹配 %d 条注册关系' % len(dubbo['rows']) if dubbo['status'] in ('COMPLETE', 'PARTIAL') else 'Dubbo 注册关系未核实'
                keys=('registry','interface','role','providerName','providerIp','providerPort','providerAppId','providerAppName','providerConfidence','consumerName','consumerIp','consumerPort','consumerAppId','consumerAppName','consumerConfidence')
                sheets['Dubbo服务'] = [['Dubbo Register','服务接口','当前应用角色','Provider Name','Provider IP','Provider 端口','Provider 应用ID','Provider 应用名称','Provider 归属置信度','Consumer Name','Consumer IP','Consumer 端口','Consumer 应用ID','Consumer 应用名称','Consumer 归属置信度']] + [[r.get(k,'') for k in keys] for r in dubbo['rows'] if r.get('role') in ('PROVIDER','CONSUMER')]
                notes = [detail, *dubbo['warnings']]
                sheets['Dubbo核查限制'] = [['说明'], ['巡检说明中的角色与名称来自应用配置声明'], *[[note] for note in notes]]
                status.append(['Dubbo', dubbo['status'], summary or '；'.join(notes)])
                log('Dubbo 检查状态：'+(NON_DUBBO if summary == NON_DUBBO else dubbo['status']))
            except (OSError, ValueError, subprocess.SubprocessError) as exc:
                detail = stage_failure('Dubbo 注册中心检查失败', exc)
                status.append(['Dubbo', 'FAILED', '；'.join(filter(None, (summary, detail)))])
                log(detail)
    if 'XXL-Job 任务定义' in selected:
        if selected & {'应用配置与关联组件', 'Dubbo'}:
            stage('XXL-Job 任务定义')
        evidence = config if config is not None else {'files': [], 'xxlJobEvidence': [], 'warnings': [config_error] if config_error else []}
        summary = xxl_summary(evidence)
        if not evidence['files']:
            note = '；'.join(evidence['warnings']) or '应用配置快照不可用，XXL-Job 配置未确认'
            status.append(['XXL-Job 任务定义', 'UNKNOWN', note])
            log('XXL-Job 任务定义状态：UNKNOWN')
        elif summary == NON_XXL:
            status.append(['XXL-Job 任务定义', 'COMPLETE', summary])
            log('XXL-Job 检查状态：'+NON_XXL)
        else:
            sheets['XXL-Job任务定义'] = [['角色', '配置项', '声明值', '配置文件', '行号']] + [
                [e.get('role', ''), e.get('name', ''), e.get('value', ''), e.get('file', ''), e.get('line', '')]
                for e in evidence.get('xxlJobEvidence', []) if e.get('value')]
            status.append(['XXL-Job 任务定义', 'COMPLETE', summary + '；生效状态未核实'])
            log('XXL-Job 检查已识别 %d 条配置声明' % len(evidence.get('xxlJobEvidence', [])))
    if 'TCP 检查' in selected and 'snap' in locals():
        stage('TCP 检查')
        log(f'开始逐台进行 {args.tcp_duration} 秒 TCP 连接检测' if not args.tcp_reports else f'读取指定的 {args.tcp_duration} 秒 TCP 检测报告')
        tcp_errors=[]
        if args.tcp_reports:
            tcp_paths = sorted(args.tcp_reports.glob('tcp-*.json'))
        else:
            tcp_paths,tcp_errors=collect_tcp(args.app_id,args.environment,args.output/'tcp_reports',log, args.tcp_duration, args.tcp_targets)
        by_ip={}; reports_by_identity={}
        for path in tcp_paths:
            try:
                report=json.loads(path.read_text(encoding='utf-8')); target=report.get('target') or {}; ip=target.get('serverIp'); pid=target.get('pid')
                if not ip or report.get('environment')!=args.environment or report.get('sourceVersion')!=snap['version'] or report.get('coverage',{}).get('requestedSeconds')!=args.tcp_duration:
                    tcp_errors.append((str(ip or path.name),'报告版本、环境或观察时长不匹配')); continue
                reports_by_identity[(target.get('assetId'), pid)] = report
            except (OSError,ValueError,TypeError): tcp_errors.append((path.name,'读取报告失败'))
        targets = json.loads((args.tcp_targets or args.targets).read_text())
        for index, target in enumerate(targets):
            ip, pid = target.get('ip') or '未知服务器', target.get('pid')
            key = f'{ip} PID {pid}'
            report=reports_by_identity.get((target.get('assetId'), pid))
            if not report:
                detail=target.get('reason') or '；'.join(message for host,message in tcp_errors if host in ('',ip)) or f'没有该实例的 {args.tcp_duration} 秒检测报告'
                status.append(['TCP '+key,'UNKNOWN',detail]); sheets['TCP_%d' % (index+1)]=[['状态','说明'],['UNKNOWN',detail]]; continue
            sheets['TCP_%d' % (index+1)]=tcp_display_rows(report)
            by_ip[key] = report
            coverage=report.get('coverage',{}); st=str(report.get('status','UNKNOWN')).upper()
            status.append(['TCP '+key,st,'请求 %s 秒，实际有效跨度 %s 秒；%s' % (args.tcp_duration, coverage.get('actualSeconds','UNKNOWN'),'；'.join(report.get('warnings',[])[:4]))])
    elif 'TCP 检查' in selected:
        status.append(['TCP ', 'UNKNOWN', '应用端点不可用'])
    stage('生成 Excel 报告')
    for name in sorted({'Nginx','配置引用','Kong网关','API 流量','DNS','进程与 JVM','日志采集与分析','应用配置与关联组件','Dubbo','XXL-Job 任务定义','TCP 检查'} - selected):
        status.append([name, 'SKIPPED', '未选择'])
    sheets['检查详情'] = [list(row) for row in status]
    snap_result, kong_result, dns_result = locals().get('snap'), locals().get('kong'), locals().get('dns')
    status = [status[0]] + [short_status(row, snap_result, kong_result, dns_result, processes_by_ip) for row in status[1:]]
    tcp_results = locals().get('by_ip', {})
    status = [status[0]] + [requested_status(row, config, tcp_results) for row in status[1:]]
    sheets = {'检查状态': status, **sheets}
    path = args.output / '巡检结果.xlsx'
    workbook(path, sheets)
    (args.output/'inspection-status.json').write_text(json.dumps({
        'status':status[1:], 'sourceVersion':args.version, 'appName':(snap_result or {}).get('appName'),
    }, ensure_ascii=False), encoding='utf-8')
    log('Excel 报告已生成；未完成项请查看检查状态')
    return 0


if __name__ == '__main__':
    sys.exit(main())
