"""在 envscope-local 容器内，经 JumpServer 转储并离线分析某个 JVM 进程的堆。"""

import argparse
import json
import sys
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

sys.path.insert(0, '/app/runtime')


def load(path):
    with open(path, encoding='utf-8') as handle:
        return json.load(handle)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--ip', required=True)
    parser.add_argument('--pid', type=int, required=True)
    parser.add_argument('--out', default='/data/jvm')
    parser.add_argument('--version', help='快照版本，默认取 /data/current.json')
    args = parser.parse_args()

    version = args.version or load('/data/current.json')['id']
    source = Path('/data/versions') / version
    snapshot = load(source / 'jumpserver-snapshot.json')
    assets = [a for a in snapshot.get('assets', []) if a.get('ip') == args.ip]
    if len(assets) != 1:
        print('资产 %s 在快照 %s 中匹配到 %d 条' % (args.ip, version, len(assets)), file=sys.stderr)
        return 2
    asset = assets[0]
    processes = [p for p in (asset.get('inspection') or {}).get('processes') or [] if p.get('pid') == args.pid]
    if len(processes) != 1:
        print('资产 %s 快照中未找到唯一 PID %d，请先刷新采集' % (args.ip, args.pid), file=sys.stderr)
        return 2

    identifier = datetime.now(ZoneInfo('Asia/Shanghai')).strftime('%Y%m%d-%H%M%S-%f')
    folder = Path(args.out) / identifier
    report = None
    import jvm_heap
    try:
        apps = load(source / 'snapshot.json').get('apps', [])
    except FileNotFoundError:
        apps = []
    application = jvm_heap.archive_application(processes[0], asset, apps)

    def progress(phase, **stats):
        detail = ' '.join('%s=%s' % item for item in stats.items())
        print('[%s] %s %s' % (datetime.now().strftime('%H:%M:%S'), phase, detail), flush=True)

    try:
        report = jvm_heap.analyze(
            folder, asset, processes[0],
            load('/data/secrets/cookies.json'), load('/data/secrets/ip-password-map.json'),
            progress=progress, application=application)
    finally:
        if report:
            report.update(taskId=identifier, sourceVersion=version)
            (folder / 'report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
            print(json.dumps({key: report.get(key) for key in
                              ('status', 'summary', 'dump', 'heap', 'runtime', 'rss', 'topComponents', 'suspects',
                               'reports', 'warnings', 'error')}, ensure_ascii=False, indent=2))
            print('报告目录：%s' % folder)
    return 0 if report and report.get('status') == 'complete' else 1


if __name__ == '__main__':
    sys.exit(main())
