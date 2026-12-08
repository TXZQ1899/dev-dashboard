#!/usr/bin/env python3
"""Operations executed on an explicitly selected Salt host through JumpServer."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import fcntl
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import platform
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time


VERSION = '3002.6'
TIMED_SUBPROCESS_SHA256 = '84f0d7c4b57169cd34d90cb4f43191a7a26257601432e95ea3dc141ab3218766'
TIMED_PROBE_OUTPUT = 'atlas-salt-timed-command'
PREFIX = Path('/opt/salt-minion')
CONFIG = Path('/etc/salt/minion.d/master.conf')
PKI = Path('/etc/salt/pki/minion')
SERVICE = 'salt-minion.service'
UNIT = Path('/etc/systemd/system') / SERVICE
RESULT = 'ATLAS_SALT_RESULT '
FINGERPRINT = re.compile(r'(?:[0-9a-f]{2}:){31}[0-9a-f]{2}')
UNIT_CONTENT = '''[Unit]
Description=Salt Minion
Wants=network-online.target
After=network-online.target
[Service]
Type=simple
ExecStart=/opt/salt-minion/bin/salt-minion -c /etc/salt
Restart=on-failure
RestartSec=10s
[Install]
WantedBy=multi-user.target
'''


def command(*args, check=True, timeout=25):
    proc = subprocess.run([str(arg) for arg in args], stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, universal_newlines=True, timeout=timeout)
    if check and proc.returncode:
        lines = (proc.stderr or proc.stdout).splitlines()
        raise RuntimeError('{} exited {}: {}'.format(args[0], proc.returncode, '\n'.join(lines[-8:])))
    return proc


def require_host(address):
    if os.geteuid() != 0:
        raise RuntimeError('Root access through the configured JumpServer account is required')
    addresses = command('ip', '-o', '-4', 'addr', 'show').stdout.splitlines()
    if not any(line.split()[3].split('/')[0] == address for line in addresses):
        raise RuntimeError('The JumpServer session does not own IP {}'.format(address))


def service_state(action, unit=SERVICE):
    return command('systemctl', action, unit, check=False).stdout.strip()


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open('rb') as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def download(entry, directory):
    path = directory / entry['filename']
    for url in entry['urls']:
        fetched = command('curl', '-fsSL', '--http1.1', '--proto', '=https', '--proto-redir', '=https',
                          '--connect-timeout', '10', '--max-time', '100', '-o', path, url,
                          check=False, timeout=108)
        if fetched.returncode == 0 and sha256_file(path) == entry['sha256']:
            print('Verified {}'.format(path.name), flush=True)
            return path
    raise RuntimeError('Could not download a SHA-256 match for {}'.format(path.name))


def minion_version():
    binary = PREFIX / 'bin/salt-minion'
    if not binary.is_file():
        return None
    output = command(binary, '--version').stdout.split()
    return output[1] if len(output) >= 2 else None


def os_release():
    options = {}
    for line in Path('/etc/os-release').read_text().splitlines():
        name, separator, value = line.partition('=')
        if separator and name in ('ID', 'VERSION_ID', 'PRETTY_NAME'):
            options[name] = ' '.join(shlex.split(value))
    return options


def fingerprints(filename):
    path = PKI / filename
    if not path.is_file():
        return None
    salt_code = 'import sys; from salt.utils.crypt import pem_finger; print(pem_finger(sys.argv[1], sum_type="sha256"))'
    value = command(PREFIX / 'bin/python', '-c', salt_code, path).stdout.strip()
    if not FINGERPRINT.fullmatch(value):
        raise RuntimeError('Invalid Salt public key fingerprint for {}'.format(filename))
    return value


def inspect_minion(master):
    system = os_release()
    version = minion_version()
    foreign = bool(shutil.which('rpm') and command('rpm', '-q', 'salt-minion', check=False).returncode == 0)
    executable = shutil.which('salt-minion')
    if executable and Path(executable).resolve() != PREFIX / 'bin/salt-minion':
        foreign = True
    fragment = command('systemctl', 'show', '-p', 'FragmentPath', '--value', SERVICE,
                       check=False).stdout.strip()
    if fragment and fragment != str(UNIT):
        foreign = True
    ports = {}
    for port in (4505, 4506):
        try:
            with socket.create_connection((master, port), timeout=4):
                ports[str(port)] = True
        except OSError:
            ports[str(port)] = False
    return dict(os=system.get('PRETTY_NAME'), arch=platform.machine(), version=version,
                supported=system.get('ID') == 'alinux' and system.get('VERSION_ID', '').split('.')[0] == '4'
                and platform.machine() == 'x86_64', foreign=foreign,
                partial_prefix=PREFIX.exists() and version is None, ports=ports,
                active=service_state('is-active'), enabled=service_state('is-enabled'),
                fingerprint=fingerprints('minion.pub') if version == VERSION else None)


def require_installable(report):
    if not report['supported'] or report['foreign'] or report['partial_prefix']:
        raise RuntimeError('Unsupported distribution or existing Salt installation needs operator review')
    if report['version'] not in (None, VERSION):
        raise RuntimeError('Installed Salt version is {}'.format(report['version']))
    if not all(report['ports'].values()):
        raise RuntimeError('Master must be reachable from the Minion on TCP 4505 and 4506')


@contextmanager
def minion_lock():
    with open('/run/lock/atlas-salt-minion.lock', 'a') as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise RuntimeError('Another Salt installation or configuration is running')
        yield


def prepare_salt_source(archive, directory):
    command('tar', '--no-same-owner', '-xzf', archive, '-C', directory, timeout=75)
    source = directory / ('salt-' + VERSION)
    probe = ('import json, platform, threading; '
             'print(json.dumps([platform.python_version(), hasattr(threading.Thread, "isAlive")]))')
    python_version, has_legacy_method = json.loads(command(PREFIX / 'bin/python', '-c', probe).stdout)
    if has_legacy_method:
        return source, {'pythonVersion': python_version, 'compatibilityPatch': 'not_required'}

    module = source / 'salt/utils/timed_subprocess.py'
    original = module.read_bytes()
    if hashlib.sha256(original).hexdigest() != TIMED_SUBPROCESS_SHA256 or original.count(b'rt.isAlive()') != 2:
        raise RuntimeError('Unexpected Salt source for the Python 3.9 compatibility patch')
    module.write_bytes(original.replace(b'rt.isAlive()', b'rt.is_alive()'))
    return source, {'pythonVersion': python_version, 'compatibilityPatch': 'applied'}


def verify_timed_command(args, target):
    result = command(*args, 'cmd.run_all', '/usr/bin/printf ' + TIMED_PROBE_OUTPUT,
                     'timeout=2', check=False, timeout=10)
    try:
        data = json.loads(result.stdout)
    except ValueError:
        data = None
    reply = data.get(target) if isinstance(data, dict) else None
    if (result.returncode != 0 or not isinstance(reply, dict) or reply.get('retcode') != 0
            or reply.get('stdout') != TIMED_PROBE_OUTPUT or reply.get('stderr') != ''):
        if isinstance(reply, str) and 'isAlive' in reply:
            raise RuntimeError('Salt cmd.run_all hit the Python 3.9 Thread.isAlive compatibility bug on ' + target)
        raise RuntimeError('Salt cmd.run_all did not return the expected timed command result for ' + target)


def test_local(directory):
    local = directory / 'local'
    local.mkdir(mode=0o700)
    (local / 'minion').write_text('id: install-check\ncachedir: {d}/cache\npki_dir: {d}/pki\n'
                                 'sock_dir: {d}/sock\nlog_file: {d}/minion.log\n'.format(d=directory))
    args = [PREFIX / 'bin/salt-call', '--local', '--retcode-passthrough', '--no-color', '--out=json', '-c', local]
    result = command(*args, 'test.version')
    if json.loads(result.stdout) != {'local': VERSION}:
        raise RuntimeError('Local Salt test.version failed')
    command(PREFIX / 'bin/python', '-c', 'import salt.crypt, salt.transport.zeromq')
    verify_timed_command(args, 'local')


def install(master):
    with minion_lock():
        report = inspect_minion(master)
        require_installable(report)
        if report['version'] == VERSION:
            return {'installed': VERSION}
        with tempfile.TemporaryDirectory(prefix='atlas-salt-minion.', dir='/var/tmp') as path:
            directory = Path(path)
            artifacts = globals().get('ARTIFACTS', [])
            if len(artifacts) != 17:
                raise RuntimeError('The validated artifact lock was not supplied')
            with ThreadPoolExecutor(max_workers=5) as pool:
                files = list(pool.map(lambda entry: download(entry, directory), artifacts))
            if PREFIX.is_symlink():
                raise RuntimeError('The installation prefix is a symbolic link')
            PREFIX.mkdir(mode=0o755)
            try:
                archives = {entry['kind']: path for entry, path in zip(artifacts, files) if entry['kind'] != 'wheel'}
                command('tar', '--no-same-owner', '-xzf', archives['python'], '-C', PREFIX, timeout=75)
                command(PREFIX / 'python/bin/python3', '-m', 'venv', PREFIX, timeout=90)
                salt_source, compatibility = prepare_salt_source(archives['salt'], directory)
                pip = [PREFIX / 'bin/python', '-m', 'pip', '--isolated', '--disable-pip-version-check', '--no-cache-dir']
                command(*pip, 'install', '--no-index', '--no-deps', *sorted(directory.glob('*.whl')), timeout=90)
                command(*pip, 'install', '--no-index', '--no-deps', '--no-build-isolation', salt_source, timeout=120)
                command(*pip, 'check')
                test_local(directory)
            except BaseException:
                shutil.rmtree(PREFIX)
                raise
    return {'installed': VERSION, **compatibility}


def place(path, content):
    """Install a new file atomically or accept a byte-identical existing one."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=str(path.parent), prefix='.' + path.name, delete=False) as handle:
        staged = Path(handle.name)
        handle.write(content.encode())
    try:
        staged.chmod(0o644)
        try:
            os.link(staged, path)
        except FileExistsError:
            if path.is_symlink() or not path.is_file() or path.read_bytes() != staged.read_bytes():
                raise RuntimeError('Existing file differs: {}'.format(path))
            return False
    finally:
        staged.unlink()
    return True


def require_effective_config(target, master, fingerprint):
    code = ('import json, os, salt.config; o=salt.config.minion_config("/etc/salt/minion", cache_minion_id=False); '
            'values=[o[k] for k in ("id","master","master_finger","hash_type","open_mode")]; '
            'print(json.dumps(values + [os.path.normpath(o["pki_dir"])]))')
    values = json.loads(command(PREFIX / 'bin/python', '-c', code).stdout)
    if values != [target, master, fingerprint, 'sha256', False, str(PKI)]:
        raise RuntimeError('Effective Minion configuration differs from the requested Master or identity')


def configure(target, master, fingerprint):
    with minion_lock():
        report = inspect_minion(master)
        require_installable(report)
        if report['version'] != VERSION:
            raise RuntimeError('Salt installation did not finish')
        cached = fingerprints('minion_master.pub')
        if cached and cached != fingerprint:
            raise RuntimeError('The Minion already trusts a different Master public key')
        if report['active'] == 'active' or (PKI / 'minion.pub').exists():
            require_effective_config(target, master, fingerprint)
        contents = "master: '{}'\nid: '{}'\nmaster_finger: '{}'\n".format(master, target, fingerprint)
        created_config = place(CONFIG, contents)
        try:
            require_effective_config(target, master, fingerprint)
        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
            if created_config and not CONFIG.is_symlink() and CONFIG.read_text() == contents:
                CONFIG.unlink()
            raise
        created_unit = place(UNIT, UNIT_CONTENT)
        for name in ('salt-minion', 'salt-call'):
            link = Path('/usr/local/bin') / name
            link.parent.mkdir(parents=True, exist_ok=True)
            try:
                link.symlink_to(PREFIX / 'bin' / name)
            except FileExistsError:
                if not link.is_symlink() or link.resolve() != PREFIX / 'bin' / name:
                    raise RuntimeError('Existing executable differs: {}'.format(link))
        if created_unit or command('systemctl', 'show', '-p', 'NeedDaemonReload', '--value', SERVICE).stdout.strip() == 'yes':
            command('systemctl', 'daemon-reload')
        command('systemctl', 'start', SERVICE)
        for attempt in range(12):
            minion_fingerprint = fingerprints('minion.pub')
            if minion_fingerprint and service_state('is-active') == 'active':
                return {'fingerprint': minion_fingerprint}
            time.sleep(1)
    raise RuntimeError('Minion did not start with a public key')


def verify_minion(target, master, fingerprint, enable=False):
    require_effective_config(target, master, fingerprint)
    if fingerprints('minion_master.pub') != fingerprint or service_state('is-active') != 'active':
        raise RuntimeError('The Minion service or authenticated Master could not be verified')
    if enable:
        command('systemctl', 'enable', SERVICE)
    report = dict(active=service_state('is-active'), enabled=service_state('is-enabled'), version=minion_version(),
                  fingerprint=fingerprints('minion.pub'))
    if report['active'] != 'active' or report['version'] != VERSION or not report['fingerprint']:
        raise RuntimeError('Minion version, service, or public key verification failed')
    if enable and report['enabled'] != 'enabled':
        raise RuntimeError('Minion boot startup was not enabled')
    return report


def master_keys(target):
    output = json.loads(command('salt-key', '-F', '--out=json', '--no-color').stdout)
    fingerprint = output['local']['master.pub']
    if not FINGERPRINT.fullmatch(fingerprint):
        raise RuntimeError('Invalid Master public key fingerprint')
    return fingerprint, {state: keys[target] for state, keys in output.items()
                         if state != 'local' and isinstance(keys, dict) and target in keys}


def master_info(target):
    import salt.config
    opts = salt.config.master_config('/etc/salt/master')
    fingerprint, keys = master_keys(target)
    return dict(version=command('salt-key', '--version').stdout.strip(),
                active=service_state('is-active', 'salt-master.service'), fingerprint=fingerprint, keys=keys,
                ports=[opts['publish_port'], opts['ret_port']], hash_type=opts['hash_type'],
                manual=not any(opts.get(key) for key in ('auto_accept', 'open_mode', 'autosign_file', 'autosign_grains_dir')))


def verify_key(target, master_fingerprint, minion_fingerprint, accept):
    for attempt in range(12 if accept else 1):
        fingerprint, keys = master_keys(target)
        if fingerprint != master_fingerprint:
            raise RuntimeError('The Master public key changed')
        if keys == {'minions': minion_fingerprint}:
            return
        if accept and keys == {'minions_pre': minion_fingerprint}:
            command('salt-key', '-y', '-a', target, '--no-color')
            if master_keys(target) == (master_fingerprint, {'minions': minion_fingerprint}):
                return
            raise RuntimeError('Accepted key could not be verified for {}'.format(target))
        if keys or not accept:
            raise RuntimeError('Minion public key is absent or conflicts for {}'.format(target))
        time.sleep(2)
    raise RuntimeError('Minion public key did not become accepted for {}'.format(target))


def master_verify(target, master_fingerprint, minion_fingerprint, accept=False):
    verify_key(target, master_fingerprint, minion_fingerprint, accept)
    args = ['salt', '-t', '5', '--static', '--out=json', '--no-color', target]
    for attempt in range(8 if accept else 1):
        try:
            result = command(*args, 'test.ping', check=False, timeout=10)
            ping = json.loads(result.stdout) if result.returncode == 0 else {}
        except (ValueError, subprocess.TimeoutExpired):
            ping = {}
        if ping == {target: True} and ping[target] is True:
            result = json.loads(command(*args, 'test.version', timeout=10).stdout)
            if result == {target: VERSION}:
                verify_timed_command(args, target)
                return {'ping': True, 'version': VERSION, 'timedCommand': True}
            raise RuntimeError('Master test.version does not match {}'.format(VERSION))
        if accept:
            time.sleep(2)
    raise RuntimeError('Master test.ping did not return True for {}'.format(target))


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('operation', choices=['inspect', 'install', 'configure', 'verify', 'enable',
                                           'master-info', 'accept', 'master-verify'])
    cli.add_argument('host', type=ipaddress.IPv4Address)
    cli.add_argument('peer', type=ipaddress.IPv4Address)
    cli.add_argument('fingerprints', nargs='*')
    args = cli.parse_args()
    host, peer = str(args.host), str(args.peer)
    try:
        if any(not FINGERPRINT.fullmatch(value) for value in args.fingerprints):
            raise RuntimeError('Expected SHA-256 Salt fingerprints')
        require_host(host)
        if args.operation == 'inspect':
            result = inspect_minion(peer)
        elif args.operation == 'install':
            signal.signal(signal.SIGTERM, lambda signum, frame: sys.exit(128 + signum))
            result = install(peer)
        elif args.operation == 'configure':
            result = configure(host, peer, *args.fingerprints)
        elif args.operation in ('verify', 'enable'):
            result = verify_minion(host, peer, *args.fingerprints, enable=args.operation == 'enable')
        elif args.operation == 'master-info':
            result = master_info(peer)
        else:
            result = master_verify(peer, *args.fingerprints, accept=args.operation == 'accept')
        print(RESULT + json.dumps(result), flush=True)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        print(str(error), file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
