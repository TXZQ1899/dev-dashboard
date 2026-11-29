"""Endpoint process classifications derived from same-version JumpServer observations."""
import ipaddress
import re


def classify_endpoints(snapshot):
    assets_by_ip = {}
    for asset in snapshot.get('assets', []):
        for raw in re.split(r'[\s,]+', str(asset.get('ip') or '')):
            try:
                ip = str(ipaddress.ip_address(raw))
            except ValueError:
                continue
            assets_by_ip.setdefault(ip, []).append(asset)
    result = []
    for ip, assets in assets_by_ip.items():
        if len(assets) != 1:
            continue
        inspection = assets[0].get('inspection') or {}
        if inspection.get('loginStatus') == 'cannot_login' or inspection.get('portStatus') in ('failed', 'not_collected') or inspection.get('processStatus') in ('failed', 'not_collected'):
            continue
        processes = {str(p.get('pid')): p for p in inspection.get('processes', []) if p.get('pid') is not None}
        by_port = {}
        for listener in inspection.get('appPorts', []):
            try:
                port = int(listener.get('port'))
            except (ValueError, TypeError):
                continue
            addresses = listener.get('addresses') or []
            compatible = {'*', '::', ip}
            if ':' not in ip:
                compatible.add('0.0.0.0')
            if addresses and not any(str(address).strip('[]').lower() in compatible for address in addresses):
                continue
            by_port.setdefault(port, []).append(listener)
        for port, listeners in by_port.items():
            categories, kinds = set(), set()
            valid = 1 <= port <= 65535
            for listener in listeners:
                pids = listener.get('pids') or []
                if not listener.get('addresses') or listener.get('ownershipConfidence') or not pids:
                    valid = False
                    break
                for pid in pids:
                    process = processes.get(str(pid))
                    kind = str((process or {}).get('kind') or '').strip()
                    listener_kind = str(listener.get('kind') or '').strip()
                    if not kind or kind.lower() in ('未分类', 'unknown', 'other', '未知进程', 'docker-proxy') or not listener_kind or listener_kind.lower() != kind.lower():
                        valid = False
                        break
                    categories.add('JAVA' if kind.lower() in ('java', 'tomcat') else 'NON_JAVA')
                    kinds.add(kind)
            if valid and len(categories) == 1:
                result.append({'ip': ip, 'port': port, 'category': next(iter(categories)), 'kinds': sorted(kinds), 'observedAt': inspection.get('checkedAt') or ''})
    return sorted(result, key=lambda item: (item['ip'], item['port']))
