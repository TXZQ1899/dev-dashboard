"""Select an available export without mixing snapshot versions."""
import json
import re
import zipfile
from datetime import datetime
from functools import lru_cache
from pathlib import Path
from xml.etree import ElementTree

VERSION = re.compile(r'[A-Za-z0-9-]{1,80}\Z')
IDENTIFIER = re.compile(r'export-[a-f0-9]{32}\Z')
NS = {'m': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
BACKEND_HEADERS = {'域名', 'URI', '后端URL', '服务IP+端口', '应用匹配说明', '应用ID', '应用名', 'Nginx服务器IP', 'Kong Admin'}
FRONTEND_HEADERS = {'域名', 'URI', '前端URL', 'Nginx服务器IP', '本地部署目录', '静态文件服务器IP+端口'}


def load_json(path):
    with path.open(encoding='utf-8') as source:
        return json.load(source)


def version_time(path):
    try:
        value = load_json(path)['createdAt']
        return datetime.fromisoformat(value.replace('Z', '+00:00')).timestamp()
    except (OSError, ValueError, TypeError, KeyError, OverflowError):
        return None


def candidates(data, version):
    data = Path(data)
    if not isinstance(version, str) or not VERSION.fullmatch(version):
        return []
    current_time = version_time(data/'versions'/version/'version.json')
    older = []
    root = data/'nginx-exports'
    if current_time is not None and root.is_dir():
        for folder in root.iterdir():
            if folder.name == version or not VERSION.fullmatch(folder.name) or not folder.is_dir(): continue
            stamp = version_time(data/'versions'/folder.name/'version.json')
            if stamp is not None and stamp < current_time:
                older.append((stamp, folder.name))
    return [version] + [name for _, name in sorted(older, reverse=True)]


def read_sheet(book, name, required):
    info = book.getinfo('xl/worksheets/' + name)
    if info.file_size > 64 * 1024 * 1024:
        raise ValueError('导出工作表超过读取上限')
    table = []
    for row in ElementTree.fromstring(book.read(info)).iterfind('m:sheetData/m:row', NS):
        cells = {}
        for cell in row.findall('m:c', NS):
            match = re.match(r'[A-Z]+', cell.get('r', ''))
            if not match:
                continue
            text = ''.join(t.text or '' for t in cell.findall('.//m:t', NS))
            cells[match[0]] = text or cell.findtext('m:v', default='', namespaces=NS)
        table.append(cells)
    if not table or not required.issubset(table[0].values()):
        raise ValueError('导出工作表缺少必要的列')
    headers = table[0]
    return [{key: row.get(col, '') for col, key in headers.items()} for row in table[1:]]


@lru_cache(maxsize=3)
def _read_monitoring(path, _stamp, _size, version):
    if path.suffix == '.json':
        result = load_json(path)
        if (result.get('schemaVersion') != 1 or result.get('sourceVersion') != version
                or any(not isinstance(result.get(k), list) for k in ('backend', 'frontend'))):
            raise ValueError('API 监测清单的来源或格式无效')
        return result
    with zipfile.ZipFile(path) as book:
        return {'sourceVersion': version,
                'backend': read_sheet(book, 'sheet1.xml', BACKEND_HEADERS),
                'frontend': read_sheet(book, 'sheet2.xml', FRONTEND_HEADERS)}


def monitoring_rows(folder, version):
    structured = folder/'api-monitoring.json'
    path = structured if structured.is_file() else folder/'nginx-applications.xlsx'
    stat = path.stat()
    return _read_monitoring(path, stat.st_mtime_ns, stat.st_size, version)


def usable_export(data, version):
    data = Path(data)
    try:
        folder = data/'versions'/version
        if load_json(folder/'version.json').get('status') != 'ready': return None
        if not all((folder/name).is_file() for name in ('snapshot.json', 'jumpserver-snapshot.json')): return None
        parent = data/'nginx-exports'/version
        manifest = load_json(parent/'latest.json')
        identifier = manifest.get('id', '')
        if manifest.get('sourceVersion') != version or not IDENTIFIER.fullmatch(identifier): return None
        path = parent/identifier
        saved = load_json(path/'manifest.json')
        if saved.get('id') != identifier or saved.get('sourceVersion') != version: return None
        if not all((path/file).is_file() for file in ('nginx-routes-full.csv', 'nginx-applications.xlsx')):
            return None
        monitoring_rows(path, version)
        return manifest
    except (OSError, ValueError, TypeError, KeyError, AttributeError, zipfile.BadZipFile, ElementTree.ParseError):
        return None


def select_export(data, version):
    for candidate in candidates(data, version):
        manifest = usable_export(data, candidate)
        if manifest: return manifest
    return None
