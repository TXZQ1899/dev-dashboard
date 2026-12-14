"""在 envscope-local 容器内，经 JumpServer 登录资产并执行一条只读命令。"""

import argparse
import json
import shlex
import sys

sys.path.insert(0, '/app/runtime')


def load(path):
    with open(path, encoding='utf-8') as handle:
        return json.load(handle)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--ip', required=True)
    parser.add_argument('--cmd', required=True)
    parser.add_argument('--timeout', type=int, default=90)
    parser.add_argument('--version', help='快照版本，默认取 /data/current.json')
    args = parser.parse_args()

    version = args.version or load('/data/current.json')['id']
    snapshot = load('/data/versions/%s/jumpserver-snapshot.json' % version)
    assets = [a for a in snapshot.get('assets', []) if a.get('ip') == args.ip]
    if len(assets) != 1:
        print('资产 %s 在快照 %s 中匹配到 %d 条' % (args.ip, version, len(assets)), file=sys.stderr)
        return 2

    import application_check as ac

    try:
        terminal, elevation = ac.open_terminal(
            assets[0],
            load('/data/secrets/cookies.json'),
            load('/data/secrets/ip-password-map.json'),
        )
    except Exception as exc:  # Cookie 失效、账号未授权、登录超时等
        print('登录失败: %s: %s' % (type(exc).__name__, exc), file=sys.stderr)
        return 3

    command = args.cmd
    if '\n' in command or '\r' in command:
        command = 'bash -c ' + shlex.quote(command)
    try:
        code, output = terminal.run(command, timeout=args.timeout)
    finally:
        terminal.close()

    print('# elevation: %s; rc: %s' % (elevation, code))
    print(output)
    return 0


if __name__ == '__main__':
    sys.exit(main())
