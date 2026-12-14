"""Read and update the DevOps instance JVM properties using its observed form contract.

Supports two deployment modes detected from the config form itself:
  - jar / springboot mode: DevOps exposes independent ``Xms`` and ``Xmx`` text fields.
  - tomcat / war8 mode: DevOps exposes a single "full JVM props" textarea (labels vary;
    common names include "theoneJVMProp", "JVM参数", "catalina JVM options" etc.) that
    contains a concatenated string like ``-server -Xmx4G -Xms4G -Xss256k ...``.

The module never guesses — it inspects the actual form rows per instance and chooses
the appropriate update path.
"""
import hashlib
import json
import re
import shlex
from html.parser import HTMLParser
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request

from export_devops import Client, ExportError

BASE = 'http://devops.folidaymall.com'
PAGE = '/theone-web/sceneResourceProp/listConfigValue'
SAVE = '/theone-web/sceneResourceProp/updatePropValues'
FIELDS = ('sceneResourceId', 'propId', 'sceneResourcePropId', 'configValue', 'scenePropDescription', 'isValid')

# Valid sizes: positive integer + unit (k/K/m/M/g/G).
SIZE = re.compile(r'^([1-9]\d*)([kKmMgG])$')
# Leading-size pattern: optional whitespace, then size token, then boundary or EOL.
LEADING_SIZE = re.compile(r'^(\s*)([1-9]\d*[kKmMgG])(?=\s|$)')

# GC flags appended to Java 8 JVM args.
GC_FLAGS = ('-XX:+PrintGCDetails', '-XX:+PrintGCDateStamps', '-XX:+PrintGCTimeStamps',
            '-XX:+PrintGCApplicationStoppedTime', '-XX:+UseGCLogFileRotation',
            '-XX:NumberOfGCLogFiles=10', '-XX:GCLogFileSize=20M')

# Regex that matches an ``-Xms<size>`` or ``-Xmx<size>`` token inside a larger args
# string.  Group 1 = leading whitespace (preserved in replacement),
# group 2 = ``ms`` or ``mx``, group 3 = size string like ``4G`` or ``512M``.
# Word boundaries so ``-Xmssmall`` is never matched.
_XMS_RE = re.compile(r'(\s)-X(ms|mx)=?(\d+[kKmMgG])(?=\s|$)')


# ---------------------------------------------------------------------------
# HTML form parser (unchanged structure; relaxed label requirement)
# ---------------------------------------------------------------------------

class FormParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.active = False
        self.in_row = False
        self.row = None
        self.cell = -1
        self.label = []
        self.field = None
        self.select = False
        self.options = []
        self.rows = []
        self.found = False

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == 'form' and attrs.get('action') == SAVE:
            if self.found: raise ValueError('配置页包含多个保存表单')
            self.found = self.active = True
        elif self.active and tag == 'tr':
            self.in_row, self.row, self.cell, self.label = True, {}, -1, []
        elif self.in_row and tag == 'td':
            self.cell += 1
        elif self.in_row and tag == 'input' and attrs.get('name') in FIELDS:
            self._set(attrs['name'], attrs.get('value', ''))
        elif self.in_row and tag == 'textarea' and attrs.get('name') in FIELDS:
            self.field = attrs['name']; self.buffer = []
        elif self.in_row and tag == 'select' and attrs.get('name') == 'isValid':
            self.select, self.options = True, []
        elif self.select and tag == 'option':
            self.options.append((attrs.get('value', ''), 'selected' in attrs))

    def _set(self, name, value):
        if name in self.row: raise ValueError('配置属性字段重复')
        self.row[name] = value

    def handle_data(self, data):
        if self.field: self.buffer.append(data)
        elif self.in_row and self.cell == 0: self.label.append(data)

    def handle_endtag(self, tag):
        if self.field and tag == 'textarea':
            self._set(self.field, ''.join(self.buffer)); self.field = None
        elif self.select and tag == 'select':
            selected = [v for v, chosen in self.options if chosen]
            if len(selected) > 1 or not self.options: raise ValueError('配置属性状态无法识别')
            self._set('isValid', selected[0] if selected else self.options[0][0]); self.select = False
        elif self.in_row and tag == 'tr':
            if self.row:
                if set(self.row) != set(FIELDS): raise ValueError('配置属性字段不完整')
                self.rows.append((''.join(self.label).strip(), self.row))
            self.in_row = False
        elif self.active and tag == 'form':
            self.active = False


def parse_form(html, resource, *, allow_new_rows=False):
    """Parse the DevOps config page and return all rows.

    Unlike the previous version this no longer requires ``Xms``/``Xmx`` fields —
    callers decide which JVM-upgrade strategy applies by calling
    :func:`detect_form_type` on the result.
    """
    p = FormParser(); p.feed(html)
    if not p.found or not p.rows: raise ValueError('无法识别 DevOps 配置表单')
    if any(r['sceneResourceId'] != str(resource) for _, r in p.rows): raise ValueError('配置页资源 ID 不一致')
    ids = [r['sceneResourcePropId'] for _, r in p.rows
           if not allow_new_rows or r['sceneResourcePropId']]
    if any(not re.fullmatch(r'\d+', v) for v in ids) or len(set(ids)) != len(ids): raise ValueError('配置属性 ID 无效或重复')
    if allow_new_rows:
        props = [r['propId'] for _, r in p.rows]
        if any(not re.fullmatch(r'[1-9]\d*', v) for v in props) or len(set(props)) != len(props):
            raise ValueError('模板属性 ID 无效或重复')
    return p.rows


# ---------------------------------------------------------------------------
# Form-type detection
# ---------------------------------------------------------------------------

# Labels that, individually or combined, indicate a single "full JVM props"
# textarea.  Matching is case-insensitive substring — DevOps labels vary by
# app-team convention (Chinese, mixed, or english).
_TOMCAT_JVM_LABEL_HINTS = (
    'jvmprop', 'jvm_prop', 'jvm参数', 'jvm选项', 'jvm options', 'jvm 参数',
    'jvmopts', 'catalina_jvm', 'catalina jvm', 'tomcat_jvm', 'tomcat jvm',
)


def _label_matches(label, hints):
    lower = label.lower()
    return any(h in lower for h in hints)


def detect_form_type(rows):
    """Decide whether the DevOps form uses the jar-style Xms/Xmx split fields
    or a single Tomcat-style full JVM-props field.

    Returns a dict: ``{'mode': 'jar', ...}`` or ``{'mode': 'tomcat', ...}``
    with extra context for the caller.
    """
    labels = [label for label, _ in rows]
    enabled = [label for label, row in rows if row.get('isValid') == 'Y']

    xms_row = next(((label, row) for label, row in rows if label == 'Xms'), None)
    xmx_row = next(((label, row) for label, row in rows if label == 'Xmx'), None)

    if xms_row and xmx_row and xms_row[1].get('isValid') == 'Y' and xmx_row[1].get('isValid') == 'Y':
        return {'mode': 'jar', 'xms': xms_row, 'xmx': xmx_row}

    # Tomcat / full-JVM-props path: find the best candidate row.  We prefer
    # enabled rows whose label hints at "full JVM props".  Among those we pick
    # the one whose configValue actually looks like a JVM args string
    # (contains "-Xms" or "-Xmx").
    candidates = [(label, row) for label, row in rows if row.get('isValid') == 'Y'
                  and _label_matches(label, _TOMCAT_JVM_LABEL_HINTS)]

    def looks_like_jvm_args(value):
        if not isinstance(value, str): return False
        return bool(re.search(r'-X(ms|mx)=\d+[kKmMgG]', value)) or bool(re.search(r'\s-X(ms|mx)\d+[kKmMgG]', value))

    jvm_like = [(label, row) for label, row in candidates if looks_like_jvm_args(row.get('configValue', ''))]
    if not jvm_like:
        # Fallback: the *first* enabled row that looks like a JVM args string.
        jvm_like = [(label, row) for label, row in rows if row.get('isValid') == 'Y'
                    and looks_like_jvm_args(row.get('configValue', ''))]
    if len(jvm_like) == 1:
        label, row = jvm_like[0]
        return {'mode': 'tomcat', 'prop': jvm_like[0], 'label': label}
    if len(jvm_like) > 1:
        raise ValueError(f'识别到多个可能的 JVM 参数字段：{", ".join(l for l, _ in jvm_like)}，无法安全决定')
    raise ValueError('该 DevOps 表单既没有独立的 Xms/Xmx 字段，也没有可识别的 JVM 参数字段')


# ---------------------------------------------------------------------------
# Helpers: size parsing, full-string replacement, GC append
# ---------------------------------------------------------------------------

def size_bytes(value):
    m = SIZE.fullmatch(value or '')
    if not m: raise ValueError('堆大小须为正整数加 K、M 或 G，例如 512M、2G')
    return int(m[1]) * {'k': 1024, 'm': 1024 ** 2, 'g': 1024 ** 3}[m[2].lower()]


def extract_xms_xmx(value):
    """Return ``(xms_str_or_None, xmx_str_or_None)`` from a JVM args string."""
    results = {'ms': None, 'mx': None}
    for m in _XMS_RE.finditer(' ' + value + ' '):
        flag = m.group(2)   # 'ms' or 'mx'
        results[flag] = m.group(3)
    return results['ms'], results['mx']


def replace_xms_xmx(value, new_xms=None, new_xmx=None):
    """Replace ``-Xms`` and ``-Xmx`` tokens in a JVM args string.

    The input may come in either form::

        -Xms4G
        -Xms 4G   (space-separated, uncommon but we handle it)

    When a token is missing, we append the new value at the end so the
    resulting string remains a valid ``JAVA_OPTS`` / ``CATALINA_OPTS`` value.
    """
    # Use a leading/trailing space wrapper so tokens at string edges match.
    wrapped = ' ' + value.rstrip() + ' '
    missing = []

    def _repl(m):
        flag = m.group(2)          # 'ms' or 'mx'
        new = new_xms if flag == 'ms' else new_xmx
        if not new: return m.group(0)
        return f" -X{flag}{new} "

    if new_xms or new_xmx:
        wrapped = _XMS_RE.sub(_repl, wrapped)

    stripped = wrapped.strip()
    if new_xms and not re.search(r'-Xms\d+[kKmMgG]', stripped):
        missing.append(f'-Xms{new_xms}')
    if new_xmx and not re.search(r'-Xmx\d+[kKmMgG]', stripped):
        missing.append(f'-Xmx{new_xmx}')

    if missing:
        stripped = stripped.rstrip() + ' ' + ' '.join(missing)

    return stripped


def add_gc_options(value, log_path):
    if not isinstance(log_path, str) or not re.fullmatch(r'/[A-Za-z0-9_./-]+', log_path) or '..' in log_path.split('/'):
        raise ValueError('GC 日志路径须为不含空格的绝对文件路径')
    desired = ('-Xloggc:' + log_path,) + GC_FLAGS
    existing = value.split()
    added = []
    for flag in desired:
        key = flag.split('=', 1)[0] if '=' in flag else '-Xloggc:' if flag.startswith('-Xloggc:') else flag.replace(':+', ':').replace(':-', ':')
        def same_option(item):
            if key == '-Xloggc:': return item.startswith(key)
            if '=' in flag: return item.split('=', 1)[0] == key
            return item.replace(':+', ':').replace(':-', ':') == key
        matches = [item for item in existing if same_option(item)]
        if matches and any(item != flag for item in matches): raise ValueError('已有 GC 参数与拟添加值冲突，请先核对 DevOps 配置')
        if not matches: added.append(flag)
    return value + ((' ' if value and not value[-1].isspace() else '') + ' '.join(added) if added else ''), added


# ---------------------------------------------------------------------------
# DevOps client
# ---------------------------------------------------------------------------

class DevopsJvm:
    def __init__(self, cookie):
        if not cookie: raise ValueError('请先配置 DevOps Cookie')
        self.client = Client(BASE, cookie, timeout=25, delay=0, retries=1)
        self.cookie = cookie

    def page(self, resource):
        request = Request(BASE + PAGE + '?' + urlencode({'sceneResourceId': resource}), headers={'Cookie': self.cookie})
        try:
            with self.client.opener.open(request, timeout=25) as response:
                return parse_form(response.read().decode('utf-8'), resource)
        except (HTTPError, URLError, OSError, UnicodeError):
            raise ValueError('读取 DevOps 配置失败，请检查登录状态和网络') from None

    def plan(self, app_id, environment, xms, xmx, gc_path=''):
        """Preview what a JVM param update would change per instance.

        For each deployment instance we first call :meth:`page` to read the
        DevOps form, then detect whether that instance uses the jar-style
        split-Xms/Xmx layout or the Tomcat-style single-JVM-props layout, and
        apply the correct transformation.
        """
        if environment not in ('TEST', 'SIMULATION', 'PRODUCT'): raise ValueError('请选择有效的应用环境')
        if not xms and not xmx and not gc_path: raise ValueError('请填写 Xms、Xmx 或添加 GC 参数')
        if xms: size_bytes(xms)
        if xmx: size_bytes(xmx)
        try:
            result = self.client.get('/theone-web/ops/app/list/app', {'appId': app_id, 'envtype': environment}, allow_empty_environment=True)
        except ExportError as exc: raise ValueError(str(exc)) from None
        deployments = result.get('deployList') if isinstance(result, dict) else None
        if not isinstance(deployments, list) or not deployments: raise ValueError('DevOps 未返回该环境的部署实例')
        targets = []
        for d in deployments:
            if not isinstance(d, dict): raise ValueError('DevOps 实例格式无效')
            ip, deploy, resource = str(d.get('ip') or ''), str(d.get('deployId') or ''), str(d.get('sceneResourceId') or '')
            if not ip or not re.fullmatch(r'\d+', deploy) or not re.fullmatch(r'\d+', resource): raise ValueError('DevOps 实例身份不完整')
            if any(t['resource'] == resource or t['deploy'] == deploy for t in targets): raise ValueError('DevOps 返回重复实例')
            if gc_path and any(t['ip'] == ip for t in targets): raise ValueError('同一主机存在多个实例，不能共用同一 GC 日志路径')

            rows = self.page(resource)
            detected = detect_form_type(rows)
            mode = detected['mode']

            if mode == 'jar':
                xms_label, xms_row = detected['xms']
                xmx_label, xmx_row = detected['xmx']
                m = LEADING_SIZE.match(xms_row['configValue'])
                current_max = xmx_row['configValue'].strip()
                if not m or not SIZE.fullmatch(current_max):
                    raise ValueError(f'{ip} 的 Xms/Xmx 格式无法安全识别')
                before_xms, before_xmx = m[2], current_max
                new_min = xms or before_xms
                new_max = xmx or before_xmx
                if size_bytes(new_min) > size_bytes(new_max):
                    raise ValueError(f'{ip} 的 Xms 不能大于 Xmx')
                changed = []
                for name, row in rows:
                    if name == 'Xms' and xms:
                        row = {**row, 'configValue': LEADING_SIZE.sub(lambda mm: mm[1] + xms, row['configValue'], count=1)}
                    elif name == 'Xmx' and xmx:
                        row = {**row, 'configValue': xmx}
                    changed.append(row)
                added = []
                if gc_path:
                    idx = next(i for i, (n, _) in enumerate(rows) if n == 'Xms')
                    changed[idx]['configValue'], added = add_gc_options(changed[idx]['configValue'], gc_path)

            else:  # tomcat / full JVM props mode
                jvm_label, jvm_row = detected['prop']
                current = jvm_row['configValue']
                before_xms, before_xmx = extract_xms_xmx(current)
                if not before_xms or not before_xmx:
                    raise ValueError(f'{ip} 的 JVM 参数字段中无法安全识别 -Xms/-Xmx')
                new_min = xms or before_xms
                new_max = xmx or before_xmx
                if size_bytes(new_min) > size_bytes(new_max):
                    raise ValueError(f'{ip} 的 Xms 不能大于 Xmx')
                new_value = replace_xms_xmx(current, new_min if xms else None, new_max if xmx else None)
                added = []
                if gc_path:
                    new_value, added = add_gc_options(new_value, gc_path)
                changed = []
                for name, row in rows:
                    if name == jvm_label:
                        row = {**row, 'configValue': new_value}
                    changed.append(row)

            targets.append({
                'ip': ip, 'deploy': deploy, 'resource': resource,
                'mode': mode, 'propLabel': jvm_label if mode == 'tomcat' else None,
                'rows': rows, 'changed': changed,
                'beforeXms': before_xms, 'beforeXmx': before_xmx,
                'afterXms': new_min, 'afterXmx': new_max,
                'gcAdded': added,
            })

        targets.sort(key=lambda t: (t['ip'], t['deploy']))
        digest = hashlib.sha256(json.dumps(
            {'app': str(app_id), 'environment': environment,
             'xms': xms, 'xmx': xmx, 'gcPath': gc_path, 'targets': targets},
            sort_keys=True, ensure_ascii=False).encode()).hexdigest()
        return targets, digest

    def save(self, rows):
        request = Request(BASE + SAVE, data=json.dumps(rows, ensure_ascii=False).encode(), method='POST', headers={
            'Cookie':self.cookie, 'Content-Type':'application/json;charset=utf-8', 'Accept':'application/json', 'X-Requested-With':'XMLHttpRequest'})
        try:
            with self.client.opener.open(request, timeout=25) as response:
                body = response.read()
            json.loads(body)
        except (HTTPError, URLError, OSError, ValueError):
            raise ValueError('提交结果不确定，请先重新读取 DevOps 配置') from None
