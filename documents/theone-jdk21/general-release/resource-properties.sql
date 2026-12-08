SET @property_lock = GET_LOCK('theone-jdk21-native-resource-props', 10);
START TRANSACTION;

INSERT INTO to_resource_prop
    (resource_type_id, prop_name, default_value, description, create_time, update_time, is_valid)
SELECT t.id, setting.name, '', setting.description, NOW(), NOW(), 'Y'
FROM to_resource_type t
CROSS JOIN (
    SELECT 'Xms' AS name, 'JVM 初始堆大小。启动和重启时读取，例如 256m。留空沿用 JDK 默认值。' AS description
    UNION ALL
    SELECT 'Xmx', 'JVM 最大堆大小。启动和重启时读取，例如 1g。留空沿用目标机运行配置。'
) setting
WHERE @property_lock = 1 AND t.is_valid = 'Y'
  AND t.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation')
  AND NOT EXISTS (SELECT 1 FROM to_resource_prop existing
                  WHERE existing.resource_type_id = t.id AND existing.prop_name = setting.name);

UPDATE to_resource_prop p JOIN to_resource_type t ON t.id = p.resource_type_id
SET p.is_valid = 'N', p.update_time = NOW()
WHERE @property_lock = 1 AND p.is_valid = 'Y' AND p.prop_name = 'MIDDLEWARE_HOST'
  AND t.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation');

-- Register the legacy Spring Boot field names for both JDK 21 resource types.
-- Unset defaults leave instance-specific values and the managed runtime configuration intact.
SET @legacy_type = (SELECT id FROM to_resource_type
                    WHERE id = 70 AND resource_type_code = 'springboot' AND is_valid = 'Y');
SET @legacy_count = (SELECT COUNT(DISTINCT prop_name) FROM to_resource_prop
                     WHERE resource_type_id = @legacy_type AND is_valid = 'Y');

INSERT INTO to_resource_prop
    (resource_type_id, prop_name, default_value, description, create_time, update_time, is_valid)
SELECT target.id, legacy.prop_name, NULL,
       CASE
           WHEN legacy.prop_name IN ('dp_username', 'dp_password')
               THEN '旧版兼容字段。JDK 21 作业和制品库的凭据由平台管理。'
           WHEN legacy.prop_name IN ('dp_jobname', 'dp_jenkins_url', 'dp_params')
               THEN '旧版兼容字段。JDK 21 构建使用当前环境对应的 Jenkins 作业和构建配置。'
           WHEN legacy.prop_name IN ('http1.1_port', 'appName', 'activeEnv', 'checkVersion')
               THEN '旧版兼容字段。JDK 21 运行和健康检查使用当前目标机的运行配置。'
           ELSE '旧版兼容字段。保存后的有效值可在自定义步骤中按属性名引用。'
       END,
       NOW(), NOW(), 'Y'
FROM to_resource_type target
JOIN to_resource_prop legacy ON legacy.resource_type_id = @legacy_type AND legacy.is_valid = 'Y'
WHERE @property_lock = 1 AND @legacy_count = 41 AND target.is_valid = 'Y'
  AND target.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation')
  AND legacy.prop_name NOT IN ('log_level','ch1_topic','jdk_version','rsyncPassWord','nacos.config.server.info')
  AND NOT EXISTS (SELECT 1 FROM to_resource_prop existing
                  WHERE existing.resource_type_id = target.id AND existing.prop_name = legacy.prop_name);

COMMIT;
DO RELEASE_LOCK('theone-jdk21-native-resource-props');
