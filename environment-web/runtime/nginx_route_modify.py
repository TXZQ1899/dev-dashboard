"""Plan and apply one HTTP proxy_pass endpoint or upstream member change."""
import base64
import hashlib
import ipaddress
import json
import posixpath
import re
import shlex
import time
import uuid
import zlib

try:
    from nginx_replace_proxy_pass import ReplaceError, find_locations, plan_changes
    from server_inventory import nginx_options, parse_nginx, parse_tree
except ModuleNotFoundError:
    from runtime.nginx_replace_proxy_pass import ReplaceError, find_locations, plan_changes
    from runtime.server_inventory import nginx_options, parse_nginx, parse_tree


class ModifyError(ValueError):
    """User-facing rejection with a reason (mapped to HTTP 400 by service.py)."""


def validate_target(new_host, new_port):
    """Accept only a private, non-loopback IPv4 host and an integer port."""
    if isinstance(new_port, str) and re.fullmatch(r'[0-9]{1,5}', new_port):
        new_port = int(new_port)
    if not isinstance(new_host, str) or not re.fullmatch(r'\d{1,3}(?:\.\d{1,3}){3}', new_host.strip() or ''):
        raise ModifyError('请输入合法的 IPv4 地址')
    try:
        address = ipaddress.ip_address(new_host.strip())
    except ValueError:
        raise ModifyError('请输入合法的 IPv4 地址')
    if address.version != 4:
        raise ModifyError('仅支持 IPv4 地址')
    if not any(address in network for network in PRIVATE_NETWORKS):
        raise ModifyError('仅支持内网 IPv4 地址')
    if type(new_port) is not int or not 1 <= new_port <= 65535:
        raise ModifyError('端口必须是 1-65535 的整数')
    return new_host.strip(), new_port


PRIVATE_NETWORKS = tuple(ipaddress.ip_network(network) for network in ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16'))


def load_collected_files(data, version, asset_id, read):
    """The authoritative conf whitelist: versions/<v>/nginx-configs/<sha>.json."""
    filename = hashlib.sha256(asset_id.encode()).hexdigest() + '.json'
    result = read(data / 'versions' / version / 'nginx-configs' / filename)
    if not isinstance(result, dict) or not isinstance(result.get('files'), list):
        raise ModifyError('该版本未保存此资产的 Nginx 原始配置，请重新采集')
    return result['files']


def validate_conf(conf, collected_files, snapshot_conf):
    if not isinstance(conf, str) or not conf.startswith('/') or '..' in conf:
        raise ModifyError('无效的配置文件路径')
    if posixpath.normpath(conf) != conf:
        raise ModifyError('无效的配置文件路径')
    if not any(f.get('path') == conf for f in collected_files):
        raise ModifyError('配置文件不在本版本的采集清单中，请重新采集后再修改')
    if conf != snapshot_conf:
        raise ModifyError('配置文件与所选路由的来源不一致，请刷新页面后重试')
    return conf


def match_route(routes, conf, uri, *, select_member=False):
    """Require a unique HTTP proxy_pass route and validate its editing mode."""
    matches = [r for r in routes if r.get('file') == conf and r.get('uri') == uri]
    if len(matches) != 1:
        raise ModifyError(f'快照中匹配到 {len(matches)} 条路由，请刷新页面后重试')
    route = matches[0]
    if route.get('context') != 'http':
        raise ModifyError('仅支持 HTTP 反向代理路由的在线修改')
    if route.get('directive') != 'proxy_pass':
        raise ModifyError('仅支持 proxy_pass 路由的在线修改')
    if select_member:
        if not upstream_name(route):
            raise ModifyError('所选路由未引用可识别的命名 upstream')
        return route
    backends = route.get('backends') or []
    if len(backends) != 1:
        raise ModifyError('该路由的后端不唯一（多后端或无后端），暂不支持在线修改')
    backend = backends[0]
    reasons = {'hostname': '后端是域名，暂不支持在线修改', 'dynamic': '转发目标含变量，暂不支持在线修改',
               'unix': '后端是 Unix socket，暂不支持在线修改'}
    if backend.get('resolution') != 'ip':
        raise ModifyError(reasons.get(backend.get('resolution'), '该路由的后端不是直连 IP:端口，暂不支持在线修改'))
    if not backend.get('host') or not backend.get('port'):
        raise ModifyError('快照中缺少后端 IP 或端口，请重新采集')
    if upstream_name(route):
        raise ModifyError('请选择要修改的 upstream 成员')
    return route


def upstream_name(route):
    match = re.match(r'^https?://([A-Za-z0-9_][A-Za-z0-9_.-]*)(?:/|$)', route.get('target') or '')
    if not match or '$' in route['target'] or match[1] != route.get('upstream'):
        return ''
    return '' if re.fullmatch(r'(?:[0-9]+\.){3}[0-9]+', match[1]) else match[1]


def upstream_blocks(nodes, name):
    http_nodes = [node for args, children in nodes if args == ['http'] for node in children]
    return [children for args, children in nodes + http_nodes if args == ['upstream', name]]


def upstream_source(files, name, instance):
    candidates = []
    try:
        for file in files:
            if file.get('instance') != instance or not instance:
                continue
            text = file.get('content') or ''
            if re.search(r'\bupstream\b', text) is None:
                continue
            candidates.extend(file['path'] for _ in upstream_blocks(parse_tree(text), name))
    except ValueError as exc:
        raise ModifyError('无法完整解析 upstream 定义，请核对原始配置') from exc
    if len(candidates) != 1:
        raise ModifyError(f'同一 Nginx 实例中匹配到 {len(candidates)} 个 upstream {name} 定义')
    conf = candidates[0]
    if any(f.get('path') == conf and f.get('instance') != instance for f in files):
        raise ModifyError('upstream 定义文件由多个 Nginx 实例共用，暂不支持在线修改')
    return validate_conf(conf, files, conf)


def member_endpoint(backend):
    host, port = backend.get('host') or '', backend.get('port')
    if (backend.get('resolution') == 'ip' and re.fullmatch(r'(?:[0-9]+\.){3}[0-9]+', host)
            and str(port).isascii() and str(port).isdigit() and 1 <= int(port) <= 65535):
        return f'{host}:{port}'
    return ''


def validate_member_edits(backends, edits):
    if not isinstance(edits, list) or not edits:
        raise ModifyError('请至少修改一个 upstream 成员')
    members = [member_endpoint(backend) for backend in backends]
    changes = {}
    for edit in edits:
        member = edit.get('member') if isinstance(edit, dict) else None
        if not isinstance(member, str) or not member or members.count(member) != 1:
            raise ModifyError('所选 IP:端口在采集的 upstream 成员中不存在或不唯一')
        if member in changes:
            raise ModifyError(f'upstream 成员 {member} 重复提交')
        operation = edit.get('operation', 'replace')
        if operation == 'remove':
            if 'newHost' in edit or 'newPort' in edit:
                raise ModifyError('移除成员时无需提交新地址')
            changes[member] = None
            continue
        if operation != 'replace':
            raise ModifyError('无效的 upstream 成员操作')
        host, port = validate_target(edit.get('newHost'), edit.get('newPort'))
        replacement = f'{host}:{port}'
        if replacement == member:
            raise ModifyError(f'upstream 成员 {member} 的新地址与当前地址相同')
        changes[member] = replacement
    replacements = [target for target in changes.values() if target is not None]
    if len(backends) == len(changes) and not replacements:
        raise ModifyError('upstream 至少需要保留一个成员')
    remaining = set(members) - changes.keys()
    if remaining.intersection(replacements) or len(set(replacements)) != len(replacements):
        raise ModifyError('新地址已是该 upstream 的保留成员，或本批次存在重复的新地址')
    return changes


def plan_upstream(text, name, member, replacement):
    """Verify a single physical line edits or removes only the selected server directive."""
    if replacement == member:
        raise ModifyError('新地址与所选 upstream 成员相同')
    try:
        expected = parse_tree(text)
        blocks = upstream_blocks(expected, name)
        if len(blocks) != 1:
            raise ModifyError(f'当前文件未能唯一定位 upstream {name}')
        block = blocks[0]
        indices = [index for index, (args, _) in enumerate(block) if args[:2] == ['server', member]]
        if len(indices) != 1:
            raise ModifyError(f'未能在 upstream {name} 定义文件内唯一定位成员 {member}')
        if replacement is None:
            del block[indices[0]]
        else:
            block[indices[0]][0][1] = replacement
        lines = text.splitlines(keepends=True)
        directive = re.compile(r'^([ \t]*server[ \t]+)' + re.escape(member) + r'(?=[ \t;])')
        for index, old in enumerate(lines):
            match = directive.match(old)
            if not match:
                continue
            new = None if replacement is None else old[:match.end(1)] + replacement + old[match.end():]
            candidate = ''.join(lines[:index] + [new or ''] + lines[index + 1:])
            try:
                candidate_tree = parse_tree(candidate)
            except ValueError:
                continue
            if candidate_tree == expected:
                return change_plan(text, index, old, new)
    except ValueError as exc:
        if isinstance(exc, ModifyError):
            raise
        raise ModifyError('无法完整解析 upstream 定义文件') from exc
    raise ModifyError('成员指令格式不支持在线修改，请核对原始配置')


def nginx_command(master, *args):
    return shlex.join([master['exe'], *args, *master['opts']])


def inspect_upstream(terminal, master, route, name, conf):
    rc, dump = terminal.run(nginx_command(master, '-T'), timeout=75)
    if rc != 0:
        raise ModifyError('无法读取当前 Nginx 生效文件清单，请先核对 nginx -T')
    # Parse the same include graph used for collection, and independently check
    # the definition path reported by this master against the archive.
    try:
        routes, warnings = parse_nginx(dump)
    except ValueError as exc:
        raise ModifyError('无法解析当前 Nginx 配置') from exc
    if any(warning.startswith('include 未展开') for warning in warnings):
        raise ModifyError('当前 Nginx 配置有未解析的 include，请核对配置')
    sections = re.split(r'(?m)^# configuration file (.+):[ \t]*\n', dump)
    instance = route['instance']
    live_files = [{'path': sections[i], 'content': sections[i + 1], 'instance': instance}
                  for i in range(1, len(sections) - 1, 2)]
    if upstream_source(live_files, name, instance) != conf:
        raise ModifyError('当前 upstream 定义文件与采集归档不一致，请重新采集')
    related = [r for r in routes if r.get('context') == 'http' and r.get('upstream') == name
               and '$' not in (r.get('target') or '')]
    matches = [r for r in related if r.get('directive') == 'proxy_pass' and all(
        r.get(key) == route.get(key) for key in ('file', 'uri', 'domains', 'listen', 'target'))]
    if len(matches) != 1:
        raise ModifyError('当前路由与采集记录不一致，请重新采集')
    active = matches[0]['backends']
    if active != route['backends']:
        raise ModifyError('当前 upstream 成员与采集记录不一致，请重新采集')
    return sorted([{'file': r['file'], 'uri': r['uri'], 'domains': r['domains'],
                    'listen': r['listen'], 'directive': r['directive']}
                   for r in related], key=lambda r: (r['file'], r['uri'], r['domains'], r['listen'], r['directive']))


def change_plan(text, index, old, new):
    old = old.strip()
    return {'line': index + 1, 'old': old, 'new': new.strip() if new is not None else None,
            'oldSha256': hashlib.sha256(old.encode()).hexdigest(),
            'fileSha256': hashlib.sha256(text.encode()).hexdigest()}


def plan(text, location, new_host, new_port, expect_host, expect_port):
    """Locate the location block and compute the single replacement line."""
    lines = text.splitlines()
    try:
        matched = [s for s in find_locations(lines) if s[2] == location]
    except ReplaceError as exc:
        raise ModifyError(str(exc))
    if not matched:
        raise ModifyError(f'当前配置中未找到 location {location}，服务器配置可能已变化，请重新采集')
    try:
        changes = plan_changes(lines, matched, new_host, str(new_port), expect_host, expect_port)
    except ReplaceError as exc:
        raise ModifyError(str(exc))
    if len(changes) != 1:
        raise ModifyError(f'该 location 内有 {len(changes)} 条 proxy_pass 指令，暂不支持在线修改')
    index, old, new = changes[0]
    return change_plan(text, index, old, new)


# Runs on the target server. Preserve bytes outside the edited token, file
# ownership and permissions. Refuse to replace links or stale content.
REMOTE_WRITE = """
import base64, hashlib, json, os, stat, subprocess, sys, tempfile, zlib
conf, file_sha, encoded = sys.argv[1:]
changes = json.loads(zlib.decompress(base64.b64decode(encoded)).decode('utf-8'))
original = os.lstat(conf)
if not stat.S_ISREG(original.st_mode) or original.st_nlink != 1:
    print('UNSUPPORTED_FILE'); sys.exit(4)
with open(conf, 'rb') as handle:
    raw = handle.read()
lines = raw.splitlines(keepends=True)
if hashlib.sha256(raw).hexdigest() != file_sha:
    print('MISMATCH'); sys.exit(3)
for line_no, old, new in changes:
    old = old.encode('utf-8')
    if not 1 <= line_no <= len(lines) or lines[line_no - 1].strip() != old:
        print('MISMATCH'); sys.exit(3)
    lines[line_no - 1] = b'' if new is None else lines[line_no - 1].replace(old, new.encode('utf-8'), 1)
fd, tmp = tempfile.mkstemp(prefix='.nginx-change-', dir=os.path.dirname(conf))
os.close(fd)
try:
    subprocess.run(['cp', '-aT', '--', conf, tmp], check=True)
    with open(tmp, 'r+b') as handle:
        handle.write(b''.join(lines))
        handle.truncate()
        handle.flush()
        os.fsync(handle.fileno())
    current_stat = os.lstat(conf)
    if (original.st_dev, original.st_ino, original.st_ctime_ns) != (current_stat.st_dev, current_stat.st_ino, current_stat.st_ctime_ns):
        print('MISMATCH'); sys.exit(3)
    os.replace(tmp, conf)
finally:
    if os.path.lexists(tmp): os.unlink(tmp)
print('OK')
"""


def read_remote_file(terminal, conf):
    marker = 'NGXMOD' + uuid.uuid4().hex
    command = ("printf '\\n%s%s\\n' " + marker + ' _FILE; base64 -- ' + shlex.quote(conf) +
               " 2>/dev/null; r=$?; printf '\\n%s%s:%s\\n' " + marker + ' _DONE "$r"')
    _, output = terminal.run(command, timeout=30)
    match = re.search(re.escape(marker + '_FILE') + r'\n(.*?)\n' + re.escape(marker + '_DONE') + r':(\d+)', output, re.S)
    if not match or match[2] != '0':
        raise ModifyError('远端配置文件读取失败：' + conf + '（检查提权与文件权限）')
    raw = base64.b64decode(''.join(match[1].split()), validate=True)
    try:
        return raw.decode('utf-8')
    except UnicodeDecodeError as exc:
        raise ModifyError('配置文件不是有效的 UTF-8，暂不支持在线修改') from exc


def nginx_master(terminal, instance):
    """Re-verify the master process behind the snapshot route is still nginx."""
    match = re.fullmatch(r'/proc/(\d+)/exe', instance or '')
    if not match:
        raise ModifyError('该路由缺少 Nginx master 进程 PID，请重新采集此服务器')
    pid = int(match[1])
    rc, output = terminal.run('test -d /proc/%d && readlink /proc/%d/exe' % (pid, pid), timeout=15)
    if rc != 0 or 'nginx' not in output:
        raise ModifyError('Nginx master 进程已变化（可能已重启），请重新采集此服务器后再修改')
    rc, cmdline = terminal.run("tr '\\0' ' ' < /proc/%d/cmdline" % pid, timeout=15)
    if rc != 0 or 'nginx: master process ' not in cmdline:
        raise ModifyError('无法读取 Nginx master 启动参数，请重新采集此服务器')
    args = cmdline.split('nginx: master process ', 1)[1].strip()
    rc, roots = terminal.run(f"stat -L -c %d:%i /proc/{pid}/root / /proc/{pid}/ns/mnt /proc/self/ns/mnt", timeout=15)
    values = roots.split()
    if rc != 0 or len(values) != 4 or not all(re.fullmatch(r'\d+:\d+', value) for value in values):
        raise ModifyError('无法确认 Nginx master 的文件系统，已中止修改')
    if values[0] != values[1] or values[2] != values[3]:
        raise ModifyError('该 Nginx 运行在容器中（独立挂载命名空间），暂不支持在线修改')
    return {'pid': pid, 'exe': '/proc/%d/exe' % pid, 'opts': nginx_options(shlex.split(args))}


def backup_remote_file(terminal, conf):
    backup = backup_prefix(conf) + time.strftime('%Y%m%d%H%M%S') + '.' + uuid.uuid4().hex[:12]
    quoted = shlex.quote(backup)
    source = shlex.quote(conf)
    rc, _ = terminal.run(f'test -f {source} && test ! -L {source} && cp -a -- {source} {quoted} && test -f {quoted}', timeout=15)
    if rc != 0:
        raise ModifyError('远端备份失败，已中止修改（检查提权与目录写权限）')
    return backup


def backup_prefix(conf):
    directory, filename = posixpath.split(conf)
    return posixpath.join(directory, f'.{filename}.bak.')


def remote_write_command(conf, changes):
    if not changes or len({change['line'] for change in changes}) != len(changes):
        raise ModifyError('未能唯一定位本批变更的配置行')
    file_sha = changes[0]['fileSha256']
    if any(change['fileSha256'] != file_sha for change in changes):
        raise ModifyError('配置行来自不同版本，无法合并修改')
    lines = [(change['line'], change['old'], change['new']) for change in changes]
    encoded = base64.b64encode(zlib.compress(json.dumps(lines, ensure_ascii=False).encode())).decode('ascii')
    command = shlex.join(['python3', '-c', f'exec({REMOTE_WRITE!r})', conf, file_sha, encoded])
    if len(command.encode()) > 3800:
        raise ModifyError('本批配置变更超过 JumpServer 单次传输上限')
    return command


def write_remote_changes(terminal, command):
    rc, output = terminal.run(command, timeout=30)
    if 'MISMATCH' in output:
        raise ModifyError('配置文件在预览后已被修改，请刷新页面重新预览')
    if 'UNSUPPORTED_FILE' in output:
        raise ModifyError('配置文件为链接或非普通文件，暂不支持在线修改')
    if rc != 0 or 'OK' not in output.splitlines():
        raise ModifyError('远端写入失败，请检查提权与文件权限')


def restore_remote_file(terminal, conf, backup):
    restore = shlex.quote(backup + '.restore')
    rc, _ = terminal.run(f'cp -a -- {shlex.quote(backup)} {restore} && mv -fT -- {restore} {shlex.quote(conf)}', timeout=15)
    return rc == 0


def test_and_reload(terminal, master, conf, backup):
    """nginx -t with the master's own options; restore on failure, reload on success."""
    rc, output = terminal.run(nginx_command(master, '-t'), timeout=60)
    result = {'testRc': rc, 'testOutput': output.strip()[:4096]}
    if rc != 0:
        restored = restore_remote_file(terminal, conf, backup)
        if not restored:
            return {**result, 'status': 'restore_failed',
                    'error': 'nginx -t 校验失败，且自动还原失败，请立即人工恢复 ' + backup}
        return {**result, 'status': 'test_failed',
                'error': 'nginx -t 校验失败，已自动还原原配置，未执行 reload'}
    rc, output = terminal.run(nginx_command(master, '-s', 'reload'), timeout=30)
    result.update(reloadRc=rc, reloadOutput=output.strip()[:4096])
    if rc != 0:
        return {**result, 'status': 'reload_failed',
                'error': '配置已通过校验并写入，但 reload 失败，请人工确认 Nginx 状态（备份：' + backup + '）'}
    return {**result, 'status': 'reloaded', 'backup': backup}
