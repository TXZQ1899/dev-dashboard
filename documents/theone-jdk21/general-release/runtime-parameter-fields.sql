-- Narrow migration for existing JDK 21 resource types. Scene values are saved by TheOne.
SET @template_lock = GET_LOCK('theone-jdk21-native-resource-props', 10);
START TRANSACTION;

SET @extra_jvm_description = '支持的 JVM 系统属性，在 -jar 前传入，以空格分隔。支持 LOG_HOME、catalina.base、catalina.home、java.io.tmpdir（/opt 下的路径）、anchor.domainName、spring.cloud.inetutils.preferred-networks、java.awt.headless，以及运行时固定的编码、时区和随机源。';

INSERT INTO to_resource_prop
    (resource_type_id,prop_name,default_value,description,create_time,update_time,is_valid)
SELECT t.id,'extraJvmOpts',NULL,@extra_jvm_description,NOW(),NOW(),'Y'
FROM to_resource_type t
WHERE @template_lock=1 AND t.is_valid='Y' AND t.resource_type_code IN
      ('jdk21-managed-jar-test','jdk21-managed-jar-simulation','jdk21-managed-jar-product')
  AND NOT EXISTS (SELECT 1 FROM to_resource_prop p WHERE p.resource_type_id=t.id AND p.prop_name='extraJvmOpts');

UPDATE to_resource_prop p
JOIN to_resource_type t ON t.id=p.resource_type_id AND t.is_valid='Y'
    AND t.resource_type_code IN ('jdk21-managed-jar-test','jdk21-managed-jar-simulation','jdk21-managed-jar-product')
SET p.description=CASE p.prop_name
    WHEN 'activeEnv' THEN 'Spring profile。测试为 test，生产为 prod，仿真可选 uat 或 test，仿真留空时自动选择。'
    WHEN 'extraJvmOpts' THEN @extra_jvm_description
    WHEN 'Xss' THEN 'JVM 线程栈大小，例如 512k。'
    WHEN 'AddOpens' THEN 'JDK 模块开放，填写 module/package=ALL-UNNAMED，多个条目以逗号分隔。'
    WHEN 'other-app-params' THEN '附加 Spring Boot 参数，填写 name=value，多个条目用中英文逗号分隔。'
    WHEN 'other-jvm-params' THEN '附加 JVM GC 和 Heap Dump 参数，填写 +UseG1GC 或 MaxRAMPercentage=50.0 等，多个条目用中英文逗号分隔。'
    WHEN 'spring.cloud.nacos.config.server-addr' THEN 'Nacos 配置中心地址。'
    WHEN 'spring.cloud.nacos.config.namespace' THEN 'Nacos 配置中心命名空间。'
    WHEN 'spring.cloud.nacos.config.group' THEN 'Nacos 配置中心分组。'
    WHEN 'spring.cloud.nacos.discovery.server-addr' THEN 'Nacos 服务注册中心地址。'
    WHEN 'spring.cloud.nacos.discovery.namespace' THEN 'Nacos 服务注册命名空间。'
    WHEN 'spring.cloud.nacos.discovery.group' THEN 'Nacos 服务注册分组。'
    END, p.update_time=NOW()
WHERE @template_lock=1 AND p.is_valid='Y' AND p.prop_name IN
    ('activeEnv','extraJvmOpts','Xss','AddOpens','other-app-params','other-jvm-params',
     'spring.cloud.nacos.config.server-addr','spring.cloud.nacos.config.namespace','spring.cloud.nacos.config.group',
     'spring.cloud.nacos.discovery.server-addr','spring.cloud.nacos.discovery.namespace','spring.cloud.nacos.discovery.group');

COMMIT;
DO RELEASE_LOCK('theone-jdk21-native-resource-props');
