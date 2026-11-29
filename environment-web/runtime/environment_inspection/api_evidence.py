"""Read the same versioned backend export used by API monitoring."""
import json
import re
import zipfile
from pathlib import Path
from xml.etree import ElementTree


def read_backend(data, version, app_id, endpoints, snapshot):
    from nginx_export_selection import monitoring_rows, select_export
    manifest = select_export(data, version)
    if not manifest:
        return {'available':False, 'rows':[], 'warning':'无可用的 API 监测导出'}
    source_version = manifest['sourceVersion']
    parent = Path(data)/'nginx-exports'/source_version
    try:
        identifier = manifest.get('id', '')
        if manifest.get('sourceVersion') != source_version or not re.fullmatch(r'export-[a-f0-9]{32}', identifier):
            raise ValueError('导出版本或标识无效')
        backend = monitoring_rows(parent/identifier, source_version)['backend']
        from api_monitoring_processes import classify_endpoints
        if source_version != version:
            snapshot = json.loads((Path(data)/'versions'/source_version/'jumpserver-snapshot.json').read_text(encoding='utf-8'))
        non_java = {f"{x['ip']}:{x['port']}" for x in classify_endpoints(snapshot) if x['category'] == 'NON_JAVA'}
        wanted = {f'{ip}:{port}' for ip,port in endpoints}
        rows = []
        for row in backend:
            if row['应用匹配说明'] not in ('未能匹配应用', '进程匹配成功'): continue
            if row['服务IP+端口'].strip() in non_java: continue
            if row['服务IP+端口'].strip() not in wanted: continue
            # A known conflicting application must never be attributed to this one.
            if row['应用ID'].strip() and row['应用ID'].strip() != str(app_id): continue
            rows.append(row)
        return {'available': True, 'rows': rows, 'generatedAt':manifest.get('generatedAt', ''), 'id':identifier, 'sourceVersion':source_version, 'fallback':source_version != version}
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, ElementTree.ParseError):
        return {'available':False, 'rows':[], 'warning':'API 监测导出缺失或无法读取'}
