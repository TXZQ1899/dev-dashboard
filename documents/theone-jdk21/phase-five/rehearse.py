#!/usr/bin/python3
"""Exercise an approved phoenix-order candidate against the real loopback TEST service."""
import argparse
import fcntl
import json
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import urlopen

sys.path.insert(0, '/opt/theone-jdk21/phoenix-order')
import target

BASELINE_RUN = '635b54e7-bee7-4cce-964a-e83a5c5c1b1a'
HEALTH_PATH = '/actuator-phase-five-drill/health'
TEST_TIMEOUT = 50


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('candidate')
    parser.add_argument('case', choices=('checksum','start-failed','health-timeout','manual-rollback'))
    args = parser.parse_args()
    binding, _, stable, stable_version = target.deployment(BASELINE_RUN)
    attempt = str(uuid.uuid4())
    _, kong, candidate, version = target.deployment(args.candidate,attempt)
    assert kong is None and stable_version != version and candidate['buildNumber'] > stable['buildNumber']
    initial = target.healthy(stable_version,binding,0)
    original_pid = target.unit_pid()
    original_env = target.digest(target.protected_file(target.HOME/'runtime.env'))
    assert target.check_release(stable_version) == stable
    print('ATTEMPT', args.case, attempt, version, initial, flush=True)
    started = time.monotonic()

    def act(action):
        with (target.CODE/'runs'/'lock').open('a') as lock:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
            rollout = target.Rollout(binding,kong,candidate,version,attempt)
            print('ACTION',action,rollout.run(action),flush=True)

    def expect_failed(action, message):
        try:
            act(action)
        except ValueError as error:
            if message not in str(error):
                raise
            print('EXPECTED_FAILURE',action,str(error),flush=True)
        else:
            raise RuntimeError('Unexpected success for '+action)

    def status():
        return target.load_json(target.CODE/'runs'/(attempt+'.json'))

    try:
        for _, step in target.STEPS[:5]:
            act(step)
        if args.case == 'checksum':
            with tempfile.TemporaryDirectory(prefix='phoenix-order-bad-jar-') as folder:
                corrupt_root = Path(folder)
                relative = Path(str(candidate['buildNumber']))/'archive'/candidate['jenkinsArchive']
                corrupt = corrupt_root/relative
                corrupt.parent.mkdir(parents=True)
                shutil.copyfile(str(target.STAGING/relative),str(corrupt))
                with corrupt.open('r+b') as fd:
                    first = fd.read(1)
                    fd.seek(0)
                    fd.write(bytes([first[0] ^ 1]))
                with patch.object(target,'STAGING',corrupt_root):
                    expect_failed('deploy','JAR does not match')
            expect_failed('sync-status','Previous step is incomplete: deploy')
            assert status()['actions']['deploy']['status']=='FAILED'
            assert 'stop' not in status()['actions'] and 'push-in' not in status()['actions']
            assert target.unit_pid() == original_pid
        else:
            for step in ('deploy','sync-status','pull-out','stop'):
                act(step)
            if args.case == 'start-failed':
                failed_start(act,expect_failed,version)
            elif args.case == 'health-timeout':
                failed_health(act,expect_failed,binding,attempt,version)
            else:
                act('start')
                act('push-in')
                assert target.check_release(version) == candidate
                print('CANDIDATE_UP',target.healthy(version,binding,0),flush=True)
                assert status()['rollback']['status']=='AVAILABLE'
                act('rollback')
            audit = status()
            assert audit['rollback']['status']=='RESTORED'
            assert audit['rollback']['version']==stable_version
            if args.case != 'manual-rollback':
                assert audit['actions']['start']['status']=='FAILED' and 'push-in' not in audit['actions']
                expect_failed('push-in','Previous step is incomplete: start')
            assert target.unit_pid() != original_pid
            assert not (target.CODE/'runs'/'active-cutover.json').exists()
    finally:
        active = target.CODE/'runs'/'active-cutover.json'
        if active.exists() and target.load_json(active).get('attempt') == attempt:
            act('rollback')
        assert target.current_version()==stable_version
        assert target.digest(target.protected_file(target.HOME/'runtime.env'))==original_env
        print('BASELINE_UP',target.healthy(stable_version,binding,0),stable_version,flush=True)
    print('PASS',args.case,attempt,'{}s'.format(round(time.monotonic()-started)),flush=True)


def failed_start(act, expect_failed, candidate):
    directory = Path('/run/systemd/system')/(target.UNIT+'.d')
    directory.mkdir(exist_ok=True)
    dropin = directory/'59-theone-phase-five-rehearsal.conf'
    assert not dropin.exists()
    phase4_commands = target.command

    def invoke(*args, **kwargs):
        if args != ('systemctl','start',target.UNIT) or target.current_version()!=candidate:
            return phase4_commands(*args,**kwargs)
        target.write(dropin,'[Service]\nExecStartPre=/bin/false\n',0o644)
        try:
            phase4_commands('systemctl','daemon-reload')
            return phase4_commands(*args,**kwargs)
        finally:
            dropin.unlink()
            phase4_commands('systemctl','daemon-reload')

    with patch.object(target,'command',invoke):
        expect_failed('start','CalledProcessError')
    assert not dropin.exists()


def failed_health(act, expect_failed, binding, attempt, candidate):
    staged = target.protected_file(target.CODE/'runs'/(attempt+'.env'))
    prefix = "SPRING_APPLICATION_JSON='"
    content = staged.read_text().strip()
    assert content.startswith(prefix) and content.endswith("'")
    properties = json.loads(content[len(prefix):-1])
    properties['management.endpoints.web.base-path'] = str(Path(HEALTH_PATH).parent)
    target.write(staged, prefix+json.dumps(properties,ensure_ascii=True)+"'\n")
    normal_health = target.healthy
    probes = {}

    def probe(url):
        try:
            with urlopen(url,timeout=4) as response:
                code = response.status
                try:
                    data = json.load(response)
                except ValueError:
                    return code,False
                return code,isinstance(data,dict) and data.get("status")=="UP"
        except HTTPError as error:
            return error.code,False
        except OSError:
            return None,False

    def bounded_health(version, scope, seconds):
        if version != candidate:
            return normal_health(version,scope,seconds)
        try:
            return normal_health(version,scope,TEST_TIMEOUT)
        except ValueError:
            origin = 'http://{}:{}'.format(binding['bind'], binding['port'])
            probes['alternate'] = probe(origin+'/phoenix/order'+HEALTH_PATH)
            probes['configured'] = probe(origin+target.HEALTH_PATH)
            print('CANDIDATE_HEALTH_PROBES alternate={} configured={}'.format(
                probes['alternate'],probes['configured']),flush=True)
            raise

    with patch.object(target,'healthy',bounded_health):
        expect_failed('start','health did not become UP')
    assert probes.get('alternate')==(200,True)
    assert probes.get('configured',(None,False))[0] is not None and not probes['configured'][1]


if __name__=='__main__':
    main()
