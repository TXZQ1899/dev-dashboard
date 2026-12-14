-- kong_upstreams: existing upstream names, NONE, or CREATE:/gateway-path.
-- port is an optional override of the application's HTTP port.
CREATE TABLE IF NOT EXISTS ops_jdk21_product_config (
    deploy_id BIGINT NOT NULL,
    port INT DEFAULT NULL,
    kong_upstreams VARCHAR(1000) NOT NULL,
    PRIMARY KEY (deploy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @jdk21_product_port_migration = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ops_jdk21_product_config'
      AND COLUMN_NAME = 'port' AND IS_NULLABLE = 'NO'
), 'ALTER TABLE ops_jdk21_product_config MODIFY COLUMN port INT DEFAULT NULL, ALGORITHM=INPLACE, LOCK=NONE', 'DO 0');
PREPARE jdk21_product_port_migration FROM @jdk21_product_port_migration;
EXECUTE jdk21_product_port_migration;
DEALLOCATE PREPARE jdk21_product_port_migration;

CREATE TABLE IF NOT EXISTS ops_jdk21_product_release (
    id BIGINT NOT NULL AUTO_INCREMENT,
    app_id BIGINT NOT NULL,
    version_id BIGINT NOT NULL,
    code_version VARCHAR(255) NOT NULL,
    user_id BIGINT NOT NULL,
    sha256 CHAR(64) NULL,
    PRIMARY KEY (id),
    KEY product_release_app (app_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ops_jdk21_product_release_target (
    release_id BIGINT NOT NULL,
    deploy_id BIGINT NOT NULL,
    resource_id BIGINT NOT NULL,
    port INT NOT NULL,
    kong_upstreams VARCHAR(1000) NOT NULL,
    published_at DATETIME NULL,
    PRIMARY KEY (release_id, deploy_id),
    KEY product_release_deploy (deploy_id, release_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

START TRANSACTION;

INSERT INTO to_resource_type
    (resource_type_name,resource_type_code,restart_sort,description,create_time,update_time,is_valid,icon)
SELECT 'JDK 21 JAR PRODUCT deployment','jdk21-managed-jar-product',src.restart_sort,
       'JDK 21 JAR PRODUCT deployment',NOW(),NOW(),'Y',src.icon
FROM to_resource_type src
WHERE src.resource_type_code='jdk21-managed-jar-simulation' AND src.is_valid='Y'
  AND NOT EXISTS (SELECT 1 FROM to_resource_type t WHERE t.resource_type_code='jdk21-managed-jar-product');

INSERT INTO to_resource_action
    (resource_type_id,action_type_id,script_type,script_content,sort,description,create_time,update_time,is_valid)
SELECT dst.id,step.id,'GROOVY',
       'import com.lvmama.ops.deploy.extra.DeployJarAppWithJDK21
import com.lvmama.theone.build.entity.ToVm
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender
import com.lvmama.theone.build.vo.ScriptResult
ScriptResult execute(Map<String, String> properties, ToVm vm, SceneResourceActionLogFileAppender log) {
    return DeployJarAppWithJDK21.executeProduct(properties, vm, log)
}',
       1,'JDK 21 JAR PRODUCT deployment',NOW(),NOW(),'Y'
FROM to_action_type step
JOIN to_resource_type dst ON dst.resource_type_code='jdk21-managed-jar-product' AND dst.is_valid='Y'
WHERE step.id IN (1,20,18,25,4,3,6,24)
  AND NOT EXISTS (SELECT 1 FROM to_resource_action existing
                  WHERE existing.resource_type_id=dst.id
                    AND existing.action_type_id=step.id AND existing.is_valid='Y');

-- Define the shared parameter names and the managed Jenkins defaults.
CREATE TEMPORARY TABLE jdk21_product_parameter_template (
    prop_name VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin PRIMARY KEY,
    description VARCHAR(255) CHARACTER SET utf8mb4 NULL,
    default_value VARCHAR(255) CHARACTER SET utf8mb4 NULL
);

INSERT INTO jdk21_product_parameter_template (prop_name,description) VALUES
    ('http1.1_port', NULL),
    ('PROP_NAME_REMOTE_FILE_PATH', NULL),
    ('targetTomcatFolderName', NULL),
    ('server_xml_docBase', NULL),
    ('server_xml_displayName', NULL),
    ('server_xml_path', NULL),
    ('dp_jenkins_url', NULL),
    ('dp_jobname', NULL),
    ('dp_params', NULL),
    ('http_install_url', NULL),
    ('version_code', '应用最近一次已部署的生产版本，由发布记录提供。'),
    ('cur_app_name', NULL),
    ('appName', NULL),
    ('checkVersion', NULL),
    ('activeEnv', 'Spring profile。测试为 test，生产为 prod，仿真可选 uat 或 test，仿真留空时自动选择。'),
    ('kongApi', NULL),
    ('kongEnv', NULL),
    ('Xms', 'JDK 21 初始堆大小，例如 2g。'),
    ('Xmx', 'JDK 21 最大堆大小，例如 2g。'),
    ('Xss', 'JVM 线程栈大小，例如 512k。留空使用 JDK 默认值。'),
    ('AddOpens', 'JDK 模块开放，填写 module/package=ALL-UNNAMED，多个条目以逗号分隔。'),
    ('spring.cloud.nacos.config.server-addr', 'Nacos 配置中心地址。'),
    ('spring.cloud.nacos.config.namespace', 'Nacos 配置中心命名空间。'),
    ('spring.cloud.nacos.config.group', 'Nacos 配置中心分组。'),
    ('spring.cloud.nacos.discovery.server-addr', 'Nacos 服务注册中心地址。'),
    ('spring.cloud.nacos.discovery.namespace', 'Nacos 服务注册命名空间。'),
    ('spring.cloud.nacos.discovery.group', 'Nacos 服务注册分组。'),
    ('other-app-params', '附加 Spring Boot 参数，填写 name=value，多个条目用中英文逗号分隔。'),
    ('other-jvm-params', '附加 JVM GC 和 Heap Dump 参数，填写 +UseG1GC 或 MaxRAMPercentage=50.0 等，多个条目用中英文逗号分隔。'),
    ('extraJvmOpts', '支持的 JVM 系统属性，在 -jar 前传入，以空格分隔。支持 LOG_HOME、catalina.base、catalina.home、java.io.tmpdir（/opt 下的路径）、anchor.domainName、spring.cloud.inetutils.preferred-networks、java.awt.headless，以及运行时固定的编码、时区和随机源。');

UPDATE jdk21_product_parameter_template
SET default_value=CASE prop_name
    WHEN 'dp_jenkins_url' THEN CONCAT('http:',CHAR(92),'/',CHAR(92),'/10.58.9.227:8080',CHAR(92),'/')
    WHEN 'dp_jobname' THEN 'JDK_21_Jar_SIMULATION'
END
WHERE prop_name IN ('dp_jenkins_url','dp_jobname');

INSERT INTO to_resource_prop
    (resource_type_id,prop_name,default_value,description,create_time,update_time,is_valid)
SELECT dst.id,setting.prop_name,setting.default_value,setting.description,NOW(),NOW(),'Y'
FROM to_resource_type dst
CROSS JOIN jdk21_product_parameter_template setting
WHERE dst.resource_type_code='jdk21-managed-jar-product' AND dst.is_valid='Y'
  AND NOT EXISTS (SELECT 1 FROM to_resource_prop existing
                  WHERE existing.resource_type_id=dst.id AND BINARY existing.prop_name=BINARY setting.prop_name);

-- Retain existing property IDs and historical resource values when retiring definitions.
UPDATE to_resource_prop p
JOIN to_resource_type dst ON dst.id=p.resource_type_id
LEFT JOIN jdk21_product_parameter_template setting ON BINARY p.prop_name=BINARY setting.prop_name
SET p.is_valid=IF(setting.prop_name IS NULL,'N','Y'),
    p.default_value=CASE WHEN setting.prop_name IN ('dp_jenkins_url','dp_jobname','version_code')
                         THEN setting.default_value ELSE p.default_value END,
    p.description=CASE WHEN setting.prop_name='version_code' THEN setting.description ELSE p.description END,
    p.update_time=NOW()
WHERE dst.resource_type_code='jdk21-managed-jar-product' AND dst.is_valid='Y'
  AND (NOT (p.is_valid <=> IF(setting.prop_name IS NULL,'N','Y'))
       OR (setting.prop_name IN ('dp_jenkins_url','dp_jobname','version_code')
           AND NOT (p.default_value <=> setting.default_value))
       OR (setting.prop_name='version_code' AND NOT (p.description <=> setting.description)));

DROP TEMPORARY TABLE jdk21_product_parameter_template;

COMMIT;
