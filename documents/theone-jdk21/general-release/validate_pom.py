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
from contextlib import ExitStack
from pathlib import Path
from xml.etree import ElementTree as ET

KNOWN_HOSTS = '/var/lib/jenkins/.ssh/known_hosts.codeup'
CATALOG = Path('/etc/jenkins/jdk21-jar-apps.conf')
TEST_CATALOG = Path('/etc/jenkins/jdk21-jar-test-apps.conf')
SIMULATION_CATALOG = Path('/etc/jenkins/jdk21-jar-simulation-apps.conf')
MAVEN_CACHE = Path('/var/lib/jenkins/.m2/repository')
POM_LIMIT = 262144
MAX_MODELS = 128
NAMESPACE = '{http://maven.apache.org/POM/4.0.0}'
EXPR = re.compile(r'\$\{([A-Za-z0-9_.-]+)\}')
COMPILER = 'maven-compiler-plugin'


class Unconfirmed(ValueError):
    pass


class RegistrationConflict(ValueError):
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
        self.parents={}
        self.visits=0

    def model(self,path, stack=()):
        checked(path not in stack and len(stack)<24, 'Maven parent loop')
        if path in self.models:
            return self.models[path]
        checked(len(self.models)<MAX_MODELS, 'Maven model limit')
        raw=self.external(path) if isinstance(path,tuple) else self.read(path)
        root=project(raw)
        parent=root.find('parent')
        parent_path=None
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
                        parent_path=local
            if own is None and self.external(expected):
                own=self.model(expected,stack+(path,))
                checked(own[2]==expected,'Cached Maven parent coordinates do not match')
                parent_path=expected
            if own is not None:
                props,compiler=dict(own[0]),dict(own[1])
        props.update(properties(root))
        compiler.update(settings(root))
        profiles(root,props,compiler)
        identity=tuple(field(root,key) or (field(parent,key) if parent is not None else None)
                       for key in ('groupId','artifactId','version'))
        self.models[path]=(props,compiler,identity,root)
        self.parents[path]=parent_path
        return self.models[path]

    def lineage(self,path):
        while path is not None:
            yield self.model(path)[3]
            path=self.parents[path]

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


def registration_profile(manual, local, peer, app_id, repo, ref, simulation):
    active=manual+local
    # The simulation tagger selects by application and ref within the simulation catalog.
    if simulation and any(row[0]==str(app_id) and row[3]==ref and row[2]!=repo for row in active):
        raise RegistrationConflict('Simulation ref belongs to multiple repositories')
    for entries in (active,peer):
        exact=exact_registrations(entries,app_id,repo,ref)
        if len(exact)>1:
            raise RegistrationConflict('Multiple exact registrations')
        if exact:
            return next(iter(exact))
    if ref=='HEAD':
        return None
    profiles={(row[0],row[1],row[2],ref,row[4],row[5],row[6])
              for row in active+peer if (row[0],row[2])==(str(app_id),repo)}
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


def boot_plugins(root, location):
    return [plugin for plugin in root.findall(location)
            if field(plugin,'groupId')=='org.springframework.boot'
            and field(plugin,'artifactId')=='spring-boot-maven-plugin']


def discover_maven_archive(read,maven,pom):
    job_modules={path for path,_ in modules(read,'pom.xml')}
    # The Jenkins job does not select profiles. A repository Maven config can, so retain
    # all profile checks there. Otherwise only profiles with activation can affect packaging.
    repository_maven_config=read('.mvn/maven.config') is not None
    archives=[]
    for module,root in modules(read,pom):
        if module not in job_modules or (field(root,'packaging') or 'jar')!='jar':
            continue
        lineage=list(maven.lineage(module))
        active=[]
        settings=[]
        for index,model in enumerate(lineage):
            direct=boot_plugins(model,'build/plugins/plugin')
            managed=boot_plugins(model,'build/pluginManagement/plugins/plugin')
            checked(len(direct)<=1 and len(managed)<=1,'Duplicate Spring Boot plugin configuration')
            active.extend(plugin for plugin in direct if index==0 or field(plugin,'inherited')!='false')
            settings.extend((plugin,index) for plugin in direct+managed
                            if index==0 or field(plugin,'inherited')!='false')
        if not active:
            continue
        active_profiles=(profile for model in lineage for profile in model.findall('profiles/profile')
                         if repository_maven_config or profile.find('activation') is not None)
        checked(not any(profile.find('build/finalName') is not None
                        or profile.find('build/directory') is not None
                        or boot_plugins(profile,'build/plugins/plugin')
                        or boot_plugins(profile,'build/pluginManagement/plugins/plugin')
                        for profile in active_profiles),'Maven profile can change the executable artifact')
        repackage=set()
        phases={}
        for plugin,index in settings:
            config=plugin.find('configuration')
            executions=plugin.findall('executions/execution')
            for configuration in [config]+[run.find('configuration') for run in executions]:
                checked(configuration is None or not any(field(configuration,key)
                        for key in ('classifier','outputDirectory','skip')), 'Custom Spring Boot artifact output')
            for run in executions:
                if index and field(run,'inherited')=='false':
                    continue
                execution_id=field(run,'id') or 'default'
                phase=field(run,'phase')
                if phase:
                    phases.setdefault(execution_id,phase)
                if any((goal.text or '').strip()=='repackage' for goal in run.findall('goals/goal')):
                    repackage.add(execution_id)
        checked(len(repackage)==1,'Cannot establish a unique Spring Boot repackage execution')
        checked(phases.get(next(iter(repackage))) in (None,'package','prepare-package'),'Unexpected repackage phase')
        props,_,identity,_=maven.model(module)
        props=dict(props,**{'project.artifactId':identity[1] or '', 'project.version':identity[2] or ''})
        final_name=next((value for model in lineage for value in [field(model,'build/finalName')] if value),
                        '${project.artifactId}-${project.version}')
        directory=next((value for model in lineage for value in [field(model,'build/directory')] if value),'target')
        filename=interpolate(final_name,props)
        checked(directory in ('target','${project.basedir}/target') and re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]*',filename),
                'Cannot establish the Maven archive path')
        archives.append((Path(module).parent/'target'/(filename+'.jar')).as_posix())
    return archives[0] if len(archives)==1 else None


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
    simulation=source.get('simulationCatalog') is True
    test=source.get('testCatalog') is True
    supplemental=SIMULATION_CATALOG if simulation else TEST_CATALOG if test else None
    prepare=source.get('prepareRegistration') is True and supplemental is not None
    local=catalog(supplemental,optional=True) if supplemental else []
    peer_path=TEST_CATALOG if simulation else SIMULATION_CATALOG
    peer=catalog(peer_path,optional=True) if prepare else []
    app_id=source.get('appId')
    exact=exact_registrations(entries+local+peer,app_id,repo,ref)
    if prepare:
        row=registration_profile(entries,local,peer,app_id,repo,ref,simulation)
    else:
        matching=exact_registrations(entries+local,app_id,repo,ref)
        row=next(iter(matching)) if len(matching)==1 else None
    key=ssh_key(repo,[row] if row else entries+local+peer)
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
        if row and valid_archive(row[4],row[5],pom):
            path_verified=True
            if row not in entries:
                try:
                    path_verified=matches_maven_artifact(read,maven,pom,row[4]) or discover_maven_archive(read,maven,pom)==row[4]
                except (Unconfirmed,ET.ParseError):
                    path_verified=False
            if path_verified:
                result.update(artifact=row[4],artifactDirectory=row[5])
        if ('artifact' not in result and prepare and not exact and ref!='HEAD'
                and valid_app_name(source.get('appName'))):
            try:
                archive=discover_maven_archive(read,maven,pom)
                directory=row[5] if row else 'apps/'+str(app_id)
                if archive and valid_archive(archive,directory,pom):
                    result.update(artifact=archive,artifactDirectory=directory,discovered=True)
            except (Unconfirmed,ET.ParseError):
                pass
        if 'artifact' in result:
            result.update(repository='https://codeup.aliyun.com/'+repo,ref=ref)
            if prepare:
                result['registrationKey']=key
        return result


def valid_app_name(name):
    return isinstance(name,str) and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_-]{0,79}',name)


def checked_as_jenkins(source,simulation=False):
    requested={key:source[key] for key in ('url','ref','pom','appId','appName') if key in source}
    requested.update(requireJar=True,prepareRegistration=True)
    requested['simulationCatalog' if simulation else 'testCatalog']=True
    argument=base64.urlsafe_b64encode(json.dumps(requested).encode()).decode('ascii')
    result=subprocess.run(['/sbin/runuser','-u','jenkins','--','/usr/bin/python3','-I',str(Path(__file__).resolve()),argument],
                          stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=40,check=True)
    prefix='THEONE_POM_RESULT '
    line,=result.stdout.decode('utf-8').splitlines()
    checked(line.startswith(prefix),'Unexpected Jenkins validation result')
    return json.loads(line[len(prefix):])


def replace_catalog(catalog_path,rows):
    with tempfile.NamedTemporaryFile(mode='w',encoding='utf-8',dir=str(catalog_path.parent),delete=False) as temp:
        path=Path(temp.name)
        try:
            temp.write('# Registered by TheOne after verifying the Git ref and Maven artifact.\n')
            for row in sorted(rows):
                temp.write('|'.join(row)+'\n')
            temp.flush()
            os.fchmod(temp.fileno(),0o644)
            os.fsync(temp.fileno())
            os.replace(str(path),str(catalog_path))
        finally:
            if path.exists():
                path.unlink()


def register_test(source,validate=checked_as_jenkins,return_proof=False):
    return register_artifact(source,validate,TEST_CATALOG,simulation=False,return_proof=return_proof)


def register_simulation(source):
    return register_artifact(source,lambda request: checked_as_jenkins(request,simulation=True),
                             SIMULATION_CATALOG,simulation=True,return_proof=True)


def register_artifact(source,validate,catalog_path,simulation,return_proof):
    app_id=source.get('appId')
    checked(type(app_id) is int and 0<app_id<10**18,'Invalid application ID')
    repo,ref,pom=coordinates(source)
    peer_path=TEST_CATALOG if simulation else SIMULATION_CATALOG
    try:
        registration_profile(catalog(),catalog(catalog_path,optional=True),catalog(peer_path,optional=True),
                             app_id,repo,ref,simulation)
    except RegistrationConflict:
        return {'result':'REGISTRATION_CONFLICT'}
    proof=validate(source)
    if proof.get('result')!='OK':
        return proof
    with ExitStack() as locks:
        for path in sorted((catalog_path,peer_path)):
            lock=path.with_name(path.name+'.lock')
            handle=locks.enter_context(os.fdopen(os.open(str(lock),os.O_WRONLY|os.O_CREAT|os.O_NOFOLLOW,0o600),'w'))
            fcntl.flock(handle,fcntl.LOCK_EX)
        manual=catalog()
        local=catalog(catalog_path,optional=True)
        peer=catalog(peer_path,optional=True)
        exact=exact_registrations(manual+local,app_id,repo,ref)
        try:
            row=registration_profile(manual,local,peer,app_id,repo,ref,simulation)
        except RegistrationConflict:
            return {'result':'REGISTRATION_CONFLICT'}
        archive=proof.get('artifact')
        directory=proof.get('artifactDirectory')
        key=proof.get('registrationKey')
        if not archive or not directory or proof.get('ref')!=ref or proof.get('repository')!='https://codeup.aliyun.com/'+repo:
            return {'result':'ARTIFACT_UNCONFIRMED'}
        if not row:
            name=source.get('appName')
            if ref=='HEAD' or not valid_app_name(name) or directory!='apps/'+str(app_id):
                return {'result':'ARTIFACT_UNCONFIRMED'}
            row=(str(app_id),name,repo,ref,archive,directory,ssh_key(repo,manual+local+peer))
        elif (proof.get('discovered') is True and not exact
              and not exact_registrations(peer,app_id,repo,ref)):
            row=row[:4]+(archive,)+row[5:]
        if (not valid_archive(archive,directory,pom) or (archive,directory,key)!=row[4:7]
                or not re.fullmatch('[a-f0-9]{40}',proof.get('commit') or '')):
            return {'result':'ARTIFACT_UNCONFIRMED'}
        if not exact:
            replace_catalog(catalog_path,set(local)|{row})
        if return_proof:
            return {key:value for key,value in proof.items() if key not in ('registrationKey','discovered')}
        return {'result':'ALREADY_REGISTERED' if exact else 'REGISTERED'}


def main():
    registration=len(sys.argv)==3 and sys.argv[1] in ('--register-test','--register-test-deployment','--register-simulation')
    if (len(sys.argv)!=2 and not registration) or len(sys.argv[-1])>4096:
        print('THEONE_POM_RESULT {"result":"UNCONFIRMED"}')
        return
    try:
        source=json.loads(base64.urlsafe_b64decode(sys.argv[-1].encode('ascii')))
        if registration:
            checked(os.geteuid()==0,'Registration requires the Jenkins host service account')
            simulation=sys.argv[1]=='--register-simulation'
            catalog_path=SIMULATION_CATALOG if simulation else TEST_CATALOG
            owner=catalog_path.parent.lstat()
            checked(stat.S_ISDIR(owner.st_mode) and owner.st_uid==0 and not owner.st_mode&0o022,
                    'Unsafe registration directory')
            result=register_simulation(source) if simulation else register_test(
                source,return_proof=sys.argv[1]=='--register-test-deployment')
        else:
            result=verify(source)
    except RegistrationConflict:
        result={'result':'REGISTRATION_CONFLICT'}
    except (Unconfirmed,ValueError,TypeError,AttributeError,ET.ParseError,binascii.Error,OSError,subprocess.SubprocessError):
        result={'result':'UNCONFIRMED'}
    print('THEONE_POM_RESULT '+json.dumps(result,sort_keys=True))


if __name__=='__main__':
    main()
