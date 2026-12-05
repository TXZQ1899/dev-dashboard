#!/usr/bin/python3
"""Execute the four Phoenix Order TEST restart actions as one durable attempt."""
import argparse
import fcntl
import sys
import uuid

import target
from environment import BASELINE_RUN, emit, run_step, status

NAMESPACE = uuid.UUID('4502bc08-f4c9-42e9-b9ba-bf550ad95701')
STEPS = target.RESTART_STEPS


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('phase', choices=[key for _,key in STEPS]+['rollback'])
    parser.add_argument('build',type=int)
    args=parser.parse_args()
    target.require(0 < args.build < 2**63,'Invalid TheOne build ID')
    binding,kong,_,_=target.deployment(BASELINE_RUN)
    target.require(kong is None and binding['bind']=='127.0.0.1','Only the loopback TEST scope is allowed')
    runs=target.CODE/'runs'
    attempt=str(uuid.uuid5(NAMESPACE,str(args.build)))
    path=runs/(attempt+'.json')
    with (runs/'lock').open('a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        active=runs/'active-cutover.json'
        target.require(not active.exists() or target.load_json(active).get('attempt')==attempt,
                       'Another cutover owns this service')
        saved=target.load_json(path) if path.exists() else None
        target.require(saved is not None or args.phase=='pull-out','Restart has not run PullOut')
        version=target.current_version()
        target.require(version is not None and (saved is None or saved.get('version')==version),
                       'The selected restart release is no longer current')
        receipt=target.check_release(version)
        rollout=target.Rollout(binding,kong,receipt,version,attempt,allow_stopped=True,restart=True)
        if args.phase=='rollback':
            print(rollout.run('rollback'),flush=True)
            return

        def execute():
            if args.phase=='pull-out' and 'pull-out' not in rollout.state['actions']:
                target.write(rollout.staged,target.protected_file(target.HOME/'runtime.env').read_text())
                rollout.prepare_stop()
            try:
                return rollout.run(args.phase)
            except target.ACTION_ERRORS:
                if args.phase=='pull-out':
                    rollout.release()
                raise

        run_step(args.phase,execute)
        if args.phase=='push-in':
            emit('ENV_RESULT',status('UP',version,target.unit_pid()))


if __name__=='__main__':
    try:
        main()
    except target.ACTION_ERRORS as error:
        print(target.error_message(error),file=sys.stderr)
        sys.exit(1)
