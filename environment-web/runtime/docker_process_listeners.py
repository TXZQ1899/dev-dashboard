"""Direct Docker process listeners in their own network namespace."""
import base64
import json
import re
import shlex
from datetime import datetime
from pathlib import Path

PROBE = Path(__file__).parent / 'probes' / 'docker_process_listeners.sh'


def candidates(processes, inventory):
    by_pid = {p['pid']: p for p in processes if isinstance(p.get('pid'), int)}
    inits = {}
    for container in inventory.get('containers', []):
        pid, cid = container.get('initPid'), container.get('id', '')
        if isinstance(pid, int) and re.fullmatch(r'[0-9a-f]{64}', cid):
            inits.setdefault(pid, []).append(container)
    selected = []
    for process in processes:
        if process.get('system') or process.get('name', '').startswith('docker-proxy'): continue
        pid = process.get('pid'); current = pid; seen = set()
        while isinstance(current, int) and current > 1 and current not in seen:
            seen.add(current)
            if current in inits:
                if len(inits[current]) == 1:
                    selected.append((process, inits[current][0]))
                break
            parent = by_pid.get(current)
            if not parent: break
            current = parent.get('ppid')
    return selected


def parse_output(body, selected):
    expected = {p['pid']: (p, c) for p, c in selected}
    found, statuses = {}, {}
    for line in body.splitlines():
        parts = line.split('\t')
        if parts[0] == 'DOCKER_PROC' and len(parts) == 7:
            try:
                pid = int(parts[1]); process, container = expected[pid]
                epoch = int(parts[5]); observed = datetime.fromisoformat(process['startedAt'].replace('Z', '+00:00')).timestamp()
                mappings = json.loads(base64.b64decode(parts[6], validate=True))
                if parts[2] != container['id'] or not re.fullmatch(r'\d+', parts[3]) or not re.fullmatch(r'net:\[\d+\]', parts[4]) or abs(observed-epoch)>2 or not isinstance(mappings, (dict, type(None))): continue
                found[pid] = {'containerId': parts[2], 'networkNamespace': parts[4], 'startTicks': parts[3], 'listenerStatus': 'observed', 'listeners': [], 'publishedPorts': []}
                for target, bindings in (mappings or {}).items():
                    if not re.fullmatch(r'\d+/tcp', target) or not isinstance(bindings, list): continue
                    for binding in bindings:
                        if isinstance(binding, dict) and str(binding.get('HostPort', '')).isdigit() and 0 < int(binding['HostPort']) < 65536 and 0 < int(target.split('/')[0]) < 65536:
                            found[pid]['publishedPorts'].append({'containerPort': int(target.split('/')[0]), 'hostIp': str(binding.get('HostIp', '')), 'hostPort': int(binding['HostPort'])})
            except (KeyError, TypeError, ValueError, UnicodeError): continue
        elif parts[0] == 'DOCKER_LISTENER' and len(parts) == 4:
            try:
                pid, port = int(parts[1]), int(parts[3]); address = parts[2]
                if pid in found and 0 < port < 65536 and re.fullmatch(r'[0-9a-fA-F:.\[*\]%_-]+', address):
                    item = {'address': address, 'port': port, 'protocol': 'tcp', 'confidence': 'EXACT'}
                    if item not in found[pid]['listeners']: found[pid]['listeners'].append(item)
            except ValueError: pass
        elif parts[0] == 'DOCKER_LISTENER_STATUS' and len(parts) == 3:
            try: statuses[int(parts[1])] = parts[2]
            except ValueError: pass
    for pid, item in found.items():
        if statuses.get(pid) != 'observed': continue
        observed_ports = {listener['port'] for listener in item['listeners']}
        item['publishedPorts'] = [p for p in item['publishedPorts'] if p['containerPort'] in observed_ports]
        expected[pid][0]['dockerListeners'] = item
    return {'status': 'complete' if 'DOCKER_END' in body.splitlines() and len(found) == len(selected) else 'partial', 'checked': len(selected), 'observed': sum(statuses.get(pid) == 'observed' for pid in found)}


def collect_docker_process_listeners(terminal, processes, inventory):
    selected = candidates(processes, inventory)
    selected.sort(key=lambda item: (item[0].get('kind') != 'Nginx', item[0]['pid']))
    chosen = selected[:32]
    if not chosen: return {'status': 'complete' if inventory.get('status') == 'complete' else 'not_collected', 'checked': 0, 'observed': 0}
    script = base64.b64encode(PROBE.read_bytes()).decode()
    total = {'status': 'complete', 'checked': len(chosen), 'observed': 0}
    for offset in range(0, len(chosen), 8):
        batch = chosen[offset:offset + 8]
        args = ' '.join(f"{p['pid']}:{c['id']}:{c['initPid']}" for p, c in batch)
        command = 'bash -c ' + shlex.quote('printf %s ' + shlex.quote(script) + ' | base64 -d | timeout 40 bash -s -- ' + args)
        try:
            rc, body = terminal.run(command, timeout=50)
            result = parse_output(body, batch) if rc in (0, 124) else {'status': 'failed', 'observed': 0}
            total['observed'] += result['observed']
            if result['status'] != 'complete': total['status'] = 'partial'
        except Exception:
            total['status'] = 'partial'
            break
    if inventory.get('status') != 'complete': total['status'] = 'partial'
    if len(selected) > len(chosen): total.update(status='partial', truncated=True)
    return total
