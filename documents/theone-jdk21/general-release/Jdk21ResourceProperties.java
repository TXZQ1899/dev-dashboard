package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.util.UserUtil;
import com.lvmama.theone.build.vo.ScenePropConfig;
import org.apache.commons.lang3.StringEscapeUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.ui.Model;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.lvmama.ops.deploy.extra.Jdk21TestDeployment.require;

public final class Jdk21ResourceProperties {
    private static final Pattern EMBEDDED_CREDENTIAL = Pattern.compile(
            "(?i)(?:pass(?:word|wd)|secret|access[_-]?token|api[_-]?key|authorization)\\s*[=:>]"
            + "|https?://[^/\\s@]+:[^/@\\s]+@");
    private static final Pattern CREDENTIAL_FIELD = Pattern.compile(
            "(?i)password|passwd|secret|token|credential|(?:api|private)[_-]?key|authorization");
    private static final Pattern PRODUCT_RESOURCE = Pattern.compile("JDK21-PRODUCT-deploy-([1-9][0-9]{0,17})-([1-9][0-9]{0,17})");
    private static final String PRODUCT_PLACEHOLDER = "旧生产资源兼容参数。JDK 21 启动只读取明确支持的参数。";
    private static final String LEGACY_NACOS_CONFIG = "nacos.config.server.info";
    private static final Pattern LEGACY_NACOS_OPTION = Pattern.compile(
            "(?:^|\\s)-D(spring\\.cloud\\.nacos\\.config\\.(?:server-addr|namespace|group))=([^\\s]+)");
    private static final String[] PRODUCT_NACOS = {
            "spring.cloud.nacos.config.server-addr", "spring.cloud.nacos.config.namespace", "spring.cloud.nacos.config.group",
            "spring.cloud.nacos.discovery.server-addr", "spring.cloud.nacos.discovery.namespace", "spring.cloud.nacos.discovery.group"
    };
    private static final Pattern MODULE_OPEN = Pattern.compile("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+=ALL-UNNAMED");
    private static final Pattern EXTRA_JVM_TOKEN = Pattern.compile(
            "-D(?:file\\.encoding=UTF-8|user\\.timezone=Asia/Shanghai|java\\.security\\.egd=file:/dev/\\./urandom"
            + "|(?:LOG_HOME|catalina\\.(?:base|home)|java\\.io\\.tmpdir)=/opt/(?:[A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+"
            + "|anchor\\.domainName=[A-Za-z0-9][A-Za-z0-9_.-]*|java\\.awt\\.headless=(?:true|false)"
            + "|spring\\.cloud\\.inetutils\\.preferred-networks=[A-Za-z0-9._:/,-]+)");
    private static final Pattern APP_OPTION_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final Pattern GC_COLLECTOR = Pattern.compile("Use(?:G1|Z|Parallel|Serial|Shenandoah)GC");
    private static final Pattern JVM_OPTION = Pattern.compile(
            "[+-](?:Use(?:G1|Z|Parallel|Serial|Shenandoah)GC|ZGenerational|DisableExplicitGC|ExplicitGCInvokesConcurrent"
            + "|UseStringDeduplication|ParallelRefProcEnabled|G1UseAdaptiveIHOP|HeapDumpOnOutOfMemoryError|ExitOnOutOfMemoryError)"
            + "|(?:MaxRAMPercentage|InitialRAMPercentage|MinRAMPercentage)=[0-9]+(?:\\.[0-9]+)?"
            + "|(?:MaxGCPauseMillis|InitiatingHeapOccupancyPercent|G1ReservePercent|ParallelGCThreads|ConcGCThreads|GCTimeRatio)=[0-9]+"
            + "|(?:G1HeapRegionSize|SoftMaxHeapSize)=[0-9]+[kKmMgG]?"
            + "|HeapDumpPath=/(?:[A-Za-z0-9_.%-]+/)*[A-Za-z0-9_.%-]+/?");
    private static final String MANAGED_RESOURCES =
            "FROM to_scene_resource r JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' "
            + "JOIN to_scene s ON s.id=r.scene_id AND s.is_valid='Y' "
            + "LEFT JOIN ops_app_instance_config c ON s.scene_type='TEST' "
            + "AND r.resource_name=CONCAT('JDK21-TEST-config-',c.id,'-',r.vm_id) "
            + "LEFT JOIN ops_app_deploy d ON d.app_env=s.scene_type AND d.vm_id=r.vm_id AND ("
            + "(s.scene_type='SIMULATION' AND r.resource_name=CONCAT('JDK21-SIM-deploy-',d.id,'-',r.vm_id)) OR "
            + "(s.scene_type='PRODUCT' AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',r.vm_id))) "
            + "WHERE r.is_valid='Y' AND t.resource_type_code IN (?,?,?) ";
    private Jdk21ResourceProperties() {}

    public static boolean testSave(OpsAppInstanceConfig form) {
        return GeneralJdk21.enabled() && Jdk21TestDeployment.isJar21(form);
    }

    public static PlatformTransactionManager transactions() {
        return SpringUtil.getBean("transactionManager", PlatformTransactionManager.class);
    }

    public static Map<String, Object> lockTestConfig(OpsAppInstanceConfig form) {
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT app_id,jdk_version,ips FROM ops_app_instance_config WHERE id=? FOR UPDATE", form.getId());
        require(rows.size() == 1 && rows.get(0).get("app_id") != null, "测试实例不存在");
        Map<String, Object> previous = rows.get(0);
        require(form.getAppId() == null || form.getAppId().longValue() == ((Number) previous.get("app_id")).longValue(),
                "测试实例与所属应用不匹配");
        return previous;
    }

    public static boolean saved(String response) {
        JSONObject result = JSON.parseObject(response);
        return result != null && result.getBooleanValue("isSucess") && result.getIntValue("code") == 200;
    }

    public static void prepareTest(OpsAppInstanceConfig form, Map<String, Object> previous) {
        Long appId = ((Number) previous.get("app_id")).longValue();
        prepareTestResources(form, previous, appId);
        String registrationError = GeneralJdk21.registerTestArtifact(form, appId);
        require(registrationError == null, registrationError);
    }

    private static void prepareTestResources(OpsAppInstanceConfig form, Map<String, Object> previous, Long appId) {
        String ips = form.getIps() == null ? (String) previous.get("ips") : form.getIps();
        if (GeneralJdk21.value(ips, "").isEmpty()) return;
        JdbcTemplate db = Jdk21TestDeployment.db();
        Long configId = form.getId();
        Long userId = UserUtil.getCurrentRequestUserId();
        require(userId != null && userId > 0, "无法确认当前操作用户");
        Long sceneId = scene(db, "TEST");
        require(db.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.end_time IS NULL",
                Integer.class, sceneId, configId, Jdk21TestDeployment.PLAN_TYPE, Jdk21TestDeployment.RESTART_TYPE,
                Jdk21TestDeployment.STOP_TYPE) == 0, "此测试实例已有 JDK 21 操作正在运行");
        Long typeId = type(db, Jdk21TestDeployment.RESOURCE_TYPE);
        boolean inherit = legacy18((String) previous.get("jdk_version"));
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        require(app != null, "未找到测试实例所属应用");
        String productionVersion = latestProductionVersion(db, appId);
        for (String ip : Jdk21TestDeployment.savedTargets(ips)) {
            ToVm host = Jdk21TestDeployment.resolveTestVm(ip, userId, true);
            Long resourceId = Jdk21TestDeployment.resource(db, sceneId, typeId, configId, userId, host, true);
            if (inherit) inherit(db, resourceId, sceneId, configId, host.getId(), appId, app.getAppName(), false, userId);
            recordProductionVersion(db, resourceId, productionVersion, userId);
        }
    }

    static Long scene(JdbcTemplate db, String env) {
        List<Long> rows = db.queryForList("SELECT id FROM to_scene WHERE scene_type=? AND is_valid='Y'", Long.class, env);
        require(rows.size() == 1, "无法唯一确认 TheOne " + env + " 场景");
        return rows.get(0);
    }

    static Long type(JdbcTemplate db, String type) {
        List<Long> rows = db.queryForList("SELECT id FROM to_resource_type WHERE resource_type_code=? AND is_valid='Y'",
                Long.class, type);
        require(rows.size() == 1, "JDK 21 资源类型尚未启用");
        return rows.get(0);
    }

    static boolean legacy18(String value) {
        return GeneralJdk21.value(value, "").matches("(?i)(?:JDK)?(?:1\\.?)?8");
    }

    static void inherit(JdbcTemplate db, Long target, Long scene, Long binding, Long vm, Long appId, String appName,
                        boolean simulation, Long user) {
        require(appName != null && appName.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}"), "无法确认继承参数的应用名称");
        String env = simulation ? "SIMULATION" : "TEST";
        String prefix = env + "-" + appName + "-APP-";
        String paired = simulation ? "d.id=?" : "d.config_id=?";
        List<Map<String, Object>> candidates = db.queryForList(
                "SELECT r.id,CASE WHEN d.id IS NOT NULL AND r.vm_id=? THEN 0 WHEN d.id IS NOT NULL THEN 1 "
                + "WHEN r.vm_id=? THEN 2 ELSE 3 END AS source_rank FROM to_scene_resource r "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' "
                + "LEFT JOIN ops_app_deploy d ON d.scene_resource_id=r.id "
                + "WHERE r.scene_id=? AND r.is_valid='Y' AND ((d.app_id=? AND d.app_env=? AND " + paired + ") "
                + "OR (d.id IS NULL AND BINARY LEFT(r.resource_name,CHAR_LENGTH(?))=BINARY ? "
                + "AND SUBSTRING(r.resource_name,CHAR_LENGTH(?)+1) REGEXP '^[0-9]+$' "
                + "AND EXISTS (SELECT 1 FROM to_scene_resource_prop v JOIN to_resource_prop p ON p.id=v.prop_id "
                + "WHERE v.resource_id=r.id AND v.is_valid='Y' AND p.resource_type_id=t.id AND p.is_valid='Y' "
                + "AND p.prop_name IN ('cur_app_name','dp_jobname') GROUP BY v.resource_id "
                + "HAVING MAX(IF(BINARY p.prop_name='cur_app_name' AND BINARY TRIM(v.config_value)=BINARY ?,1,0))=1 "
                + "AND MAX(IF(BINARY p.prop_name='dp_jobname' AND LOWER(TRIM(v.config_value)) "
                + "REGEXP '(^|[_-])jdk(1[.]?)?8($|[_-])',1,0))=1))) "
                + "ORDER BY source_rank,r.id", vm, vm, simulation ? "spring-boot-fangzhen" : "springboot",
                scene, appId, env, binding, prefix, prefix, prefix, appName);

        Map<String, String> inherited = new HashMap<String, String>();
        Set<Long> compared = new HashSet<Long>();
        for (Map<String, Object> candidate : candidates) {
            if (!candidate.get("source_rank").equals(candidates.get(0).get("source_rank"))) break;
            Long id = ((Number) candidate.get("id")).longValue();
            if (!compared.add(id)) continue;
            Map<String, String> values = legacyValues(db, id);
            if (compared.size() == 1) inherited.putAll(values);
            else inherited.entrySet().retainAll(values.entrySet());
        }
        saveMissingValues(db, target, inherited, user);
    }

    private static Long legacyProductSource(JdbcTemplate db, Long scene, Long deploy, Long vm, Long app) {
        List<Long> sources = db.queryForList("SELECT r.id FROM ops_app_deploy d "
                + "JOIN to_scene_resource r ON r.id=d.scene_resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' "
                + "WHERE d.app_env='PRODUCT' AND d.id=? AND d.vm_id=? AND r.scene_id=? "
                + "AND (? IS NULL OR d.app_id=?) AND t.resource_type_code<>?",
                Long.class, deploy, vm, scene, app, app, Jdk21Product.TYPE);
        require(sources.size() <= 1, "无法唯一确认旧生产资源");
        return sources.isEmpty() ? null : sources.get(0);
    }

    static void inheritProduct(JdbcTemplate db, Long target, Long scene, Long deploy, Long vm, Long app, Long user) {
        Long source = legacyProductSource(db, scene, deploy, vm, app);
        if (source == null) return;
        db.queryForObject("SELECT id FROM to_scene_resource WHERE id=? FOR UPDATE", Long.class, target);
        Map<String, Map<String, Object>> inherited = new HashMap<String, Map<String, Object>>();
        for (Map<String, Object> property : properties(db, source)) {
            String key = propertyKey((String) property.get("prop_name"));
            require(inherited.put(key, property) == null, "旧生产资源存在重复参数：" + key);
        }
        Map<String, String> legacyNacos = legacyNacosParameters(propertyValue(inherited.get(LEGACY_NACOS_CONFIG)));
        for (Map<String, Object> property : properties(db, target)) {
            String name = (String) property.get("prop_name");
            String key = propertyKey(name);
            Map<String, Object> previous = inherited.get(key);
            if (LEGACY_NACOS_CONFIG.equals(key) || CREDENTIAL_FIELD.matcher(name).find() || skipLegacyInheritance(key)) continue;
            String value = propertyValue(previous);
            if (blank(value)) value = legacyNacos.get(key);
            String description = previous == null ? null : (String) previous.get("scene_description");
            if (sensitive(value)) value = null;
            if (sensitive(description)) description = null;
            if (blank(value) && blank(description)) continue;
            Object id = property.get("value_id"), prop = property.get("prop_id");
            if (id == null) {
                db.update("INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,description,creator_id,create_time,update_time,is_valid) "
                        + "SELECT ?,?,?,?,?,NOW(),NOW(),'Y' FROM DUAL WHERE NOT EXISTS "
                        + "(SELECT 1 FROM to_scene_resource_prop WHERE resource_id=? AND prop_id=?)",
                        target, prop, value, description, user, target, prop);
            } else {
                db.update("UPDATE to_scene_resource_prop SET "
                        + "config_value=CASE WHEN TRIM(COALESCE(config_value,''))='' AND ? IS NOT NULL THEN ? ELSE config_value END, "
                        + "description=CASE WHEN TRIM(COALESCE(description,''))='' AND ? IS NOT NULL THEN ? ELSE description END, "
                        + "update_time=NOW() WHERE id=? AND resource_id=? AND is_valid='Y' AND updater_id IS NULL "
                        + "AND ((TRIM(COALESCE(config_value,''))='' AND ? IS NOT NULL) "
                        + "OR (TRIM(COALESCE(description,''))='' AND ? IS NOT NULL))",
                        value, value, description, description, id, target, value, description);
            }
        }
    }

    public static void applyManagedParameterView(Model model, Long resource) {
        if (resource == null || !GeneralJdk21.enabled()) return;
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Map<String, Object>> rows = db.queryForList("SELECT r.resource_name,r.scene_id,r.vm_id,r.resource_type_id,"
                + "t.resource_type_code,COALESCE(c.app_id,d.app_id) AS app_id,"
                + "(SELECT a.app_name FROM ops_app a WHERE a.id=COALESCE(c.app_id,d.app_id)) AS app_name "
                + MANAGED_RESOURCES + "AND r.id=?",
                Jdk21TestDeployment.RESOURCE_TYPE, Jdk21Simulation.TYPE, Jdk21Product.TYPE, resource);
        if (rows.size() != 1) return;
        Map<String, Object> target = rows.get(0);
        boolean production = Jdk21Product.TYPE.equals(target.get("resource_type_code"));
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        boolean all = request instanceof ServletRequestAttributes
                && "1".equals(((ServletRequestAttributes) request).getRequest().getParameter("legacy"));
        Object entries = model.asMap().get("scenePropConfigList");
        if (!(entries instanceof Iterable)) return;

        final Map<String, Integer> templateOrder = new HashMap<String, Integer>();
        for (String name : templateNames(db)) templateOrder.put(propertyKey(name), templateOrder.size());

        Object app = target.get("app_id");
        boolean compatibilityLink = !production && !"phoenix-product".equals(target.get("app_name"));
        boolean compatibilityView = all && compatibilityLink;
        List<Long> extraProperties = compatibilityView
                ? db.queryForList("SELECT p.id FROM ops_jdk21_parameter_template_extra extra "
                        + "JOIN to_resource_prop p ON p.id=extra.prop_id WHERE p.resource_type_id=?",
                        Long.class, target.get("resource_type_id")) : Collections.<Long>emptyList();
        Map<String, String> descriptions = production ? legacyProductDescriptions(db, target)
                : Collections.<String, String>emptyMap();
        String version = latestProductionVersion(db, app == null ? null : ((Number) app).longValue());
        List<ScenePropConfig> visible = new ArrayList<ScenePropConfig>();
        for (Object entry : (Iterable<?>) entries) {
            ScenePropConfig field = (ScenePropConfig) entry;
            String key = propertyKey(field.getPropName());
            if (LEGACY_NACOS_CONFIG.equals(key)) continue;
            if (compatibilityView ? extraProperties.contains(field.getPropId()) : !templateOrder.containsKey(key)) continue;
            String description = field.getPropDescription();
            if ("version_code".equals(key)) {
                field.setConfigValue(version);
            } else if (descriptions.containsKey(key)) {
                description = descriptions.get(key);
            } else if (PRODUCT_PLACEHOLDER.equals(description)) {
                description = null;
            }
            field.setPropDescription(StringEscapeUtils.escapeHtml4(description));
            // The native JSP interpolates these directly into textarea elements.
            field.setConfigValue(StringEscapeUtils.escapeHtml4(field.getConfigValue()));
            field.setScenePropDescription(StringEscapeUtils.escapeHtml4(field.getScenePropDescription()));
            visible.add(field);
        }
        if (!compatibilityView) {
            Collections.sort(visible, new Comparator<ScenePropConfig>() {
                public int compare(ScenePropConfig left, ScenePropConfig right) {
                    return Integer.compare(templateOrder.get(propertyKey(left.getPropName())),
                            templateOrder.get(propertyKey(right.getPropName())));
                }
            });
        }
        model.addAttribute("scenePropConfigList", visible);
        model.addAttribute("jdk21ManagedParameters", true);
        model.addAttribute("jdk21ParameterView", compatibilityLink);
        model.addAttribute("jdk21LegacyParameterView", compatibilityView);
    }

    private static List<String> templateNames(JdbcTemplate db) {
        return db.queryForList("SELECT p.prop_name FROM to_resource_prop p "
                + "JOIN to_resource_type t ON t.id=p.resource_type_id "
                + "WHERE t.resource_type_code=? AND t.is_valid='Y' AND p.is_valid='Y' ORDER BY p.id",
                String.class, Jdk21Product.TYPE);
    }

    static String latestProductionVersion(JdbcTemplate db, Long app) {
        if (app == null) return "";
        List<String> codes = db.queryForList("SELECT DISTINCT v.app_version_code FROM ops_app_deploy d "
                + "JOIN ops_app_version v ON v.id=d.app_version_id AND v.app_id=d.app_id AND v.is_valid='Y' "
                + "WHERE d.app_id=? AND d.app_env='PRODUCT' AND d.app_last_deploy_time=("
                + "SELECT MAX(p.app_last_deploy_time) FROM ops_app_deploy p "
                + "WHERE p.app_id=d.app_id AND p.app_env='PRODUCT' AND p.app_version_id IS NOT NULL)",
                String.class, app);
        return codes.size() == 1 && !blank(codes.get(0)) ? codes.get(0) : "";
    }

    static void refreshProductionVersions(JdbcTemplate db, Long app, Long user) {
        String code = latestProductionVersion(db, app);
        for (Long resource : db.queryForList("SELECT r.id " + MANAGED_RESOURCES
                + "AND COALESCE(c.app_id,d.app_id)=? ORDER BY r.id",
                Long.class, Jdk21TestDeployment.RESOURCE_TYPE, Jdk21Simulation.TYPE, Jdk21Product.TYPE, app)) {
            recordProductionVersion(db, resource, code, user);
        }
    }

    static void recordProductionVersion(JdbcTemplate db, Long resource, String code, Long user) {
        db.queryForObject("SELECT id FROM to_scene_resource WHERE id=? AND is_valid='Y' FOR UPDATE",
                Long.class, resource);
        db.update("UPDATE to_scene_resource_prop v JOIN to_resource_prop p ON p.id=v.prop_id AND p.is_valid='Y' "
                + "JOIN to_scene_resource r ON r.id=v.resource_id AND r.resource_type_id=p.resource_type_id "
                + "SET v.config_value=?,v.updater_id=?,v.update_time=NOW() "
                + "WHERE r.id=? AND BINARY p.prop_name='version_code' AND v.is_valid='Y' "
                + "AND NOT (v.config_value <=> ?)", code, user, resource, code);
        if (code.isEmpty()) return;
        db.update("INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,creator_id,create_time,update_time,is_valid) "
                + "SELECT r.id,p.id,?,?,NOW(),NOW(),'Y' FROM to_scene_resource r "
                + "JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id AND p.is_valid='Y' "
                + "WHERE r.id=? AND BINARY p.prop_name='version_code' "
                + "AND NOT EXISTS (SELECT 1 FROM to_scene_resource_prop v WHERE v.resource_id=r.id AND v.prop_id=p.id)",
                code, user, resource);
    }

    private static Map<String, String> legacyProductDescriptions(JdbcTemplate db, Map<String, Object> target) {
        Map<String, String> descriptions = new HashMap<String, String>();
        Matcher name = PRODUCT_RESOURCE.matcher((String) target.get("resource_name"));
        if (!name.matches() || !Long.valueOf(name.group(2)).equals(Jdk21Product.number(target, "vm_id"))) return descriptions;
        Long source = legacyProductSource(db, Jdk21Product.number(target, "scene_id"), Long.valueOf(name.group(1)),
                Jdk21Product.number(target, "vm_id"), null);
        if (source == null) return descriptions;
        for (Map<String, Object> property : db.queryForList("SELECT p.prop_name,p.description "
                + "FROM to_scene_resource r JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id "
                + "WHERE r.id=? AND p.is_valid='Y'", source)) {
            descriptions.put(propertyKey((String) property.get("prop_name")), (String) property.get("description"));
        }
        return descriptions;
    }

    private static String propertyKey(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static boolean sensitive(String value) {
        return value != null && EMBEDDED_CREDENTIAL.matcher(value).find();
    }

    private static Map<String, String> runtimeValues(JdbcTemplate db, Long resource) {
        Map<String, String> values = new HashMap<String, String>();
        for (Map<String, Object> property : properties(db, resource)) {
            String name = (String) property.get("prop_name");
            require(!values.containsKey(name), "JDK 21 生产资源存在重复参数：" + name);
            values.put(name, GeneralJdk21.value((String) property.get("config_value"), "").trim());
        }
        return values;
    }

    static List<String> productRuntime(JdbcTemplate db, Long resource) {
        Map<String, String> values = runtimeValues(db, resource);
        String initial = GeneralJdk21.value(values.get("Xms"), "");
        String maximum = GeneralJdk21.value(values.get("Xmx"), "");
        require(initial.isEmpty() || heap(initial) > 0, "生产参数 Xms 必须使用 k、m 或 g 单位");
        require(maximum.isEmpty() || heap(maximum) > 0, "生产参数 Xmx 必须使用 k、m 或 g 单位");
        require(initial.isEmpty() || heap(initial) <= heap(maximum.isEmpty() ? "512m" : maximum),
                "生产参数 Xms 不能超过 Xmx");
        List<String> args = new ArrayList<String>();
        args.add(initial);
        args.add(maximum);
        appendRuntimeOptions(args, values);
        return args;
    }

    static List<String> nonProductionRuntime(JdbcTemplate db, Long resource, boolean simulation) {
        Map<String, String> values = runtimeValues(db, resource);
        List<String> args = new ArrayList<String>();
        String profile = GeneralJdk21.value(values.get("activeEnv"), "");
        if (simulation && ("test".equals(profile) || "uat".equals(profile))) {
            args.add("--runtime-profile=" + profile);
        }
        appendRuntimeOptions(args, values);
        return args;
    }

    static void appendRuntimeOptions(List<String> args, Map<String, String> values) {
        String stack = GeneralJdk21.value(values.get("Xss"), "");
        if (!stack.isEmpty()) {
            require(heap(stack) > 0 && stack.matches("[1-9][0-9]{0,8}[kKmM]"), "生产参数 Xss 必须使用 k 或 m 单位");
            args.add("--jvm-xss=" + stack);
        }
        String opens = GeneralJdk21.value(values.get("AddOpens"), "");
        if (!opens.isEmpty()) {
            String[] modules = opens.split(",", -1);
            require(modules.length <= 12, "生产参数 AddOpens 最多填写 12 项");
            Set<String> unique = new HashSet<String>();
            for (String module : modules) {
                String open = module.trim();
                require(open.length() <= 180 && MODULE_OPEN.matcher(open).matches() && unique.add(open),
                        "生产参数 AddOpens 应填写不重复的 module/package=ALL-UNNAMED，以逗号分隔");
                args.add("--jvm-add-opens=" + open);
            }
        }
        for (String name : PRODUCT_NACOS) {
            String value = GeneralJdk21.value(values.get(name), "");
            if (value.isEmpty()) continue;
            require(validNacosParameter(name, value), "生产参数格式无效：" + name);
            args.add("--" + name + "=" + value);
        }
        appendProductOptions(args, values.get("other-app-params"), values.get("other-jvm-params"));
        String extra = GeneralJdk21.value(values.get("extraJvmOpts"), "");
        if (!extra.isEmpty()) {
            Set<String> unique = new HashSet<String>();
            for (String token : extra.trim().split("\\s+")) {
                require(EXTRA_JVM_TOKEN.matcher(token).matches() && !token.endsWith("/..") && !token.contains("/../")
                                && !CREDENTIAL_FIELD.matcher(token).find(),
                        "extraJvmOpts 含不支持的系统属性、路径或疑似凭据");
                require(unique.add(token.substring(0, token.indexOf('='))), "extraJvmOpts 存在重复系统属性");
                args.add("--jvm-extra=" + token);
            }
        }
    }

    static void appendProductOptions(List<String> args, String appOptions, String jvmOptions) {
        Set<String> appNames = new HashSet<String>();
        for (String field : optionFields(appOptions)) {
            int equals = field.indexOf('=');
            require(equals > 0, "other-app-params 应填写 name=value，以逗号分隔");
            String name = field.substring(0, equals).trim();
            String value = field.substring(equals + 1).trim();
            require(APP_OPTION_NAME.matcher(name).matches() && !Pattern.compile("[\\p{Cntrl}]").matcher(value).find(),
                    "other-app-params 中的参数名或值格式无效");
            String key = name.toLowerCase(Locale.ROOT).replaceAll("[_.-]", "");
            require(!managedAppOption(key) && !CREDENTIAL_FIELD.matcher(name).find() && !sensitive(value),
                    "other-app-params 不能填写专用运行参数或凭据");
            require(appNames.add(key), "other-app-params 存在重复参数：" + name);
            args.add("--app-property=" + name + "=" + value);
        }
        Set<String> jvmNames = new HashSet<String>();
        boolean collector = false;
        for (String field : optionFields(jvmOptions)) {
            require(JVM_OPTION.matcher(field).matches() && !field.matches(".*[/]\\.\\.([/].*)?"),
                    "other-jvm-params 仅支持约定的 GC、内存比例及 Heap Dump 参数");
            String name = field.replaceFirst("^[+-]", "").split("=", 2)[0];
            require(jvmNames.add(name), "other-jvm-params 存在重复参数：" + name);
            if (field.startsWith("+") && GC_COLLECTOR.matcher(name).matches()) {
                require(!collector, "other-jvm-params 只能显式启用一种垃圾收集器");
                collector = true;
            }
            args.add("--jvm-xx=" + field);
        }
    }

    private static String[] optionFields(String value) {
        return value == null || value.trim().isEmpty() ? new String[0] : value.trim().split("\\s*[,，]\\s*", -1);
    }

    private static boolean managedAppOption(String key) {
        if (key.startsWith("springprofiles") || key.startsWith("springconfig") || key.equals("springapplicationjson")
                || key.equals("serverport") || key.equals("serverservletcontextpath")) return true;
        for (String name : PRODUCT_NACOS) {
            if (key.equals(name.replaceAll("[.-]", ""))) return true;
        }
        return false;
    }

    private static Map<String, String> legacyValues(JdbcTemplate db, Long resource) {
        Map<String, String> values = new HashMap<String, String>();
        Set<String> names = new HashSet<String>();
        String legacyNacos = null;
        for (Map<String, Object> property : properties(db, resource)) {
            String name = (String) property.get("prop_name");
            require(names.add(name), "旧版部署资源存在重复参数：" + name);
            String value = (String) property.get("config_value");
            if (blank(value)) value = (String) property.get("default_value");
            if (LEGACY_NACOS_CONFIG.equalsIgnoreCase(name)) legacyNacos = value;
            else if (!blank(value) && copyable(name, value)) values.put(name, value);
        }
        for (Map.Entry<String, String> entry : legacyNacosParameters(legacyNacos).entrySet()) {
            if (blank(values.get(entry.getKey()))) values.put(entry.getKey(), entry.getValue());
        }
        return values;
    }

    private static String propertyValue(Map<String, Object> property) {
        if (property == null) return null;
        String value = (String) property.get("config_value");
        return value == null ? (String) property.get("default_value") : value;
    }

    private static boolean validNacosParameter(String key, String value) {
        return value.matches(key.endsWith(".server-addr")
                ? "[A-Za-z0-9][A-Za-z0-9:./,_-]{0,511}" : "[A-Za-z0-9_.-]{1,128}");
    }

    private static Map<String, String> legacyNacosParameters(String value) {
        Map<String, String> fields = new HashMap<String, String>();
        Set<String> seen = new HashSet<String>();
        if (value == null) return fields;
        Matcher matcher = LEGACY_NACOS_OPTION.matcher(value);
        while (matcher.find()) {
            String key = matcher.group(1), setting = matcher.group(2);
            if (!seen.add(key)) fields.remove(key);
            else if (validNacosParameter(key, setting)) fields.put(key, setting);
        }
        return fields;
    }

    private static boolean copyable(String name, String value) {
        String field = name.toLowerCase(Locale.ROOT);
        return !field.equals("dp_username") && !field.equals("dp_password") && !field.equals("rsyncpassword")
                && !field.equals("dp_params") && !field.equals("middleware_host") && !skipLegacyInheritance(field)
                && !EMBEDDED_CREDENTIAL.matcher(value).find();
    }

    private static boolean skipLegacyInheritance(String key) {
        return "dp_jobname".equals(key) || "dp_jenkins_url".equals(key) || "version_code".equals(key)
                || "other-app-params".equals(key) || "other-jvm-params".equals(key) || "extrajvmopts".equals(key);
    }

    private static List<Map<String, Object>> properties(JdbcTemplate db, Long resource) {
        return db.queryForList("SELECT p.id AS prop_id,p.prop_name,p.default_value,v.id AS value_id,v.config_value,"
                + "v.description AS scene_description "
                + "FROM to_scene_resource r JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id AND p.is_valid='Y' "
                + "LEFT JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=p.id AND v.is_valid='Y' "
                + "WHERE r.id=?", resource);
    }

    private static void saveMissingValues(JdbcTemplate db, Long target, Map<String, String> inherited, Long user) {
        db.queryForObject("SELECT id FROM to_scene_resource WHERE id=? FOR UPDATE", Long.class, target);
        List<Map<String, Object>> properties = properties(db, target);
        Map<String, String> current = new HashMap<String, String>();
        for (Map<String, Object> property : properties) {
            String name = (String) property.get("prop_name");
            require(!current.containsKey(name), "JDK 21 部署资源存在重复参数：" + name);
            current.put(name, (String) property.get("config_value"));
        }
        Set<String> template = new HashSet<String>(templateNames(db));
        checkHeap(current, inherited);
        for (Map<String, Object> property : properties) {
            String name = (String) property.get("prop_name");
            if (!template.contains(name)) continue;
            String value = inherited.get(name);
            if (blank(value) || !blank(current.get(name))) continue;
            Object valueId = property.get("value_id");
            if (valueId == null) {
                Object propId = property.get("prop_id");
                Integer entries = db.queryForObject("SELECT COUNT(*) FROM to_scene_resource_prop WHERE resource_id=? AND prop_id=?",
                        Integer.class, target, propId);
                if (entries == 0) {
                    db.update("INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,creator_id,create_time,update_time,is_valid) "
                            + "VALUES (?,?,?,?,NOW(),NOW(),'Y')", target, propId, value, user);
                }
            } else {
                db.update("UPDATE to_scene_resource_prop SET config_value=?,updater_id=?,update_time=NOW() "
                        + "WHERE id=? AND is_valid='Y' AND (config_value IS NULL OR TRIM(config_value)='')", value, user, valueId);
            }
        }
    }

    private static void checkHeap(Map<String, String> current, Map<String, String> inherited) {
        long initial = heap(GeneralJdk21.value(current.get("Xms"), inherited.get("Xms")));
        long maximum = heap(GeneralJdk21.value(current.get("Xmx"), inherited.get("Xmx")));
        if (initial == 0 || maximum == 0 || initial > maximum) inherited.remove("Xms");
        if (maximum == 0 || (!blank(current.get("Xms")) && initial > maximum)) inherited.remove("Xmx");
    }

    private static long heap(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,8}[kKmMgG]")) return 0;
        char unit = Character.toLowerCase(value.charAt(value.length() - 1));
        return Long.parseLong(value.substring(0, value.length() - 1)) << (unit == 'g' ? 30 : unit == 'm' ? 20 : 10);
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
