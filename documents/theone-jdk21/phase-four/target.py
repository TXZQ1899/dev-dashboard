#!/usr/bin/python3
"""Run the scoped phoenix-order TEST lifecycle on the selected host."""
import argparse
import fcntl
import grp
import ipaddress
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.request import urlopen
from zipfile import ZipFile

from kong import Kong
from release import (APP, ARTIFACT, CONFIG, RUN_PATTERN, SCENE, STEPS, digest, load_json,
                     protected_file, require, validate_receipt)

HOME = Path('/opt/theone-test/phoenix-order-jdk21')
CODE = Path('/opt/theone-jdk21/phoenix-order')
JAVA = Path('/opt/jdk-21/bin/java')
UNIT = 'phoenix-order-jdk21-test.service'
SERVICE_ACCOUNT = 'phoenixorder'
DATA = Path('/var/lib/phoenix-order-jdk21-test')
STAGING = Path('/var/lib/jenkins/jobs/JDK_21_Jar/builds')
HEALTH_PATH = '/phoenix/order/actuator/health'
PACKAGE_URL = 'http://devopspkg.folidaymall.com/install_packages/theone-jdk21/phoenix-order/1.0.0/'
PACKAGE_NAME = 'spring-boot-jdk21-runtime-1.0.0.tar.gz'
PACKAGE_SHA = '25ad1b761fb255a00f3d0549a22e36ea4e91f5f510a9f2e3c4203fc8d2b401f5'
NACOS_DATA_ID = 'phoenix-order-test.yaml'
RESTART_STEPS = ((25,'pull-out'),(4,'stop'),(3,'start'),(24,'push-in'))


def command(*args, **kwargs):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, timeout=kwargs.get('timeout', 20)).decode()


def write(path, content, mode=0o600, group=0):
    with tempfile.NamedTemporaryFile(mode='w', dir=str(path.parent), delete=False) as fd:
        temporary = Path(fd.name)
        try:
            fd.write(content)
            fd.flush()
            os.fchown(fd.fileno(), 0, group)
            os.fchmod(fd.fileno(), mode)
            os.fsync(fd.fileno())
            os.replace(str(temporary), str(path))
        finally:
            if temporary.exists():
                temporary.unlink()


def run_state(path, run, version):
    if path.exists():
        state = load_json(path)
        require((state.get('runId'), state.get('version')) == (run, version), 'Run state changed')
        return state
    return {'runId': run, 'version': version, 'actions': {}}


def port_free(bind_ip, port):
    with socket.socket() as probe:
        probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        probe.bind((bind_ip, port))


def unit_pid():
    line = command('systemctl', 'show', UNIT, '-p', 'MainPID').strip()
    return int(line.partition('=')[2])


def verified_jar(path, receipt):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size == receipt['size']
            and digest(path) == receipt['sha256'], 'JAR does not match the locally verified repository receipt')
    with ZipFile(str(path)) as jar:
        manifest = jar.read('META-INF/MANIFEST.MF').decode('utf-8')
        require(re.search(r'^Build-Jdk-Spec: 21\r?$', manifest, re.M)
                and re.search(r'^Spring-Boot-Version: '+re.escape(receipt['springBoot'])+r'\r?$', manifest, re.M)
                and 'BOOT-INF/classes/application-test.yml' in jar.namelist()
                and NACOS_DATA_ID in jar.read('BOOT-INF/classes/application-test.yml').decode(),
                'JAR TEST profile or build metadata mismatch')


def check_release(version):
    path = HOME/'releases'/version
    require(path.is_dir() and not path.is_symlink(), 'Expected an immutable release directory')
    receipt = load_json(path/'READY')
    require(validate_receipt(receipt, receipt['runId']) == version, 'Release receipt mismatch')
    verified_jar(protected_file(path/ARTIFACT), receipt)
    return receipt


def make_release(archive, receipt, version):
    dest = HOME/'releases'/version
    if dest.exists():
        require(dest.is_dir() and not dest.is_symlink() and load_json(dest/'READY') == receipt, 'Existing release mismatch')
        verified_jar(dest/ARTIFACT, receipt)
        return
    with tempfile.TemporaryDirectory(prefix='.staging-', dir=str(HOME/'releases')) as folder:
        temp = Path(folder)/'release'
        temp.mkdir()
        gid = grp.getgrnam(SERVICE_ACCOUNT).gr_gid
        os.chown(str(temp), 0, gid)
        temp.chmod(0o750)
        artifact = temp/ARTIFACT
        with archive.open('rb') as src, artifact.open('xb') as dst:
            shutil.copyfileobj(src, dst, 1024*1024)
        os.chown(str(artifact), 0, gid)
        artifact.chmod(0o440)
        verified_jar(artifact, receipt)
        write(temp/'READY', json.dumps(receipt, sort_keys=True)+'\n', 0o440, gid)
        temp.rename(dest)


def current_version():
    current = HOME/'current'
    if not current.is_symlink():
        require(not current.exists(), 'Invalid current release link')
        return None
    path = current.readlink() if hasattr(current, 'readlink') else Path(os.readlink(str(current)))
    require(path.parent == Path('releases') and re.fullmatch(r'jenkins-[0-9]+-[0-9a-f]{12}', path.name)
            and (HOME/path/'READY').is_file(), 'Invalid current release link')
    return path.name


def activate(version):
    current = HOME/'current'
    if version is None:
        if current.is_symlink():
            current.unlink()
        return
    with tempfile.TemporaryDirectory(prefix='.link-', dir=str(HOME)) as directory:
        link = Path(directory)/'current'
        link.symlink_to('releases/'+version)
        os.replace(str(link), str(current))


def healthy(version, binding, seconds):
    deadline = time.monotonic()+seconds
    last_error = None
    while True:
        try:
            pid = unit_pid()
            require(pid > 0 and (Path('/proc')/str(pid)/'exe').resolve() == JAVA.resolve(),
                    'The configured JDK 21 process is not running')
            require(current_version() == version, 'Unexpected running release')
            address = binding['bind']
            url = 'http://{}:{}{}'.format(address, binding['port'], HEALTH_PATH)
            with urlopen(url, timeout=5) as response:
                payload = json.load(response)
                require(isinstance(payload, dict) and payload.get('status') == 'UP', 'Application health is not UP')
            return 'Health UP, PID {}'.format(pid)
        except (ValueError, OSError, subprocess.SubprocessError) as err:
            last_error = type(err).__name__
        remaining = deadline-time.monotonic()
        if remaining <= 0:
            raise ValueError('JDK 21 application health did not become UP ({})'.format(last_error))
        time.sleep(min(3, remaining))


def validate_scope(binding):
    expected = {'appId': APP, 'configId': CONFIG, 'sceneId': SCENE,
                'vmId': 2969, 'host': '10.58.9.227'}
    require(all(binding.get(k) == v for k, v in expected.items()), 'Unexpected TEST scope')
    require(binding.get('enabled') is True and os.geteuid() == 0, 'Run the scoped action as root')
    addresses = command('ip', '-o', '-4', 'address', 'show')
    require(re.search(r'\binet\s+10\.58\.9\.227/', addresses), 'Unexpected target host')
    require(binding.get('port') == 6003, 'Unexpected target port')
    require(binding.get('bind') in ('127.0.0.1', binding['host']), 'Unexpected listen address')
    require(binding.get('nacos') == '10.58.1.112:8848', 'Unexpected TEST Nacos endpoint')
    require(binding.get('logging') == 'journald' and binding.get('anchor') == 'disabled',
            'Expected explicit TEST logging and Anchor policy')
    if binding.get('kong'):
        require(not (HOME/'phoenix-order-test-compat.jar').exists(), 'The loopback compatibility release cannot enter Kong')
        require(binding['bind'] == binding['host'], 'Kong requires an address reachable by the TEST gateway')
        return Kong(binding['kong'], '{}:{}'.format(binding['host'], binding['port']))
    require(ipaddress.ip_address(binding['bind']).is_loopback, 'Without Kong the pilot must bind to loopback')
    return None


def install_runtime():
    if not Path('/etc/systemd/system/'+UNIT).exists():
        port_free('127.0.0.1', 6003)
    java_info = Path('/opt/jdk-21/release').read_text()
    require('JAVA_VERSION="21.0.13.1"' in java_info and 'IMPLEMENTOR="Amazon.com Inc."' in java_info,
            'Require the verified Corretto 21.0.13.1 installation')
    require('21.0.13.1' in command(str(JAVA), '-version'), 'Cannot execute Corretto 21')
    with tempfile.TemporaryDirectory(prefix='phoenix-order-runtime-') as temporary:
        bundle = Path(temporary)/PACKAGE_NAME
        command('curl', '-fSs', '--max-time', '25', '-o', str(bundle), PACKAGE_URL+PACKAGE_NAME, timeout=30)
        require(digest(bundle) == PACKAGE_SHA, 'Runtime template SHA-256 mismatch')
        command('tar', '-tzf', str(bundle))
    if shutil.which('getent') and subprocess.call(['getent','passwd',SERVICE_ACCOUNT],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) != 0:
        command('useradd','--system','--user-group','--no-create-home','--shell','/sbin/nologin',SERVICE_ACCOUNT)
    command('install','-d','-o','root','-g',SERVICE_ACCOUNT,'-m','0750',str(HOME),str(HOME/'releases'))
    command('install','-d','-o',SERVICE_ACCOUNT,'-g',SERVICE_ACCOUNT,'-m','0750',str(DATA),str(DATA/'logs'))
    unit = Path('/etc/systemd/system')/UNIT
    definition = protected_file(CODE/UNIT).read_text()
    if unit.exists():
        require(protected_file(unit).read_text() == definition, 'Existing Order unit differs from release')
    else:
        write(unit, definition, 0o644)
    protected_file(HOME/'phoenix-order-test-compat.jar')
    command('systemctl', 'daemon-reload')
    return 'Corretto 21 and runtime template verified, order unit installed'


def configure(binding, staged):
    order = {
        'spring.profiles.active': 'test',
        'spring.application.name': 'phoenix-order',
        'server.address': binding['bind'],
        'server.port': binding['port'],
        'spring.cloud.nacos.config.server-addr': binding['nacos'],
        'spring.cloud.nacos.config.namespace': 'phoenix',
        'spring.cloud.nacos.config.group': 'test',
        'spring.config.import': 'nacos:'+NACOS_DATA_ID,
        'spring.cloud.nacos.discovery.enabled': False,
        'spring.cloud.nacos.discovery.register-enabled': False,
        'spring.cloud.service-registry.auto-registration.enabled': False,
        'xxljob.admin.addresses': '',
        'xxljob.executor.address': '',
        'xxljob.executor.ip': '127.0.0.1',
        'xxljob.executor.port': 16003,
        'management.endpoints.web.exposure.include': 'health',
        'logging.file': str(DATA/'logs'),
    }
    override = CODE/'application-local.json'
    if override.exists():
        settings = load_json(override)
        allowed = {'spring.cloud.nacos.username','spring.cloud.nacos.password',
                   'spring.cloud.nacos.config.username','spring.cloud.nacos.config.password',
                   'xxljob.accessToken'}
        require(isinstance(settings,dict) and set(settings) <= allowed and
                all(isinstance(value,str) for value in settings.values()), 'Unexpected Order TEST override')
        order.update(settings)
    data = json.dumps(order, ensure_ascii=True, separators=(',', ':'))
    require("'" not in data, 'Unsupported quote in Order TEST configuration')
    write(staged,'SPRING_APPLICATION_JSON=\''+data+'\'\n')
    return 'TEST profile, required Nacos data ID and listen address verified and staged'


def pull_out(binding, kong):
    if kong is None:
        require(ipaddress.ip_address(binding['bind']).is_loopback, 'A non-loopback service requires an approved Kong target')
        return 'SKIPPED_KONG: loopback-only TEST'
    kong.set_weight(0)
    return 'Target drained'


def stop_service(binding, kong):
    if kong is not None:
        require(kong.weight() == 0, 'Kong target is not drained')
    command('systemctl','stop',UNIT,timeout=70)
    require(unit_pid() == 0, 'The Order process did not exit')
    port_free(binding['bind'], binding['port'])
    return 'Order unit stopped and port released'


def execute(action, binding, kong, receipt, version, staged):
    archive = STAGING/str(receipt['buildNumber'])/'archive'/receipt['jenkinsArchive']
    if action == 'install':
        return install_runtime()
    if action == 'install-flume':
        require(command('systemctl','show',UNIT,'-p','StandardOutput').strip() == 'StandardOutput=journal',
                'Expected journald logging')
        return 'SKIPPED_FLUME: journald selected for this pilot'
    if action == 'configure-anchor':
        require('-javaagent' not in protected_file(CODE/UNIT).read_text(), 'Unexpected Java Agent')
        return 'SKIPPED_ANCHOR: disabled for this pilot'
    if action == 'update-configuration':
        return configure(binding, staged)
    if action == 'rsync-center':
        return 'VERIFIED_LOCAL: receipt from repository 10.179.2.153; no transfer from repository'
    if action == 'deploy':
        verified_jar(archive, receipt)
        return 'JDK_21_Jar #{} exact archive accepted'.format(receipt['buildNumber'])
    if action == 'sync-status':
        make_release(archive, receipt, version)
        return version+' staged and verified'
    if action == 'pull-out':
        return pull_out(binding,kong)
    if action == 'stop':
        return stop_service(binding,kong)
    if action == 'start':
        if kong is not None:
            require(kong.weight() == 0, 'Kong target is not drained')
        protected_file(HOME/'phoenix-order-test-compat.jar')
        if unit_pid() == 0:
            write(HOME/'runtime.env', protected_file(staged).read_text())
            activate(version)
            command('systemctl','start',UNIT)
        return healthy(version,binding,100)
    require(action == 'push-in', 'Unknown lifecycle action')
    result = healthy(version,binding,0)
    if kong is None:
        return 'SKIPPED_KONG: loopback-only TEST; '+result
    kong.set_weight(kong.binding['weight'])
    return result+'; TEST target enabled'


class Rollout:
    def __init__(self, binding, kong, receipt, version, attempt, allow_stopped=False, restart=False):
        self.binding = binding
        self.kong = kong
        self.receipt = receipt
        self.version = version
        self.attempt = attempt
        self.allow_stopped = allow_stopped
        self.restart = restart
        self.steps = RESTART_STEPS if restart else STEPS
        runs = CODE/'runs'
        self.path = runs/(attempt+'.json')
        self.active = runs/'active-cutover.json'
        self.accepted = runs/'accepted-cutover.json'
        self.staged = runs/(attempt+'.env')
        self.previous_env = runs/(attempt+'.previous.env')
        self.state = run_state(self.path, receipt['runId'], version)
        require(self.state.get('attempt',attempt) == attempt, 'Deployment attempt mismatch')
        self.state['attempt'] = attempt

    def save(self):
        write(self.path, json.dumps(self.state, sort_keys=True)+'\n')

    def claim(self):
        if self.active.exists():
            require(load_json(self.active).get('attempt') == self.attempt, 'Another cutover owns this service')
        else:
            write(self.active, json.dumps({'attempt':self.attempt})+'\n')

    def release(self):
        if self.active.exists() and load_json(self.active).get('attempt') == self.attempt:
            self.active.unlink()

    def prepare_stop(self):
        require(protected_file(self.staged).stat().st_size > 0, 'Missing staged runtime configuration')
        require(check_release(self.version) == self.receipt, 'Candidate release has changed')
        rollback = self.state.get('rollback')
        if rollback is None:
            previous = current_version()
            prior_pid = unit_pid()
            if previous is not None:
                check_release(previous)
                if prior_pid > 0 and not self.restart:
                    healthy(previous,self.binding,0)
                if prior_pid == 0:
                    require(self.allow_stopped, 'Previous release is stopped')
                    port_free(self.binding['bind'],self.binding['port'])
                write(self.previous_env, protected_file(HOME/'runtime.env').read_text())
            else:
                require(prior_pid==0, 'Running service has no verified current version')
            accepted = load_json(self.accepted) if self.accepted.exists() else None
            require(accepted is None or accepted.get('version')==previous,
                    'Accepted deployment and current release disagree')
            self.state['rollback'] = {'version':previous,'status':'PENDING','accepted':accepted,
                                      'wasRunning':prior_pid > 0}
            self.save()
        self.claim()

    def ensure_cutover(self):
        rollback = self.state.get('rollback')
        require(rollback and rollback['status']=='PENDING' and self.active.exists()
                and load_json(self.active).get('attempt') == self.attempt, 'No active cutover for this deployment')
        return rollback

    def finish(self):
        if not self.restart:
            write(self.accepted, json.dumps({'attempt': self.attempt, 'version': self.version})+'\n')
        self.release()

    def recover(self, rollback):
        previous = rollback['version']
        restarting = False
        try:
            if self.kong is not None:
                self.kong.set_weight(0)
            require(current_version() in (previous,self.version), 'Unexpected version during rollback')
            command('systemctl','stop',UNIT,timeout=70)
            require(unit_pid() == 0, 'Candidate process did not stop')
            port_free(self.binding['bind'],self.binding['port'])
            if previous is None:
                activate(None)
                env = HOME/'runtime.env'
                if env.exists():
                    protected_file(env).unlink()
                rollback.update(status='STOPPED',detail='No prior verified release; service is stopped')
            else:
                check_release(previous)
                write(HOME/'runtime.env', protected_file(self.previous_env).read_text())
                activate(previous)
                detail = 'Previous release and configuration restored; service remains stopped'
                if rollback.get('wasRunning', True):
                    restarting = True
                    command('systemctl','start',UNIT)
                    detail = healthy(previous,self.binding,100)
                rollback.update(status='RESTORED',detail=detail)
        except ACTION_ERRORS as err:
            rollback.update(status='FAILED',detail=error_message(err))
            if restarting:
                try:
                    command('systemctl','stop',UNIT,timeout=70)
                    require(unit_pid()==0, 'Unhealthy rollback process did not stop')
                except ACTION_ERRORS as stop_error:
                    rollback['detail'] += '; stop failed: '+error_message(stop_error)
            self.save()
            raise ValueError(rollback['detail'])
        for action in self.state['actions'].values():
            if action.get('status') == 'RUNNING':
                action.update(status='ABORTED',detail='Interrupted action ended by rollback')
        self.save()
        accepted = rollback.get('accepted')
        if accepted:
            write(self.accepted,json.dumps(accepted)+'\n')
        elif self.accepted.exists():
            self.accepted.unlink()
        self.release()
        return rollback['detail']

    def run(self, action):
        actions = self.state['actions']
        if action == 'rollback':
            rollback = self.state.get('rollback')
            require(rollback and rollback['status'] in ('PENDING','AVAILABLE','FAILED'),
                    'There is no rollback to perform')
            if rollback['status']=='AVAILABLE':
                require(rollback['version'] is not None and current_version()==self.version
                        and self.accepted.exists() and load_json(self.accepted)=={
                            'attempt':self.attempt,'version':self.version}, 'This accepted deployment is no longer current')
            else:
                require(self.active.exists() and load_json(self.active).get('attempt')==self.attempt,
                        'No interrupted cutover belongs to this attempt')
            self.claim()
            return self.recover(rollback)
        for _, step in self.steps:
            if step == action:
                break
            require(actions.get(step,{}).get('status') in ('OK','SKIPPED'), 'Previous step is incomplete: '+step)
        rollback = self.state.get('rollback',{})
        require(rollback.get('status') not in ('FAILED','STOPPED','RESTORED'),
                'This attempt has ended; use a new attempt')
        if actions.get(action,{}).get('status') in ('OK','SKIPPED'):
            if action in ('start','push-in'):
                healthy(self.version,self.binding,0)
            if (action == 'push-in' and rollback.get('status') in ('AVAILABLE','COMPLETE') and self.active.exists()
                    and load_json(self.active).get('attempt')==self.attempt):
                self.finish()
            return actions[action]['detail']
        actions[action] = {'status':'RUNNING','time':int(time.time())}
        self.save()
        try:
            if action == 'stop':
                self.prepare_stop()
            elif action in ('start','push-in'):
                self.ensure_cutover()
            detail = execute(action,self.binding,self.kong,self.receipt,self.version,self.staged)
            actions[action].update(status='SKIPPED' if detail.startswith('SKIPPED_') else 'OK',detail=detail)
            if action == 'push-in':
                self.state['rollback']['status']='COMPLETE' if self.restart else 'AVAILABLE'
        except ACTION_ERRORS as err:
            detail = error_message(err)
            actions[action].update(status='FAILED',detail=detail)
            self.save()
            if action in ('stop','start','push-in') and self.active.exists() \
                    and load_json(self.active).get('attempt') == self.attempt:
                try:
                    detail += '; rollback: '+self.recover(self.state['rollback'])
                except ACTION_ERRORS as rollback_error:
                    detail += '; rollback failed: '+error_message(rollback_error)
            raise ValueError(detail)
        finally:
            self.save()
        if action == 'push-in':
            self.finish()
        return detail


ACTION_ERRORS = (ValueError, OSError, subprocess.SubprocessError, KeyError, TypeError)


def error_message(err):
    return str(err) if type(err) is ValueError else type(err).__name__


def deployment(run, attempt=None):
    require(re.fullmatch(RUN_PATTERN,run), 'Invalid build run ID')
    binding = load_json(CODE/'scope.json')
    kong = validate_scope(binding)
    if binding['runId'] == run:
        require(attempt is None, 'The native pilot run has a fixed attempt')
        receipt = load_json(CODE/'receipt.json')
    else:
        require(attempt and re.fullmatch(RUN_PATTERN,attempt) and attempt != binding['runId']
                and attempt != run, 'An approved candidate needs a separate deployment attempt ID')
        require(kong is None, 'Rehearsal requires loopback-only TEST')
        receipt = load_json(CODE/'approved'/(run+'.json'))
    return binding,kong,receipt,validate_receipt(receipt,run)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('run_id')
    parser.add_argument('action', choices=['verify','rollback']+[action for _, action in STEPS])
    parser.add_argument('--attempt')
    args = parser.parse_args()
    binding,kong,receipt,version = deployment(args.run_id,args.attempt)
    if args.action == 'verify':
        print(healthy(version,binding,0))
        if kong is not None:
            print('Kong target weight', kong.weight())
        return
    with (CODE/'runs'/'lock').open('a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        rollout = Rollout(binding,kong,receipt,version,args.attempt or args.run_id)
        print(rollout.run(args.action))


if __name__ == '__main__':
    try:
        main()
    except ACTION_ERRORS as error:
        print(error_message(error), file=sys.stderr)
        sys.exit(1)
