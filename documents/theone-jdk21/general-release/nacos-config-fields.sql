-- Apply after product.sql and parameter-template.sql. Leave legacy resource types intact.
SET @nacos_lock = GET_LOCK('theone-jdk21-native-resource-props', 10);
START TRANSACTION;

CREATE TEMPORARY TABLE jdk21_nacos_values AS
SELECT r.id AS resource_id, v.id AS legacy_id, typed.id AS prop_id, typed.prop_name, v.creator_id,
       CONCAT(' ', REPLACE(REPLACE(REPLACE(v.config_value, CHAR(9), ' '), CHAR(10), ' '), CHAR(13), ' ')) AS raw_value,
       CONCAT(' -D', typed.prop_name, '=') AS token
FROM to_scene_resource r
JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y'
JOIN to_resource_prop legacy ON legacy.resource_type_id=t.id AND legacy.prop_name='nacos.config.server.info'
JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=legacy.id AND v.is_valid='Y'
JOIN to_resource_prop typed ON typed.resource_type_id=t.id AND typed.is_valid='Y'
  AND typed.prop_name IN ('spring.cloud.nacos.config.server-addr', 'spring.cloud.nacos.config.namespace', 'spring.cloud.nacos.config.group')
WHERE @nacos_lock=1 AND r.is_valid='Y'
  AND t.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation', 'jdk21-managed-jar-product')
  AND TRIM(COALESCE(v.config_value,''))<>'';

-- Require one source and one definition for each destination before writing.
CREATE TEMPORARY TABLE jdk21_nacos_migration (
    resource_id BIGINT NOT NULL, legacy_id BIGINT NOT NULL, prop_id BIGINT NOT NULL,
    prop_name VARCHAR(128) NOT NULL, creator_id BIGINT, config_value VARCHAR(512) NOT NULL,
    PRIMARY KEY (resource_id, prop_name)
) ENGINE=InnoDB;

INSERT INTO jdk21_nacos_migration
SELECT parsed.resource_id,parsed.legacy_id,parsed.prop_id,parsed.prop_name,parsed.creator_id,parsed.config_value
FROM (
    SELECT resource_id,legacy_id,prop_id,prop_name,creator_id,
           SUBSTRING_INDEX(SUBSTRING_INDEX(raw_value,token,-1),' ',1) AS config_value
    FROM jdk21_nacos_values
    WHERE LENGTH(raw_value)-LENGTH(REPLACE(raw_value,token,''))=LENGTH(token)
) parsed
WHERE (parsed.prop_name='spring.cloud.nacos.config.server-addr'
       AND CHAR_LENGTH(parsed.config_value)<=512 AND BINARY parsed.config_value REGEXP '^[A-Za-z0-9][A-Za-z0-9:./,_-]*$')
   OR (parsed.prop_name<>'spring.cloud.nacos.config.server-addr'
       AND CHAR_LENGTH(parsed.config_value)<=128 AND BINARY parsed.config_value REGEXP '^[A-Za-z0-9_.-]+$');

UPDATE to_scene_resource_prop v
JOIN jdk21_nacos_migration m ON m.resource_id=v.resource_id AND m.prop_id=v.prop_id
SET v.config_value=m.config_value,v.update_time=NOW()
WHERE v.is_valid='Y' AND TRIM(COALESCE(v.config_value,''))='';

INSERT INTO to_scene_resource_prop (resource_id,prop_id,config_value,creator_id,create_time,update_time,is_valid)
SELECT m.resource_id,m.prop_id,m.config_value,m.creator_id,NOW(),NOW(),'Y'
FROM jdk21_nacos_migration m
WHERE NOT EXISTS (SELECT 1 FROM to_scene_resource_prop v WHERE v.resource_id=m.resource_id AND v.prop_id=m.prop_id);

-- Keep the original values for audit, but prevent a second migration from filling a field
-- that an operator clears after reviewing the new parameters.
UPDATE to_scene_resource_prop v
JOIN (SELECT DISTINCT legacy_id FROM jdk21_nacos_migration) m ON m.legacy_id=v.id
SET v.is_valid='N',v.update_time=NOW()
WHERE v.is_valid='Y';

UPDATE to_resource_prop p
JOIN to_resource_type t ON t.id=p.resource_type_id AND t.is_valid='Y'
SET p.is_valid='N',p.update_time=NOW()
WHERE @nacos_lock=1 AND p.is_valid='Y' AND p.prop_name='nacos.config.server.info'
  AND t.resource_type_code IN ('jdk21-managed-jar-test', 'jdk21-managed-jar-simulation', 'jdk21-managed-jar-product');

SELECT 'JDK21_NACOS_TYPED_VALUES',COUNT(*),COUNT(DISTINCT resource_id) FROM jdk21_nacos_migration;
DROP TEMPORARY TABLE jdk21_nacos_migration;
DROP TEMPORARY TABLE jdk21_nacos_values;
COMMIT;
DO RELEASE_LOCK('theone-jdk21-native-resource-props');
