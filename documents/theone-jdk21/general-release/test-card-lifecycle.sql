CREATE TABLE IF NOT EXISTS ops_jdk21_test_detached_card (
    config_id BIGINT NOT NULL,
    ip VARCHAR(15) CHARACTER SET ascii NOT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    PRIMARY KEY (config_id, ip)
) ENGINE=InnoDB;

-- Recover the two already-detached phoenix-product TEST targets from their recorded builds.
INSERT IGNORE INTO ops_jdk21_test_detached_card (config_id, ip)
SELECT DISTINCT c.id, v.ip
FROM ops_app_instance_config c
JOIN to_plan p ON p.object_id = c.id AND p.object_type IN ('jdk21_test_deploy','jdk21_test_restart','jdk21_test_stop')
JOIN to_scene_resource r ON r.scene_id = p.scene_id AND r.resource_name = CONCAT('JDK21-TEST-config-', c.id, '-', r.vm_id)
JOIN to_vm v ON v.id = r.vm_id AND v.vm_group = 'TEST'
WHERE c.id = 18473 AND c.app_id = 1508
    AND LOWER(c.app_type) = 'app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21')
    AND IS_IPV4(v.ip) AND FIND_IN_SET(v.ip, REPLACE(COALESCE(c.ips, ''), ' ', '')) = 0
    AND EXISTS (SELECT 1 FROM to_build b WHERE b.plan_id = p.id
                AND b.description REGEXP CONCAT('(^|,)', r.id, '[|][0-9]+(,|$)'))
    AND NOT EXISTS (SELECT 1 FROM ops_app_deploy d WHERE d.config_id = c.id
                    AND d.app_id = c.app_id AND d.app_env = 'TEST' AND d.ip = v.ip);
