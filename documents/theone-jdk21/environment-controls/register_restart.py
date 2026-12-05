"""Append a scoped restart resource with the four existing TheOne action types."""
import hashlib
import json
import re
from pathlib import Path

from register import sql

ROOT = Path('/opt/devops-jdk21-lab')
SOURCE = ROOT/'releases/environment-controls'
SCOPE = ROOT/'environment-controls/scope.json'
STAGED = SOURCE/'restart-scope.json'
TYPE = 'spring-boot-jdk21-test-order-restart'
RESOURCE = 'TEST-phoenix-order-JDK21-RESTART-1532'
PLAN_TYPE = 'jdk21_env_restart4'
MARK = 'phoenix-order JDK21 native restart'
STEPS = ((25,'pull-out'),(4,'stop'),(3,'start'),(24,'push-in'))


def script(template, phase, operator):
    return (template.replace('environment.py @OP@','restart.py @OP@')
            .replace('get("_sceneResourceId")=="38519"','get("_sceneResourceId")=="@RESOURCE@"')
            .replace('@OP@',phase).replace('@OPERATOR@',str(operator)))


def main():
    scope=json.loads(SCOPE.read_text())
    operator=scope['operatorId']
    assert scope['resourceId']==38519 and type(operator) is int and operator>0
    assert scope.get('legacyRestartPlanId',scope['plans']['restart']['planId'])==17000
    template=(SOURCE/'action.groovy').read_text()
    assert template.count('environment.py @OP@')==1
    assert template.count('get("_sceneResourceId")=="38519"')==1
    content="CONCAT("+",',JOIN,',".join("CONCAT(@resource,'|{}')".format(action) for action,_ in STEPS)+")"
    statements=[
        "SET @locked=GET_LOCK('theone-jdk21-order-restart',10)",'START TRANSACTION',
        "SET @valid=(@locked=1 AND (SELECT COUNT(*) FROM to_scene_resource r JOIN to_vm v ON v.id=r.vm_id "
        "JOIN to_scene s ON s.id=r.scene_id JOIN ops_app_instance_config c ON c.id=18557 "
        "WHERE r.id=38519 AND r.scene_id=283 AND r.is_valid='Y' AND r.resource_type_id=167 "
        "AND v.id=2969 AND v.ip='10.58.9.227' AND v.is_valid='Y' AND s.scene_type='TEST' "
        "AND c.app_id=1532 AND c.app_type='app' AND c.jdk_version='JDK21')=1)",
        "INSERT INTO to_resource_type(resource_type_name,resource_type_code,restart_sort,description,create_time,update_time,is_valid,icon) "
        "SELECT 'Phoenix Order JDK21 TEST restart','{t}',restart_sort,'{m}',NOW(),NOW(),'Y',icon "
        "FROM to_resource_type WHERE id=167 AND @valid AND NOT EXISTS("
        "SELECT 1 FROM to_resource_type WHERE resource_type_code='{t}')".format(t=TYPE,m=MARK),
        "SET @type=(SELECT id FROM to_resource_type WHERE resource_type_code='{}' AND description='{}' AND is_valid='Y')".format(TYPE,MARK),
        "INSERT INTO to_scene_resource(scene_id,vm_id,resource_type_id,resource_name,description,create_time,update_time,is_valid) "
        "SELECT 283,2969,@type,'{r}','{m}',NOW(),NOW(),'Y' FROM DUAL WHERE @valid AND @type>0 AND NOT EXISTS("
        "SELECT 1 FROM to_scene_resource WHERE resource_type_id=@type OR resource_name='{r}')".format(r=RESOURCE,m=MARK),
        "SET @resource=(SELECT id FROM to_scene_resource WHERE scene_id=283 AND vm_id=2969 AND resource_type_id=@type "
        "AND resource_name='{}' AND description='{}' AND is_valid='Y')".format(RESOURCE,MARK),
        "INSERT INTO to_resource_prop(resource_type_id,prop_name,default_value,description,create_time,update_time,is_valid) "
        "SELECT @type,p.prop_name,p.default_value,'{}',NOW(),NOW(),'Y' FROM to_resource_prop p "
        "WHERE p.resource_type_id=167 AND p.is_valid='Y' AND @valid AND @resource>0 AND NOT EXISTS("
        "SELECT 1 FROM to_resource_prop existing WHERE existing.resource_type_id=@type AND existing.prop_name=p.prop_name)".format(MARK),
        'SET @content='+content,
        "INSERT INTO to_plan(scene_id,plan_name,plan_content,create_time,update_time,object_id,object_type) "
        "SELECT 283,'Phoenix Order JDK21 TEST restart',@content,NOW(),NOW(),@resource,'{kind}' FROM DUAL "
        "WHERE @valid AND @resource>0 AND NOT EXISTS(SELECT 1 FROM to_plan WHERE scene_id=283 AND object_type='{kind}' "
        "AND object_id=@resource)".format(kind=PLAN_TYPE),
        "SET @plan=(SELECT id FROM to_plan WHERE scene_id=283 AND object_id=@resource AND object_type='{}' AND plan_content=@content)".format(PLAN_TYPE),
    ]
    for action,phase in STEPS:
        prefix,remainder=script(template,phase,operator).split('@RESOURCE@')
        middle,suffix=remainder.split('@PLAN@')
        body="CONCAT(UNHEX('{}'),@resource,UNHEX('{}'),@plan,UNHEX('{}'))".format(
                prefix.encode().hex(),middle.encode().hex(),suffix.encode().hex())
        statements.extend([
            "INSERT INTO to_resource_action(resource_type_id,action_type_id,script_type,script_content,sort,description,create_time,update_time,is_valid) "
            "SELECT @type,{a},'GROOVY',{b},1,'{m}',NOW(),NOW(),'Y' FROM DUAL WHERE @valid AND @plan>0 AND NOT EXISTS("
            "SELECT 1 FROM to_resource_action WHERE resource_type_id=@type AND action_type_id={a})".format(a=action,b=body,m=MARK),
            "SELECT @type,@resource,@plan,{a},SHA2(script_content,256) FROM to_resource_action WHERE @valid "
            "AND resource_type_id=@type AND action_type_id={a} AND is_valid='Y' AND description='{m}'".format(a=action,m=MARK),
        ])
    statements+=['COMMIT',"DO RELEASE_LOCK('theone-jdk21-order-restart')"]
    records=sql(';\n'.join(statements)+';').splitlines()
    assert len(records)==len(STEPS)
    identities=set()
    for row,(action,phase) in zip(records,STEPS):
        kind,resource,plan,actual,digest=row.split('\t')
        assert int(actual)==action and all(re.fullmatch(r'[1-9][0-9]*',n) for n in (kind,resource,plan))
        expected=script(template,phase,operator).replace('@RESOURCE@',resource).replace('@PLAN@',plan)
        assert hashlib.sha256(expected.encode()).hexdigest()==digest
        identities.add((int(kind),int(resource),int(plan)))
    (kind,resource,plan),=identities
    scope['legacyRestartPlanId']=17000
    scope['plans']['restart']={'planId':plan,'resourceId':resource,'resourceTypeId':kind}
    STAGED.write_text(json.dumps(scope,sort_keys=True)+'\n')
    print('Native restart resource {}, plan {}, actions 25,4,3,24'.format(resource,plan))


if __name__=='__main__':
    main()
