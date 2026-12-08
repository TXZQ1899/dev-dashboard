"""Manual, bounded repository configuration snapshots for catalog applications."""
import hashlib
import json
import os
import re
import shutil
import tempfile
import time
import unicodedata
import xml.etree.ElementTree as ET
from collections import OrderedDict
from pathlib import Path, PurePosixPath
from urllib.error import HTTPError, URLError
from urllib.parse import unquote, urlsplit
from urllib.request import ProxyHandler, Request, build_opener

from aliyun_openapi import CODEUP_HOST, CODEUP_VERSION, OpenApiError, RoaClient, _AUTH_CODES
from application_config import nacos
from application_config_mapper import mapper_path, mapper_content, mapper_directory
from deployment_catalog import decode
from export_devops import AuthenticationError, ExportError

LIMIT = 2 * 1024 * 1024
CODEUP_AUTH_CODES = {code.upper() for code in _AUTH_CODES} | {
    'FORBIDDEN.USERNOTADMINOROWNER', 'FORBIDDEN.USERNOTINCURRENTORGANIZATION',
}
GROUPS = ('dev', 'test', 'uat', 'prod', 'other')
ENVIRONMENT_GROUPS = {'TEST':'test', 'SIMULATION':'uat', 'PRODUCT':'prod'}
CONVENTION_BRANCH = '非测试环境按约定使用 master'
MAVEN_TYPES = {'app', 'war', 'war8', 'jar', 'springboot'}
EXT = re.compile(r'\.(?:properties|ya?ml|xml|conf|ini|json|toml)$', re.I)
SKIP_RESOURCE_DIRECTORIES = frozenset(('static', 'template', 'templates'))
NACOS_ERROR_KINDS = {
    'Nacos 连接超时': 'Nacos 连接超时',
    'Nacos 连接或认证失败': 'Nacos 连接失败',
    'Nacos 连接、认证或响应解析失败': 'Nacos 连接失败',
    'Nacos Group 查询失败或结果不完整': 'Nacos Group 查询失败',
    'Nacos 配置超过 256 KiB，未保存': 'Nacos 响应超过 256 KiB',
    'Nacos 地址不是单个明确的服务器': 'Nacos 声明无效',
    'Nacos 服务器地址无效': 'Nacos 声明无效',
    'Nacos 服务器端口无效': 'Nacos 声明无效',
    'Nacos 服务器端口未声明': 'Nacos 声明无效',
    'Nacos 登录信息不完整': 'Nacos 声明无效',
}


def skip_resource_directory(path):
    return any(part.lower() in SKIP_RESOURCE_DIRECTORIES for part in PurePosixPath(path).parts)


def log_error_kind(exc):
    """Use fixed labels only; exception text may contain sensitive data."""
    message = str(exc)
    match = re.fullmatch(r'Codeup HTTP (\d{3})', message)
    if match: return 'Codeup HTTP ' + match[1]
    match = re.fullmatch(r'Nacos (?:配置读取|Group 查询|认证)失败（HTTP (\d{3})）', message)
    if match: return 'Nacos HTTP ' + match[1]
    if message in NACOS_ERROR_KINDS: return NACOS_ERROR_KINDS[message]
    if message == 'Codeup 连接失败或超时': return 'Codeup 连接失败或超时'
    if message == 'Codeup 文件树响应无效': return 'Codeup 文件树响应无效'
    if isinstance(exc, CodeupAuthenticationError): return 'Codeup AccessKey 鉴权失败'
    return '请求失败'


class RepositoryCache:
    """Small, short-lived per-job cache of POM and tree responses only."""
    def __init__(self, limit=16*1024*1024, ttl=300):
        self.limit, self.ttl, self.size = limit, ttl, 0
        self.entries = OrderedDict()

    def get(self, key):
        item = self.entries.pop(key, None)
        if item is None: return None
        timestamp, data = item
        if time.monotonic() - timestamp > self.ttl:
            self.size -= len(data)
            return None
        self.entries[key] = item
        return data

    def put(self, key, data):
        if len(data) > self.limit: return
        old = self.entries.pop(key, None)
        if old: self.size -= len(old[1])
        while self.entries and self.size + len(data) > self.limit:
            _, (_, removed) = self.entries.popitem(last=False)
            self.size -= len(removed)
        self.entries[key] = (time.monotonic(), data)
        self.size += len(data)


class CodeupAuthenticationError(ValueError):
    """AccessKey or organization authorization failed for the job."""


class CodeupPermissionDenied(ValueError):
    """Codeup explicitly reports that the current account lacks access."""


def safe_relative(path):
    if not isinstance(path, str) or not path or '\\' in path or '\0' in path:
        raise ValueError('无效仓库路径')
    p = PurePosixPath(path)
    if p.is_absolute() or any(x in ('.', '..') for x in path.split('/')):
        raise ValueError('无效仓库路径')
    return str(p)


def branch_name(value):
    if not isinstance(value, str):
        return ''
    value = value.strip().removeprefix('refs/heads/')
    if (not value or value.startswith('-') or value.endswith('.') or value == '@' or
            '..' in value or '@{' in value or re.search(r'[\x00-\x20\x7f~^:?*\\\[]', value) or
            any(not part or part.startswith('.') or part.endswith('.lock') for part in value.split('/'))):
        return ''
    return value


def repository_url(value):
    return (value or '').strip().rstrip('/').removesuffix('.git')


def configuration_sources(app):
    """Use captured deployment evidence and never read production's placeholder ref."""
    app_url = repository_url(app.get('repository'))
    envs = app.get('envs') or {}
    deployed = {env:[r for r in envs.get(env, []) if r.get('deploy') or r.get('ip')]
                for env in ENVIRONMENT_GROUPS}
    declared = branch_name(app.get('branch'))
    if not any(deployed.values()):
        return {(app_url, declared or 'master'): {}}, []

    def source(row):
        return repository_url(row.get('repository')) or app_url

    known = {}
    if declared:
        known.setdefault(app_url, set()).add(declared)
    for rows in deployed.values():
        for row in rows:
            branch = branch_name(row.get('branch'))
            if branch and row.get('branchSource') != CONVENTION_BRANCH:
                known.setdefault(source(row), set()).add(branch)
    production = app.get('productionVersion') or {}
    code = (production.get('code') or '') if production.get('status') == 'found' else ''
    version = re.fullmatch(r'\d{8}-\d{6}-'+re.escape(str(app['id']))+r'-(.+)-[A-Za-z0-9_.]+', code)

    sources, warnings = {}, []
    for env, rows in deployed.items():
        if not rows:
            continue
        locations = {source(row) for row in rows}
        explicit = {branch_name(row.get('branch')) if row.get('branchSource') != CONVENTION_BRANCH else ''
                    for row in rows}
        observed = explicit - {''}
        if len(locations) != 1 or '' in locations or len(observed) > 1:
            warnings.append(env+' 部署仓库或分支存在冲突，未同步该环境')
            continue
        url = next(iter(locations))
        if len(observed) == 1 and '' not in explicit:
            branch, basis = next(iter(observed)), '部署实例分支'
        elif env == 'PRODUCT' and version and version[1] in known.get(url, set()) and observed <= {version[1]}:
            branch, basis = version[1], '生产线上版本号与已声明分支一致'
        else:
            warnings.append(env+' 未能确认部署分支，未同步该环境')
            continue
        sources.setdefault((url, branch), {})[env] = basis
    return sources, warnings


def folder_name(name, app_id):
    if not re.fullmatch(r'[0-9]+', str(app_id)):
        raise ValueError('应用 ID 无效')
    name = unicodedata.normalize('NFC', name or '')
    name = re.sub(r'[^\w.\-]+', '_', name, flags=re.UNICODE).strip('._-')[:120]
    if not name: raise ValueError('应用名称无法用于目录')
    return name + '-' + str(app_id)


def catalog_app_ids(store):
    with store.connection() as conn:
        rows = store.execute(conn, "SELECT s.native_key_json FROM deployment_unit_source s JOIN deployment_unit u ON u.id=s.unit_id WHERE s.source_instance_key=%s AND s.object_kind='DEVOPS_APPLICATION' AND s.presence_status='PRESENT' AND u.unit_type='APPLICATION'", (store.source_key,))
    ids = [str(decode(row['native_key_json'])['appId']) for row in rows]
    if len(ids) != len(set(ids)): raise ValueError('部署单元存在重复应用绑定')
    return sorted(ids, key=lambda x: int(x) if x.isdigit() else -1)


def codeup_http(method, url, headers, body, timeout):
    # JSON escaping can use six bytes for each byte in a text file.
    limit = 6 * LIMIT + 8192 if urlsplit(url).path.endswith('/files/blobs') else LIMIT
    opener = build_opener(ProxyHandler({}), nacos.NoRedirect())
    try:
        with opener.open(Request(url, headers=headers, data=body, method=method), timeout=timeout) as response:
            raw = response.read(limit + 1)
            if len(raw) > limit:
                raise ValueError('Codeup 响应超过大小上限')
            return response.status, raw
    except HTTPError as exc:
        with exc:
            if exc.code == 401:
                raise AuthenticationError('Codeup HTTP 401') from None
            return exc.code, exc.read(8192)


class CodeupAccess:
    def __init__(self, access_key_id, access_key_secret, organization_id):
        self.organization_id = organization_id
        self.client = RoaClient(access_key_id, access_key_secret, CODEUP_HOST, CODEUP_VERSION,
                                timeout=15, send=codeup_http)

    def call(self, action, path, params):
        auth_error = 'Codeup AccessKey 鉴权失败，请检查设置中的 AccessKey 和云效企业权限'
        try:
            return self.client.call(action, path, {**params, 'organizationId': self.organization_id})
        except AuthenticationError:
            raise CodeupAuthenticationError(auth_error) from None
        except OpenApiError as exc:
            code = str(exc.code or '').upper()
            if code in CODEUP_AUTH_CODES:
                raise CodeupAuthenticationError(auth_error) from None
            if code in ('SYSTEM_FORBIDDEN_ERROR', 'FORBIDDEN', 'ACCESS_DENIED'):
                raise CodeupPermissionDenied('Codeup 当前 AccessKey 无权访问该仓库') from None
            if exc.status == 404 or code in ('SYSTEM_NOT_FOUND_ERROR', 'NOT_FOUND', 'PROJECT_NOT_FOUND'):
                raise ValueError('Codeup HTTP 404') from None
            if exc.status >= 400:
                raise ValueError('Codeup HTTP ' + str(exc.status)) from None
            raise ValueError('Codeup 接口返回失败') from None
        except (URLError, TimeoutError, OSError):
            raise ValueError('Codeup 连接失败或超时') from None
        except (ExportError, AttributeError):
            raise ValueError('Codeup 接口响应无效') from None


def codeup_repository_path(value):
    url = urlsplit(value)
    if (url.scheme != 'https' or url.hostname != 'codeup.aliyun.com' or url.port or
            url.username or url.password or url.query or url.fragment):
        raise ValueError('仅支持 Codeup HTTPS 仓库')
    return safe_relative(unquote(url.path.strip('/')).removesuffix('.git'))


class Codeup:
    def __init__(self, repo, access, cache=None):
        path = codeup_repository_path(repo['url'])
        self.access = access
        self.cache = cache
        self.branch = 'master'
        self.id = str(repo.get('codeupId') or '')
        if not re.fullmatch(r'[0-9]+', self.id):
            self.id = self.resolve_id(path)

    def resolve_id(self, path):
        """Resolve the exact declared path from Codeup; do not match by name."""
        try:
            data = self.access.call('GetRepository', '/repository/get', {'identity': path})
        except ValueError as exc:
            if str(exc) == 'Codeup HTTP 404':
                raise ValueError('Codeup 未找到该仓库，或当前账号无法查看') from None
            raise
        repo = data.get('repository')
        if data.get('success') is True and isinstance(repo, dict):
            repo_id = str(repo.get('id') or '')
            clone_url = repo.get('httpUrlToRepository') or repo.get('webUrl')
            if isinstance(clone_url, str) and re.fullmatch(r'[0-9]+', repo_id):
                if codeup_repository_path(clone_url) == path:
                    return repo_id
        raise ValueError('Codeup 仓库身份无法唯一确认')

    def get(self, action, suffix, params, cache_key=None):
        if cache_key is not None and self.cache is not None:
            cached = self.cache.get(cache_key)
            if cached is not None:
                return json.loads(cached)
        data = self.access.call(action, f'/repository/{self.id}/files/{suffix}', params)
        if data.get('success') is not True:
            raise ValueError('Codeup 接口响应无效')
        result = data.get('result')
        if cache_key is not None and self.cache is not None:
            self.cache.put(cache_key, json.dumps(result, ensure_ascii=False).encode())
        return result

    def raw(self, path):
        path = safe_relative(path)
        trace = getattr(self, 'trace', lambda *args, **kwargs: None)
        trace('file_start', path=path)
        started = time.monotonic()
        cache_key = (self.id, self.branch, 'file', path) if PurePosixPath(path).name == 'pom.xml' else None
        try:
            result = self.get('GetFileBlobs', 'blobs', {'ref': self.branch, 'filePath': path}, cache_key)
            if not isinstance(result, dict) or not isinstance(result.get('content'), str) or type(result.get('size')) is not int:
                raise ValueError('Codeup 文件内容响应无效')
            data = result['content'].encode('utf-8')
            if result['size'] > LIMIT or len(data) > LIMIT:
                raise ValueError('文件超过 2 MiB')
            if len(data) != result['size']:
                raise ValueError('Codeup 文件内容大小与元数据不符')
        except Exception as exc:
            trace('file_error', path=path, errorKind=log_error_kind(exc), elapsedMs=int((time.monotonic()-started)*1000))
            raise
        trace('file_done', path=path, elapsedMs=int((time.monotonic()-started)*1000))
        return data

    def tree(self, path):
        if path:
            path = safe_relative(path)
        trace = getattr(self, 'trace', lambda *args, **kwargs: None)
        trace('tree_start', path=path or '.')
        started = time.monotonic()
        rows, seen = [], set()
        try:
            batch = self.get('ListRepositoryTree', 'tree', {'refName': self.branch, 'path': path or None,
                                                           'type': 'DIRECT'}, (self.id, self.branch, 'tree', path))
            if not isinstance(batch, list):
                raise ValueError('Codeup 文件树响应无效')
            if len(batch) > 5000:
                raise ValueError('Codeup 文件树条目超过上限')
            for row in batch:
                if not isinstance(row, dict) or row.get('type') not in ('tree', 'blob', 'commit'):
                    raise ValueError('Codeup 文件树条目无效')
                item = safe_relative(row.get('path'))
                if str(PurePosixPath(item).parent) != (path or '.') or item in seen:
                    raise ValueError('Codeup 文件树路径异常或重复')
                seen.add(item)
                if row['type'] != 'commit':
                    rows.append({**row, 'path': item})
        except Exception as exc:
            trace('tree_error', path=path or '.', errorKind=log_error_kind(exc), elapsedMs=int((time.monotonic()-started)*1000))
            raise
        trace('tree_done', path=path or '.', count=len(rows), elapsedMs=int((time.monotonic()-started)*1000))
        return rows


def maven_modules(client, app_name):
    pending, visited, matches = ['pom.xml'], set(), []
    directory_matches = []
    directory_name = re.sub(r'(?:（废弃）|\(废弃\)|-废弃)$', '', app_name)
    root_fallback = False
    while pending:
        path = pending.pop()
        if path in visited: continue
        if len(visited) >= 250: raise ValueError('Maven 模块超过上限')
        visited.add(path)
        try:
            content = client.raw(path)
        except (CodeupAuthenticationError, CodeupPermissionDenied):
            raise
        except ValueError as e:
            # Some multi-project repositories have no aggregator at the root.
            # Enumerate POMs in repository directories without scanning source
            # trees, but never reinterpret permission or connectivity failures.
            if (path == 'pom.xml' and not root_fallback and
                    str(e) == 'Codeup HTTP 404'):
                root_fallback = True
                directories, discovered, searched = [('', 0)], [], 0
                while directories:
                    directory, depth = directories.pop()
                    searched += 1
                    if searched > 250 or len(discovered) + len(directories) > 250:
                        raise ValueError('仓库 POM 搜索超过上限') from None
                    for row in client.tree(directory):
                        candidate = row['path']
                        leaf = PurePosixPath(candidate).name
                        if row['type'] == 'blob' and leaf == 'pom.xml': discovered.append(candidate)
                        elif row['type'] == 'tree' and depth < 4 and leaf not in ('src', 'target', 'node_modules', '.git'):
                            directories.append((candidate, depth+1))
                if not discovered: raise ValueError('仓库根目录和限定搜索范围内均未找到 POM') from None
                pending.extend(discovered)
                continue
            raise ValueError(('根 POM 读取失败：' if path == 'pom.xml' else '模块 POM 读取失败：'+path+'；')+str(e)) from None
        try:
            root = ET.fromstring(content)
        except ET.ParseError:
            raise ValueError('POM XML 解析失败：'+path) from None
        # Only literal declarations in build, not unrelated XML fields.
        direct = lambda e,n: [x for x in e if x.tag.rsplit('}',1)[-1] == n]
        names = [x.text.strip() for build in direct(root,'build') for x in direct(build,'finalName') if x.text]
        artifacts = [x.text.strip() for x in direct(root,'artifactId') if x.text]
        parents = [x.text.strip() for parent in direct(root, 'parent') for x in direct(parent, 'artifactId') if x.text]
        replacements = {}
        if len(artifacts) == 1 and re.fullmatch(r'[\w.-]+', artifacts[0]):
            replacements.update({'${project.artifactId}':artifacts[0], '${artifactId}':artifacts[0]})
        if len(parents) == 1 and re.fullmatch(r'[\w.-]+', parents[0]):
            replacements.update({'${parent.artifactId}':parents[0], '${project.parent.artifactId}':parents[0]})
        resolved = []
        for raw in names:
            value = raw
            for key, replacement in replacements.items(): value = value.replace(key, replacement)
            if '${' not in value: resolved.append(value)
        if app_name in resolved or app_name+'-exec' in resolved:
            packaging = next((x.text.strip() for x in direct(root,'packaging') if x.text), 'jar')
            basis = ('finalName' if app_name in names else 'finalName resolves to artifactId' if app_name in resolved
                     else 'explicit finalName matches application + -exec')
            matches.append((str(PurePosixPath(path).parent), packaging,
                            basis))
        module_dir = PurePosixPath(path).parent
        if directory_name and module_dir.name == directory_name:
            packaging = next((x.text.strip() for x in direct(root,'packaging') if x.text), 'jar')
            basis = 'module directory matches application name'
            if directory_name != app_name: basis += ' after removing deprecated suffix'
            directory_matches.append((str(module_dir), packaging, basis))
        for modules in direct(root,'modules'):
            for module in direct(modules,'module'):
                if module.text:
                    value = safe_relative(module.text.strip())
                    pending.append(safe_relative(str(PurePosixPath(path).parent / value / 'pom.xml').removeprefix('./')))
    return matches if matches else directory_matches


def group_for(path):
    parts = PurePosixPath(path).parts
    name = parts[-1].lower()
    m = re.match(r'^(?:application|bootstrap)[-_](dev|test|uat|prod)(?:\.|$)', name)
    if m: return m[1]
    for part in parts[:-1]:
        if part.lower() in GROUPS[:4]: return part.lower()
    return 'other'


def ant_match(path, pattern):
    """Match literal Maven resource patterns, including zero-depth **/."""
    if not pattern or pattern.startswith('/') or '..' in pattern.split('/') or '\\' in pattern or '[' in pattern:
        raise ValueError('Maven 资源匹配规则不受支持')
    expression = ''
    i = 0
    while i < len(pattern):
        if pattern.startswith('**/', i): expression += '(?:.*/)?'; i += 3
        elif pattern.startswith('**', i): expression += '.*'; i += 2
        elif pattern[i] == '*': expression += '[^/]*'; i += 1
        elif pattern[i] == '?': expression += '[^/]'; i += 1
        else: expression += re.escape(pattern[i]); i += 1
    return re.fullmatch(expression, path) is not None


def resource_rules(client, module):
    pom_path = str(PurePosixPath(module)/'pom.xml').removeprefix('./')
    try: root = ET.fromstring(client.raw(pom_path))
    except ET.ParseError: raise ValueError('模块 POM XML 解析失败：'+pom_path) from None
    direct = lambda e,n: [x for x in e if x.tag.rsplit('}',1)[-1] == n]
    resources = [r for build in direct(root,'build') for block in direct(build,'resources') for r in direct(block,'resource')]
    if not resources:
        return [(str(PurePosixPath(module)/'src/main/resources').removeprefix('./'), ['**/*'], [], False)]
    if len(resources) > 32: raise ValueError('Maven 资源目录超过上限')
    rules = []
    for resource in resources:
        dirs = [x.text.strip() for x in direct(resource,'directory') if x.text and x.text.strip()]
        if len(dirs) != 1 or '${' in dirs[0]: raise ValueError('Maven 资源目录无法确定')
        directory = safe_relative(dirs[0])
        source = safe_relative(str(PurePosixPath(module)/directory).removeprefix('./'))
        includes = [x.text.strip() for block in direct(resource,'includes') for x in direct(block,'include') if x.text and x.text.strip()] or ['**/*']
        excludes = [x.text.strip() for block in direct(resource,'excludes') for x in direct(block,'exclude') if x.text and x.text.strip()]
        for pattern in includes+excludes: ant_match('validation',pattern)
        filtering = [x.text.strip().lower() for x in direct(resource,'filtering') if x.text and x.text.strip()]
        if len(filtering) > 1 or (filtering and filtering[0] not in ('true', 'false')):
            raise ValueError('Maven 资源过滤设置无法确定')
        rules.append((source, includes, excludes, filtering == ['true']))
    return rules


def put(root, relative, data):
    path = root / safe_relative(relative)
    path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    if path.exists():
        if path.read_bytes() == data: return
        raise ValueError('配置路径冲突：'+relative)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, 'wb') as f: f.write(data)


def discover_profiles(content):
    profiles = set()
    for doc in nacos.documents(content):
        try: d = nacos.spring_scalars(doc)
        except ValueError: continue
        for key in ('spring.profiles','spring.config.activate.on-profile','spring.profiles.active'):
            value = d.get(key,'')
            if re.fullmatch(r'[\w.-]+', value): profiles.add(value)
    return sorted(profiles)


def properties_as_yaml(content):
    """Handle literal single-line properties; leave escapes and continuations unresolved."""
    rows = []
    for line in content.splitlines():
        line = line.strip()
        if not line or line.startswith(('#', '!')): continue
        relevant = line.startswith(('nacos.', 'spring.cloud.nacos.', 'spring.application.', 'spring.profiles.'))
        if '\\' in line:
            if relevant: raise ValueError('Nacos properties 包含转义或续行，无法安全解析')
            continue
        match = re.fullmatch(r'([\w.\[\]-]+)\s*[=:]\s*(.*)', line)
        if not match:
            if relevant: raise ValueError('Nacos properties 包含不支持的语法')
            continue
        rows.append(match[1]+': '+match[2])
    return '\n'.join(rows)


def properties_nacos_extensions(content):
    """Extract literal indexed Nacos Boot extension declarations from one file."""
    values, duplicates = {}, set()
    for line in content.splitlines():
        line = line.strip()
        if not line or line.startswith(('#','!')): continue
        match = re.fullmatch(r'(nacos\.config\.[\w.\[\]-]+)\s*[=:]\s*(.*)', line)
        if not match: continue
        key, value = match[1], match[2].strip()
        if key in values: duplicates.add(key)
        values[key] = value
    indices = sorted({int(m[1]) for key in values if (m := re.fullmatch(r'nacos\.config\.ext-config\[(\d+)\]\.data-id',key))})
    if not indices: return [], []
    base_keys = ('server-addr','namespace','username','password')
    if any('nacos.config.'+key in duplicates for key in base_keys):
        return [], ['扩展 Nacos 连接声明包含重复字段']
    if values.get('nacos.config.enabled','').lower() == 'false' or values.get('nacos.config.bootstrap.enable','').lower() == 'false':
        return [], []
    found, warnings = [], []
    for index in indices:
        prefix = 'nacos.config.ext-config['+str(index)+'].'
        keys = ('data-id','group','server-addr','namespace','username','password')
        if any(prefix+key in duplicates for key in keys):
            warnings.append('扩展 Nacos 配置包含重复字段：索引 '+str(index)); continue
        data_id = values.get(prefix+'data-id','')
        get = lambda key: values.get(prefix+key, values.get('nacos.config.'+key,''))
        address, namespace = get('server-addr'), get('namespace')
        username, password = get('username'), get('password')
        # Extension group defaults independently to DEFAULT_GROUP.
        group = values.get(prefix+'group') or 'DEFAULT_GROUP'
        if (not re.fullmatch(r'[\w.:-]+',data_id) or not address or
                any('\\' in v or '${' in v or (v and v[0] in '[{&*!|>') for v in (address,namespace,username,password,group))):
            warnings.append('扩展 Nacos 配置的连接或 Data ID 无法确定：索引 '+str(index)); continue
        found.append({'address':address,'namespace':namespace,'username':username,'password':password,'group':group,'dataId':data_id})
    return found, warnings


def resolve_local_placeholders(content):
    """Resolve unique simple literal scalars within each YAML document only."""
    resolved = []
    for document in nacos.documents(content):
        values, duplicates, seen, stack = {}, set(), set(), []
        for line in document.splitlines():
            m = re.match(r'^( *)([\w.-]+):(?:\s+(.*?))?\s*$', line)
            if not m: continue
            level, key, value = len(m[1]), m[2], m[3]
            while stack and stack[-1][0] >= level: stack.pop()
            path = '.'.join([item[1] for item in stack]+[key])
            if path in seen: duplicates.add(path)
            seen.add(path)
            if value is None:
                stack.append((level,key))
                continue
            value = re.sub(r'\s+#.*$', '', value).strip()
            if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'": value = value[1:-1]
            values[path] = value
        def replace(match):
            key = match[1]
            value = values.get(key, '')
            # Restrict interpolation to unambiguous address-like literals;
            # complex YAML and nested placeholders remain unresolved.
            if any(key == d or key.startswith(d+'.') for d in duplicates) or not re.fullmatch(r'[A-Za-z0-9_.:/-]+', value): return match[0]
            return value
        resolved.append(re.sub(r'\$\{([\w.-]+)\}', replace, document))
    return '\n---\n'.join(resolved)


def shared_dataids(fields, profile):
    """Resolve explicitly declared legacy Spring shared Data IDs in one profile."""
    prefix = 'spring.cloud.nacos.config.'
    values = [fields[prefix+k] for k in ('shared-dataids','sharedDataids','shared-data-ids') if fields.get(prefix+k)]
    if not values: return [], []
    if len(set(values)) != 1: return [], ['共享 Nacos Data ID 声明冲突']
    if fields.get(prefix+'enabled', '').lower() == 'false': return [], []
    address = fields.get(prefix+'server-addr') or fields.get(prefix+'serverAddr') or ''
    namespace = fields.get(prefix+'namespace', '')
    username, password = fields.get(prefix+'username',''), fields.get(prefix+'password','')
    if not address or any('${' in x or (x and x[0] in '[{&*!|>') for x in (address,namespace,username,password)):
        return [], ['共享 Nacos 地址、命名空间或凭据无法确定']
    resolved, issues = [], []
    for raw in values[0].split(','):
        item = re.sub(r'\$\{spring\.profiles\.active(?::[^}]*)?\}', profile, raw.strip()) if profile else raw.strip()
        if not re.fullmatch(r'[\w.:-]+', item) or '.' not in item:
            issues.append('共享 Nacos Data ID 无法确定')
            continue
        resolved.append({'address':address, 'namespace':namespace, 'group':'DEFAULT_GROUP',
                         'dataId':item, 'username':username, 'password':password})
    return resolved, issues


def sync_one(app, repo, access, output, progress=lambda *args: None, cache=None, *,
             branch='master', environments=(), source_dir='', unreachable=None):
    unreachable = set() if unreachable is None else unreachable
    progress('匹配 Maven 模块', 0, 0)
    client = Codeup(repo, access, cache=cache) if cache is not None else Codeup(repo, access)
    client.branch = branch
    client.trace = getattr(progress, 'trace', lambda *args, **kwargs: None)
    result = {'appId':str(app['id']), 'name':app['name'], 'branch':branch, 'status':'partial', 'files':[], 'warnings':[], 'notes':[], 'missingCandidates':[]}
    allowed_groups = {ENVIRONMENT_GROUPS[env] for env in environments}
    excluded_groups = set(ENVIRONMENT_GROUPS.values()) - allowed_groups if environments else set()
    matches = maven_modules(client, app['name'])
    deployable = [m for m in matches if m[1] in ('war', 'jar')]
    if deployable: matches = deployable
    if len(matches) > 1 and app.get('appType') in ('war','war8'):
        war = [m for m in matches if m[1] == 'war']
        if len(war) == 1: matches = war
    if len(matches) != 1:
        method = '模块目录名' if matches and matches[0][2].startswith('module directory') else 'finalName 或模块目录名'
        raise ValueError(method+' 匹配模块数量为 '+str(len(matches))+'，无法唯一定位')
    module, packaging, match_basis = matches[0]
    if packaging not in ('war', 'jar'): raise ValueError('匹配模块的 Maven packaging 不是 WAR/JAR：'+packaging)
    result['module'], result['packaging'], result['moduleMatchBasis'] = module, packaging, match_basis
    found = {}
    for resources, includes, excludes, filtering in resource_rules(client, module):
        relative_root = str(PurePosixPath(resources).relative_to(module))
        if mapper_directory(relative_root) or skip_resource_directory(relative_root):
            client.trace('mapper_skip' if mapper_directory(relative_root) else 'resource_skip', path=resources)
            continue
        progress('发现资源文件', 0, 0)
        if filtering:
            result['notes'].append('Maven 资源目录 '+resources+' 声明了 filtering；已保存仓库原文，未执行构建时变量替换')
        queue = [resources]
        while queue:
            path = queue.pop()
            for row in client.tree(path):
                if row['type'] == 'tree':
                    relative_dir = str(PurePosixPath(row['path']).relative_to(resources))
                    if mapper_directory(relative_dir): client.trace('mapper_skip', path=row['path'])
                    elif skip_resource_directory(relative_dir): client.trace('resource_skip', path=row['path'])
                    else: queue.append(row['path'])
                elif EXT.search(row['path']):
                    rel = str(PurePosixPath(row['path']).relative_to(resources))
                    if not mapper_path(rel) and not skip_resource_directory(str(PurePosixPath(rel).parent)) and any(ant_match(rel, pat) for pat in includes) and not any(ant_match(rel, pat) for pat in excludes):
                        found.setdefault(row['path'], rel)
            if len(queue) + len(found) > 1000: raise ValueError('资源文件超过上限')
    if not found: raise ValueError('匹配模块没有发现支持的 resources 配置文件')
    entries = []
    for index, (path, rel) in enumerate(sorted(found.items()), 1):
        progress('下载仓库配置', index-1, len(found))
        group = group_for(rel)
        if group in excluded_groups:
            continue
        saved = False
        try:
            data = client.raw(path)
            if path.lower().endswith('.xml') and mapper_content(data):
                continue
            dest = str(PurePosixPath(group, 'resources', source_dir, rel))
            put(output, dest, data)
            saved = True
            result['files'].append({'source':'repository','path':path,'file':dest})
            if re.search(r'(?:^|/)(?:application|bootstrap)(?:-[\w.-]+)?\.(?:ya?ml|properties)$',path,re.I):
                content = data.decode('utf-8')
                extensions, issues = properties_nacos_extensions(content) if path.lower().endswith('.properties') else ([], [])
                result['warnings'].extend(path+'：'+issue for issue in issues)
                if path.lower().endswith('.properties'): content = properties_as_yaml(content)
                entries.append((path,resolve_local_placeholders(content),extensions))
        except (CodeupAuthenticationError, CodeupPermissionDenied):
            raise
        except (ValueError, UnicodeError) as e:
            result['warnings'].append(('配置解析失败（原文件已保存）：' if saved else '资源文件失败：')+path+'；'+str(e))
    seen = set()
    for entry_index, (path, content, extensions) in enumerate(entries, 1):
        progress('读取 Nacos 配置声明', entry_index-1, len(entries))
        profiles = discover_profiles(content)
        filename = PurePosixPath(path).name
        named = re.match(r'^(?:application|bootstrap)-([\w.-]+)\.(?:ya?ml|properties)$', filename, re.I)
        if named: profiles = sorted(set(profiles+[named[1]]))
        if not profiles: profiles = ['']
        for profile in profiles:
            if profile in excluded_groups:
                continue
            # Spring profile documents are resolved separately; top-level Nacos
            # documents are parsed only when their own profile matches.
            spring_configs, warnings = nacos.spring_declarations(content, {'command':'java -Dspring.profiles.active='+profile} if profile else {})
            for warning in warnings:
                target = result['notes'] if warning.startswith('Spring Nacos Data ID 根据声明和 profile ') else result['warnings']
                target.append(path+'：'+warning)
            configs = list(spring_configs)
            explicit = {tuple(c[k] for k in ('address','namespace','group','dataId')) for c in extensions}
            configs.extend(extensions)
            for doc in nacos.documents(content):
                try: fields = nacos.spring_scalars(doc)
                except ValueError: continue
                selected = fields.get('spring.profiles') or fields.get('spring.config.activate.on-profile')
                if selected and selected != profile: continue
                direct = nacos.declaration(doc)
                business, issues = nacos.business_declarations(doc)
                declared = ([direct] if direct else [])+business
                shared, shared_issues = shared_dataids(fields, profile)
                declared.extend(shared)
                result['warnings'].extend(path+'：'+issue for issue in shared_issues)
                extensions, extension_issues = nacos.spring_extension_configs(doc, profile, fields)
                declared.extend(extensions)
                result['warnings'].extend(path+'：'+issue for issue in extension_issues)
                explicit_data_id = fields.get('spring.cloud.nacos.config.data-id') or fields.get('spring.cloud.nacos.config.dataId')
                if explicit_data_id and (not selected or selected == profile):
                    data_id = re.sub(r'\$\{spring\.profiles\.active(?::[^}]*)?\}', profile, explicit_data_id)
                    if (spring_configs and profile and data_id and '${' not in data_id and
                            re.fullmatch(r'[\w.:-]+', data_id)):
                        declared.append({**spring_configs[0], 'dataId':data_id})
                    else:
                        result['warnings'].append(path+'：显式 Spring Nacos Data ID 或连接信息无法确定')
                configs.extend(declared)
                explicit.update(tuple(c[k] for k in ('address','namespace','group','dataId')) for c in declared)
                result['warnings'].extend(path+'：'+x for x in issues)
            generated = {tuple(c[k] for k in ('address','namespace','group','dataId')) for c in spring_configs}
            missing_404 = []
            for config in configs:
                coordinate = tuple(config[k] for k in ('address','namespace','group','dataId'))
                inferred = coordinate in generated and coordinate not in explicit
                identity = coordinate+(profile,)
                if identity in seen:
                    continue
                seen.add(identity)
                if len(seen) > 100: result['warnings'].append('Nacos 候选超过上限'); break
                started = time.monotonic()
                target = {'path':path, 'profile':profile, 'server':config['address'],
                          'namespace':config['namespace'], 'group':config['group'], 'dataId':config['dataId'],
                          'module':result.get('module','')}
                if config['address'] in unreachable:
                    client.trace('nacos_error', **target, errorKind='Nacos 服务器不可达', elapsedMs=0)
                    result['warnings'].append('Nacos '+profile+' / '+config['dataId']+
                                              '：服务器 '+config['address']+' 此前连接超时，本次跳过')
                    continue
                try:
                    progress('下载 Nacos 配置', len(seen)-1, 0)
                    client.trace('nacos_start', **target)
                    data = nacos.fetch(config)
                    client.trace('nacos_done', **{**target, 'group':config['group']},
                                 elapsedMs=int((time.monotonic()-started)*1000))
                    group = profile if profile in GROUPS[:4] else 'other'
                    key = hashlib.sha256('\0'.join(config[k] for k in ('address','namespace','group','dataId')).encode()).hexdigest()[:16]
                    basename = re.sub(r'[^\w.\-]', '_', config['dataId'])[:120] or 'config'
                    dest = str(PurePosixPath(group, 'nacos', source_dir, profile or 'unidentified', key+'-'+basename))
                    put(output, dest, data)
                    result['files'].append({'source':'nacos','declaration':path,'profile':profile,'namespace':config['namespace'],'group':config['group'],'dataId':config['dataId'],'file':dest})
                except (ValueError, OSError) as e:
                    if str(e) == 'Nacos 连接超时':
                        unreachable.add(config['address'])
                    client.trace('nacos_error', **{**target, 'group':config.get('group','')},
                                 errorKind=log_error_kind(e), elapsedMs=int((time.monotonic()-started)*1000))
                    if str(e) == 'Nacos 配置读取失败（HTTP 404）':
                        # HTTP 404 means the Data ID does not exist on that Nacos
                        # server; absence is not a collection fault and must not
                        # mark the result partial. Each miss stays in the trace
                        # log; at most one note per profile lists the Data IDs.
                        missing_404.append(config['dataId'])
                        result['missingCandidates'].append({'declaration':path,'profile':profile,
                                                            'dataId':config['dataId'],'reason':'HTTP 404',
                                                            'declared':not inferred})
                    else:
                        result['warnings'].append('Nacos '+profile+' / '+config['dataId']+'：'+str(e))
            if missing_404:
                shown = '、'.join(missing_404[:5])+(' 等' if len(missing_404) > 5 else '')
                result['notes'].append('Nacos '+profile+'：'+shown+' 未找到配置（HTTP 404），该配置在此 Nacos 上不存在，已跳过')
    if not result['files']: raise ValueError('未能下载配置文件')
    result['status'] = 'partial' if result['warnings'] else 'ready'
    return result


def sync_application(app, repositories, access, output, progress, cache, unreachable=None):
    unreachable = set() if unreachable is None else unreachable
    progress('检查部署分支', 0, 0)
    sources, warnings = configuration_sources(app)
    if not sources:
        raise ValueError('；'.join(warnings))
    results, provenance = [], {}
    for (url, branch), environments in sources.items():
        if not url: raise ValueError('当前 DevOps 快照未提供应用仓库地址')
        candidates = repositories.get(url, [])
        if len(candidates) != 1: raise ValueError('当前快照中仓库匹配数量为 '+str(len(candidates)))
        repo = candidates[0]
        source_dir = hashlib.sha256((url+'\0'+branch).encode()).hexdigest()[:16] if len(sources) > 1 else ''
        try:
            result = sync_one(app, repo, access, output, progress, cache, branch=branch,
                              environments=environments, source_dir=source_dir, unreachable=unreachable)
        except (CodeupAuthenticationError, CodeupPermissionDenied):
            raise
        except ValueError as exc:
            if not environments:
                raise
            raise ValueError(f'{"/".join(environments)} 分支 {branch}：{exc}') from None
        for environment, basis in environments.items():
            provenance[environment] = {'repository':url, 'branch':branch, 'basis':basis, 'module':result['module'],
                                       'moduleMatchBasis':result['moduleMatchBasis']}
        for entry in result.get('files', []):
            if environments:
                entry.update(branch=branch, environments=list(environments))
        results.append(result)

    combined = dict(results[0])
    if provenance:
        combined['environmentSources'] = provenance
    if len(results) > 1:
        for key in ('branch', 'module', 'packaging', 'moduleMatchBasis'):
            combined.pop(key, None)
    for key in ('files', 'warnings', 'notes', 'missingCandidates'):
        combined[key] = [entry for result in results for entry in result.get(key, [])]
    combined['warnings'] = warnings + combined['warnings']
    combined['status'] = 'partial' if combined['warnings'] or any(r['status'] == 'partial' for r in results) else 'ready'
    return combined


def run(data, store, version, apps, repos, access, update, activity=lambda *args: None, previous_results=None, app_ids=None, scope_ids=None, excluded_ids=None):
    base = data/'application-config'; base.mkdir(mode=0o700, parents=True, exist_ok=True)
    catalog_ids = set(catalog_app_ids(store))
    ids = sorted(catalog_ids, key=lambda x: int(x) if x.isdigit() else -1)
    if scope_ids is not None:
        if not isinstance(scope_ids, list) or any(not isinstance(x, str) or not re.fullmatch(r'\d+', x) for x in scope_ids) or len(set(scope_ids)) != len(scope_ids):
            raise ValueError('重试范围无效')
        ids = scope_ids
    if app_ids is not None:
        if len(app_ids) != 1 or app_ids[0] not in ids: raise ValueError('应用不在当前部署目录中')
        ids = list(app_ids)
    by_id = {str(a.get('id')):a for a in apps}
    by_url = {}
    for repo in repos:
        url = repository_url(repo.get('url'))
        by_url.setdefault(url, []).append(repo)
    counts = {'total':len(ids),'completed':0,'ready':0,'partial':0,'failed':0,'skipped':0}
    cache = RepositoryCache()
    # Nacos addresses that timed out earlier in this job; later candidates skip
    # them instead of waiting out another 5s timeout per Data ID.
    unreachable = set()
    previous_results = previous_results or []
    excluded = set(excluded_ids or [])
    completed_ids = set()
    for previous in previous_results:
        app_id, status = previous.get('appId'), previous.get('status')
        if app_id not in ids or app_id in completed_ids or status not in ('ready','partial','failed','skipped'):
            raise ValueError('无法验证续传任务的已完成应用')
        completed_ids.add(app_id)
        counts[status] += 1
        counts['completed'] += 1
    for app_id in ids:
        if app_id in completed_ids: continue
        app = by_id.get(app_id); stage = None
        def progress(phase, completed=0, total=0):
            activity({'appId':app_id, 'name':app.get('name','') if app else '',
                      'phase':phase, 'completed':completed, 'total':total})
        def trace(event, **details):
            callback = getattr(activity, 'trace', None)
            if callback: callback(event, appId=app_id, name=app.get('name','') if app else '', **details)
        progress.trace = trace
        progress('准备应用')
        try:
            if app_id in excluded:
                counts['skipped'] += 1
                result = {'appId':app_id, 'name':app.get('name','') if app else '', 'status':'skipped',
                          'reason':'用户标记为不用同步', 'skipReason':'USER_EXCLUDED', 'snapshotVersion':version}
                counts['completed'] += 1
                update(dict(counts), result)
                continue
            if app_id not in catalog_ids: raise ValueError('应用不在当前部署目录中，无法同步')
            if not app: raise ValueError('当前快照中没有此应用')
            if not app.get('appType'): raise ValueError('应用类型未知，无法判断是否应跳过')
            if app.get('appType', '').lower() not in MAVEN_TYPES:
                counts['skipped'] += 1
                result = {'appId':app_id, 'name':app.get('name',''), 'status':'skipped',
                          'reason':'非 WAR/JAR 应用类型：'+str(app.get('appType') or '未知'), 'snapshotVersion':version}
                counts['completed'] += 1
                update(dict(counts), result)
                continue
            name = folder_name(app.get('name',''), app_id)
            target = base/name; backup = base/('.previous-'+name)
            if backup.exists() and not target.exists(): os.replace(backup, target)
            (base/name).mkdir(mode=0o700, exist_ok=True)
            for group in GROUPS: (base/name/group).mkdir(mode=0o700,exist_ok=True)
            stage = Path(tempfile.mkdtemp(prefix='.sync-', dir=base))
            for group in GROUPS: (stage/group).mkdir(mode=0o700)
            result = sync_application(app, by_url, access, stage, progress, cache, unreachable=unreachable)
            result['snapshotVersion'] = version
            put(stage, 'other/manifest.json', json.dumps(result,ensure_ascii=False,indent=2).encode())
            # Replace only after a bounded per-app snapshot has completed. A backup
            # survives interrupted swaps and is never treated as current output.
            if backup.exists(): shutil.rmtree(backup)
            os.replace(target,backup)
            try: os.replace(stage,target); stage=None
            except Exception: os.replace(backup,target); raise
            shutil.rmtree(backup)
            counts[result['status']] += 1
        except CodeupAuthenticationError:
            raise
        except CodeupPermissionDenied as e:
            counts['skipped'] += 1
            result = {'appId':app_id, 'name':app.get('name','') if app else '', 'status':'skipped',
                      'reason':str(e), 'skipReason':'REPOSITORY_FORBIDDEN', 'snapshotVersion':version}
        except Exception as e:
            counts['failed'] += 1
            result = {'appId':app_id, 'name':app.get('name','') if app else '', 'status':'failed', 'error':str(e)[:300], 'snapshotVersion':version}
        finally:
            if stage: shutil.rmtree(stage,ignore_errors=True)
        counts['completed'] += 1
        update(dict(counts), result)
    return counts
