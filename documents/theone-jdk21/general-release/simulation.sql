CREATE TABLE IF NOT EXISTS ops_simulation_instance_config (
    deploy_id BIGINT NOT NULL,
    app_id BIGINT NOT NULL,
    app_type VARCHAR(32) NOT NULL,
    jdk_version VARCHAR(16) NOT NULL,
    vcs VARCHAR(8) NOT NULL,
    repository VARCHAR(512) NOT NULL,
    pom VARCHAR(340) NOT NULL,
    goals VARCHAR(512) NOT NULL,
    updated_by BIGINT NOT NULL,
    PRIMARY KEY (deploy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ops_simulation_release_request (
    id BIGINT NOT NULL AUTO_INCREMENT,
    deploy_id BIGINT NOT NULL,
    app_id BIGINT NOT NULL,
    resource_id BIGINT NOT NULL,
    repository VARCHAR(512),
    pom VARCHAR(340),
    validated_source TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY sim_release_target (deploy_id, resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

START TRANSACTION;
INSERT INTO to_resource_type
    (resource_type_name,resource_type_code,restart_sort,description,create_time,update_time,is_valid,icon)
SELECT 'JDK 21 JAR SIMULATION deployment','jdk21-managed-jar-simulation',src.restart_sort,
       'JDK 21 JAR SIMULATION deployment',NOW(),NOW(),'Y',src.icon
FROM to_resource_type src
WHERE src.resource_type_code='jdk21-managed-jar-test' AND src.is_valid='Y'
  AND NOT EXISTS (SELECT 1 FROM to_resource_type t WHERE t.resource_type_code='jdk21-managed-jar-simulation');

INSERT INTO to_resource_action
    (resource_type_id,action_type_id,script_type,script_content,sort,description,create_time,update_time,is_valid)
SELECT dst.id,a.action_type_id,a.script_type,
       REPLACE(REPLACE(REPLACE(a.script_content,'Jdk21TestAction.execute(','DeployJarAppWithJDK21.executeTest('),
               'import com.lvmama.ops.deploy.extra.Jdk21TestAction','import com.lvmama.ops.deploy.extra.DeployJarAppWithJDK21'),
               'DeployJarAppWithJDK21.executeTest(','DeployJarAppWithJDK21.executeSimulation('),a.sort,
       'JDK 21 JAR SIMULATION deployment',NOW(),NOW(),'Y'
FROM to_resource_action a
JOIN to_resource_type src ON src.id=a.resource_type_id AND src.resource_type_code='jdk21-managed-jar-test' AND src.is_valid='Y'
JOIN to_resource_type dst ON dst.resource_type_code='jdk21-managed-jar-simulation' AND dst.is_valid='Y'
WHERE a.is_valid='Y' AND a.action_type_id IN (1,8,19,5,20,11,18,25,4,3,24)
  AND (LOCATE('Jdk21TestAction.execute(',a.script_content)>0
       OR LOCATE('DeployJarAppWithJDK21.executeTest(',a.script_content)>0)
  AND NOT EXISTS (SELECT 1 FROM to_resource_action existing
                  WHERE existing.resource_type_id=dst.id
                    AND existing.action_type_id=a.action_type_id AND existing.is_valid='Y');
COMMIT;
