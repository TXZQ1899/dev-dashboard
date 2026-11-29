"""Read the same versioned backend export used by API monitoring."""
import json
import re
import zipfile
from pathlib import Path
from xml.etree import ElementTree

NS = {'m': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
REQUIRED = ('应用ID', '服务IP+端口', '应用匹配说明', 'Nginx服务器IP', 'URI', '域名')


def read_backend(data, version, app_id, endpoints, snapshot):
    from nginx_export_selection import select_export
    manifest = select_export(data, version)
    if not manifest:
        return {'available':False, 'rows':[], 'warning':'无可用的 API 监测导出'}
    source_version = manifest['sourceVersion']
    parent = Path(data)/'nginx-exports'/source_version
    try:
        identifier = manifest.get('id', '')
        if manifest.get('sourceVersion') != source_version or not re.fullmatch(r'export-[a-f0-9]{32}', identifier):
            raise ValueError('导出版本或标识无效')
        path = parent/identifier/'nginx-applications.xlsx'
        with zipfile.ZipFile(path) as book:
            info = book.getinfo('xl/worksheets/sheet1.xml')
            if info.file_size > 64*1024*1024: raise ValueError('导出工作表超过读取上限')
            root = ElementTree.fromstring(book.read(info))
        table = []
        for row in root.findall('.//m:sheetData/m:row', NS):
            cells = {}
            for cell in row.findall('m:c', NS):
                match = re.match(r'([A-Z]+)', cell.get('r', ''))
                if not match: continue
                index = 0
                for char in match.group(1): index = index*26+ord(char)-64
                text = ''.join(t.text or '' for t in cell.findall('.//m:t', NS))
                if not text: text = cell.findtext('m:v', default='', namespaces=NS)
                cells[index-1] = text
            table.append(cells)
        if not table: raise ValueError('导出工作表为空')
        headers = {value:index for index,value in table[0].items()}
        if any(name not in headers for name in REQUIRED): raise ValueError('导出缺少必要列')
        from api_monitoring_processes import classify_endpoints
        if source_version != version:
            snapshot = json.loads((Path(data)/'versions'/source_version/'jumpserver-snapshot.json').read_text(encoding='utf-8'))
        non_java = {f"{x['ip']}:{x['port']}" for x in classify_endpoints(snapshot) if x['category'] == 'NON_JAVA'}
        wanted = {f'{ip}:{port}' for ip,port in endpoints}
        rows = []
        for cells in table[1:]:
            row = {name:cells.get(index, '') for name,index in headers.items()}
            if row['应用匹配说明'] not in ('未能匹配应用', '进程匹配成功'): continue
            if row['服务IP+端口'].strip() in non_java: continue
            if row['服务IP+端口'].strip() not in wanted: continue
            # A known conflicting application must never be attributed to this one.
            if row['应用ID'].strip() and row['应用ID'].strip() != str(app_id): continue
            rows.append(row)
        return {'available': True, 'rows': rows, 'generatedAt':manifest.get('generatedAt', ''), 'id':identifier, 'sourceVersion':source_version, 'fallback':source_version != version}
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, ElementTree.ParseError):
        return {'available':False, 'rows':[], 'warning':'API 监测导出缺失或无法读取'}
