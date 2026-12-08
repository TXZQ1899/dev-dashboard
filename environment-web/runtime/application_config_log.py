"""Bounded, metadata-only diagnostic log for the application config batch."""
import csv
import io
import json
import os
import re
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

MAX_BYTES = 1024 * 1024
READ_BYTES = 192 * 1024
MAX_LINES = 250
EVENTS = {'task_start', 'task_finish', 'task_error', 'phase', 'app_finish',
          'file_start', 'file_done', 'file_error', 'tree_start', 'tree_done', 'tree_error',
          'nacos_start', 'nacos_done', 'nacos_error', 'mapper_skip', 'resource_skip'}
UNREACHABLE_REASONS = {'Nacos 连接超时':'Nacos 不可达（连接超时）',
                       'Nacos 服务器不可达':'Nacos 不可达（服务器此前超时，跳过）'}
UNREACHABLE_HEADER = ('应用ID', '应用名称', '模块', '配置文件', 'profile', 'Data ID', 'Nacos地址', '说明')


def reset(folder):
    path = folder/'application-config-job.log'
    with path.open('w', encoding='utf-8') as output:
        os.chmod(path, 0o600)
    (folder/'application-config-job.log.1').unlink(missing_ok=True)
    reset_unreachable(folder)


def reset_unreachable(folder):
    fd = os.open(folder/'nacos-unreachable.csv', os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, 'w', encoding='utf-8-sig', newline='') as output:
        csv.writer(output).writerow(UNREACHABLE_HEADER)


def _unreachable_cell(value, limit):
    if not isinstance(value, str): return ''
    text = ''.join(c for c in value if c.isprintable())[:limit]
    # Guard spreadsheet formula injection for values collected from repositories.
    return "'"+text if text and text[0] in '=+-@' else text


def append_unreachable(folder, values):
    """Record one row per unreachable Nacos attempt; other events are ignored."""
    if values.get('event') != 'nacos_error': return
    reason = UNREACHABLE_REASONS.get(values.get('errorKind'))
    if not reason: return
    path = values.get('path')
    row = (_unreachable_cell(values.get('appId'), 20), _unreachable_cell(values.get('name'), 120),
           _unreachable_cell(values.get('module'), 120),
           _unreachable_cell(path if isinstance(path, str) and re.fullmatch(r'[\w./-]{1,300}', path)
                             and '..' not in path.split('/') else '', 300),
           _unreachable_cell(values.get('profile'), 40), _unreachable_cell(values.get('dataId'), 120),
           _unreachable_cell(values.get('server'), 160), reason)
    target = folder/'nacos-unreachable.csv'
    if not target.exists():
        reset_unreachable(folder)
    buffer = io.StringIO()
    csv.writer(buffer).writerow(row)
    fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    with os.fdopen(fd, 'ab') as output: output.write(buffer.getvalue().encode('utf-8'))


def append(folder, event, **values):
    if event not in EVENTS: return
    record = {'time':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(timespec='seconds'), 'event':event}
    for key in ('appId', 'name', 'phase', 'status', 'server', 'namespace', 'group', 'dataId', 'profile'):
        value = values.get(key)
        if isinstance(value, str): record[key] = ''.join(c for c in value if c.isprintable())[:120]
    path = values.get('path')
    if isinstance(path, str):
        record['path'] = path[:300] if re.fullmatch(r'[\w./-]{1,300}', path) and '..' not in path.split('/') else '[路径无法安全显示]'
    kind = values.get('errorKind')
    if isinstance(kind, str) and (kind in ('请求失败', 'Codeup 连接失败或超时', 'Codeup 文件树响应无效', 'Codeup 登录失效', 'Codeup AccessKey 鉴权失败',
                                           'Nacos 连接超时', 'Nacos 连接失败', 'Nacos 认证失败', 'Nacos Group 查询失败', 'Nacos 响应超过 256 KiB', 'Nacos 声明无效',
                                           'Nacos 服务器不可达')
                                  or re.fullmatch(r'(?:Codeup|Nacos) HTTP \d{3}', kind)):
        record['errorKind'] = kind
    for key in ('page', 'count', 'elapsedMs', 'completed', 'total'):
        value = values.get(key)
        if isinstance(value, int) and 0 <= value <= 100000000: record[key] = value
    raw = (json.dumps(record, ensure_ascii=False, separators=(',', ':'))+'\n').encode('utf-8')
    path = folder/'application-config-job.log'
    if path.exists() and path.stat().st_size + len(raw) > MAX_BYTES:
        os.replace(path, folder/'application-config-job.log.1')
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    with os.fdopen(fd, 'wb') as output: output.write(raw)


def tail(folder):
    path = folder/'application-config-job.log'
    try:
        with path.open('rb') as source:
            source.seek(0, os.SEEK_END)
            size = source.tell()
            start = max(0, size-READ_BYTES)
            source.seek(start)
            raw = source.read(READ_BYTES)
        lines = raw.splitlines()
        if start and lines: lines = lines[1:]
        events = []
        for line in lines[-MAX_LINES:]:
            try:
                event = json.loads(line)
                if isinstance(event, dict) and event.get('event') in EVENTS: events.append(event)
            except (ValueError, UnicodeError): continue
        return {'events':events, 'truncated': start > 0 or len(lines) > MAX_LINES or (folder/'application-config-job.log.1').exists()}
    except FileNotFoundError:
        return {'events':[], 'truncated':False}
