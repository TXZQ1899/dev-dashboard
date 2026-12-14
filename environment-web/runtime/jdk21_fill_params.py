#!/usr/bin/env python3
"""根据 Java 命令行自动填写 TheOne JDK 21 参数页。

读取一条完整的 java 启动命令（ps 捕获或粘贴的整行 / 每行一个 token 均可），
按 JDK 21 托管运行时的参数模板（documents/theone-jdk21/general-release/
product.sql 与 target.sh 的正向生成逻辑）反向归类每个 token，然后填写
sceneResourceProp/listConfigValue 参数页的对应字段：

  -Xms/-Xmx/-Xss                       → Xms / Xmx / Xss
  --spring.profiles.active=<env>        → activeEnv
  --spring.cloud.nacos.{config,discovery}.{server-addr,namespace,group}
                                        → 六个同名模板字段
  支持的 -D<name>=<value>               → extraJvmOpts（空格分隔）
  其余 --<name>=<value> Spring 属性     → other-app-params（name=value 逗号分隔）
  非默认的 -XX:<option>                 → other-jvm-params（逗号分隔）
  --add-opens <module/package=ALL-UNNAMED> → AddOpens

与运行时相同的固定系统属性和 GC 默认值显示在预览说明中。
默认仅预览，--apply 才提交 updatePropValues 并重新读取核对。
version_code 只读字段始终跳过。
"""
import argparse
import getpass
import json
import os
import re
import shlex
import sys
from http.client import HTTPException
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

# A copy in the checkout's scripts directory still uses the shared runtime modules.
script_dir = Path(__file__).resolve().parent
if script_dir.name == 'scripts':
    runtime_dir = script_dir.parent / 'environment-web' / 'runtime'
    if (runtime_dir / 'devops_jvm.py').is_file():
        sys.path.insert(0, str(runtime_dir))

from devops_jvm import parse_form

DEFAULT_BASE = 'http://10.179.2.152:18090'
DEFAULT_COOKIE_FILE = script_dir / 'devops_params' / 'devops-cookie.txt'
PAGE = '/theone-web/sceneResourceProp/listConfigValue'
SAVE = '/theone-web/sceneResourceProp/updatePropValues'
READONLY = 'version_code'

STACK_SIZE = re.compile(r'[1-9][0-9]{0,8}[kKmM]')
PROFILE_ENVS = ('test', 'uat', 'prod')
UNIT_BITS = {'k': 10, 'm': 20, 'g': 30}

NACOS_FIELDS = ('spring.cloud.nacos.config.server-addr',
                'spring.cloud.nacos.config.namespace',
                'spring.cloud.nacos.config.group',
                'spring.cloud.nacos.discovery.server-addr',
                'spring.cloud.nacos.discovery.namespace',
                'spring.cloud.nacos.discovery.group')

# -D 系统属性：JDK 21 执行器固定注入（值不同则提示核对）。
RUNTIME_SYSPROPS = {'file.encoding': 'UTF-8', 'user.timezone': 'Asia/Shanghai',
                    'java.security.egd': 'file:/dev/./urandom'}
EXTRA_JVM_PROPERTY = {
    **{name: re.compile(r'/opt/(?:[A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+')
       for name in ('LOG_HOME', 'catalina.base', 'catalina.home', 'java.io.tmpdir')},
    'anchor.domainName': re.compile(r'[A-Za-z0-9][A-Za-z0-9_.-]*'),
    'java.awt.headless': re.compile(r'true|false'),
    'spring.cloud.inetutils.preferred-networks': re.compile(r'[A-Za-z0-9._:/,-]+'),
}
CREDENTIAL_FIELD = re.compile(r'password|passwd|secret|token|credential|(?:api|private)[_-]?key|authorization',
                              re.IGNORECASE)
EMBEDDED_CREDENTIAL = re.compile(
    r'(?:pass(?:word|wd)|secret|access[_-]?token|api[_-]?key|authorization)\s*[=:>]'
    r'|https?://[^/\s@]+:[^/@\s]+@', re.IGNORECASE)
# -XX 选项：运行时默认注入，值一致时无需填写。
RUNTIME_XX_DEFAULTS = {'+UseG1GC', 'MaxRAMPercentage=50.0', '+HeapDumpOnOutOfMemoryError',
                       '+ExitOnOutOfMemoryError'}

# 参数模板支持的 -XX 条目（与 Jdk21ResourceProperties.JVM_OPTION 一致）。
JVM_OPTION = re.compile(
    r'[+-](?:Use(?:G1|Z|Parallel|Serial|Shenandoah)GC|ZGenerational|DisableExplicitGC|ExplicitGCInvokesConcurrent'
    + r'|UseStringDeduplication|ParallelRefProcEnabled|G1UseAdaptiveIHOP|HeapDumpOnOutOfMemoryError|ExitOnOutOfMemoryError)'
    + r'|(?:MaxRAMPercentage|InitialRAMPercentage|MinRAMPercentage)=[0-9]+(?:\.[0-9]+)?'
    + r'|(?:MaxGCPauseMillis|InitiatingHeapOccupancyPercent|G1ReservePercent|ParallelGCThreads|ConcGCThreads|GCTimeRatio)=[0-9]+'
    + r'|(?:G1HeapRegionSize|SoftMaxHeapSize)=[0-9]+[kKmMgG]?'
    + r'|HeapDumpPath=/(?:[A-Za-z0-9_.%-]+/)*[A-Za-z0-9_.%-]+/?')

APP_OPTION_NAME = re.compile(r'[A-Za-z0-9][A-Za-z0-9._-]*')
ADD_OPENS = re.compile(r'[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+=ALL-UNNAMED')


def heap_bytes(size):
    return int(size[:-1]) << UNIT_BITS[size[-1].lower()]


def normalized(name):
    return name.strip().lower()


def _managed_key(name):
    return re.sub(r'[_.\-]', '', name.lower())


def managed_app_option(name):
    """模板禁止写入 other-app-params 的专用运行参数（含六个 Nacos 字段）。"""
    key = _managed_key(name)
    return (key.startswith(('springprofiles', 'springconfig'))
            or key in ('springapplicationjson', 'serverport', 'serverservletcontextpath')
            or key in {_managed_key(field) for field in NACOS_FIELDS})


def valid_nacos(field, value):
    if field.endswith('server-addr'):
        return bool(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9:./,_-]{0,511}', value))
    return bool(re.fullmatch(r'[A-Za-z0-9_.-]{1,128}', value))


# ---------------------------------------------------------------------------
# 命令行解析
# ---------------------------------------------------------------------------

def parse_command(text):
    """拆分 argv，并记录有冲突的重复属性与参数分隔位置。"""
    tokens = shlex.split(re.sub(r'\\\r?\n', '', text.strip().lstrip('\ufeff')))
    if not tokens:
        raise ValueError('命令行为空')
    has_jar = '-jar' in tokens
    command = {'java': None, 'jar': None, 'heap': {}, 'addOpens': [],
               'xx': [], 'sysprops': {}, 'appargs': {}, 'unknown': [], 'conflicts': set()}
    index = 0
    if not tokens[0].startswith('-'):
        command['java'] = tokens[0]
        index = 1
    total = len(tokens)
    while index < total:
        token = tokens[index]
        index += 1
        if command['jar'] is not None:
            match = re.fullmatch(r'--([^=]+)=(.*)', token)
            if not match:
                command['unknown'].append(token)
                continue
            sink = command['appargs']
        elif token == '-jar':
            if index >= total:
                raise ValueError('-jar 缺少 JAR 路径')
            command['jar'] = tokens[index]
            index += 1
            continue
        elif token == '--add-opens':
            if index >= total:
                raise ValueError('--add-opens 缺少模块声明')
            command['addOpens'].append(tokens[index])
            index += 1
            continue
        else:
            match = re.fullmatch(r'-X(ms|mx|ss)([1-9][0-9]{0,8}[kKmMgG])', token)
            if match:
                command['heap'][{'ms': 'Xms', 'mx': 'Xmx', 'ss': 'Xss'}[match[1]]] = match[2]
                continue
            if token.startswith('-XX:'):
                command['xx'].append(token[4:])
                continue
            match = re.fullmatch(r'-D([^=]+)(?:=(.*))?', token)
            sink = command['sysprops']
            if not match and not has_jar:
                match = re.fullmatch(r'--([^=]+)=(.*)', token)
                sink = command['appargs']
            if not match:
                command['unknown'].append(token)
                continue
        name, value = match[1], match[2] or ''
        if name in sink and sink[name] != value:
            command['conflicts'].add(name)
        sink[name] = value
    return command


# ---------------------------------------------------------------------------
# 命令行 → 参数页字段
# ---------------------------------------------------------------------------

def build_assignment(command):
    """返回 (values, notes, verify)：values 为字段名→新值；notes 为运行时托管说明；
    verify 为需人工确认的核对项。"""
    values, notes, verify = {}, [], []

    for name in ('Xms', 'Xmx', 'Xss'):
        size = command['heap'].get(name)
        if not size:
            continue
        if name == 'Xss' and not STACK_SIZE.fullmatch(size):
            verify.append(f'Xss={size} 不是模板支持的 k/M 单位，未填写')
            continue
        values[name.lower()] = size
    if 'xms' in values and 'xmx' in values and heap_bytes(values['xms']) > heap_bytes(values['xmx']):
        raise ValueError('Xms 不能大于 Xmx')

    for entry in command['addOpens']:
        if ADD_OPENS.fullmatch(entry):
            values.setdefault('addopens', []).append(entry)
        else:
            verify.append(f'--add-opens {entry} 不符合 module/package=ALL-UNNAMED，未填写')
    if 'addopens' in values:
        values['addopens'] = ','.join(values['addopens'])

    app_entries = {}
    extra_entries = {}
    conflicts = command['conflicts']
    for name in sorted(conflicts):
        verify.append(f'{name} 在命令行中出现多个不同值，请人工确认')

    def _collect(name, value, prefix, sink):
        if name in conflicts:
            return
        if CREDENTIAL_FIELD.search(name) or EMBEDDED_CREDENTIAL.search(value):
            verify.append(f'{prefix}{name} 含疑似凭据，未填写')
        elif name == 'spring.profiles.active':
            if value in PROFILE_ENVS:
                values['activeenv'] = value
            else:
                verify.append(f'{prefix}spring.profiles.active={value} 不是 '
                              f'{"、".join(PROFILE_ENVS)}，未填写 activeEnv')
        elif name in NACOS_FIELDS:
            if valid_nacos(name, value):
                values[name] = value
            else:
                verify.append(f'{prefix}{name}={value} 格式无效，未填写')
        elif managed_app_option(name):
            verify.append(f'{prefix}{name} 属于运行时专用参数，未填写')
        else:
            sink(name, value)

    def _app_entry(name, value):
        app_entries[name] = value

    def _extra_entry(name, value):
        """-D 业务参数保留为真实 JVM 系统属性，进入 extraJvmOpts。"""
        if name in app_entries and app_entries[name] != value:
            verify.append(f'-D{name} 与 -- 形式的取值冲突，未写入 extraJvmOpts，请人工确认')
        else:
            extra_entries[name] = value

    for name, value in command['appargs'].items():
        _collect(name, value, '--', _app_entry)
    for name, value in command['sysprops'].items():
        if name in conflicts:
            continue
        if name in NACOS_FIELDS or name == 'spring.profiles.active':
            if name in command['appargs'] and command['appargs'][name] != value:
                verify.append(f'-D{name} 与 -- 形式的取值冲突，沿用 -- 形式')
                continue
        if name in RUNTIME_SYSPROPS:
            if value == RUNTIME_SYSPROPS[name]:
                notes.append(f'-D{name}={value} 由 JDK 21 执行器固定注入，无需填写')
            else:
                verify.append(f'-D{name}={value} 与运行时固定值 {RUNTIME_SYSPROPS[name]} 不同，请人工确认')
        else:
            _collect(name, value, '-D', _extra_entry)

    app_options = []
    for name, value in app_entries.items():
        if not APP_OPTION_NAME.fullmatch(name) or any(ord(c) < 32 or c in ',，' for c in value):
            verify.append(f'{name}={value} 不是模板支持的 other-app-params 条目，未填写')
        else:
            app_options.append(f'{name}={value}')
    if app_options:
        values['other-app-params'] = ','.join(app_options)

    extra_options = []
    for name, value in extra_entries.items():
        allowed = EXTRA_JVM_PROPERTY.get(name)
        if not allowed or not allowed.fullmatch(value) or '..' in value.split('/') or CREDENTIAL_FIELD.search(value):
            verify.append(f'-D{name} 不是模板支持的 extraJvmOpts 条目，未填写')
        else:
            extra_options.append(f'-D{name}={value}')
    if extra_options:
        values['extrajvmopts'] = ' '.join(extra_options)

    jvm_options, jvm_seen, jvm_conflicts = [], {}, set()
    for entry in command['xx']:
        name = entry.lstrip('+-').split('=', 1)[0]
        if entry in RUNTIME_XX_DEFAULTS:
            notes.append(f'-XX:{entry} 为运行时默认注入，无需填写')
        elif not JVM_OPTION.fullmatch(entry) or '..' in entry.split('=', 1)[-1].split('/'):
            verify.append(f'-XX:{entry} 不被 JDK 21 参数模板支持，未填写')
        elif name in jvm_seen:
            if jvm_seen[name] != entry:
                jvm_conflicts.add(name)
        else:
            jvm_seen[name] = entry
            jvm_options.append(entry)
    for name in jvm_conflicts:
        verify.append(f'-XX:{name} 在命令行中出现多个不同值，未写入 other-jvm-params，请人工确认')
        jvm_options = [entry for entry in jvm_options
                       if entry.lstrip('+-').split('=', 1)[0] != name]
    if jvm_options:
        values['other-jvm-params'] = ','.join(jvm_options)

    if command['java']:
        notes.append(f'JDK 路径由目标机运行模板选择（命令行：{command["java"]}）')
    if command['jar']:
        verify.append(f'制品路径 {command["jar"]} 由发布流程管理（运行时使用版本目录 JAR），未映射到参数页')
    for token in command['unknown']:
        verify.append(f'命令行 token “{token}” 无法映射到参数模板，请人工确认')

    return {'values': values, 'notes': notes, 'verify': verify}


# ---------------------------------------------------------------------------
# 表单填写
# ---------------------------------------------------------------------------

def apply_values(rows, values):
    """把 values 合入表单行。返回 (payload, changes, unchanged, missing)：
    payload 为待提交的行字典列表（跳过只读 version_code），changes 为
    (label, old, new) 列表，unchanged 为 (label, value) 列表，missing 为
    参数页上不存在的字段名列表。"""
    labels, seen = {}, set()
    for label, row in rows:
        key = normalized(label)
        if key in seen:
            raise ValueError(f'参数页存在重复字段：{label}')
        seen.add(key)
        if row['isValid'] == 'Y':
            labels[key] = label
    if values and not any(key in labels for key in values):
        raise ValueError('该参数页没有 JDK 21 模板字段（Xmx、other-jvm-params 等），无法自动填写')

    payload, changes, unchanged, missing = [], [], [], []
    for label, row in rows:
        key = normalized(label)
        if key == READONLY:
            continue
        new = values.get(key) if row['isValid'] == 'Y' else None
        if new is None:
            unchanged.append((label, row['configValue']))
            continue
        old = row['configValue']
        if old.strip() != new:
            payload.append({**row, 'configValue': new})
            changes.append((label, old, new))
        else:
            unchanged.append((label, old))
    for key in values:
        if key not in labels:
            missing.append(key)
    return payload, changes, unchanged, missing


# ---------------------------------------------------------------------------
# TheOne 页面读写
# ---------------------------------------------------------------------------

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch_rows(base, cookie, resource):
    request = Request(base + PAGE + '?' + urlencode({'sceneResourceId': resource}),
                      headers={'Cookie': cookie})
    try:
        with build_opener(NoRedirect()).open(request, timeout=30) as response:
            html = response.read().decode('utf-8')
    except (HTTPError, URLError, OSError, HTTPException, UnicodeError):
        raise ValueError('读取参数页失败，请检查登录状态和网络') from None
    return parse_form(html, resource, allow_new_rows=True)


def save_rows(base, cookie, rows):
    request = Request(base + SAVE, data=json.dumps(rows, ensure_ascii=False).encode(), method='POST',
                      headers={'Cookie': cookie, 'Content-Type': 'application/json;charset=utf-8',
                               'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest'})
    try:
        with build_opener(NoRedirect()).open(request, timeout=30) as response:
            body = response.read()
        if not body.strip():
            return None
        result = json.loads(body)
    except (HTTPError, URLError, OSError, HTTPException, ValueError):
        raise ValueError('提交结果不确定，请重新读取参数页确认') from None
    if not (isinstance(result, dict) and result.get('isSucess') is True and str(result.get('code')) == '200'):
        raise ValueError('参数页保存被拒绝：' + json.dumps(result, ensure_ascii=False)[:200])
    return result


def read_cookie(args):
    cookie = os.environ.get('DEVOPS_COOKIE')
    if args.cookie_file:
        cookie = args.cookie_file.read_text(encoding='utf-8')
    elif not cookie:
        if args.base_url.rstrip('/') == DEFAULT_BASE and DEFAULT_COOKIE_FILE.is_file():
            cookie = DEFAULT_COOKIE_FILE.read_text(encoding='utf-8')
        else:
            cookie = getpass.getpass('粘贴已登录请求的 Cookie（输入不回显）：')
    cookie = cookie.strip()
    if cookie.lower().startswith('cookie:'):
        cookie = cookie[7:].strip()
    if not cookie or '\n' in cookie or '\r' in cookie:
        raise ValueError('Cookie 必须是非空的单行请求头值')
    return cookie


# ---------------------------------------------------------------------------
# 预览与入口
# ---------------------------------------------------------------------------

def print_preview(base, resource, rows, assignment, changes, unchanged, missing):
    print(f'参数页：{base}{PAGE}?sceneResourceId={resource}')
    print(f'表单字段 {len(rows)} 个；命令行可映射 {len(assignment["values"])} 个字段，'
          f'其中 {len(changes)} 个将更新、{len(missing)} 个页面缺失。')
    if changes:
        print('\n将填写（旧值 → 新值）：')
        for label, old, new in changes:
            print(f'  {label}: {old.strip() or "（空）"} → {new}')
    same = [label for label, value in unchanged if normalized(label) in assignment['values']]
    if same:
        print('\n已是相同值（不改动）：' + '、'.join(same))
    kept = [label for label, _ in unchanged if normalized(label) not in assignment['values']]
    if kept:
        print(f'\n未从命令行推导的字段保持原值（{len(kept)} 个）：' + '、'.join(kept))
    if assignment['notes']:
        print('\n运行时固定或托管（有意不填写）：')
        for note in assignment['notes']:
            print(f'  - {note}')
    if missing or assignment['verify']:
        print('\n核对项（请人工确认）：')
        for index, item in enumerate([*(f'参数页缺少字段 {name}，未填写' for name in missing),
                                      *assignment['verify']], 1):
            print(f'  {index}. {item}')


def main(argv=None):
    parser = argparse.ArgumentParser(
        description='根据 Java 命令行自动填写 TheOne JDK 21 参数页（默认仅预览）')
    parser.add_argument('--resource', required=True, help='参数页 sceneResourceId，例如 38653')
    parser.add_argument('cmdline', nargs='?',
                        help='Java 命令行文本文件（整行或每行一个 token 均可）；缺省读标准输入')
    parser.add_argument('--base-url', default=DEFAULT_BASE, help=f'默认 {DEFAULT_BASE}')
    parser.add_argument('--cookie-file', type=Path,
                        help='包含 Cookie 请求头的本地文本文件；副本默认可读取脚本旁的 devops_params/devops-cookie.txt')
    parser.add_argument('--apply', action='store_true', help='提交保存；缺省仅预览')
    args = parser.parse_args(argv)
    if not re.fullmatch(r'\d+', args.resource):
        parser.error('--resource 必须是数字')
    parts = urlsplit(args.base_url)
    if (parts.scheme not in ('http', 'https') or not parts.netloc or parts.username
            or parts.password or parts.query or parts.fragment or parts.path not in ('', '/')):
        parser.error('--base-url 必须是平台源地址，例如 http://10.179.2.152:18090')
    base = args.base_url.rstrip('/')

    try:
        text = Path(args.cmdline).read_text(encoding='utf-8') if args.cmdline else sys.stdin.read()
        assignment = build_assignment(parse_command(text))
        cookie = read_cookie(args)
        rows = fetch_rows(base, cookie, args.resource)
        payload, changes, unchanged, missing = apply_values(rows, assignment['values'])
        print_preview(base, args.resource, rows, assignment, changes, unchanged, missing)
        if not args.apply:
            print('\n预览模式，未保存。确认无误后加 --apply 提交。')
            return 0
        if missing:
            raise ValueError('参数页缺少可用字段，未提交保存：' + '、'.join(missing))
        if payload:
            result_error = None
            try:
                save_rows(base, cookie, payload)
            except ValueError as exc:
                result_error = exc
            verified = fetch_rows(base, cookie, args.resource)
            _, differences, _, unverified = apply_values(verified, assignment['values'])
            if differences or unverified:
                if result_error:
                    raise result_error
                raise ValueError('保存后的参数回读与预期不一致，请核对参数页')
        print('\n参数页已核对，所有已映射字段与命令行一致。')
        return 0
    except (ValueError, OSError, EOFError) as exc:
        print(f'未完成：{exc}', file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print('已中断。', file=sys.stderr)
        return 130


if __name__ == '__main__':
    sys.exit(main())
