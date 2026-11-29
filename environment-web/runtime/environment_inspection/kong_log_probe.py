"""Aggregate cached Kong files inside the application container."""
import collections
import datetime as dt
import gzip
import re
import time
import zlib
from urllib.parse import urlsplit

PATTERN = re.compile(r'^\S+\s+\S+\s+\S+\s+\[([^]]+)\]\s+"([A-Z]+)\s+(\S+)\s+HTTP/[^\"]+"\s+(\d{3})\s+\S+\s+"([^\"]*)"')


def analyze(paths, prefixes, progress=lambda *_: None, start_day=None, end_day=None):
    counts = collections.Counter(); methods = collections.Counter(); statuses = collections.Counter()
    days = collections.Counter(); hours = collections.Counter(); referers = collections.Counter(); modules = collections.Counter()
    warnings = set(); scanned = parsed = matching = files_read = unparsed = 0
    first = last = None
    last_progress = time.monotonic()
    for index, path in enumerate(paths, 1):
        progress('分析日志文件 %d/%d' % (index, len(paths)))
        try:
            with (gzip.open(path, 'rb') if str(path).endswith('.gz') else open(path, 'rb')) as source:
                files_read += 1
                while True:
                    line = source.readline(1024*1024+1)
                    if not line: break
                    scanned += len(line)
                    tick = time.monotonic()
                    if tick - last_progress >= 20:
                        progress('分析日志文件 %d/%d，已读取 %d MiB、解析 %d 行' % (index, len(paths), scanned // (1024*1024), parsed))
                        last_progress = tick
                    if len(line)>1024*1024:
                        warnings.add('日志行超过读取上限'); break
                    if not line.endswith(b'\n'):
                        warnings.add('日志末尾存在未完成的行'); break
                    match = PATTERN.match(line.decode('utf-8','replace'))
                    if not match:
                        unparsed += 1; continue
                    try: stamp = dt.datetime.strptime(match[1], '%d/%b/%Y:%H:%M:%S %z').astimezone(dt.timezone.utc)
                    except ValueError:
                        unparsed += 1; continue
                    day = stamp.astimezone(dt.timezone(dt.timedelta(hours=8))).date().isoformat()
                    if start_day and day < start_day or end_day and day > end_day: continue
                    parsed += 1
                    first = min(first, stamp) if first else stamp
                    last = max(last, stamp) if last else stamp
                    uri = match[3].split('?',1)[0]
                    hits = [p for p in prefixes if uri == p.rstrip('/') or uri.startswith(p if p.endswith('/') else p+'/')]
                    if not hits: continue
                    matching += 1; methods[match[2]] += 1; statuses[match[4]] += 1
                    prefix = max(hits,key=len)
                    module = uri[len(prefix.rstrip('/')):].strip('/').split('/',1)[0] or '(根路径)'
                    module = re.sub(r'^\d{2,}$', '{id}', module)[:128]
                    if len(modules) >= 5000 and module not in modules:
                        module = '(其他模块)'; warnings.add('模块种类超过上限，已合并其他项')
                    modules[module] += 1
                    local = stamp.astimezone(dt.timezone(dt.timedelta(hours=8)))
                    days[local.strftime('%Y-%m-%d')] += 1; hours[local.strftime('%Y-%m-%d %H:00')] += 1
                    normalized = re.sub(r'/\d{2,}(?=/|$)', '/{id}', uri)[:512]
                    if len(counts) >= 5000 and normalized not in counts:
                        normalized = '(其他路径)'; warnings.add('API 路径种类超过上限，已合并其他项')
                    counts[normalized] += 1
                    try: domain = urlsplit(match[5]).hostname or '(none)'
                    except ValueError: domain = '(invalid)'
                    domain = domain[:253]
                    if len(referers) >= 5000 and domain not in referers:
                        domain = '(其他域名)'; warnings.add('Referer 域名种类超过上限，已合并其他项')
                    referers[domain] += 1
        except (OSError, EOFError, zlib.error): warnings.add('日志文件不可读取或解压失败')
    if unparsed: warnings.add('%d 行日志格式或时间无法解析' % unparsed)
    return {'start':first.isoformat() if first else '', 'end':last.isoformat() if last else '', 'files':files_read,
            'filesDiscovered':len(paths), 'bytes':scanned, 'parsed':parsed, 'requests':matching,
            'methods':dict(methods), 'statusCodes':dict(statuses), 'days':dict(days), 'hours':dict(hours),
            'modules':modules.most_common(30), 'topApis':counts.most_common(30),
            'referers':referers.most_common(15), 'warnings':sorted(warnings)}
