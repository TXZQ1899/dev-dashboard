package com.lvmama.ops.jdk21;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/**
 * JDK21 参数模板：扩容/保存时先建实例参数行并按环境模板初始化，部署只消费不重建。
 * 复用平台既有 to_resource_type / to_resource_prop / to_scene_resource_prop 模型。
 */
public class Jdk21ParamTemplateService {

    private static final Logger log = LoggerFactory.getLogger(Jdk21ParamTemplateService.class);

    /** 为实例配置下所有 IP 建立/补齐 JDK21 参数行（TEST 场景）。 */
    public void ensureForConfig(Long configId) {
        OpsAppInstanceConfig config = Jdk21Support.config(configId);
        if (config == null || !Jdk21Support.isJdk21(config.getJdkVersion())) {
            return;
        }
        Long sceneId = Jdk21Support.sceneId(Jdk21Const.ENV_TEST);
        Long typeId = Jdk21Support.resourceTypeId(Jdk21Const.TYPE_TEST);
        if (sceneId == null || typeId == null) {
            throw new IllegalStateException("JDK21 TEST 参数模板缺失（to_scene/to_resource_type）");
        }
        List<Long> vmIds = Jdk21Support.vmIdsOf(config.getVmIds());
        if (vmIds.isEmpty()) {
            vmIds = Jdk21Support.vmIdsByIps(config.getIps());
        }
        for (Long vmId : vmIds) {
            String name = Jdk21Const.RESOURCE_NAME_TEST_PREFIX + configId + "-" + vmId;
            Long resourceId = Jdk21Support.findResource(sceneId, vmId, typeId, name);
            if (resourceId == null) {
                resourceId = createResource(sceneId, vmId, typeId, name);
                log.info("JDK21 参数行已创建 configId=" + configId + " vmId=" + vmId + " resourceId=" + resourceId);
            }
            initializeProps(resourceId, config.getAppId(), Jdk21Const.ENV_TEST, configId, null);
        }
    }

    /** 部署资源（SIMULATION/PRODUCT）参数初始化。 */
    public void ensureForDeployResource(Long resourceId, Long appId, String env, Long configId) {
        if (resourceId == null) {
            return;
        }
        initializeProps(resourceId, appId, env, configId, null);
    }

    public boolean isInitialized(Long configId, String env) {
        if (!Jdk21Const.ENV_TEST.equalsIgnoreCase(env)) {
            return true;
        }
        OpsAppInstanceConfig config = Jdk21Support.config(configId);
        if (config == null || !Jdk21Support.isJdk21(config.getJdkVersion())) {
            return false;
        }
        Long sceneId = Jdk21Support.sceneId(Jdk21Const.ENV_TEST);
        Long typeId = Jdk21Support.resourceTypeId(Jdk21Const.TYPE_TEST);
        if (sceneId == null || typeId == null) {
            return false;
        }
        List<Long> vmIds = Jdk21Support.vmIdsOf(config.getVmIds());
        if (vmIds.isEmpty()) {
            vmIds = Jdk21Support.vmIdsByIps(config.getIps());
        }
        if (vmIds.isEmpty()) {
            return false;
        }
        for (Long vmId : vmIds) {
            String name = Jdk21Const.RESOURCE_NAME_TEST_PREFIX + configId + "-" + vmId;
            Long resourceId = Jdk21Support.findResource(sceneId, vmId, typeId, name);
            if (resourceId == null) {
                return false;
            }
            String xmx = Jdk21Support.resourceProps(resourceId).get("Xmx");
            if (Jdk21Support.isEmpty(xmx)) {
                return false;
            }
        }
        return true;
    }

    private Long createResource(Long sceneId, Long vmId, Long typeId, String name) {
        Jdk21Support.jdbc().update(
                "INSERT INTO to_scene_resource(scene_id,vm_id,resource_type_id,resource_name,description,"
                        + "create_time,update_time,is_valid) VALUES(?,?,?,?,?,?,?,'Y')",
                sceneId, vmId, typeId, name, "JDK21 参数实例", new Date(), new Date());
        return Jdk21Support.jdbc().queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void initializeProps(Long resourceId, Long appId, String env, Long configId,
                                 Map<String, String> overrides) {
        Long typeId = null;
        List<Long> typeIds = Jdk21Support.jdbc().queryForList(
                "SELECT resource_type_id FROM to_scene_resource WHERE id=?", Long.class, resourceId);
        if (!typeIds.isEmpty()) {
            typeId = typeIds.get(0);
        }
        if (typeId == null) {
            return;
        }
        OpsAppEntity app = Jdk21Support.app(appId);
        Map<String, String> values = buildValues(app, env, configId);
        if (overrides != null) {
            values.putAll(overrides);
        }
        Map<String, String> existing = Jdk21Support.resourceProps(resourceId);
        List<Map<String, Object>> props = Jdk21Support.jdbc().queryForList(
                "SELECT id,prop_name,default_value FROM to_resource_prop WHERE resource_type_id=? AND is_valid='Y' ORDER BY id",
                typeId);
        boolean jdk21Prop = false;
        for (Map<String, Object> prop : props) {
            String name = String.valueOf(prop.get("prop_name"));
            Long propId = ((Number) prop.get("id")).longValue();
            if (isJdk21Specific(name)) {
                markJdk21Prop(propId);
                jdk21Prop = true;
            }
            String want = values.get(name);
            if (want == null) {
                want = prop.get("default_value") == null ? "" : String.valueOf(prop.get("default_value"));
            }
            String current = existing.get(name);
            if (current == null) {
                insertProp(resourceId, propId, want);
            } else if (current.trim().isEmpty() && !Jdk21Support.isEmpty(want)) {
                updateProp(resourceId, propId, want);
            }
        }
        if (jdk21Prop) {
            log.debug("JDK21 参数模板已初始化 resourceId=" + resourceId + " env=" + env);
        }
    }

    private Map<String, String> buildValues(OpsAppEntity app, String env, Long configId) {
        Map<String, String> values = new LinkedHashMap<String, String>();
        String appName = app == null ? "" : app.getAppName();
        String webName = app == null || app.getWebName() == null ? "" : app.getWebName().trim();
        while (webName.endsWith("/") && webName.length() > 1) {
            webName = webName.substring(0, webName.length() - 1);
        }
        String xms = Jdk21Support.property(Jdk21Const.PROP_XMS_DEFAULT, Jdk21Const.DEFAULT_XMS);
        String xmx = Jdk21Support.property(Jdk21Const.PROP_XMX_DEFAULT, Jdk21Const.DEFAULT_XMX);
        if (app != null && app.getJvm() != null) {
            String jvm = app.getJvm();
            xms = matchJvm(jvm, "-Xms", xms);
            xmx = matchJvm(jvm, "-Xmx", xmx);
        }
        values.put("Xms", xms);
        values.put("Xmx", xmx);
        values.put("appName", appName);
        values.put("cur_app_name", appName);
        values.put("app_name", appName);
        values.put("jdk_version", Jdk21Const.JDK21);
        values.put("http1.1_port", app == null || app.getHttpPort() == null ? "" : app.getHttpPort());
        values.put("checkVersion", app == null || app.getCheckVersionLink() == null ? "" : app.getCheckVersionLink());
        values.put("dp_jenkins_url", Jdk21Support.property(Jdk21Const.PROP_JENKINS_URL, Jdk21Const.DEFAULT_JENKINS_URL) + "/");
        String job = new Jdk21JobResolver().resolve(env);
        if (job != null) {
            values.put("dp_jobname", job);
        }
        values.put("context_path", webName);
        values.put("server_port", app == null || app.getHttpPort() == null ? "" : app.getHttpPort());
        values.put("spring_profiles", Jdk21Const.ENV_PRODUCT.equalsIgnoreCase(env) ? "prod" : "test");
        values.put("activeEnv", Jdk21Const.ENV_PRODUCT.equalsIgnoreCase(env) ? "prod" : "test");
        return values;
    }

    private static String matchJvm(String jvm, String flag, String defaultValue) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile(java.util.regex.Pattern.quote(flag) + "([0-9]+[kKmMgG])")
                .matcher(jvm);
        return m.find() ? m.group(1) : defaultValue;
    }

    private static boolean isJdk21Specific(String name) {
        return "Xms".equals(name) || "Xmx".equals(name) || "Xss".equals(name)
                || "AddOpens".equals(name) || "extraJvmOpts".equals(name)
                || "other-app-params".equals(name) || "other-jvm-params".equals(name)
                || name.startsWith("spring.cloud.nacos.")
                || "runtime-profile".equals(name) || "version_code".equals(name);
    }

    private void markJdk21Prop(Long propId) {
        try {
            List<Long> exists = Jdk21Support.jdbc().queryForList(
                    "SELECT prop_id FROM ops_jdk21_parameter_template_extra WHERE prop_id=?", Long.class, propId);
            if (exists.isEmpty()) {
                Jdk21Support.jdbc().update(
                        "INSERT INTO ops_jdk21_parameter_template_extra(prop_id) VALUES(?)", propId);
            }
        } catch (DataAccessException e) {
            log.debug("标记 JDK21 专有参数失败 propId=" + propId, e);
        }
    }

    private void insertProp(Long resourceId, Long propId, String value) {
        Jdk21Support.jdbc().update(
                "INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,create_time,update_time,is_valid) "
                        + "VALUES(?,?,?,?,?,'Y')",
                resourceId, propId, value, new Date(), new Date());
    }

    private void updateProp(Long resourceId, Long propId, String value) {
        Jdk21Support.jdbc().update(
                "UPDATE to_scene_resource_prop SET config_value=?,update_time=? "
                        + "WHERE resource_id=? AND prop_id=? AND is_valid='Y'",
                value, new Date(), resourceId, propId);
    }

    /** 供执行器读取部署资源参数：缺失时按环境模板补齐一次。 */
    public Map<String, String> runtimeArgs(Long resourceId, Long appId, String env, Long configId) {
        ensureForDeployResource(resourceId, appId, env, configId);
        Map<String, String> props = new HashMap<String, String>(Jdk21Support.resourceProps(resourceId));
        return props;
    }

    public List<String> nonProductionOptions(Map<String, String> props) {
        List<String> options = new ArrayList<String>();
        appendOption(options, props, "Xss", "--jvm-xss");
        appendOption(options, props, "AddOpens", "--jvm-add-opens");
        appendOption(options, props, "extraJvmOpts", "--jvm-xx");
        String appParams = props.get("other-app-params");
        if (!Jdk21Support.isEmpty(appParams)) {
            for (String part : appParams.split("[\\r\\n]+")) {
                if (!part.trim().isEmpty()) {
                    options.add("--app-property " + part.trim());
                }
            }
        }
        String jvmParams = props.get("other-jvm-params");
        if (!Jdk21Support.isEmpty(jvmParams)) {
            for (String part : jvmParams.split("[\\r\\n]+")) {
                if (!part.trim().isEmpty()) {
                    options.add("--jvm-extra " + part.trim());
                }
            }
        }
        appendNacos(options, props, "spring.cloud.nacos.config.server-addr", "spring.cloud.nacos.config.namespace",
                "spring.cloud.nacos.config.group", "config");
        appendNacos(options, props, "spring.cloud.nacos.discovery.server-addr", "spring.cloud.nacos.discovery.namespace",
                "spring.cloud.nacos.discovery.group", "discovery");
        return options;
    }

    private static void appendNacos(List<String> options, Map<String, String> props, String addrKey,
                                    String namespaceKey, String groupKey, String prefix) {
        String addr = props.get(addrKey);
        String namespace = props.get(namespaceKey);
        String group = props.get(groupKey);
        if (!Jdk21Support.isEmpty(addr)) {
            options.add("--app-property spring.cloud.nacos." + prefix + ".server-addr=" + addr.trim());
            if (!Jdk21Support.isEmpty(namespace)) {
                options.add("--app-property spring.cloud.nacos." + prefix + ".namespace=" + namespace.trim());
            }
            if (!Jdk21Support.isEmpty(group)) {
                options.add("--app-property spring.cloud.nacos." + prefix + ".group=" + group.trim());
            }
        }
    }

    private static void appendOption(List<String> options, Map<String, String> props, String key, String flag) {
        String value = props.get(key);
        if (!Jdk21Support.isEmpty(value)) {
            options.add(flag + " " + value.trim());
        }
    }
}
