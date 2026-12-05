#!/usr/bin/python3
"""Read Maven configuration from a named Codeup revision without running project code."""
import base64
import binascii
import fcntl
import json
import os
import posixpath
import re
import shlex
import stat
import subprocess
import sys
import tempfile
from pathlib import Path
from xml.etree import ElementTree as ET

KNOWN_HOSTS = '/var/lib/jenkins/.ssh/known_hosts.codeup'
CATALOG = Path('/etc/jenkins/jdk21-jar-apps.conf')
TEST_CATALOG = Path('/etc/jenkins/jdk21-jar-test-apps.conf')
MAVEN_CACHE = Path('/var/lib/jenkins/.m2/repository')
POM_LIMIT = 262144
MAX_MODELS = 128
NAMESPACE = '{http://maven.apache.org/POM/4.0.0}'
EXPR = re.compile(r'\$\{([A-Za-z0-9_.-]+)\}')
COMPILER = 'maven-compiler-plugin'


class Unconfirmed(ValueError):
    pass


def checked(condition, reason):
    if not condition:
        raise Unconfirmed(reason)


def coordinates(source):
    repo = re.fullmatch(r'(?:https://codeup\.aliyun\.com/|ssh://git@codeup\.aliyun\.com(?::22)?/|git@codeup\.aliyun\.com:)([A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+){1,16}\.git)', source.get('url',''))
    checked(repo is not None and all(part not in ('.','..') for part in repo.group(1).split('/')), 'Unsupported Git URL')
    ref=source.get('ref') or 'HEAD'
    if ref!='HEAD' and not ref.startswith('refs/'):
        ref='refs/heads/'+ref
    checked(ref=='HEAD' or (len(ref)<=220 and re.fullmatch(r'refs/(?:heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]*',ref)
            and '..' not in ref and '//' not in ref and not ref.endswith(('/', '.', '.lock'))), 'Invalid Git ref')
    return repo.group(1),ref,pom_path('',source.get('pom') or 'pom.xml')


def pom_path(base,relative):
    checked(len(relative)<=340 and re.fullmatch(r'[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*',relative), 'Invalid Maven project path')
    path=posixpath.normpath(posixpath.join(base,relative))
    checked(path not in ('.','..') and not path.startswith('../'),'POM path leaves repository')
    return path


def field(node,name):
    item=node.find(name)
    if item is None:
        return None
    return (item.text or '').strip()


def interpolate(value,props):
    if value is None:
        return None
    for _ in range(24):
        new=EXPR.sub(lambda f:props.get(f.group(1),f.group(0)), value)
        if new==value:
            break
        value=new
    if '${' in value:
        raise Unconfirmed('Maven version property could not be resolved')
    return value


def java(value,props):
    number=interpolate(value,props)
    valid=re.fullmatch(r'(?:1\.)?([0-9]+)',number or '')
    checked(valid is not None,'No definitive compiler version')
    return int(valid.group(1))


def settings(node):
    result={}
    for at in ('build/pluginManagement/plugins/plugin','build/plugins/plugin'):
        for plugin in node.findall(at):
            if field(plugin,'artifactId') != COMPILER or field(plugin,'groupId') not in (None,'org.apache.maven.plugins'):
                continue
            config=plugin.find('configuration')
            if config is not None:
                for key in ('release','source','target'):
                    value=field(config,key)
                    if value:
                        result[key]=value
            for run in plugin.findall('executions/execution'):
                config=run.find('configuration')
                checked(config is None or not any(field(config,k) for k in ('release','source','target')),
                        'Maven execution selects a separate compiler version')
    return result


def properties(node):
    result={}
    props=node.find('properties')
    if props is not None:
        result.update({child.tag:(child.text or '').strip() for child in props})
    return result


def profiles(node, props, compiler):
    for profile in node.findall('profiles/profile'):
        overrides=properties(profile)
        parsed=settings(profile)
        changed=any(key in overrides and overrides[key]!=props.get(key)
                    for key in ('java.version','jdk.version','maven.compiler.release','maven.compiler.source','maven.compiler.target'))
        if changed or any(compiler.get(key)!=value for key,value in parsed.items()):
            raise Unconfirmed('Maven profile changes Java version')


def project(raw):
    checked(raw and len(raw)<=POM_LIMIT and not re.search(br'<!\s*(?:DOCTYPE|ENTITY)',raw,re.I), 'Invalid or oversized POM')
    root=ET.fromstring(raw)
    for node in root.iter():
        if node.tag.startswith(NAMESPACE):
            node.tag=node.tag[len(NAMESPACE):]
    checked(root.tag=='project','Not a Maven POM')
    return root


def module_poms(root,path):
    for module in root.findall('modules/module'):
        child=pom_path(posixpath.dirname(path),(module.text or '').strip())
        yield child if child.endswith('.xml') else child+'/pom.xml'


def package_types(read,pom):
    types={field(model,'packaging') or 'jar' for _,model in modules(read,pom)}-{'pom'}
    checked(types and all(re.fullmatch('[a-zA-Z0-9_-]+', kind) for kind in types),'Unknown Maven package type')
    return types


def modules(read,pom):
    pending=[pom]
    seen=set()
    while pending:
        path=pending.pop()
        if path in seen:
            continue
        checked(len(seen)<MAX_MODELS,'Maven packaging model limit')
        seen.add(path)
        root=project(read(path))
        checked(not root.findall('profiles/profile/modules/module'),'Maven profiles change the module set')
        yield path,root
        pending.extend(module_poms(root,path))


class Maven:
    def __init__(self, read, external):
        self.read=read
        self.external=external
        self.models={}
        self.visits=0

    def model(self,path, stack=()):
        checked(path not in stack and len(stack)<24, 'Maven parent loop')
        if path in self.models:
            return self.models[path]
        checked(len(self.models)<MAX_MODELS, 'Maven model limit')
        raw=self.external(path) if isinstance(path,tuple) else self.read(path)
        root=project(raw)
        parent=root.find('parent')
        props,compiler={},{}
        if parent is not None:
            expected=tuple(field(parent,key) for key in ('groupId','artifactId','version'))
            relative=field(parent,'relativePath')
            if relative is None:
                relative='../pom.xml'
            own=None
            if relative and isinstance(path,str):
                local=posixpath.normpath(posixpath.join(posixpath.dirname(path),relative))
                inherited=self.read(local) if local!='..' and not local.startswith(('../','/')) else None
                if inherited:
                    local_model=self.model(local,stack+(path,))
                    if all(x==y or (x=='${revision}' and y==local_model[0].get('revision'))
                           for x,y in zip(expected,local_model[2])):
                        own=local_model
            if own is None and self.external(expected):
                own=self.model(expected,stack+(path,))
                checked(own[2]==expected,'Cached Maven parent coordinates do not match')
            if own is not None:
                props,compiler=dict(own[0]),dict(own[1])
        props.update(properties(root))
        compiler.update(settings(root))
        profiles(root,props,compiler)
        identity=tuple(field(root,key) or (field(parent,key) if parent is not None else None)
                       for key in ('groupId','artifactId','version'))
        self.models[path]=(props,compiler,identity,root)
        return self.models[path]

    def versions(self,path, stack=()):
        self.visits+=1
        checked(path not in stack and len(stack)<24 and self.visits<=MAX_MODELS,'Maven module graph limit')
        props,compiler,_,root=self.model(path)
        modules=list(module_poms(root,path))
        checked(len(modules)<=MAX_MODELS,'Too many Maven modules')
        versions=[]
        if field(root,'packaging')!='pom' or not modules:
            release=compiler.get('release') or props.get('maven.compiler.release')
            source=compiler.get('source') or props.get('maven.compiler.source')
            target=compiler.get('target') or props.get('maven.compiler.target')
            if release:
                versions.append(java(release,props))
            elif source or target:
                declared=props.get('java.version') or props.get('jdk.version')
                versions.extend([java(source or declared,props),java(target or declared,props)])
            else:
                versions.append(java(props.get('java.version') or props.get('jdk.version'),props))
        for child in modules:
            versions.extend(self.versions(child,stack+(path,)))
        return versions


def catalog(path=None,optional=False):
    path=CATALOG if path is None else path
    try:
        info=path.lstat()
    except FileNotFoundError:
        if optional:
            return []
        raise
    checked(stat.S_ISREG(info.st_mode) and not info.st_mode&0o022,'Unsafe Git identity catalog')
    entries=[tuple(line.split('|')) for line in path.read_text().splitlines() if line.strip() and not line.startswith('#')]
    checked((optional or entries) and all(len(item)==7 for item in entries),'Invalid existing Git identity catalog')
    return entries


def exact_registrations(entries,app_id,repo,ref):
    return {row for row in entries if (row[0],row[2],row[3])==(str(app_id),repo,ref)}


def profile_for_test(entries,app_id,repo,ref):
    if not ref.startswith('refs/heads/'):
        return None
    profiles={(row[0],row[1],row[2],ref,row[4],row[5],row[6])
              for row in entries if (row[0],row[2])==(str(app_id),repo)}
    return next(iter(profiles)) if len(profiles)==1 else None


def valid_archive(archive,directory,pom):
    path=r'[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*'
    return (re.fullmatch(path+r'\.jar',archive) and re.fullmatch(path,directory)
            and not any(part in ('.','..') for part in (archive+'/'+directory).split('/'))
            and Path(pom).parent in Path(archive).parents)


def matches_maven_artifact(read,maven,pom,archive):
    output=Path(archive)
    if output.parent.name!='target':
        return False
    module=(output.parent.parent/'pom.xml').as_posix()
    if module not in {path for path,_ in modules(read,pom)} or (
            pom!='pom.xml' and module not in {path for path,_ in modules(read,'pom.xml')}):
        return False
    props,_,identity,root=maven.model(module)
    if (field(root,'packaging') or 'jar')!='jar':
        return False
    props=dict(props,**{'project.artifactId':identity[1] or '', 'project.version':identity[2] or ''})
    filename=interpolate(field(root,'build/finalName') or '${project.artifactId}-${project.version}',props)
    if filename+'.jar'!=output.name or field(root,'build/directory') not in (None,'target','${project.basedir}/target'):
        return False
    if root.findall('profiles/profile/build/finalName') or root.findall('profiles/profile/build/directory'):
        return False
    plugins=[plugin for plugin in root.findall('build/plugins/plugin')
             if field(plugin,'artifactId')=='spring-boot-maven-plugin'
             and field(plugin,'groupId')=='org.springframework.boot']
    if len(plugins)!=1:
        return False
    plugin=plugins[0]
    outputs=[plugin.find('configuration')]+plugin.findall('executions/execution/configuration')
    return all(node is None or not any(field(node,key) for key in ('classifier','outputDirectory','skip'))
               for node in outputs)


def ssh_key(repo, entries):
    matching={item[6] for item in entries if item[2]==repo}
    keys=matching or {item[6] for item in entries}
    checked(len(keys)==1,'No unambiguous existing Git identity')
    key,=keys
    checked(re.fullmatch(r'/var/lib/jenkins/\.ssh/[A-Za-z0-9_.-]+',key) and os.access(key,os.R_OK),'Git identity unavailable')
    return key


def cached_parent(coordinate):
    group,artifact,version=coordinate
    if not all(isinstance(part,str) and len(part)<=180 for part in coordinate):
        return None
    if not re.fullmatch(r'[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*',group):
        return None
    if not all(re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]*',part) for part in (artifact,version)):
        return None
    path=MAVEN_CACHE.joinpath(*group.split('.'),artifact,version,artifact+'-'+version+'.pom')
    if not path.is_file() or not str(path.resolve()).startswith(str(MAVEN_CACHE)+'/'):
        return None
    with path.open('rb') as handle:
        return handle.read(POM_LIMIT+1)


def verify(source):
    repo,ref,pom=coordinates(source)
    entries=catalog()
    key=ssh_key(repo,entries)
    test=source.get('testCatalog') is True
    prepare=test and source.get('prepareTestRegistration') is True
    known=entries+catalog(TEST_CATALOG,optional=True) if test else entries
    matching=exact_registrations(known,source.get('appId'),repo,ref)
    profile=None if matching or not prepare else profile_for_test(entries,source.get('appId'),repo,ref)
    env=dict(os.environ, GIT_CONFIG_NOSYSTEM='1', GIT_TERMINAL_PROMPT='0', LC_ALL='C')
    env['GIT_SSH_COMMAND']=' '.join(shlex.quote(arg) for arg in ('ssh','-F','/dev/null','-o','BatchMode=yes',
                            '-o','ConnectTimeout=6','-o','IdentitiesOnly=yes','-o','StrictHostKeyChecking=yes',
                            '-o','CheckHostIP=no','-o','UserKnownHostsFile='+KNOWN_HOSTS,
                            '-o','GlobalKnownHostsFile=/dev/null','-i',key))
    # Git 1.8 uses GIT_SSH, so give it a fixed wrapper instead of falling back to ambient keys.
    with tempfile.TemporaryDirectory(prefix='theone-pom-validation-') as tmp:
        wrapper=Path(tmp)/'ssh'
        wrapper.write_text('#!/bin/sh\nexec '+env['GIT_SSH_COMMAND']+' "$@"\n')
        wrapper.chmod(0o700)
        env['GIT_SSH']=str(wrapper)
        env.pop('GIT_SSH_COMMAND')
        # Suppress user-global credential helpers, hooks, and Git URL rewrites.
        env['HOME']=tmp
        env['XDG_CONFIG_HOME']=tmp
        def git(*args, **kwargs):
            return subprocess.check_output(['/usr/bin/git']+list(args),cwd=tmp,env=env,
                    stderr=subprocess.DEVNULL,timeout=kwargs.get('timeout',5))
        git('init','--quiet','--template=')
        git('fetch','--quiet','--no-tags','--depth=1','ssh://git@codeup.aliyun.com:22/'+repo,ref,timeout=22)
        commit=git('rev-parse','--verify','FETCH_HEAD^{commit}').decode().strip()
        checked(re.fullmatch('[a-f0-9]{40}',commit),'Invalid repository commit')
        cache={}
        def read(path):
            if path not in cache:
                safe=pom_path('',path)
                spec=commit+':'+safe
                try:
                    size=int(git('cat-file','-s',spec))
                except subprocess.CalledProcessError:
                    cache[path]=None
                else:
                    checked(size<=POM_LIMIT,'Oversized Maven model')
                    # Require a real blob in the requested Git tree, not a symlink or submodule.
                    tree=git('ls-tree',commit,'--',safe)
                    checked(tree.startswith((b'100644 blob ',b'100755 blob ')),'POM is not a regular Git file')
                    cache[path]=git('cat-file','blob',spec)
            return cache[path]
        if source.get('requireJar') is True:
            try:
                types=package_types(read,pom)
            except (Unconfirmed,ET.ParseError):
                return {'result':'PACKAGING_UNCONFIRMED','commit':commit}
            if types!={'jar'}:
                return {'result':'PACKAGING_MISMATCH','commit':commit}
        maven=Maven(read,cached_parent)
        versions=maven.versions(pom) if source.get('checkJdk21',True) else [21]
        result={'result':'OK' if versions and all(v==21 for v in versions) else 'MISMATCH','commit':commit}
        if result['result']!='OK':
            return result
        row=next(iter(matching)) if len(matching)==1 else profile
        if row and valid_archive(row[4],row[5],pom):
            if row not in entries:
                try:
                    if not matches_maven_artifact(read,maven,pom,row[4]):
                        return result
                except (Unconfirmed,ET.ParseError):
                    return result
            result.update(artifact=row[4],artifactDirectory=row[5],repository='https://codeup.aliyun.com/'+repo,ref=ref)
        return result


def checked_as_jenkins(source):
    requested={key:source[key] for key in ('url','ref','pom','appId') if key in source}
    requested.update(requireJar=True,testCatalog=True,prepareTestRegistration=True)
    argument=base64.urlsafe_b64encode(json.dumps(requested).encode()).decode('ascii')
    result=subprocess.run(['/sbin/runuser','-u','jenkins','--','/usr/bin/python3','-I',str(Path(__file__).resolve()),argument],
                          stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=40,check=True)
    prefix='THEONE_POM_RESULT '
    line,=result.stdout.decode('utf-8').splitlines()
    checked(line.startswith(prefix),'Unexpected Jenkins validation result')
    return json.loads(line[len(prefix):])


def replace_test_catalog(rows):
    with tempfile.NamedTemporaryFile(mode='w',encoding='utf-8',dir=str(TEST_CATALOG.parent),delete=False) as temp:
        path=Path(temp.name)
        try:
            temp.write('# Registered by the TEST instance save workflow.\n')
            for row in sorted(rows):
                temp.write('|'.join(row)+'\n')
            temp.flush()
            os.fchmod(temp.fileno(),0o644)
            os.fsync(temp.fileno())
            os.replace(str(path),str(TEST_CATALOG))
        finally:
            if path.exists():
                path.unlink()


def register_test(source,validate=checked_as_jenkins):
    app_id=source.get('appId')
    checked(type(app_id) is int and 0<app_id<10**18,'Invalid application ID')
    repo,ref,pom=coordinates(source)
    manual=catalog()
    exact=exact_registrations(manual+catalog(TEST_CATALOG,optional=True),app_id,repo,ref)
    proposed=profile_for_test(manual,app_id,repo,ref)
    if len(exact)>1:
        return {'result':'REGISTRATION_CONFLICT'}
    if not exact and not proposed:
        return {'result':'PROFILE_MISSING'}
    proof=validate(source)
    if proof.get('result')!='OK':
        return proof
    lock=TEST_CATALOG.with_name(TEST_CATALOG.name+'.lock')
    with os.fdopen(os.open(str(lock),os.O_WRONLY|os.O_CREAT|os.O_NOFOLLOW,0o600),'w') as handle:
        fcntl.flock(handle,fcntl.LOCK_EX)
        manual=catalog()
        test_rows=catalog(TEST_CATALOG,optional=True)
        exact=exact_registrations(manual+test_rows,app_id,repo,ref)
        if len(exact)>1:
            return {'result':'REGISTRATION_CONFLICT'}
        row=next(iter(exact)) if exact else profile_for_test(manual,app_id,repo,ref)
        if not row:
            return {'result':'PROFILE_MISSING'}
        if (not valid_archive(row[4],row[5],pom) or proof.get('ref')!=ref
                or proof.get('repository')!='https://codeup.aliyun.com/'+repo
                or (proof.get('artifact'),proof.get('artifactDirectory'))!=(row[4],row[5])
                or not re.fullmatch('[a-f0-9]{40}',proof.get('commit') or '')):
            return {'result':'ARTIFACT_UNCONFIRMED'}
        if exact:
            return {'result':'ALREADY_REGISTERED'}
        replace_test_catalog(set(test_rows)|{row})
        return {'result':'REGISTERED'}


def main():
    registration=len(sys.argv)==3 and sys.argv[1]=='--register-test'
    if (len(sys.argv)!=2 and not registration) or len(sys.argv[-1])>4096:
        print('THEONE_POM_RESULT {"result":"UNCONFIRMED"}')
        return
    try:
        source=json.loads(base64.urlsafe_b64decode(sys.argv[-1].encode('ascii')))
        if registration:
            checked(os.geteuid()==0,'Registration requires the Jenkins host service account')
            owner=TEST_CATALOG.parent.lstat()
            checked(stat.S_ISDIR(owner.st_mode) and owner.st_uid==0 and not owner.st_mode&0o022,
                    'Unsafe TEST catalog directory')
            result=register_test(source)
        else:
            result=verify(source)
    except (Unconfirmed,ValueError,TypeError,AttributeError,ET.ParseError,binascii.Error,OSError,subprocess.SubprocessError):
        result={'result':'UNCONFIRMED'}
    print('THEONE_POM_RESULT '+json.dumps(result,sort_keys=True))


if __name__=='__main__':
    main()
