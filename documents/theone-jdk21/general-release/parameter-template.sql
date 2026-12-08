-- Apply after product.sql. Register the fields needed by the shared application form
-- without dropping the original TEST and SIMULATION definitions or instance values.
CREATE TABLE IF NOT EXISTS ops_jdk21_parameter_template_extra (
    prop_id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB;

SET @template_lock = GET_LOCK('theone-jdk21-native-resource-props', 10);
START TRANSACTION;

CREATE TEMPORARY TABLE jdk21_parameter_template_missing AS
SELECT dst.id AS resource_type_id, canonical.prop_name,
       CASE WHEN canonical.prop_name IN ('other-app-params','other-jvm-params')
            THEN CONCAT(canonical.description, '此字段由生产发布读取，当前环境沿用目标机运行配置。')
            WHEN canonical.prop_name IN ('Xss', 'AddOpens') OR canonical.prop_name LIKE 'spring.cloud.nacos.%'
            THEN '模板字段。此环境的内置部署从目标机运行配置读取对应设置。'
            ELSE canonical.description END AS description
FROM to_resource_type src
JOIN to_resource_prop canonical ON canonical.resource_type_id=src.id AND canonical.is_valid='Y'
JOIN to_resource_type dst ON dst.is_valid='Y'
    AND dst.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation')
LEFT JOIN to_resource_prop existing ON existing.resource_type_id=dst.id AND existing.is_valid='Y'
    AND BINARY existing.prop_name=BINARY canonical.prop_name
WHERE @template_lock=1 AND src.resource_type_code='jdk21-managed-jar-product' AND src.is_valid='Y'
  AND canonical.prop_name<>'nacos.config.server.info'
  AND existing.id IS NULL;

INSERT INTO to_resource_prop
    (resource_type_id,prop_name,default_value,description,create_time,update_time,is_valid)
SELECT missing.resource_type_id,missing.prop_name,NULL,missing.description,NOW(),NOW(),'Y'
FROM jdk21_parameter_template_missing missing
WHERE NOT EXISTS (SELECT 1 FROM to_resource_prop existing WHERE existing.resource_type_id=missing.resource_type_id
                  AND BINARY existing.prop_name=BINARY missing.prop_name);

UPDATE to_resource_prop p
JOIN jdk21_parameter_template_missing missing ON p.resource_type_id=missing.resource_type_id
    AND BINARY p.prop_name=BINARY missing.prop_name
SET p.is_valid='Y',p.update_time=NOW()
WHERE NOT (p.is_valid <=> 'Y');

UPDATE to_resource_prop p
JOIN to_resource_type dst ON dst.id=p.resource_type_id AND dst.is_valid='Y'
    AND dst.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation')
JOIN to_resource_type src ON src.resource_type_code='jdk21-managed-jar-product' AND src.is_valid='Y'
JOIN to_resource_prop canonical ON canonical.resource_type_id=src.id AND canonical.is_valid='Y'
    AND BINARY canonical.prop_name=BINARY p.prop_name
SET p.default_value=CASE WHEN p.prop_name='dp_jobname' AND dst.resource_type_code='jdk21-managed-jar-test'
                         THEN 'JDK_21_Jar_TEST' ELSE canonical.default_value END,
    p.description=CASE WHEN p.prop_name='version_code' THEN canonical.description ELSE p.description END,
    p.update_time=NOW()
WHERE @template_lock=1 AND p.is_valid='Y' AND p.prop_name IN ('dp_jenkins_url','dp_jobname','version_code')
  AND (NOT (p.default_value <=> CASE WHEN p.prop_name='dp_jobname' AND dst.resource_type_code='jdk21-managed-jar-test'
                                   THEN 'JDK_21_Jar_TEST' ELSE canonical.default_value END)
       OR (p.prop_name='version_code' AND NOT (p.description <=> canonical.description)));

UPDATE to_resource_prop p
JOIN to_resource_type dst ON dst.id=p.resource_type_id AND dst.is_valid='Y'
    AND dst.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation')
SET p.is_valid='N',p.update_time=NOW()
WHERE @template_lock=1 AND p.is_valid='Y'
  AND p.prop_name IN ('log_level','ch1_topic','jdk_version','rsyncPassWord');

INSERT INTO ops_jdk21_parameter_template_extra (prop_id)
SELECT p.id FROM to_resource_prop p
JOIN jdk21_parameter_template_missing missing ON p.resource_type_id=missing.resource_type_id
    AND BINARY p.prop_name=BINARY missing.prop_name
ON DUPLICATE KEY UPDATE prop_id=VALUES(prop_id);

DROP TEMPORARY TABLE jdk21_parameter_template_missing;
COMMIT;
DO RELEASE_LOCK('theone-jdk21-native-resource-props');
