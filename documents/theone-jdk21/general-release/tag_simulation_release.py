#!/usr/bin/python3
"""Create a Codeup release tag for a verified JDK 21 simulation artifact."""
import base64
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile

CATALOG = Path('/etc/jenkins/jdk21-jar-apps.conf')
SIMULATION_CATALOG = Path('/etc/jenkins/jdk21-jar-simulation-apps.conf')
KNOWN_HOSTS = '/var/lib/jenkins/.ssh/known_hosts.codeup'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def simulation_scope(spec):
    app = str(spec.get('appId', ''))
    ref = spec.get('ref', '')
    tag = spec.get('codeVersion', '')
    commit = spec.get('commit', '')
    require(re.fullmatch(r'[1-9][0-9]{0,17}', app), 'Invalid application ID')
    require(re.fullmatch(r'refs/(?:heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}', ref), 'Invalid Git ref')
    require(re.fullmatch(r'[a-f0-9]{40}', commit), 'Invalid build commit')
    branch = ref.split('/', 2)[2].replace('/', '_')
    prefix = r'[0-9]{8}-[0-9]{6}-' + app + '-' + re.escape(branch) + '-'
    require(len(tag) <= 255 and re.fullmatch(prefix + r'[A-Za-z0-9][A-Za-z0-9_.-]{0,99}', tag),
            'The tag must match the simulation version and Git ref')
    lines = CATALOG.read_text().splitlines()
    try:
        lines.extend(SIMULATION_CATALOG.read_text().splitlines())
    except FileNotFoundError:
        pass
    rows = {tuple(line.split('|')) for line in lines if line.startswith(app + '|')}
    require(rows and all(len(row) == 7 for row in rows), 'Invalid JDK 21 application registration')
    matches = [row for row in rows if row[3] == ref]
    require(len(matches) == 1, 'Git ref must match one JDK 21 artifact registration')
    _, _, repository, _, _, _, key = matches[0]
    require(re.fullmatch(r'[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+){1,16}\.git', repository)
            and '..' not in repository.split('/'), 'Invalid registered Codeup repository')
    require(re.fullmatch(r'/var/lib/jenkins/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*', key),
            'Invalid registered Codeup SSH key')
    env = dict(os.environ, GIT_TERMINAL_PROMPT='0', GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL='/dev/null')
    ssh = [
        'ssh', '-F', '/dev/null', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=8',
        '-o', 'ServerAliveInterval=5', '-o', 'ServerAliveCountMax=3', '-o', 'IdentitiesOnly=yes',
        '-o', 'StrictHostKeyChecking=yes', '-o', 'CheckHostIP=no',
        '-o', 'UserKnownHostsFile=' + KNOWN_HOSTS, '-o', 'GlobalKnownHostsFile=/dev/null', '-i', key,
    ]
    env['GIT_SSH_COMMAND'] = ' '.join(shlex.quote(arg) for arg in ssh)
    return 'ssh://git@codeup.aliyun.com:22/' + repository, ref, tag, commit, env


def git(env, work, *args):
    try:
        return subprocess.run(
            ['git', '-c', 'protocol.version=2', *args], cwd=work, env=env,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True, timeout=60,
        )
    except subprocess.TimeoutExpired:
        raise ValueError('Git operation timed out: ' + args[0]) from None


def checked_git(env, work, *args):
    result = git(env, work, *args)
    if result.returncode:
        diagnostic = result.stderr.lower()
        if any(marker.lower() in diagnostic for marker in ('permission denied', 'not authorized',
                                                            'access denied', 'read only', 'protected tag')):
            raise ValueError('Codeup rejected Git permissions: ' + args[0])
        raise ValueError('Git operation failed: ' + args[0])
    return result.stdout.strip()


def remote_commit(env, work, repository, target):
    records = checked_git(env, work, 'ls-remote', '--tags', repository, target, target + '^{}')
    found = {}
    for line in records.splitlines():
        fields = line.split('\t')
        if len(fields) == 2 and fields[1] in (target, target + '^{}'):
            require(fields[1] not in found and re.fullmatch(r'[a-f0-9]{40}', fields[0]),
                    'Invalid Codeup tag response')
            found[fields[1]] = fields[0]
    return found.get(target + '^{}', found.get(target))


def fetch_verified_commit(env, workspace, repository, ref, commit):
    fetched = git(env, workspace, 'fetch', '--no-tags', '--depth=1', repository, commit)
    if fetched.returncode:
        checked_git(env, workspace, 'fetch', '--no-tags', '--depth=1', repository, ref)
        if checked_git(env, workspace, 'rev-parse', 'FETCH_HEAD^{commit}') != commit:
            # Git 1.8 servers can reject direct SHA fetches even for reachable commits.
            if (Path(workspace) / 'shallow').is_file():
                checked_git(env, workspace, 'fetch', '--no-tags', '--unshallow', repository, ref)
    verified = git(env, workspace, 'rev-parse', '--verify', commit + '^{commit}')
    require(verified.returncode == 0 and verified.stdout.strip() == commit,
            'Codeup did not return the exact commit used to build the JAR')


def publish_tag(repository, ref, tag, commit, env, dry_run=False):
    target = 'refs/tags/' + tag
    with tempfile.TemporaryDirectory(prefix='theone-jdk21-simulation-tag-') as workspace:
        env = dict(env)
        ssh_command = env.pop('GIT_SSH_COMMAND', None)
        if ssh_command:
            # Git 1.8 uses GIT_SSH. Keep the checked host and registered key in a private wrapper.
            wrapper = Path(workspace) / 'ssh'
            wrapper.write_text('#!/bin/sh\nexec ' + ssh_command + ' "$@"\n')
            wrapper.chmod(0o700)
            env['GIT_SSH'] = str(wrapper)
            env['GIT_SSH_VARIANT'] = 'ssh'
        checked_git(env, workspace, 'check-ref-format', target)
        current = remote_commit(env, workspace, repository, target)
        if current is not None:
            require(current == commit, 'Codeup tag already points to another commit')
            return 'reused'
        checked_git(env, workspace, 'init', '--bare', '--quiet')
        fetch_verified_commit(env, workspace, repository, ref, commit)
        checked_git(env, workspace, '-c', 'user.name=TheOne JDK21 Jenkins',
                    '-c', 'user.email=theone-jdk21@localhost', '-c', 'tag.gpgSign=false',
                    'tag', '-a', '-m', 'devops tag', tag, commit)
        args = ['push', '--dry-run'] if dry_run else ['push']
        result = git(env, workspace, *args, repository, target + ':' + target)
        if dry_run and result.returncode == 0:
            return 'dry-run'
        current = remote_commit(env, workspace, repository, target)
        require(current is None or current == commit, 'Codeup tag already points to another commit')
        if not dry_run and current == commit:
            return 'created' if result.returncode == 0 else 'reused'
        if result.returncode and any(marker in result.stderr.lower() for marker in
                                    ('permission denied', 'access denied', 'not authorized', 'read only', 'protected tag')):
            raise ValueError('Codeup refused permission to create the simulation tag')
        raise ValueError('Codeup did not confirm the simulation tag')


def main():
    require((len(sys.argv) == 2 or (len(sys.argv) == 3 and sys.argv[2] == '--dry-run'))
            and len(sys.argv[1]) <= 2048, 'Invalid simulation tag request')
    request = json.loads(base64.urlsafe_b64decode(sys.argv[1]).decode('utf-8'))
    repository, ref, tag, commit, env = simulation_scope(request)
    dry_run = len(sys.argv) == 3
    result = publish_tag(repository, ref, tag, commit, env, dry_run=dry_run)
    prefix = 'JDK21_SIMULATION_TAG_DRY_RUN' if dry_run else 'JDK21_SIMULATION_TAG'
    print(prefix, tag, commit, result)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, TypeError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
