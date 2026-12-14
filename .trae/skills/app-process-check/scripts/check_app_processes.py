"""一键核查某应用在指定环境（默认 PRODUCT）是否有运行进程。

流程（全部在 envscope-local 容器内完成，只读）：
1. 从 /data/current.json 指向的快照版本读取 devops.json；
2. 按 --app（应用名或数字 ID）匹配应用，取 --env 环境的实例列表；
3. 对每台实例经 JumpServer 登录，执行一条只读诊断命令（监听端口、匹配进程、部署目录）；
4. 解析输出，逐台给出 listen / process / dirs 判定，最后汇总结论。

用法（在仓库根目录，脚本经 stdin 送入容器）：
    docker --context lenovo exec -i envscope-local python3 - --app pos-api \
      < .trae/skills/app-process-check/scripts/check_app_processes.py
可选：--env PRODUCT（默认）、--version <snapshotId>、--verbose
"""

import argparse
import json
import shlex
import sys

sys.path.insert(0, '/app/runtime')


def load(path):
    with open(path, encoding='utf-8') as handle:
        return json.load(handle)


def find_app(apps, token):
    """按应用名（大小写不敏感、包含匹配）或数字 ID 精确匹配。"""
    token = (token or '').strip()
    exact_id = [a for a in apps if str(a.get('id')) == token]
    if exact_id:
        return exact_id[0]
    lower = token.lower()
    name_match = [a for a in apps if lower in (a.get('name') or '').lower()]
    if name_match:
        return name_match[0]
    return None


def build_command(app_name, port):
    """构造单台只读诊断命令。app_name 仅用于目录名/进程关键字，来自快照且为受控值。"""
    q = shlex.quote(app_name)
    return (
        "echo '===HOST==='; hostname; "
        f"echo '===LISTEN {port}==='; ss -lntp 2>/dev/null | grep ':{port}'; "
        f"echo '===PROCESS==='; ps -eo pid,user,etimes,args | grep -iE {q} | grep -v grep; "
        f"echo '===DIRS==='; ls -ld /var/www/webapps/{app_name}* "
        f"/opt/apache-tomcat-{app_name} /opt/anchor-packages/{app_name} 2>/dev/null"
    )


def parse_diag(output, port):
    """按标记切分诊断输出，返回各段落行列表。"""
    sections = {'host': [], 'listen': [], 'process': [], 'dirs': []}
    cur = None
    for line in output.splitlines():
        s = line.strip()
        if s == '===HOST===':
            cur = 'host'; continue
        if s == f'===LISTEN {port}===':
            cur = 'listen'; continue
        if s == '===PROCESS===':
            cur = 'process'; continue
        if s == '===DIRS===':
            cur = 'dirs'; continue
        if s.startswith('===') and s.endswith('==='):
            cur = None; continue
        if cur is not None and s:
            sections[cur].append(line)
    return sections


def check_one(asset, cookies, pwmap, app_name, port, timeout):
    import application_check as ac
    terminal, elevation = ac.open_terminal(asset, cookies, pwmap)
    try:
        code, output = terminal.run(build_command(app_name, port), timeout=timeout)
    finally:
        terminal.close()
    sec = parse_diag(output, port)
    # 取 ===HOST=== 段首行作为主机名；提权失败时前面可能有 bash 噪声，故按段取
    hostname_line = sec['host'][0].strip() if sec['host'] else ''
    return {
        'hostname': hostname_line,
        'elevation': elevation,
        'rc': code,
        'listen': bool(sec['listen']),
        'listen_lines': sec['listen'],
        'process': bool(sec['process']),
        'process_lines': sec['process'],
        'dirs': bool(sec['dirs']),
        'dir_lines': sec['dirs'],
        'raw': output,
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--app', required=True, help='应用名（如 pos-api）或数字应用 ID（如 1659）')
    parser.add_argument('--env', default='PRODUCT', help='环境名，默认 PRODUCT')
    parser.add_argument('--version', help='快照版本 ID，默认 /data/current.json')
    parser.add_argument('--timeout', type=int, default=100, help='单台命令超时秒数')
    parser.add_argument('--verbose', action='store_true', help='打印每台原始诊断输出')
    args = parser.parse_args()

    version = args.version or load('/data/current.json')['id']
    devops = load(f'/data/versions/{version}/devops.json')
    apps = devops.get('apps', [])
    app = find_app(apps, args.app)
    if app is None:
        print(f'未在快照 {version} 中找到应用: {args.app}', file=sys.stderr)
        return 2

    app_name = app.get('name')
    app_id = app.get('id')
    declared_port = app.get('port')
    instances = app.get('envs', {}).get(args.env, [])
    if not instances:
        print(f'应用 {app_name}({app_id}) 在环境 {args.env} 中无实例', file=sys.stderr)
        return 2

    snap = load(f'/data/versions/{version}/jumpserver-snapshot.json')
    assets_by_ip = {a.get('ip'): a for a in snap.get('assets', [])}
    cookies = load('/data/secrets/cookies.json')
    pwmap = load('/data/secrets/ip-password-map.json')

    print(f'应用: {app_name} (id={app_id})  环境: {args.env}  声明端口: {declared_port}  快照: {version}')
    print(f'实例数: {len(instances)}')
    print('-' * 78)

    results = []
    for inst in instances:
        ip = inst.get('ip')
        port = inst.get('port') or declared_port
        deploy = inst.get('deploy')
        asset = assets_by_ip.get(ip)
        row = {'ip': ip, 'port': port, 'deploy': deploy, 'status': inst.get('status')}
        if asset is None:
            row.update(error=f'资产 {ip} 不在 JumpServer 快照中', listen=None, process=None, dirs=None)
            results.append(row); continue
        try:
            diag = check_one(asset, cookies, pwmap, app_name, str(port), args.timeout)
            row.update(diag)
        except Exception as exc:
            row.update(error=f'登录/执行失败: {type(exc).__name__}: {exc}',
                       listen=None, process=None, dirs=None)
        results.append(row)
        if args.verbose:
            print(f'--- raw {ip} ---'); print(row.get('raw', ''))

    # 汇总表
    print(f'{"IP":<16}{"PORT":<7}{"DEPLOY":<9}{"HOST":<22}{"LISTEN":<8}{"PROCESS":<9}{"DIRS":<6}NOTE')
    print('-' * 78)
    running = 0
    for r in results:
        ip = r.get('ip'); port = r.get('port'); deploy = r.get('deploy') or ''
        host = (r.get('hostname') or '')[:20]
        listen = 'YES' if r.get('listen') else ('NO' if r.get('listen') is False else '?')
        proc = 'YES' if r.get('process') else ('NO' if r.get('process') is False else '?')
        dirs = 'YES' if r.get('dirs') else ('NO' if r.get('dirs') is False else '?')
        note = ''
        if r.get('elevation') and r['elevation'] not in ('password', 'sudo', 'su'):
            note = f"elevation={r['elevation']}"
        if r.get('error'):
            note = r['error']
        if r.get('process') and r.get('listen'):
            running += 1
        print(f'{ip:<16}{str(port):<7}{str(deploy):<9}{host:<22}{listen:<8}{proc:<9}{dirs:<6}{note}')

    print('-' * 78)
    total = len(results)
    print(f'结论: {running}/{total} 台有运行进程并监听端口; '
          f'{total - running}/{total} 台无运行进程（或核查失败）。')
    if running == 0:
        print('  => 该环境下应用当前无存活进程（仅可能残留部署目录）。')
    return 0


if __name__ == '__main__':
    sys.exit(main())
