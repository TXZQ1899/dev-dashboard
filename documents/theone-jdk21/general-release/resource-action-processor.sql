START TRANSACTION;

UPDATE to_resource_action a JOIN to_resource_type t ON t.id=a.resource_type_id
SET a.script_content=REPLACE(REPLACE(a.script_content,
        'import com.lvmama.ops.deploy.extra.Jdk21TestAction',
        'import com.lvmama.ops.deploy.extra.DeployJarAppWithJDK21'),
        'Jdk21TestAction.execute(', 'DeployJarAppWithJDK21.executeTest(')
WHERE t.resource_type_code='jdk21-managed-jar-test' AND t.is_valid='Y' AND a.is_valid='Y'
  AND a.script_type='GROOVY' AND LOCATE('Jdk21TestAction.execute(',a.script_content)>0;

UPDATE to_resource_action a JOIN to_resource_type t ON t.id=a.resource_type_id
SET a.script_content=REPLACE(REPLACE(a.script_content,
        'import com.lvmama.ops.deploy.extra.Jdk21TestAction',
        'import com.lvmama.ops.deploy.extra.DeployJarAppWithJDK21'),
        'Jdk21TestAction.executeSimulation(', 'DeployJarAppWithJDK21.executeSimulation(')
WHERE t.resource_type_code='jdk21-managed-jar-simulation' AND t.is_valid='Y' AND a.is_valid='Y'
  AND a.script_type='GROOVY' AND LOCATE('Jdk21TestAction.executeSimulation(',a.script_content)>0;

COMMIT;
