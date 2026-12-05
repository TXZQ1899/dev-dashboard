#!/usr/bin/python3
"""Dispatch one TheOne build to the fixed phoenix-order loopback TEST service."""
import argparse
import fcntl
import json
import sys
import uuid

import target

BASELINE_RUN = '635b54e7-bee7-4cce-964a-e83a5c5c1b1a'
NAMESPACE = uuid.UUID('b916e6e3-62bf-4f8b-a94d-d5f6b85431b2')


def status(state, version, pid):
    return {'service': state, 'version': version, 'pid': pid}


def emit(prefix, data):
    print(prefix+' '+json.dumps(data, separators=(',',':'), ensure_ascii=True), flush=True)


def run_step(key, action):
    try:
        detail = action()
    except target.ACTION_ERRORS as error:
        emit('ENV_STEP', {'key':key,'status':'FAILED','detail':target.error_message(error)})
        raise
    state = 'SKIPPED' if detail.startswith('SKIPPED_') else 'SUCCESS'
    emit('ENV_STEP', {'key':key,'status':state,'detail':detail})


def manage(op, binding, kong, receipt, version, build):
    if op == 'deploy':
        attempt = str(uuid.uuid5(NAMESPACE, str(build)))
        rollout = target.Rollout(binding, kong, receipt, version, attempt, allow_stopped=True)
        for _, step in target.STEPS:
            run_step(step, lambda: rollout.run(step))
        target.healthy(version,binding,0)
        return status('UP',version,target.unit_pid())
    current = target.current_version()
    target.require(current, 'No deployed Order release')
    target.check_release(current)
    if op == 'stop':
        run_step('pull-out', lambda: target.pull_out(binding,kong))
    run_step('stop', lambda: target.stop_service(binding,kong))
    if op == 'stop':
        return status('STOPPED',current,0)
    try:
        target.command('systemctl','start',target.UNIT)
        detail = target.healthy(current,binding,100)
    except target.ACTION_ERRORS as error:
        emit('ENV_STEP', {'key':'start','status':'FAILED','detail':target.error_message(error)})
        target.stop_service(binding,kong)
        raise
    emit('ENV_STEP', {'key':'start','status':'SUCCESS','detail':detail})
    return status('UP',current,target.unit_pid())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('op', choices=['deploy','restart','stop','recover'])
    parser.add_argument('build', type=int)
    args = parser.parse_args()
    target.require(0 < args.build < 2**63, 'Invalid TheOne build ID')
    binding,kong,receipt,version = target.deployment(BASELINE_RUN)
    target.require(kong is None and binding['bind']=='127.0.0.1', 'Only the loopback TEST scope is allowed')
    runs = target.CODE/'runs'
    with (runs/'lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX|fcntl.LOCK_NB)
        path = runs/('environment-'+str(args.build)+'.json')
        if args.op == 'recover':
            result = target.load_json(path)
            target.require(result.get('op')=='deploy' and result.get('status') in ('RUNNING','FAILED'),
                           'This TheOne build has no interrupted deployment')
            attempt = str(uuid.uuid5(NAMESPACE,str(args.build)))
            rollout = target.Rollout(binding,None,receipt,version,attempt,allow_stopped=True)
            detail = rollout.run('rollback')
            result.update(status='RECOVERED',detail=detail)
            target.write(path,json.dumps(result)+'\n')
            print(detail,flush=True)
            return
        if path.exists():
            result = target.load_json(path)
            target.require(result.get('op')==args.op, 'TheOne build operation changed')
            target.require(result.get('status')=='SUCCESS', 'The previous execution of this build requires review')
        else:
            target.require(not (runs/'active-cutover.json').exists(), 'Another cutover owns this service')
            result = {'op': args.op, 'status':'RUNNING'}
            target.write(path,json.dumps(result)+'\n')
            try:
                result['runtime'] = manage(args.op,binding,kong,receipt,version,args.build)
                result['status'] = 'SUCCESS'
            except target.ACTION_ERRORS as error:
                result.update(status='FAILED',detail=target.error_message(error))
                emit('ENV_ERROR', {'detail':result['detail']})
                raise
            finally:
                target.write(path,json.dumps(result)+'\n')
        emit('ENV_RESULT',result['runtime'])


if __name__ == '__main__':
    try:
        main()
    except target.ACTION_ERRORS as error:
        print(target.error_message(error), file=sys.stderr)
        sys.exit(1)
