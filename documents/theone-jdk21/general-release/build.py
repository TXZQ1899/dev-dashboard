#!/usr/bin/python3
"""Submit a registered JDK 21 build and link its exact Jenkins queue, build and artifact."""
import base64
import fcntl
import json
import os
import re
import tempfile
import time
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

ROOT = Path('/opt/devops-jdk21-lab')
CONFIG = ROOT / 'phase-three/scope.json'
STATE = ROOT / 'phase-three-state'
JAR = 'phoenix-order-web-exec.jar'
ARTIFACT_PATH = 'phoenix-order/phoenix-order-web/target/' + JAR
LEGACY_JOB = 'JDK_21_Jar'
DEPLOY_JOBS = {'TEST': 'JDK_21_Jar_TEST', 'SIMULATION': 'JDK_21_Jar_SIMULATION'}
WRITTEN = None

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def require(ok, description):
    if not ok:
        raise ValueError(description)

def atomic(path, data):
    fd, name = tempfile.mkstemp(dir=str(path.parent), prefix='.'+path.name)
    with os.fdopen(fd, 'w') as target:
        json.dump(data, target, ensure_ascii=False, sort_keys=True)
        target.write('\n')
    os.chmod(name, 0o640)
    os.replace(name, str(path))

def update(status, **values):
    WRITTEN.update(values)
    WRITTEN.update(status=status, updated=int(time.time()))
    atomic(run / 'status.json', WRITTEN)

def start_request(path, data=None):
    require(path.startswith('/') and not path.startswith('//'), 'Invalid Jenkins path')
    headers = {'Authorization': 'Basic '+authorization, 'Accept': 'application/json'}
    return opener.open(Request(scope['jenkins']+path,
        data=None if data is None else urlencode(data).encode('ascii'),
        headers=headers), timeout=30)

def get(path, **parameters):
    with start_request(path+('?' + urlencode(parameters) if parameters else '')) as result:
        return json.load(result)

def job_path():
    job = scope.get('job', LEGACY_JOB)
    expected = DEPLOY_JOBS[scope['environment']] if 'environment' in scope else LEGACY_JOB
    require(job == expected, 'Invalid Jenkins job for environment')
    return '/job/' + job

def wait_queue(queue_id, deadline):
    queuepath = '/queue/item/{}/api/json'.format(queue_id)
    while time.monotonic() < deadline:
        try:
            item = get(queuepath,tree='id,cancelled,executable[number]')
        except HTTPError as err:
            if err.code != 404:
                raise
            # Jenkins may drop the queue item after a fast build. Match only the issued queue ID.
            builds = get(job_path()+'/api/json',tree='builds[number,queueId]{0,30}')
            found = [x['number'] for x in builds.get('builds',[]) if x.get('queueId') == queue_id]
            require(len(found)<=1,'Duplicate queue ID in Jenkins history')
            if found:
                return found[0]
        else:
            require(item.get('id')==queue_id and not item.get('cancelled'),'Jenkins queue item expired or was cancelled')
            build_id = (item.get('executable') or {}).get('number')
            if build_id:
                return build_id
        time.sleep(4)
    raise ValueError('Timed out waiting for the exact Jenkins queue item')

def parameters(build):
    values = {}
    for action in build.get('actions',[]):
        for entry in action.get('parameters',[]):
            key = entry.get('name')
            require(key not in values,'Duplicate Jenkins build parameter')
            values[key] = str(entry.get('value'))
    return values

def wait_build(build_id, queue_id, expected, deadline):
    path = job_path() + '/{}/api/json'.format(build_id)
    while time.monotonic() < deadline:
        build = get(path,tree='number,queueId,building,result,actions[parameters[name,value]],artifacts[fileName,relativePath]')
        require(build.get('number')==build_id and build.get('queueId')==queue_id,'Jenkins build does not match the queue item')
        given = parameters(build)
        require(all(given.get(k)==str(v) for k,v in expected.items()),'Jenkins build parameters do not match the request')
        if not build.get('building'):
            require(build.get('result')=='SUCCESS','Jenkins build result '+str(build.get('result')))
            return build
        time.sleep(6)
    raise ValueError('Timed out waiting for the exact Jenkins build')

def package_version(build_number):
    path = job_path() + '/{}/consoleText'.format(build_number)
    pattern = re.compile(rb'^THEONE_JDK21_PACKAGE_VERSION ' + str(build_number).encode('ascii') + rb' ([0-9]{14})\r?\n$')
    version = ''
    with start_request(path) as output:
        for line in output:
            match = pattern.fullmatch(line)
            if match:
                require(not version, 'Duplicate JDK 21 package version in Jenkins build')
                version = match[1].decode('ascii')
    return version

def build():
    artifact_path=scope.get('archive',ARTIFACT_PATH)
    path=job_path()
    job=path.rsplit('/',1)[-1]
    update('SUBMITTING', appId=scope['appId'], configId=scope['config'], resourceId=scope['resourceId'],
           gitRef=scope['gitRef'], job=job, artifact=Path(artifact_path).name)
    payload={'APP_ID':scope['appId'],'GIT_URL':scope['gitUrl'],'GIT_REF':scope['gitRef'],'res_id':scope['resourceId']}
    if job != LEGACY_JOB:
        payload['VALIDATED_COMMIT']=scope['validatedCommit']
    with start_request(path+'/buildWithParameters',payload) as reply:
        require(reply.status==201,'Jenkins did not accept the build')
        location=urlsplit(reply.headers.get('Location',''))
        expected=urlsplit(scope['jenkins'])
        require(not location.netloc or (location.scheme,location.netloc)==(expected.scheme,expected.netloc),
                'Jenkins returned an unexpected queue host')
        found=re.fullmatch(r'/queue/item/([0-9]+)/?',location.path)
        require(found,'Jenkins did not return a queue ID')
        queue=int(found.group(1))
    update('QUEUED',queueId=queue)
    deadline=time.monotonic()+900
    number=wait_queue(queue,deadline)
    update('BUILDING',buildNumber=number)
    compiled=wait_build(number,queue,payload,deadline)
    archive = [item['relativePath'] for item in compiled.get('artifacts', [])
               if item.get('relativePath') == artifact_path]
    require(len(archive) <= 1, 'Duplicate Jenkins archive path')
    if 'archive' in scope:
        require(archive,'Jenkins completed without the configured JAR archive')
    version = package_version(number) if 'archive' in scope else ''
    update('BUILT', buildResult=compiled['result'], jenkinsArchive=archive[0] if archive else '', packageVersion=version,
           repositoryVerification='PENDING_LOCAL')

def perform(path, configuration, token):
    global run, scope, authorization, opener, WRITTEN
    run, scope = path, configuration
    WRITTEN = json.loads((run/'status.json').read_text())
    authorization = base64.b64encode(('theone-phoenix-trigger:'+token).encode('ascii')).decode('ascii')
    opener = build_opener(NoRedirect)
    with (STATE/'build.lock').open('a') as lock:
        try:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            update('BUSY',error='已有 JDK 21 构建正在运行，请稍后再试')
            return
        if 'archive' in scope and scope.get('environment') != 'SIMULATION':
            atomic(STATE/('latest.app-{}.json'.format(scope['appId'])),{'runId':run.name})
        if 'archive' not in scope or (scope['appId'], scope['config'])==(1532,18557):
            atomic(STATE/'latest.json',{'runId':run.name})
        try:
            build()
        except HTTPError as err:
            update('FAILED',error='Jenkins returned HTTP '+str(err.code))
        except (URLError,TimeoutError):
            update('FAILED',error='Jenkins did not respond in time')
        except ValueError as err:
            update('FAILED',error=str(err))
        except Exception as err:
            update('FAILED',error='Local build tracking failed: '+type(err).__name__)
