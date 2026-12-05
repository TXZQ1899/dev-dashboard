#!/usr/bin/python3
import grp
import json
import os
import pwd
import re
import signal
import socket
import stat
import struct
import uuid
from pathlib import Path

import build

ROOT = Path("/opt/devops-jdk21-lab")
SOCKET = ROOT / "phase-three-ipc/submit.sock"
TOKEN = Path("/etc/theone-ci/phoenix-jenkins.token")
THEONE_SERVICE_CGROUP = "/system.slice/devops-jdk21-lab-theone.service"


def authorized_sender(request, ui_uid):
    pid, uid, _ = struct.unpack("3i", request.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
    if uid == ui_uid:
        return True
    if uid != 0 or pid <= 0:
        return False
    try:
        groups = (Path('/proc') / str(pid) / 'cgroup').read_text(encoding='utf-8').splitlines()
    except (OSError, UnicodeError):
        return False
    return any(line == '0::' + THEONE_SERVICE_CGROUP
               or line.split(':', 2)[1:] == ['name=systemd', THEONE_SERVICE_CGROUP]
               for line in groups)


def general_scope(request, previous):
    data=json.loads(request)
    app,config=data.get('appId'),data.get('configId')
    operator=data.get('operator','')
    repo,ref,archive=(data.get(k,'') for k in ('repository','ref','artifact'))
    commit=data.get('validatedCommit','')
    environment=data.get('environment','TEST')
    if type(app) is not int or app<=0 or type(config) is not int or config<0:
        raise ValueError('Invalid application or configuration')
    if not isinstance(environment,str) or environment not in build.DEPLOY_JOBS or (environment=='SIMULATION' and config!=0):
        raise ValueError('Invalid deployment environment')
    if not re.fullmatch(r'[A-Za-z0-9._-]{1,64}',operator):
        raise ValueError('Invalid operator')
    if not re.fullmatch(r'https://codeup\.aliyun\.com/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+){1,16}\.git',repo):
        raise ValueError('Invalid Codeup repository')
    if not re.fullmatch(r'refs/(?:heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}',ref) or '..' in ref:
        raise ValueError('Invalid Git ref')
    if not re.fullmatch(r'[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*\.jar',archive) or '..' in archive.split('/'):
        raise ValueError('Invalid artifact path')
    if not re.fullmatch('[0-9a-f]{40}',commit):
        raise ValueError('Invalid validated commit')
    resource=previous['resourceId'] if (app,config)==(previous['appId'],previous['config']) else ''
    # The selected Jenkins job independently checks APP_ID, repository and branch in its own catalog.
    return operator,dict(appId=app,config=config,resourceId=resource,gitUrl=repo,gitRef=ref,
                         archive=archive,jenkins=previous['jenkins'],validatedCommit=commit,
                         environment=environment,job=build.DEPLOY_JOBS[environment])

def validate_settings():
    scope = json.loads(build.CONFIG.read_text())
    if (scope.get('appId'),scope.get('resourceId'),scope.get('gitRef'),scope.get('jenkins')) != (
        1532,38516,'refs/heads/release-test-jdk21','http://10.58.9.227:8080'):
        raise RuntimeError('Invalid phoenix-order build configuration')
    if scope.get('gitUrl', '').split('://',1)[-1] != 'codeup.aliyun.com/61a9cf2465322dff5b9e01f2/fosun-fyh/backend-order/hotels/phoenix.git':
        raise RuntimeError('Invalid Phoenix repository')
    return scope

def main():
    os.umask(0o027)
    account = pwd.getpwnam("theone-jdk21-ci")
    ui = pwd.getpwnam("devops-jdk21-lab")
    group = grp.getgrnam("devops-jdk21-lab").gr_gid
    scope = validate_settings()
    if TOKEN.stat().st_uid != 0 or stat.S_IMODE(TOKEN.stat().st_mode) != 0o600:
        raise RuntimeError("Unexpected Jenkins token permissions")
    token = TOKEN.read_text().strip()
    if not re.fullmatch(r"[A-Za-z0-9]{20,90}", token):
        raise RuntimeError("Unexpected Jenkins credential format")
    if SOCKET.exists():
        if not stat.S_ISSOCK(SOCKET.lstat().st_mode) or SOCKET.lstat().st_uid != 0:
            raise RuntimeError("Unexpected local broker socket")
        SOCKET.unlink()
    with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as listener:
        listener.bind(str(SOCKET))
        os.chown(str(SOCKET),0,group)
        SOCKET.chmod(0o660)
        listener.listen(4)
        # Handle no input until all privileged setup and credential loading have completed.
        os.setgroups([])
        os.setgid(group)
        os.setuid(account.pw_uid)
        assert os.getuid() == account.pw_uid and os.getuid() != 0
        signal.signal(signal.SIGCHLD,signal.SIG_IGN)
        while True:
            request,_ = listener.accept()
            with request:
                try:
                    if not authorized_sender(request, ui.pw_uid):
                        continue
                    request.settimeout(4)
                    data=request.makefile('rb').readline(3074)
                    if not data.endswith(b'\n') or len(data)>3073:
                        continue
                    operator=data.rstrip(b'\n').decode('ascii')
                    if operator.startswith('{'):
                        operator,selected=general_scope(operator,scope)
                    elif operator in scope['operators']:
                        selected=scope
                    else:
                        request.sendall(b'DENIED\n')
                        continue
                    run_id=str(uuid.uuid4())
                    run=build.STATE/run_id
                    run.mkdir(mode=0o750)
                    build.atomic(run/'status.json',{'runId':run_id,'operator':operator,
                                 'appId':selected['appId'],'status':'REQUESTED'})
                    if os.fork()==0:
                        request.close()
                        listener.close()
                        try:
                            build.perform(run,selected,token)
                        finally:
                            os._exit(0)
                    request.sendall((run_id+'\n').encode('ascii'))
                except (OSError,ValueError,TypeError,AttributeError,UnicodeError):
                    continue

if __name__=="__main__":
    main()
