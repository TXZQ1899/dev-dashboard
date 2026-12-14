"""Export selected saved application configuration and extract explicit declarations."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from urllib.parse import urlsplit, urlunsplit

sys.path.insert(0, '/app/runtime')
from application_config.endpoints import parse_config


def classify(key, kind):
    key = key.lower()
    if 'dubbo' in key and any(part in key for part in ('registry', 'registries', 'register')): return 'Dubbo 注册中心'
    if 'xxl' in key and 'admin' in key: return 'XXL-Job 调度中心'
    if 'zookeeper' in key or 'zookeeper' in kind.lower(): return 'ZooKeeper'
    if 'eureka' in key: return 'Eureka 注册中心'
    if 'nacos' in key: return 'Nacos'
    if 'consul' in key: return 'Consul'
    if 'spring.cloud.config' in key: return '配置中心'
    return kind


def clean_url(value):
    try:
        parsed = urlsplit(value)
        if parsed.scheme.lower() not in ('http','https') or not parsed.netloc: return None
        host = parsed.hostname or ''
        if not host: return None
        display = '['+host+']' if ':' in host and not host.startswith('[') else host
        if parsed.port is not None: display += ':'+str(parsed.port)
        return urlunsplit((parsed.scheme.lower(),display,parsed.path,'',''))
    except ValueError: return None


def select_file(rel, environment, profiles):
    parts=Path(rel).parts
    if len(parts)<2 or parts[0] not in ('prod','test','uat','dev','other'): return False
    selected={'PRODUCT':'prod','TEST':'test','SIMULATION':None}[environment]
    groups={'other'}
    if selected: groups.add(selected)
    # Only use the legacy uat folder when the running process explicitly
    # names that profile; SIMULATION alone does not establish equivalence.
    if environment=='SIMULATION' and 'uat' in profiles: groups.add('uat')
    if parts[0] not in groups: return False
    filename=parts[-1].lower()
    m=re.match(r'^(?:application|bootstrap)-([a-z0-9_.-]+)\.(?:ya?ml|properties|xml)$',filename)
    if parts[0]=='other' and m and m.group(1) not in profiles: return False
    return True


def dubbo_declarations(text, file):
    text = re.sub(r'<!--.*?-->', lambda m: '\n' * m[0].count('\n'), text, flags=re.S)
    roles = {'service':'PROVIDER', 'provider':'PROVIDER', 'reference':'CONSUMER', 'consumer':'CONSUMER'}
    for tag in re.finditer(r'<dubbo:(service|reference|provider|consumer|registry)\b([^<>]*)>', text, re.I):
        kind = tag[1].lower()
        attrs = {m[1].lower(): m[3] for m in re.finditer(r'\b([\w-]+)\s*=\s*(["\'])(.*?)\2', tag[2], re.S)}
        line = text.count('\n', 0, tag.start()) + 1
        if kind == 'registry':
            yield {'file':file, 'line':line, 'role':'REGISTRY', 'address':attrs.get('address', ''),
                   'protocol':attrs.get('protocol', '')}
        else:
            name = attrs.get('name') or attrs.get('id') or attrs.get('interface') or ''
            yield {'file':file, 'line':line, 'role':roles[kind], 'name':name}

    parents = []
    for line, raw in enumerate(text.splitlines(), 1):
        stripped = raw.lstrip()
        prop = re.match(r'([\w.-]+)\s*([:=])\s*([^#]*)', stripped)
        if not prop:
            continue
        indent = len(raw) - len(stripped)
        while parents and parents[-1][0] >= indent:
            parents.pop()
        key = '.'.join([parent for _, parent in parents] + [prop[1]]).lower()
        value = prop[3].strip().strip('"\'')
        if prop[2] == ':' and not value:
            parents.append((indent, prop[1]))
        parts = key.split('.')
        if len(parts) < 2 or parts[0] != 'dubbo':
            continue
        if parts[1] in ('registry', 'registries'):
            yield {'file':file, 'line':line, 'role':'REGISTRY'}
        elif parts[1] in ('provider', 'consumer'):
            name = value if parts[-1] in ('name', 'id', 'interface') else ''
            yield {'file':file, 'line':line, 'role':roles[parts[1]], 'name':name}


XXL_EXECUTOR_PROPERTIES = {'appname', 'port'}


def xxl_declarations(text, file):
    """Yield explicit XXL-Job binding declarations from properties/YAML and executor beans."""
    text = re.sub(r'<!--.*?-->', lambda m: '\n' * m[0].count('\n'), text, flags=re.S)

    def clean(value):
        value = ' '.join(str(value).split())
        return value[:300] if re.fullmatch(r'[\w.$:/,{}[\]-]{1,300}', value) else ''

    for bean in re.finditer(r'<bean\b[^>]*class="[^"]*XxlJob(?:Spring)?Executor[^"]*"[^>]*>(.*?)</bean>', text, re.S | re.I):
        line = text.count('\n', 0, bean.start()) + 1
        for prop in re.finditer(r'<property\b([^<>]*)>', bean[1], re.I):
            attrs = {m[1].lower(): m[3] for m in re.finditer(r'\b([\w-]+)\s*=\s*(["\'])(.*?)\2', prop[1], re.S)}
            name = attrs.get('name', '').lower()
            value = clean(attrs.get('value', ''))
            if not value:
                continue
            if name == 'adminaddresses':
                yield {'file':file, 'line':line, 'role':'ADMIN', 'name':'adminAddresses', 'value':value}
            elif name in XXL_EXECUTOR_PROPERTIES:
                yield {'file':file, 'line':line, 'role':'EXECUTOR', 'name':name, 'value':value}

    parents = []
    for line, raw in enumerate(text.splitlines(), 1):
        stripped = raw.lstrip()
        prop = re.match(r'([\w.-]+)\s*([:=])\s*([^#]*)', stripped)
        if not prop:
            continue
        indent = len(raw) - len(stripped)
        while parents and parents[-1][0] >= indent:
            parents.pop()
        key = '.'.join([parent for _, parent in parents] + [prop[1]]).lower()
        value = prop[3].strip().strip('"\'')
        if prop[2] == ':' and not value:
            parents.append((indent, prop[1]))
        if not key.startswith('xxl.job.'):
            continue
        tail = key[len('xxl.job.'):]
        value = clean(value)
        if not value:
            continue
        if tail == 'admin.addresses':
            yield {'file':file, 'line':line, 'role':'ADMIN', 'name':'adminAddresses', 'value':value}
        elif tail == 'executor.appname':
            yield {'file':file, 'line':line, 'role':'EXECUTOR', 'name':'appname', 'value':value}
        elif tail == 'executor.port':
            yield {'file':file, 'line':line, 'role':'EXECUTOR', 'name':'port', 'value':value}


def scan(data, app_id, environment, profiles):
    files=[]; components=[]; urls=[]; evidence=[]; warnings=[]; xxl_evidence=[]
    result = {'appId': app_id, 'name': '', 'snapshotVersion': '', 'files': files,
              'components': components, 'urls': urls, 'dubboEvidence': evidence,
              'xxlJobEvidence': xxl_evidence, 'warnings': warnings, 'profiles': sorted(profiles)}
    root = data/'application-config'
    try:
        folders = [p for p in root.iterdir() if not p.name.startswith('.') and
                   p.name.endswith('-'+app_id) and not p.is_symlink() and p.is_dir()]
    except FileNotFoundError:
        folders = []
    if not folders:
        warnings.append('未找到应用配置快照，请先同步应用配置')
        return result
    if len(folders) != 1:
        warnings.append('应用配置目录无法唯一定位')
        return result
    folder = folders[0]
    manifest_path = folder/'other'/'manifest.json'
    if not manifest_path.resolve().is_relative_to(folder.resolve()):
        warnings.append('应用配置快照清单路径无效')
        return result
    try:
        manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
    except FileNotFoundError:
        warnings.append('应用配置目录缺少快照清单，请检查应用配置同步结果')
        return result
    except ValueError:
        warnings.append('应用配置快照清单无法解析')
        return result
    if not isinstance(manifest, dict) or str(manifest.get('appId')) != app_id:
        warnings.append('应用配置快照身份无法确认')
        return result
    manifest_files = manifest.get('files')
    if not isinstance(manifest_files, list):
        warnings.append('应用配置快照文件清单无效')
        return result
    result.update(name=manifest.get('name', ''), snapshotVersion=manifest.get('snapshotVersion', ''))
    scoped = isinstance(manifest.get('environmentSources'), dict)
    if scoped and environment not in manifest['environmentSources']:
        warnings.append('配置快照中没有对应环境的分支文件：'+environment)
        return result
    entries = {e['file']: e for e in manifest_files if isinstance(e, dict) and isinstance(e.get('file'), str)}
    seen_bytes=0
    for current, dirs, names in os.walk(folder,followlinks=False):
        dirs[:]=[d for d in dirs if not (Path(current)/d).is_symlink()]
        for name in sorted(names):
            path=Path(current)/name
            if path==manifest_path or path.is_symlink() or not path.is_file(): continue
            rel=path.relative_to(folder).as_posix()
            if not select_file(rel,environment,profiles):continue
            item=entries.get(rel,{})
            if scoped and environment not in (item.get('environments') or []):continue
            if not path.resolve().is_relative_to(folder.resolve()): warnings.append('跳过越界路径');continue
            try: raw=path.read_bytes()
            except OSError: warnings.append('读取配置失败：'+rel);continue
            seen_bytes+=len(raw)
            if len(raw)>2*1024*1024 or seen_bytes>32*1024*1024: warnings.append('配置超过读取上限：'+rel);continue
            info={'file':rel,'sourcePath':item.get('path') or item.get('dataId') or rel,'source':item.get('source','unknown'),'group':Path(rel).parts[0], 'sha256':hashlib.sha256(raw).hexdigest(),'size':len(raw)}
            files.append(info)
            text=raw.decode('utf-8','replace')
            lines = text.splitlines()
            endpoints=parse_config(text,info['sourcePath'])
            if len(endpoints)>=200:warnings.append('端点条目达到限制：'+rel)
            for e in endpoints:
                e['kind']=classify(e.get('key',''),e.get('kind','未知服务'))
                line_text = lines[e['line']-1]
                if e['kind']=='Dubbo 注册中心':
                    scheme = re.search(r'\b([a-z][\w+.-]*)://', line_text, re.I)
                    e['registryProtocol'] = scheme.group(1).lower() if scheme else 'UNKNOWN'
                literal = re.search(re.escape(str(e.get('host','')))+r'\s*:\s*'+re.escape(str(e.get('port','')))+r'(?!\d)', line_text, re.I)
                e.update(source=info['source'], group=info['group'], confidence='EXACT' if literal else 'INFERRED', scope='配置声明；类型按配置键推断，生效状态未核实')
                components.append(e)
            for declaration in dubbo_declarations(text, info['sourcePath']):
                address = declaration.pop('address', '')
                protocol = declaration.pop('protocol', '').lower()
                name = declaration.get('name', '')
                if name and not re.fullmatch(r'[\w.$:/-]{1,200}', name):
                    declaration['name'] = ''
                evidence.append(declaration)
                if not address or '${' in address:
                    continue
                scheme, separator, authorities = address.partition('://')
                if separator:
                    protocol = scheme.lower()
                else:
                    authorities = address
                if not re.fullmatch(r'[a-z][\w+.-]*', protocol):
                    protocol = 'UNKNOWN'
                for authority in re.split(r'[/?#]', authorities, maxsplit=1)[0].split(','):
                    try:
                        target = urlsplit('//'+authority.strip())
                        if not target.hostname or not target.port or not re.fullmatch(r'[\w.:%-]+', target.hostname):
                            continue
                        row = {'kind':'Dubbo 注册中心','host':target.hostname,'port':target.port,'protocol':'tcp',
                               'file':info['sourcePath'],'key':'dubbo:registry.address','line':declaration['line'],
                               'source':info['source'],'group':info['group'],'confidence':'EXACT',
                               'scope':'配置声明；生效状态未核实','registryProtocol':protocol}
                        if not any(all(e.get(k)==row[k] for k in ('kind','host','port','file','line')) for e in components):
                            components.append(row)
                    except ValueError:
                        warnings.append('Dubbo 注册中心地址格式无法解析：'+info['sourcePath']+':'+str(declaration['line']))
            for declaration in xxl_declarations(text, info['sourcePath']):
                if declaration not in xxl_evidence:
                    xxl_evidence.append(declaration)
            for lineno,line in enumerate(lines,1):
                if line.lstrip().startswith(('#','!','<!--')): continue
                if '${' in line and re.search(r'registry|register|nacos|eureka|zookeeper|redis|rabbit|kafka|rocketmq|datasource|jdbc',line,re.I) and not re.search(r'password|passwd|secret|token|username',line,re.I):
                    key=re.split(r'[:=]',line.strip(),maxsplit=1)[0][:160]
                    components.append({'kind':classify(key,'未知服务'),'host':'未解析变量','port':'','protocol':'','file':info['sourcePath'],'key':key,'line':lineno,'source':info['source'],'group':info['group'],'confidence':'UNKNOWN','scope':'配置含变量，端点未解析'})
                for match in re.finditer(r'https?://[^\s\"\'<>]+',line,re.I):
                    clean=clean_url(match.group(0).rstrip(';,)]}'))
                    if clean:urls.append({'url':clean,'file':info['sourcePath'],'line':lineno,'source':info['source'],'scope':'已下载配置，生效状态未核实'})
    return result


if __name__=='__main__':
    try:
        config=scan(Path(os.environ.get('ENVSCOPE_DATA','/data')),sys.argv[1],sys.argv[2],set(json.loads(base64.b64decode(sys.argv[3]))))
        print(json.dumps(config,ensure_ascii=False))
    except Exception as exc:
        print('应用配置导出失败：'+type(exc).__name__,file=sys.stderr);sys.exit(1)
