#!/usr/bin/env python3
"""Run Salt enrollment through the Application Atlas container and JumpServer."""

import argparse
from contextlib import contextmanager
import ipaddress
import json
from pathlib import Path
import re
import shlex
import sys
import time


VERSION = '3002.6'
JOB = 'atlas-salt-minion-install.service'
RESULT = 'ATLAS_SALT_RESULT '


def emit(ip, stage, values):
    print('{} {} {}'.format(ip, stage, json.dumps(values, ensure_ascii=False)), flush=True)


def one_asset(snapshot, address):
    matches = [asset for asset in snapshot.get('assets', []) if asset.get('ip') == address]
    if len(matches) != 1:
        raise RuntimeError('{} matched {} JumpServer assets in the current snapshot'.format(address, len(matches)))
    return matches[0]


def result_of(output):
    lines = [line[len(RESULT):] for line in output.splitlines() if line.startswith(RESULT)]
    if len(lines) != 1:
        raise RuntimeError('Expected a single structured result from the remote script')
    return json.loads(lines[0])


class Atlas:
    def __init__(self, addresses, bundle):
        sys.path.insert(0, '/app/runtime')
        import application_check as ac
        self.open_terminal = ac.open_terminal
        data = Path('/data')
        version = json.loads((data / 'current.json').read_text())['id']
        snapshot = json.loads((data / 'versions' / version / 'jumpserver-snapshot.json').read_text())
        self.assets = {ip: one_asset(snapshot, ip) for ip in addresses}
        self.saved = json.loads((data / 'secrets/cookies.json').read_text())
        self.elevation = json.loads((data / 'secrets/ip-password-map.json').read_text())
        self.script = bundle['salt_host.py']
        self.install_script = 'ARTIFACTS = ' + repr(json.loads(bundle['artifacts.json'])) + '\n' + self.script

    @contextmanager
    def session(self, ip):
        terminal, _ = self.open_terminal(self.assets[ip], self.saved, self.elevation)
        try:
            code, output = terminal.run('id -u', timeout=12, wait_for_prompt=True)
            if code or output.strip() != '0':
                raise RuntimeError('JumpServer session is not root')
            yield terminal
        finally:
            terminal.close()

    @staticmethod
    def run(terminal, command, timeout):
        code, output = terminal.run(command, timeout=timeout, wait_for_prompt=True)
        if code:
            raise RuntimeError('Remote command returned {}\n{}'.format(code, '\n'.join(output.splitlines()[-8:])))
        return output

    def call(self, ip, operation, peer, *args, timeout=45):
        with self.session(ip) as terminal:
            path = terminal.prepare_probe(self.script)
            command = ' '.join(shlex.quote(arg) for arg in ('python3', path, operation, ip, peer, *args))
            return result_of(self.run(terminal, command, timeout))

    def install(self, ip, master):
        with self.session(ip) as terminal:
            path = terminal.prepare_probe(self.install_script)
            # systemd owns the process because file downloads can outlast the PTY session.
            job = ('if systemctl is-active --quiet {unit}; then systemctl show -p InvocationID --value {unit}; else '
                   'systemd-run --quiet --collect --unit={unit} --description="Install Salt Minion 3002.6" '
                   '--property=RuntimeMaxSec=600s /usr/bin/python3 -c "$(cat {path})" install {ip} {master} && '
                   'systemctl show -p InvocationID --value {unit}; fi')
            invocation = self.run(terminal, job.format(unit=JOB, path=shlex.quote(path), ip=ip, master=master), 25).strip()
        if not re.fullmatch('[0-9a-f]{32}', invocation) or invocation == '0' * 32:
            raise RuntimeError('Could not record the installation job invocation ID')
        emit(ip, 'install', {'state': 'started', 'unit': JOB, 'invocation': invocation})
        deadline = time.monotonic() + 620
        while time.monotonic() < deadline:
            with self.session(ip) as terminal:
                command = ('if [ "$(systemctl show -p InvocationID --value {unit})" = {invocation} ] && '
                           'systemctl is-active --quiet {unit}; then printf "running\\n"; else '
                           'journalctl -q -o cat --no-pager -n 12 _SYSTEMD_INVOCATION_ID={invocation}; fi')
                output = self.run(terminal, command.format(unit=JOB, invocation=invocation), 18)
            if output.strip() != 'running':
                try:
                    result = result_of(output)
                except RuntimeError:
                    raise RuntimeError('Installation job did not finish successfully\n' + output)
                if isinstance(result, dict) and result.get('installed') == VERSION:
                    emit(ip, 'install', result)
                    return
                raise RuntimeError('Unexpected installation job result')
            time.sleep(15)
        raise RuntimeError('Installation verification deadline reached for {}'.format(invocation))


def process(atlas, action, target, master):
    master_info = atlas.call(master, 'master-info', target)
    emit(target, 'master', master_info)
    local = atlas.call(target, 'inspect', master)
    emit(target, 'minion', local)
    if action == 'check':
        return
    if master_info['active'] != 'active' or master_info['hash_type'] != 'sha256' or master_info['ports'] != [4505, 4506]:
        raise RuntimeError('The Master must be online and use SHA-256 and TCP 4505/4506')
    fingerprint = master_info['fingerprint']
    if action == 'verify':
        status = atlas.call(target, 'verify', master, fingerprint)
        tested = atlas.call(master, 'master-verify', target, fingerprint, status['fingerprint'])
        emit(target, 'verified', {**status, **tested})
        if status['enabled'] != 'enabled':
            raise RuntimeError('Minion boot startup is not enabled')
        return

    if not master_info['manual']:
        raise RuntimeError('Master key auto-accept or open mode prevents the manual verification flow')
    if not local['supported'] or local['foreign'] or local['partial_prefix'] or local['version'] not in (None, VERSION):
        raise RuntimeError('Unsupported distribution or existing Salt installation needs operator review')
    if not all(local['ports'].values()):
        raise RuntimeError('Master TCP ports are unreachable from the Minion')
    keys = master_info['keys']
    local_key = local['fingerprint']
    if keys and (not local_key or keys not in ({'minions': local_key}, {'minions_pre': local_key})):
        raise RuntimeError('A conflicting Master key exists for this Minion ID')
    if local['version'] is None:
        atlas.install(target, master)
    pending = atlas.call(target, 'configure', master, fingerprint, timeout=75)
    tested = atlas.call(master, 'accept', target, fingerprint, pending['fingerprint'], timeout=115)
    status = atlas.call(target, 'enable', master, fingerprint)
    if status['fingerprint'] != pending['fingerprint']:
        raise RuntimeError('The Minion public key changed after Master verification')
    emit(target, 'verified', {**status, **tested})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['check', 'apply', 'verify'])
    parser.add_argument('--master', required=True, type=ipaddress.IPv4Address)
    parser.add_argument('--minion', required=True, action='append', type=ipaddress.IPv4Address)
    args = parser.parse_args()
    master = str(args.master)
    targets = [str(address) for address in args.minion]
    if master in targets or len(set(targets)) != len(targets):
        parser.error('Minion addresses must be distinct from one another and from the Master')
    try:
        atlas = Atlas([master, *targets], BUNDLE)
    except (OSError, ValueError, RuntimeError, KeyError) as error:
        print(str(error), file=sys.stderr)
        return 1
    failed = False
    for target in targets:
        try:
            process(atlas, args.action, target, master)
        except (OSError, ValueError, RuntimeError, KeyError) as error:
            print('{} failed: {}'.format(target, error), file=sys.stderr, flush=True)
            failed = True
    return int(failed)


if __name__ == '__main__':
    sys.exit(main())
