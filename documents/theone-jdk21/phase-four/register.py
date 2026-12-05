"""Register only the phoenix-order pilot resource, actions and joined plan."""
import grp
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path
from urllib.parse import urlsplit

from release import APP, CONFIG, RESOURCE_TYPE, SCENE, STEPS, validate_receipt

ROOT = Path('/opt/devops-jdk21-lab')
SOURCE = ROOT/'releases/phase-four/sources'
NATIVE = ROOT/'phase-four/native.json'
RUN = '635b54e7-bee7-4cce-964a-e83a5c5c1b1a'
VM = 2969
IP = '10.58.9.227'
NAME = 'TEST-phoenix-order-JDK21-DEPLOY-1532'
MARK = 'phoenix-order JDK21 phase four'
OBJECT = 'jdk21_order_test'


def sql(statement):
    config = ROOT/'apps/theone-web/WEB-INF/classes/resources.properties'
    props = dict(line.strip().split('=',1) for line in config.read_text().splitlines()
                 if line.strip().startswith('connection.') and '=' in line)
    url = urlsplit(props['connection.url'].strip()[5:])
    if url.scheme != 'mysql' or not re.fullmatch(r'/[A-Za-z0-9_]+', url.path):
        raise ValueError('Unexpected TheOne database configuration')
    cmd = ['mysql','--no-defaults','-BN','--connect-timeout=5','-h',url.hostname,
           '-P',str(url.port or 3306),'-u',props['connection.username'].strip(),url.path[1:]]
    result = subprocess.run(cmd,input=statement.encode(),stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                            env=dict(os.environ,MYSQL_PWD=props['connection.password'].strip()),timeout=25)
    if result.returncode:
        error = re.search(rb'ERROR (\d+)', result.stderr)
        raise RuntimeError('Database operation failed: '+(error.group(1).decode() if error else str(result.returncode)))
    return result.stdout.decode().strip()


def main():
    status=ROOT/'phase-three-state'/RUN/'status.json'
    validate_receipt(json.loads(status.read_text()),RUN)
    template=(SOURCE/'action.groovy').read_text()
    exact = sql("""SELECT COUNT(*) FROM ops_app a JOIN ops_app_instance_config c ON c.app_id=a.id
        JOIN to_scene s ON s.id=283 JOIN to_vm v ON v.id=2969 JOIN to_resource_type t ON t.id=167
        WHERE a.id=1532 AND a.app_name='phoenix-order' AND a.app_type='war8' AND a.jdk_version='JDK18'
        AND c.id=18557 AND c.app_type='app' AND c.jdk_version='JDK21' AND c.version_control_name='release-test-jdk21'
        AND COALESCE(c.vm_id,'')='' AND NOT EXISTS(SELECT 1 FROM ops_app_deploy WHERE config_id=c.id)
        AND s.scene_type='TEST' AND s.is_valid='Y' AND v.ip='10.58.9.227' AND v.vm_group='TEST' AND v.is_valid='Y'
        AND t.resource_type_code='spring-boot-jdk21-test-phoenix-order' AND t.is_valid='Y';""")
    if exact!='1':
        raise ValueError('TheOne TEST pilot scope changed')
    source = "(SELECT id FROM to_scene_resource WHERE scene_id={0} AND vm_id={1} AND resource_type_id={2} " \
             "AND resource_name='{3}' AND description='{4}' AND is_valid='Y')".format(SCENE,VM,RESOURCE_TYPE,NAME,MARK)
    steps = ",',JOIN,',".join("CONCAT(@resource, '|{}')".format(action) for action,_ in STEPS)
    statements = [
        "SET @locked=GET_LOCK('theone-jdk21-phoenix-order-stage-four',10)",
        "START TRANSACTION",
        "INSERT INTO to_scene_resource(scene_id,vm_id,resource_type_id,resource_name,description,create_time,update_time,is_valid) "
        "SELECT {0},{1},{2},'{3}','{4}',NOW(),NOW(),'Y' FROM DUAL WHERE @locked=1 AND NOT EXISTS("
        "SELECT 1 FROM to_scene_resource WHERE resource_type_id={2} OR resource_name='{3}')".format(SCENE,VM,RESOURCE_TYPE,NAME,MARK),
        'SET @resource='+source,
        "SET @allowed=(@locked=1 AND @resource>0 AND NOT EXISTS(SELECT 1 FROM to_resource_action "
        "WHERE RESOURCE_TYPE_ID={} AND IS_VALID='Y' AND COALESCE(DESCRIPTION,'')<>'{}'))".format(RESOURCE_TYPE,MARK),
        'SET @content=CONCAT('+steps+')',
    ]
    for action,key in STEPS:
        script=template.replace('@RUN_ID@', RUN).replace('@ACTION@', key)
        before, after=script.split('@RESOURCE_ID@')
        body='CONCAT(UNHEX(\'{}\'),@resource,UNHEX(\'{}\'))'.format(
            before.encode().hex(),after.encode().hex())
        statements.append(
            "INSERT INTO to_resource_action(resource_type_id,action_type_id,script_type,script_content,sort,description,create_time,update_time,is_valid) "
            "SELECT {t},{a},'GROOVY',{b},1,'{m}',NOW(),NOW(),'Y' FROM DUAL WHERE @allowed AND NOT EXISTS("
            "SELECT 1 FROM to_resource_action WHERE resource_type_id={t} AND action_type_id={a} AND is_valid='Y')"
            .format(t=RESOURCE_TYPE,a=action,b=body,m=MARK))
    statements.extend([
        "INSERT INTO to_plan(scene_id,plan_name,plan_content,create_time,update_time,object_id,object_type) "
        "SELECT {},'{}',@content,NOW(),NOW(),@resource,'{}' FROM DUAL WHERE @allowed AND NOT EXISTS("
        "SELECT 1 FROM to_plan WHERE scene_id={} AND object_id=@resource AND object_type='{}')"
        .format(SCENE,NAME,OBJECT,SCENE,OBJECT),
        "SELECT p.object_id,p.id FROM to_plan p WHERE @allowed AND p.scene_id={} AND p.object_id=@resource "
        "AND p.object_type='{}' AND p.plan_content=@content "
        "AND (SELECT COUNT(*) FROM to_resource_action WHERE resource_type_id={} AND is_valid='Y' AND description='{}')=11"
        .format(SCENE,OBJECT,RESOURCE_TYPE,MARK),
        'COMMIT',
        "DO RELEASE_LOCK('theone-jdk21-phoenix-order-stage-four')",
    ])
    result=sql(';\n'.join(statements)+';').split('\t')
    if len(result)!=2 or not all(re.fullmatch('[0-9]+',value) for value in result):
        raise RuntimeError('TheOne TEST action registration did not pass validation')
    resource, plan=map(int,result)
    rows=sql("SELECT action_type_id,SHA2(script_content,256) FROM to_resource_action WHERE resource_type_id={} "
             "AND description='{}' AND is_valid='Y' ORDER BY action_type_id".format(RESOURCE_TYPE,MARK))
    expected={str(action):hashlib.sha256(template.replace('@RUN_ID@',RUN).replace('@ACTION@',key)
              .replace('@RESOURCE_ID@',str(resource)).encode()).hexdigest() for action,key in STEPS}
    if dict(row.split('\t') for row in rows.splitlines()) != expected:
        raise RuntimeError('Unexpected native action scripts')
    NATIVE.parent.mkdir(mode=0o750,exist_ok=True)
    group=grp.getgrnam('devops-jdk21-lab').gr_gid
    os.chown(str(NATIVE.parent),0,group)
    NATIVE.parent.chmod(0o750)
    temporary=NATIVE.with_suffix('.tmp')
    temporary.write_text(json.dumps(dict(appId=APP,configId=CONFIG,vmId=VM,runId=RUN,resourceId=resource,planId=plan))+'\n')
    os.chown(str(temporary),0,group)
    temporary.chmod(0o640)
    temporary.replace(NATIVE)
    print('Resource {}, native plan {}, 11 scripts verified'.format(resource,plan))


if __name__ == '__main__':
    main()
