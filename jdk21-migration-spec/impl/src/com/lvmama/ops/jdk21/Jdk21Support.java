package com.lvmama.ops.jdk21;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.theone.build.util.DBPropertyUtil;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * JDK21 能力的公共支撑：数据源、属性、应用/实例、场景与资源查询。
 * 只做只读查询与必要的资源行维护，不改变原生部署主流程。
 */
public final class Jdk21Support {

    private static final Logger log = LoggerFactory.getLogger(Jdk21Support.class);
    private static volatile JdbcTemplate jdbcTemplate;

    private Jdk21Support() {
    }

    public static JdbcTemplate jdbc() {
        JdbcTemplate tpl = jdbcTemplate;
        if (tpl == null) {
            synchronized (Jdk21Support.class) {
                tpl = jdbcTemplate;
                if (tpl == null) {
                    DataSource ds = (DataSource) SpringUtil.getBean("dataSource");
                    tpl = new JdbcTemplate(ds);
                    jdbcTemplate = tpl;
                }
            }
        }
        return tpl;
    }

    public static String property(String name, String defaultValue) {
        String value = null;
        try {
            value = DBPropertyUtil.getProperty(name);
        } catch (RuntimeException e) {
            log.warn("读取平台属性失败: " + name, e);
        }
        return isEmpty(value) ? defaultValue : value.trim();
    }

    public static boolean isEmpty(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static boolean isJdk21(String jdkVersion) {
        if (jdkVersion == null) {
            return false;
        }
        String v = jdkVersion.trim();
        return Jdk21Const.JDK21.equalsIgnoreCase(v) || "21".equals(v) || v.toUpperCase().contains("21");
    }

    public static OpsAppEntity app(Long appId) {
        if (appId == null) {
            return null;
        }
        return SpringUtil.getBean(OpsAppService.class).findOne(appId);
    }

    public static OpsAppInstanceConfig config(Long configId) {
        if (configId == null) {
            return null;
        }
        return SpringUtil.getBean(OpsAppInstanceConfigService.class).findOne(configId);
    }

    public static List<OpsAppInstanceConfig> configsOfApp(Long appId) {
        List<OpsAppInstanceConfig> list = SpringUtil.getBean(OpsAppInstanceConfigService.class).findByAppId(appId);
        return list == null ? Collections.<OpsAppInstanceConfig>emptyList() : list;
    }

    public static Long sceneId(String sceneType) {
        List<Long> ids = jdbc().queryForList(
                "SELECT id FROM to_scene WHERE scene_type=? AND is_valid='Y' ORDER BY id DESC LIMIT 1",
                Long.class, sceneType);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public static Long resourceTypeId(String code) {
        List<Long> ids = jdbc().queryForList(
                "SELECT id FROM to_resource_type WHERE resource_type_code=? AND is_valid='Y' ORDER BY id DESC LIMIT 1",
                Long.class, code);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public static Long vmIdByIp(String ip) {
        List<Long> ids = jdbc().queryForList(
                "SELECT id FROM to_vm WHERE ip=? ORDER BY id DESC LIMIT 1", Long.class, ip);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public static String ipOfVm(Long vmId) {
        List<String> ips = jdbc().queryForList(
                "SELECT ip FROM to_vm WHERE id=?", String.class, vmId);
        return ips.isEmpty() ? null : ips.get(0);
    }

    public static List<Long> vmIdsOf(String vmIds) {
        List<Long> result = new ArrayList<Long>();
        if (isEmpty(vmIds)) {
            return result;
        }
        String[] parts = vmIds.split(",");
        for (String part : parts) {
            String value = part.trim();
            if (value.matches("[1-9][0-9]{0,17}")) {
                result.add(Long.valueOf(value));
            }
        }
        return result;
    }

    public static List<Long> vmIdsByIps(String ips) {
        List<Long> result = new ArrayList<Long>();
        if (isEmpty(ips)) {
            return result;
        }
        for (String part : ips.split(",")) {
            String ip = part.trim();
            if (ip.isEmpty()) {
                continue;
            }
            Long vmId = vmIdByIp(ip);
            if (vmId != null && !result.contains(vmId)) {
                result.add(vmId);
            }
        }
        return result;
    }

    public static Long findResource(Long sceneId, Long vmId, Long typeId, String resourceName) {
        List<Long> ids = jdbc().queryForList(
                "SELECT id FROM to_scene_resource WHERE scene_id=? AND vm_id=? AND resource_type_id=? "
                        + "AND resource_name=? AND is_valid='Y' ORDER BY id DESC LIMIT 1",
                Long.class, sceneId, vmId, typeId, resourceName);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public static Map<String, String> resourceProps(Long resourceId) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        List<Map<String, Object>> rows = jdbc().queryForList(
                "SELECT p.prop_name, v.config_value FROM to_scene_resource_prop v "
                        + "JOIN to_resource_prop p ON p.id=v.prop_id "
                        + "WHERE v.resource_id=? AND v.is_valid='Y' AND p.is_valid='Y' ORDER BY p.id",
                resourceId);
        for (Map<String, Object> row : rows) {
            Object name = row.get("prop_name");
            Object value = row.get("config_value");
            if (name != null) {
                result.put(String.valueOf(name), value == null ? "" : String.valueOf(value));
            }
        }
        return result;
    }

    public static String resourceTypeCode(Long resourceTypeId) {
        List<String> codes = jdbc().queryForList(
                "SELECT resource_type_code FROM to_resource_type WHERE id=?", String.class, resourceTypeId);
        return codes.isEmpty() ? null : codes.get(0);
    }

    /** 目标机上的部署执行器脚本，以内嵌资源方式随补丁发布。 */
    public static byte[] targetScript() {
        try {
            java.io.InputStream in = Jdk21Support.class.getResourceAsStream(
                    "/com/lvmama/ops/jdk21/extra/jdk21-test-target.sh");
            if (in == null) {
                throw new IllegalStateException("JDK21 目标机脚本未随应用发布（jdk21-test-target.sh）");
            }
            try {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } finally {
                in.close();
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读取 JDK21 目标机脚本失败", e);
        }
    }

    public static String shellQuote(String value) {
        if (value == null) {
            return "''";
        }
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    public static String normalizeJdk(String value) {
        if (isEmpty(value)) {
            return Jdk21Const.JDK21;
        }
        String v = value.trim();
        if (v.contains("21")) {
            return Jdk21Const.JDK21;
        }
        return v;
    }

    /** 部署单是否属于 JDK21：以实例版本为准，回退到应用版本意图。 */
    public static boolean isJdk21Deploy(com.lvmama.ops.deploy.entity.OpsAppDeployEntity deploy) {
        if (deploy == null) {
            return false;
        }
        OpsAppInstanceConfig config = config(deploy.getConfigId());
        if (config != null && isJdk21(config.getJdkVersion())) {
            return true;
        }
        OpsAppEntity app = app(deploy.getAppId());
        return app != null && isJdk21(app.getJdkVersion());
    }

    public static String envTypeOf(String appEnv) {
        if (Jdk21Const.ENV_SIMULATION.equalsIgnoreCase(appEnv)) {
            return Jdk21Const.ENV_SIMULATION;
        }
        if (Jdk21Const.ENV_PRODUCT.equalsIgnoreCase(appEnv)) {
            return Jdk21Const.ENV_PRODUCT;
        }
        return Jdk21Const.ENV_TEST;
    }
}
