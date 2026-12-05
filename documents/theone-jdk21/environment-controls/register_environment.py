"""Add the three environment operations to the scoped resource and native plan history."""
import grp
import hashlib
import json
import os
import re
from pathlib import Path

from register import sql

ROOT = Path('/opt/devops-jdk21-lab')
SOURCE = ROOT/'releases/environment-controls'
SCOPE = ROOT/'environment-controls/scope.json'
DESCRIPTION = 'phoenix-order JDK21 TEST environment operation'
OPS = ('deploy','restart','stop')
RESOURCE = 38519


def main():
    operator = int(sql("""SELECT CREATOR_ID FROM to_build WHERE ID=1495095 AND PLAN_ID=16998 AND SCENE_ID=283 AND STATUS='SUCCESS';"""))
    valid = sql("""SELECT COUNT(*) FROM to_scene_resource r JOIN to_vm v ON v.id=r.vm_id
        JOIN to_scene s ON s.id=r.scene_id JOIN ops_app_instance_config c ON c.id=18557
        JOIN ops_app a ON a.id=c.app_id WHERE r.ID=38519 AND r.RESOURCE_TYPE_ID=167 AND r.IS_VALID='Y'
        AND v.id=2969 AND v.ip='10.58.9.227' AND v.vm_group='TEST' AND v.IS_VALID='Y'
        AND s.id=283 AND s.scene_type='TEST' AND c.app_id=1532 AND c.jdk_version='JDK21'
        AND c.app_type='app' AND a.app_type='war8' AND a.jdk_version='JDK18';""")
    if valid != '1' or operator <= 0:
        raise ValueError('The scoped TEST configuration has changed')
    template = (SOURCE/'action.groovy').read_text()
    statements = ["SET @locked=GET_LOCK('theone-jdk21-order-environment',10)",'START TRANSACTION']
    for op in OPS:
        name = 'Phoenix Order JDK21 TEST '+op
        kind = 'jdk21_env_'+op
        script = template.replace('@OP@',op).replace('@OPERATOR@',str(operator))
        before,after = script.split('@PLAN@')
        body = "CONCAT(UNHEX('{}'),@plan,UNHEX('{}'))".format(before.encode().hex(),after.encode().hex())
        statements.extend([
            "INSERT INTO to_action_type(action_type,description,create_time,update_time,is_valid) "
            "SELECT '{n}','{m}',NOW(),NOW(),'Y' FROM DUAL WHERE @locked=1 AND NOT EXISTS("
            "SELECT 1 FROM to_action_type WHERE action_type='{n}')".format(n=name,m=DESCRIPTION),
            "SET @action=(SELECT ID FROM to_action_type WHERE action_type='{}' AND description='{}' AND is_valid='Y')".format(name,DESCRIPTION),
            "INSERT INTO to_plan(scene_id,plan_name,plan_content,create_time,update_time,object_id,object_type) "
            "SELECT 283,'{n}',CONCAT('38519|',@action),NOW(),NOW(),38519,'{k}' FROM DUAL WHERE @locked=1 AND @action>0 AND NOT EXISTS("
            "SELECT 1 FROM to_plan WHERE scene_id=283 AND object_type='{k}' AND object_id=38519)".format(n=name,k=kind),
            "SET @plan=(SELECT ID FROM to_plan WHERE scene_id=283 AND object_type='{}' AND object_id=38519 AND plan_content=CONCAT('38519|',@action))".format(kind),
            "INSERT INTO to_resource_action(resource_type_id,action_type_id,script_type,script_content,sort,description,create_time,update_time,is_valid) "
            "SELECT 167,@action,'GROOVY',{b},1,'{m}',NOW(),NOW(),'Y' FROM DUAL WHERE @locked=1 AND @plan>0 AND NOT EXISTS("
            "SELECT 1 FROM to_resource_action WHERE resource_type_id=167 AND action_type_id=@action)".format(b=body,m=DESCRIPTION),
            "SELECT '{op}',@action,@plan,SHA2(script_content,256) FROM to_resource_action WHERE @locked=1 "
            "AND resource_type_id=167 AND action_type_id=@action AND is_valid='Y' AND description='{m}'".format(op=op,m=DESCRIPTION),
        ])
    statements+=['COMMIT',"DO RELEASE_LOCK('theone-jdk21-order-environment')"]
    plans={}
    for row in sql(';\n'.join(statements)+';').splitlines():
        op, action, plan, digest = row.split('\t')
        expected=template.replace('@OP@',op).replace('@OPERATOR@',str(operator)).replace('@PLAN@',plan)
        if op not in OPS or op in plans or not all(re.fullmatch(r'[1-9][0-9]*',n) for n in (action,plan)):
            raise ValueError('Unexpected action or plan identifier')
        if hashlib.sha256(expected.encode()).hexdigest()!=digest:
            raise ValueError('Stored action does not match the intended implementation')
        plans[op]={'actionId':int(action),'planId':int(plan)}
    if len(plans)!=len(OPS):
        raise ValueError('Environment operation plan registration incomplete')
    group=grp.getgrnam('devops-jdk21-lab').gr_gid
    SCOPE.parent.mkdir(mode=0o750,exist_ok=True)
    os.chown(str(SCOPE.parent),0,group)
    SCOPE.parent.chmod(0o750)
    temporary=SCOPE.with_suffix('.tmp')
    temporary.write_text(json.dumps({'resourceId':RESOURCE,'operatorId':operator,'plans':plans})+'\n')
    os.chown(str(temporary),0,group)
    temporary.chmod(0o640)
    temporary.replace(SCOPE)
    print('Registered scoped plans:',plans)


if __name__=='__main__':
    main()
