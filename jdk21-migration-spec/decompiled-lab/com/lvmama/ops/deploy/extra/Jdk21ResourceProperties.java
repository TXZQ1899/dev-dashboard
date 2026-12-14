/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.util.UserUtil;
import com.lvmama.theone.build.vo.ScenePropConfig;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringEscapeUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.ui.Model;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public final class Jdk21ResourceProperties {
    private static final Pattern EMBEDDED_CREDENTIAL = Pattern.compile("(?i)(?:pass(?:word|wd)|secret|access[_-]?token|api[_-]?key|authorization)\\s*[=:>]|https?://[^/\\s@]+:[^/@\\s]+@");
    private static final Pattern CREDENTIAL_FIELD = Pattern.compile("(?i)password|passwd|secret|token|credential|(?:api|private)[_-]?key|authorization");
    private static final Pattern PRODUCT_RESOURCE = Pattern.compile("JDK21-PRODUCT-deploy-([1-9][0-9]{0,17})-([1-9][0-9]{0,17})");
    private static final String PRODUCT_PLACEHOLDER = "\u65e7\u751f\u4ea7\u8d44\u6e90\u517c\u5bb9\u53c2\u6570\u3002JDK 21 \u542f\u52a8\u53ea\u8bfb\u53d6\u660e\u786e\u652f\u6301\u7684\u53c2\u6570\u3002";
    private static final String LEGACY_NACOS_CONFIG = "nacos.config.server.info";
    private static final Pattern LEGACY_NACOS_OPTION = Pattern.compile("(?:^|\\s)-D(spring\\.cloud\\.nacos\\.config\\.(?:server-addr|namespace|group))=([^\\s]+)");
    private static final String[] PRODUCT_NACOS = new String[]{"spring.cloud.nacos.config.server-addr", "spring.cloud.nacos.config.namespace", "spring.cloud.nacos.config.group", "spring.cloud.nacos.discovery.server-addr", "spring.cloud.nacos.discovery.namespace", "spring.cloud.nacos.discovery.group"};
    private static final Pattern MODULE_OPEN = Pattern.compile("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+=ALL-UNNAMED");
    private static final Pattern EXTRA_JVM_TOKEN = Pattern.compile("-D(?:file\\.encoding=UTF-8|user\\.timezone=Asia/Shanghai|java\\.security\\.egd=file:/dev/\\./urandom|(?:LOG_HOME|catalina\\.(?:base|home)|java\\.io\\.tmpdir)=/opt/(?:[A-Za-z0-9_.-]+/)*[A-Za-z0-9_.-]+|anchor\\.domainName=[A-Za-z0-9][A-Za-z0-9_.-]*|java\\.awt\\.headless=(?:true|false)|spring\\.cloud\\.inetutils\\.preferred-networks=[A-Za-z0-9._:/,-]+)");
    private static final Pattern APP_OPTION_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final Pattern GC_COLLECTOR = Pattern.compile("Use(?:G1|Z|Parallel|Serial|Shenandoah)GC");
    private static final Pattern JVM_OPTION = Pattern.compile("[+-](?:Use(?:G1|Z|Parallel|Serial|Shenandoah)GC|ZGenerational|DisableExplicitGC|ExplicitGCInvokesConcurrent|UseStringDeduplication|ParallelRefProcEnabled|G1UseAdaptiveIHOP|HeapDumpOnOutOfMemoryError|ExitOnOutOfMemoryError)|(?:MaxRAMPercentage|InitialRAMPercentage|MinRAMPercentage)=[0-9]+(?:\\.[0-9]+)?|(?:MaxGCPauseMillis|InitiatingHeapOccupancyPercent|G1ReservePercent|ParallelGCThreads|ConcGCThreads|GCTimeRatio)=[0-9]+|(?:G1HeapRegionSize|SoftMaxHeapSize)=[0-9]+[kKmMgG]?|HeapDumpPath=/(?:[A-Za-z0-9_.%-]+/)*[A-Za-z0-9_.%-]+/?");
    private static final String MANAGED_RESOURCES = "FROM to_scene_resource r JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' JOIN to_scene s ON s.id=r.scene_id AND s.is_valid='Y' LEFT JOIN ops_app_instance_config c ON s.scene_type='TEST' AND r.resource_name=CONCAT('JDK21-TEST-config-',c.id,'-',r.vm_id) LEFT JOIN ops_app_deploy d ON d.app_env=s.scene_type AND d.vm_id=r.vm_id AND ((s.scene_type='SIMULATION' AND r.resource_name=CONCAT('JDK21-SIM-deploy-',d.id,'-',r.vm_id)) OR (s.scene_type='PRODUCT' AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',r.vm_id))) WHERE r.is_valid='Y' AND t.resource_type_code IN (?,?,?) ";

    private Jdk21ResourceProperties() {
    }

    public static boolean testSave(OpsAppInstanceConfig opsAppInstanceConfig) {
        return GeneralJdk21.enabled() && Jdk21TestDeployment.isJar21(opsAppInstanceConfig);
    }

    public static PlatformTransactionManager transactions() {
        return (PlatformTransactionManager)SpringUtil.getBean((String)"transactionManager", PlatformTransactionManager.class);
    }

    public static Map<String, Object> lockTestConfig(OpsAppInstanceConfig opsAppInstanceConfig) {
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT app_id,jdk_version,ips FROM ops_app_instance_config WHERE id=? FOR UPDATE", new Object[]{opsAppInstanceConfig.getId()});
        Jdk21TestDeployment.require(list.size() == 1 && ((Map)list.get(0)).get("app_id") != null, "\u6d4b\u8bd5\u5b9e\u4f8b\u4e0d\u5b58\u5728");
        Map map = (Map)list.get(0);
        Jdk21TestDeployment.require(opsAppInstanceConfig.getAppId() == null || opsAppInstanceConfig.getAppId().longValue() == ((Number)map.get("app_id")).longValue(), "\u6d4b\u8bd5\u5b9e\u4f8b\u4e0e\u6240\u5c5e\u5e94\u7528\u4e0d\u5339\u914d");
        return map;
    }

    public static boolean saved(String string) {
        JSONObject jSONObject = JSON.parseObject((String)string);
        return jSONObject != null && jSONObject.getBooleanValue("isSucess") && jSONObject.getIntValue("code") == 200;
    }

    public static void prepareTest(OpsAppInstanceConfig opsAppInstanceConfig, Map<String, Object> map) {
        Long l = ((Number)map.get("app_id")).longValue();
        Jdk21ResourceProperties.prepareTestResources(opsAppInstanceConfig, map, l);
        String string = GeneralJdk21.registerTestArtifact(opsAppInstanceConfig, l);
        Jdk21TestDeployment.require(string == null, string);
    }

    private static void prepareTestResources(OpsAppInstanceConfig opsAppInstanceConfig, Map<String, Object> map, Long l) {
        String string;
        String string2 = string = opsAppInstanceConfig.getIps() == null ? (String)map.get("ips") : opsAppInstanceConfig.getIps();
        if (GeneralJdk21.value(string, "").isEmpty()) {
            return;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        Long l2 = (Long)opsAppInstanceConfig.getId();
        Long l3 = UserUtil.getCurrentRequestUserId();
        Jdk21TestDeployment.require(l3 != null && l3 > 0L, "\u65e0\u6cd5\u786e\u8ba4\u5f53\u524d\u64cd\u4f5c\u7528\u6237");
        Long l4 = Jdk21ResourceProperties.scene(jdbcTemplate, "TEST");
        Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.end_time IS NULL", Integer.class, new Object[]{l4, l2, "jdk21_test_deploy", "jdk21_test_restart", "jdk21_test_stop"}) == 0, "\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u5df2\u6709 JDK 21 \u64cd\u4f5c\u6b63\u5728\u8fd0\u884c");
        Long l5 = Jdk21ResourceProperties.type(jdbcTemplate, "jdk21-managed-jar-test");
        boolean bl = Jdk21ResourceProperties.legacy18((String)map.get("jdk_version"));
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l);
        Jdk21TestDeployment.require(opsAppEntity != null, "\u672a\u627e\u5230\u6d4b\u8bd5\u5b9e\u4f8b\u6240\u5c5e\u5e94\u7528");
        String string3 = Jdk21ResourceProperties.latestProductionVersion(jdbcTemplate, l);
        for (String string4 : Jdk21TestDeployment.savedTargets(string)) {
            ToVm toVm = Jdk21TestDeployment.resolveTestVm(string4, l3, true);
            Long l6 = Jdk21TestDeployment.resource(jdbcTemplate, l4, l5, l2, l3, toVm, true);
            if (bl) {
                Jdk21ResourceProperties.inherit(jdbcTemplate, l6, l4, l2, (Long)toVm.getId(), l, opsAppEntity.getAppName(), false, l3);
            }
            Jdk21ResourceProperties.recordProductionVersion(jdbcTemplate, l6, string3, l3);
        }
    }

    static Long scene(JdbcTemplate jdbcTemplate, String string) {
        List list = jdbcTemplate.queryForList("SELECT id FROM to_scene WHERE scene_type=? AND is_valid='Y'", Long.class, new Object[]{string});
        Jdk21TestDeployment.require(list.size() == 1, "\u65e0\u6cd5\u552f\u4e00\u786e\u8ba4 TheOne " + string + " \u573a\u666f");
        return (Long)list.get(0);
    }

    static Long type(JdbcTemplate jdbcTemplate, String string) {
        List list = jdbcTemplate.queryForList("SELECT id FROM to_resource_type WHERE resource_type_code=? AND is_valid='Y'", Long.class, new Object[]{string});
        Jdk21TestDeployment.require(list.size() == 1, "JDK 21 \u8d44\u6e90\u7c7b\u578b\u5c1a\u672a\u542f\u7528");
        return (Long)list.get(0);
    }

    static boolean legacy18(String string) {
        return GeneralJdk21.value(string, "").matches("(?i)(?:JDK)?(?:1\\.?)?8");
    }

    static void inherit(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4, Long l5, String string, boolean bl, Long l6) {
        Map map;
        Jdk21TestDeployment.require(string != null && string.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}"), "\u65e0\u6cd5\u786e\u8ba4\u7ee7\u627f\u53c2\u6570\u7684\u5e94\u7528\u540d\u79f0");
        String string2 = bl ? "SIMULATION" : "TEST";
        String string3 = string2 + "-" + string + "-APP-";
        String string4 = bl ? "d.id=?" : "d.config_id=?";
        List list = jdbcTemplate.queryForList("SELECT r.id,CASE WHEN d.id IS NOT NULL AND r.vm_id=? THEN 0 WHEN d.id IS NOT NULL THEN 1 WHEN r.vm_id=? THEN 2 ELSE 3 END AS source_rank FROM to_scene_resource r JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' LEFT JOIN ops_app_deploy d ON d.scene_resource_id=r.id WHERE r.scene_id=? AND r.is_valid='Y' AND ((d.app_id=? AND d.app_env=? AND " + string4 + ") " + "OR (d.id IS NULL AND BINARY LEFT(r.resource_name,CHAR_LENGTH(?))=BINARY ? " + "AND SUBSTRING(r.resource_name,CHAR_LENGTH(?)+1) REGEXP '^[0-9]+$' " + "AND EXISTS (SELECT 1 FROM to_scene_resource_prop v JOIN to_resource_prop p ON p.id=v.prop_id " + "WHERE v.resource_id=r.id AND v.is_valid='Y' AND p.resource_type_id=t.id AND p.is_valid='Y' " + "AND p.prop_name IN ('cur_app_name','dp_jobname') GROUP BY v.resource_id " + "HAVING MAX(IF(BINARY p.prop_name='cur_app_name' AND BINARY TRIM(v.config_value)=BINARY ?,1,0))=1 " + "AND MAX(IF(BINARY p.prop_name='dp_jobname' AND LOWER(TRIM(v.config_value)) " + "REGEXP '(^|[_-])jdk(1[.]?)?8($|[_-])',1,0))=1))) " + "ORDER BY source_rank,r.id", new Object[]{l4, l4, bl ? "spring-boot-fangzhen" : "springboot", l2, l5, string2, l3, string3, string3, string3, string});
        HashMap<String, String> hashMap = new HashMap<String, String>();
        HashSet<Long> hashSet = new HashSet<Long>();
        Iterator iterator = list.iterator();
        while (iterator.hasNext() && (map = (Map)iterator.next()).get("source_rank").equals(((Map)list.get(0)).get("source_rank"))) {
            Long l7 = ((Number)map.get("id")).longValue();
            if (!hashSet.add(l7)) continue;
            Map<String, String> map2 = Jdk21ResourceProperties.legacyValues(jdbcTemplate, l7);
            if (hashSet.size() == 1) {
                hashMap.putAll(map2);
                continue;
            }
            hashMap.entrySet().retainAll(map2.entrySet());
        }
        Jdk21ResourceProperties.saveMissingValues(jdbcTemplate, l, hashMap, l6);
    }

    private static Long legacyProductSource(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4) {
        List list = jdbcTemplate.queryForList("SELECT r.id FROM ops_app_deploy d JOIN to_scene_resource r ON r.id=d.scene_resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' WHERE d.app_env='PRODUCT' AND d.id=? AND d.vm_id=? AND r.scene_id=? AND (? IS NULL OR d.app_id=?) AND t.resource_type_code<>?", Long.class, new Object[]{l2, l3, l, l4, l4, "jdk21-managed-jar-product"});
        Jdk21TestDeployment.require(list.size() <= 1, "\u65e0\u6cd5\u552f\u4e00\u786e\u8ba4\u65e7\u751f\u4ea7\u8d44\u6e90");
        return list.isEmpty() ? null : (Long)list.get(0);
    }

    static void inheritProduct(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4, Long l5, Long l6) {
        Long l7 = Jdk21ResourceProperties.legacyProductSource(jdbcTemplate, l2, l3, l4, l5);
        if (l7 == null) {
            return;
        }
        jdbcTemplate.queryForObject("SELECT id FROM to_scene_resource WHERE id=? FOR UPDATE", Long.class, new Object[]{l});
        HashMap<String, Object> hashMap = new HashMap<String, Object>();
        for (Map<String, Object> map : Jdk21ResourceProperties.properties(jdbcTemplate, l7)) {
            String object = Jdk21ResourceProperties.propertyKey((String)map.get("prop_name"));
            Jdk21TestDeployment.require(hashMap.put(object, map) == null, "\u65e7\u751f\u4ea7\u8d44\u6e90\u5b58\u5728\u91cd\u590d\u53c2\u6570\uff1a" + object);
        }
        Map<String, String> map = Jdk21ResourceProperties.legacyNacosParameters(Jdk21ResourceProperties.propertyValue((Map)hashMap.get(LEGACY_NACOS_CONFIG)));
        for (Map map2 : Jdk21ResourceProperties.properties(jdbcTemplate, l)) {
            String string;
            String string2 = (String)map2.get("prop_name");
            String string3 = Jdk21ResourceProperties.propertyKey(string2);
            Map map3 = (Map)hashMap.get(string3);
            if (LEGACY_NACOS_CONFIG.equals(string3) || CREDENTIAL_FIELD.matcher(string2).find() || Jdk21ResourceProperties.skipLegacyInheritance(string3)) continue;
            String string4 = Jdk21ResourceProperties.propertyValue(map3);
            if (Jdk21ResourceProperties.blank(string4)) {
                string4 = (String)map.get(string3);
            }
            String string5 = string = map3 == null ? null : (String)map3.get("scene_description");
            if (Jdk21ResourceProperties.sensitive(string4)) {
                string4 = null;
            }
            if (Jdk21ResourceProperties.sensitive(string)) {
                string = null;
            }
            if (Jdk21ResourceProperties.blank(string4) && Jdk21ResourceProperties.blank(string)) continue;
            Object v = map2.get("value_id");
            Object v2 = map2.get("prop_id");
            if (v == null) {
                jdbcTemplate.update("INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,description,creator_id,create_time,update_time,is_valid) SELECT ?,?,?,?,?,NOW(),NOW(),'Y' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM to_scene_resource_prop WHERE resource_id=? AND prop_id=?)", new Object[]{l, v2, string4, string, l6, l, v2});
                continue;
            }
            jdbcTemplate.update("UPDATE to_scene_resource_prop SET config_value=CASE WHEN TRIM(COALESCE(config_value,''))='' AND ? IS NOT NULL THEN ? ELSE config_value END, description=CASE WHEN TRIM(COALESCE(description,''))='' AND ? IS NOT NULL THEN ? ELSE description END, update_time=NOW() WHERE id=? AND resource_id=? AND is_valid='Y' AND updater_id IS NULL AND ((TRIM(COALESCE(config_value,''))='' AND ? IS NOT NULL) OR (TRIM(COALESCE(description,''))='' AND ? IS NOT NULL))", new Object[]{string4, string4, string, string, v, l, string4, string});
        }
    }

    public static void applyManagedParameterView(Model model, Long l) {
        if (l == null || !GeneralJdk21.enabled()) {
            return;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT r.resource_name,r.scene_id,r.vm_id,r.resource_type_id,t.resource_type_code,COALESCE(c.app_id,d.app_id) AS app_id,(SELECT a.app_name FROM ops_app a WHERE a.id=COALESCE(c.app_id,d.app_id)) AS app_name FROM to_scene_resource r JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' JOIN to_scene s ON s.id=r.scene_id AND s.is_valid='Y' LEFT JOIN ops_app_instance_config c ON s.scene_type='TEST' AND r.resource_name=CONCAT('JDK21-TEST-config-',c.id,'-',r.vm_id) LEFT JOIN ops_app_deploy d ON d.app_env=s.scene_type AND d.vm_id=r.vm_id AND ((s.scene_type='SIMULATION' AND r.resource_name=CONCAT('JDK21-SIM-deploy-',d.id,'-',r.vm_id)) OR (s.scene_type='PRODUCT' AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',r.vm_id))) WHERE r.is_valid='Y' AND t.resource_type_code IN (?,?,?) AND r.id=?", new Object[]{"jdk21-managed-jar-test", "jdk21-managed-jar-simulation", "jdk21-managed-jar-product", l});
        if (list.size() != 1) {
            return;
        }
        Map map = (Map)list.get(0);
        boolean bl = "jdk21-managed-jar-product".equals(map.get("resource_type_code"));
        RequestAttributes requestAttributes = RequestContextHolder.getRequestAttributes();
        boolean bl2 = requestAttributes instanceof ServletRequestAttributes && "1".equals(((ServletRequestAttributes)requestAttributes).getRequest().getParameter("legacy"));
        Object v = model.asMap().get("scenePropConfigList");
        if (!(v instanceof Iterable)) {
            return;
        }
        final HashMap<String, Integer> hashMap = new HashMap<String, Integer>();
        for (String string : Jdk21ResourceProperties.templateNames(jdbcTemplate)) {
            hashMap.put(Jdk21ResourceProperties.propertyKey(string), hashMap.size());
        }
        Iterator<String> iterator = map.get("app_id");
        boolean bl3 = !bl && !"phoenix-product".equals(map.get("app_name"));
        boolean bl4 = bl2 && bl3;
        List list2 = bl4 ? jdbcTemplate.queryForList("SELECT p.id FROM ops_jdk21_parameter_template_extra extra JOIN to_resource_prop p ON p.id=extra.prop_id WHERE p.resource_type_id=?", Long.class, new Object[]{map.get("resource_type_id")}) : Collections.emptyList();
        Map map2 = bl ? Jdk21ResourceProperties.legacyProductDescriptions(jdbcTemplate, map) : Collections.emptyMap();
        String string = Jdk21ResourceProperties.latestProductionVersion(jdbcTemplate, iterator == null ? null : Long.valueOf(((Number)((Object)iterator)).longValue()));
        ArrayList<ScenePropConfig> arrayList = new ArrayList<ScenePropConfig>();
        for (Object t : (Iterable)v) {
            ScenePropConfig scenePropConfig = (ScenePropConfig)t;
            String string2 = Jdk21ResourceProperties.propertyKey(scenePropConfig.getPropName());
            if (LEGACY_NACOS_CONFIG.equals(string2) || (bl4 ? list2.contains(scenePropConfig.getPropId()) : !hashMap.containsKey(string2))) continue;
            String string3 = scenePropConfig.getPropDescription();
            if ("version_code".equals(string2)) {
                scenePropConfig.setConfigValue(string);
            } else if (map2.containsKey(string2)) {
                string3 = (String)map2.get(string2);
            } else if (PRODUCT_PLACEHOLDER.equals(string3)) {
                string3 = null;
            }
            scenePropConfig.setPropDescription(StringEscapeUtils.escapeHtml4((String)string3));
            scenePropConfig.setConfigValue(StringEscapeUtils.escapeHtml4((String)scenePropConfig.getConfigValue()));
            scenePropConfig.setScenePropDescription(StringEscapeUtils.escapeHtml4((String)scenePropConfig.getScenePropDescription()));
            arrayList.add(scenePropConfig);
        }
        if (!bl4) {
            Collections.sort(arrayList, new Comparator<ScenePropConfig>(){

                @Override
                public int compare(ScenePropConfig scenePropConfig, ScenePropConfig scenePropConfig2) {
                    return Integer.compare((Integer)hashMap.get(Jdk21ResourceProperties.propertyKey(scenePropConfig.getPropName())), (Integer)hashMap.get(Jdk21ResourceProperties.propertyKey(scenePropConfig2.getPropName())));
                }
            });
        }
        model.addAttribute("scenePropConfigList", arrayList);
        model.addAttribute("jdk21ManagedParameters", (Object)true);
        model.addAttribute("jdk21ParameterView", (Object)bl3);
        model.addAttribute("jdk21LegacyParameterView", (Object)bl4);
    }

    private static List<String> templateNames(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForList("SELECT p.prop_name FROM to_resource_prop p JOIN to_resource_type t ON t.id=p.resource_type_id WHERE t.resource_type_code=? AND t.is_valid='Y' AND p.is_valid='Y' ORDER BY p.id", String.class, new Object[]{"jdk21-managed-jar-product"});
    }

    static String latestProductionVersion(JdbcTemplate jdbcTemplate, Long l) {
        if (l == null) {
            return "";
        }
        List list = jdbcTemplate.queryForList("SELECT DISTINCT v.app_version_code FROM ops_app_deploy d JOIN ops_app_version v ON v.id=d.app_version_id AND v.app_id=d.app_id AND v.is_valid='Y' WHERE d.app_id=? AND d.app_env='PRODUCT' AND d.app_last_deploy_time=(SELECT MAX(p.app_last_deploy_time) FROM ops_app_deploy p WHERE p.app_id=d.app_id AND p.app_env='PRODUCT' AND p.app_version_id IS NOT NULL)", String.class, new Object[]{l});
        return list.size() == 1 && !Jdk21ResourceProperties.blank((String)list.get(0)) ? (String)list.get(0) : "";
    }

    static void refreshProductionVersions(JdbcTemplate jdbcTemplate, Long l, Long l2) {
        String string = Jdk21ResourceProperties.latestProductionVersion(jdbcTemplate, l);
        for (Long l3 : jdbcTemplate.queryForList("SELECT r.id FROM to_scene_resource r JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' JOIN to_scene s ON s.id=r.scene_id AND s.is_valid='Y' LEFT JOIN ops_app_instance_config c ON s.scene_type='TEST' AND r.resource_name=CONCAT('JDK21-TEST-config-',c.id,'-',r.vm_id) LEFT JOIN ops_app_deploy d ON d.app_env=s.scene_type AND d.vm_id=r.vm_id AND ((s.scene_type='SIMULATION' AND r.resource_name=CONCAT('JDK21-SIM-deploy-',d.id,'-',r.vm_id)) OR (s.scene_type='PRODUCT' AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',r.vm_id))) WHERE r.is_valid='Y' AND t.resource_type_code IN (?,?,?) AND COALESCE(c.app_id,d.app_id)=? ORDER BY r.id", Long.class, new Object[]{"jdk21-managed-jar-test", "jdk21-managed-jar-simulation", "jdk21-managed-jar-product", l})) {
            Jdk21ResourceProperties.recordProductionVersion(jdbcTemplate, l3, string, l2);
        }
    }

    static void recordProductionVersion(JdbcTemplate jdbcTemplate, Long l, String string, Long l2) {
        jdbcTemplate.queryForObject("SELECT id FROM to_scene_resource WHERE id=? AND is_valid='Y' FOR UPDATE", Long.class, new Object[]{l});
        jdbcTemplate.update("UPDATE to_scene_resource_prop v JOIN to_resource_prop p ON p.id=v.prop_id AND p.is_valid='Y' JOIN to_scene_resource r ON r.id=v.resource_id AND r.resource_type_id=p.resource_type_id SET v.config_value=?,v.updater_id=?,v.update_time=NOW() WHERE r.id=? AND BINARY p.prop_name='version_code' AND v.is_valid='Y' AND NOT (v.config_value <=> ?)", new Object[]{string, l2, l, string});
        if (string.isEmpty()) {
            return;
        }
        jdbcTemplate.update("INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,creator_id,create_time,update_time,is_valid) SELECT r.id,p.id,?,?,NOW(),NOW(),'Y' FROM to_scene_resource r JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id AND p.is_valid='Y' WHERE r.id=? AND BINARY p.prop_name='version_code' AND NOT EXISTS (SELECT 1 FROM to_scene_resource_prop v WHERE v.resource_id=r.id AND v.prop_id=p.id)", new Object[]{string, l2, l});
    }

    private static Map<String, String> legacyProductDescriptions(JdbcTemplate jdbcTemplate, Map<String, Object> map) {
        HashMap<String, String> hashMap = new HashMap<String, String>();
        Matcher matcher = PRODUCT_RESOURCE.matcher((String)map.get("resource_name"));
        if (!matcher.matches() || !Long.valueOf(matcher.group(2)).equals(Jdk21Product.number(map, "vm_id"))) {
            return hashMap;
        }
        Long l = Jdk21ResourceProperties.legacyProductSource(jdbcTemplate, Jdk21Product.number(map, "scene_id"), Long.valueOf(matcher.group(1)), Jdk21Product.number(map, "vm_id"), null);
        if (l == null) {
            return hashMap;
        }
        for (Map map2 : jdbcTemplate.queryForList("SELECT p.prop_name,p.description FROM to_scene_resource r JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id WHERE r.id=? AND p.is_valid='Y'", new Object[]{l})) {
            hashMap.put(Jdk21ResourceProperties.propertyKey((String)map2.get("prop_name")), (String)map2.get("description"));
        }
        return hashMap;
    }

    private static String propertyKey(String string) {
        return string.toLowerCase(Locale.ROOT);
    }

    private static boolean sensitive(String string) {
        return string != null && EMBEDDED_CREDENTIAL.matcher(string).find();
    }

    private static Map<String, String> runtimeValues(JdbcTemplate jdbcTemplate, Long l) {
        HashMap<String, String> hashMap = new HashMap<String, String>();
        for (Map<String, Object> map : Jdk21ResourceProperties.properties(jdbcTemplate, l)) {
            String string = (String)map.get("prop_name");
            Jdk21TestDeployment.require(!hashMap.containsKey(string), "JDK 21 \u751f\u4ea7\u8d44\u6e90\u5b58\u5728\u91cd\u590d\u53c2\u6570\uff1a" + string);
            hashMap.put(string, GeneralJdk21.value((String)map.get("config_value"), "").trim());
        }
        return hashMap;
    }

    static List<String> productRuntime(JdbcTemplate jdbcTemplate, Long l) {
        Map<String, String> map = Jdk21ResourceProperties.runtimeValues(jdbcTemplate, l);
        String string = GeneralJdk21.value(map.get("Xms"), "");
        String string2 = GeneralJdk21.value(map.get("Xmx"), "");
        Jdk21TestDeployment.require(string.isEmpty() || Jdk21ResourceProperties.heap(string) > 0L, "\u751f\u4ea7\u53c2\u6570 Xms \u5fc5\u987b\u4f7f\u7528 k\u3001m \u6216 g \u5355\u4f4d");
        Jdk21TestDeployment.require(string2.isEmpty() || Jdk21ResourceProperties.heap(string2) > 0L, "\u751f\u4ea7\u53c2\u6570 Xmx \u5fc5\u987b\u4f7f\u7528 k\u3001m \u6216 g \u5355\u4f4d");
        Jdk21TestDeployment.require(string.isEmpty() || Jdk21ResourceProperties.heap(string) <= Jdk21ResourceProperties.heap(string2.isEmpty() ? "512m" : string2), "\u751f\u4ea7\u53c2\u6570 Xms \u4e0d\u80fd\u8d85\u8fc7 Xmx");
        ArrayList<String> arrayList = new ArrayList<String>();
        arrayList.add(string);
        arrayList.add(string2);
        Jdk21ResourceProperties.appendRuntimeOptions(arrayList, map);
        return arrayList;
    }

    static List<String> nonProductionRuntime(JdbcTemplate jdbcTemplate, Long l, boolean bl) {
        Map<String, String> map = Jdk21ResourceProperties.runtimeValues(jdbcTemplate, l);
        ArrayList<String> arrayList = new ArrayList<String>();
        String string = GeneralJdk21.value(map.get("activeEnv"), "");
        if (bl && ("test".equals(string) || "uat".equals(string))) {
            arrayList.add("--runtime-profile=" + string);
        }
        Jdk21ResourceProperties.appendRuntimeOptions(arrayList, map);
        return arrayList;
    }

    static void appendRuntimeOptions(List<String> list, Map<String, String> map) {
        Object object;
        String string;
        String string2 = GeneralJdk21.value(map.get("Xss"), "");
        if (!string2.isEmpty()) {
            Jdk21TestDeployment.require(Jdk21ResourceProperties.heap(string2) > 0L && string2.matches("[1-9][0-9]{0,8}[kKmM]"), "\u751f\u4ea7\u53c2\u6570 Xss \u5fc5\u987b\u4f7f\u7528 k \u6216 m \u5355\u4f4d");
            list.add("--jvm-xss=" + string2);
        }
        if (!(string = GeneralJdk21.value(map.get("AddOpens"), "")).isEmpty()) {
            object = string.split(",", -1);
            Jdk21TestDeployment.require(((String[])object).length <= 12, "\u751f\u4ea7\u53c2\u6570 AddOpens \u6700\u591a\u586b\u5199 12 \u9879");
            HashSet<String> hashSet = new HashSet<String>();
            for (String string3 : object) {
                String string4 = string3.trim();
                Jdk21TestDeployment.require(string4.length() <= 180 && MODULE_OPEN.matcher(string4).matches() && hashSet.add(string4), "\u751f\u4ea7\u53c2\u6570 AddOpens \u5e94\u586b\u5199\u4e0d\u91cd\u590d\u7684 module/package=ALL-UNNAMED\uff0c\u4ee5\u9017\u53f7\u5206\u9694");
                list.add("--jvm-add-opens=" + string4);
            }
        }
        for (String string5 : PRODUCT_NACOS) {
            String string6 = GeneralJdk21.value(map.get(string5), "");
            if (string6.isEmpty()) continue;
            Jdk21TestDeployment.require(Jdk21ResourceProperties.validNacosParameter(string5, string6), "\u751f\u4ea7\u53c2\u6570\u683c\u5f0f\u65e0\u6548\uff1a" + string5);
            list.add("--" + string5 + "=" + string6);
        }
        Jdk21ResourceProperties.appendProductOptions(list, map.get("other-app-params"), map.get("other-jvm-params"));
        object = GeneralJdk21.value(map.get("extraJvmOpts"), "");
        if (!((String)object).isEmpty()) {
            HashSet<String> hashSet = new HashSet<String>();
            for (String string3 : ((String)object).trim().split("\\s+")) {
                Jdk21TestDeployment.require(EXTRA_JVM_TOKEN.matcher(string3).matches() && !string3.endsWith("/..") && !string3.contains("/../") && !CREDENTIAL_FIELD.matcher(string3).find(), "extraJvmOpts \u542b\u4e0d\u652f\u6301\u7684\u7cfb\u7edf\u5c5e\u6027\u3001\u8def\u5f84\u6216\u7591\u4f3c\u51ed\u636e");
                Jdk21TestDeployment.require(hashSet.add(string3.substring(0, string3.indexOf(61))), "extraJvmOpts \u5b58\u5728\u91cd\u590d\u7cfb\u7edf\u5c5e\u6027");
                list.add("--jvm-extra=" + string3);
            }
        }
    }

    static void appendProductOptions(List<String> list, String string, String string2) {
        String string3;
        HashSet<String> hashSet = new HashSet<String>();
        for (String string4 : Jdk21ResourceProperties.optionFields(string)) {
            int n = string4.indexOf(61);
            Jdk21TestDeployment.require(n > 0, "other-app-params \u5e94\u586b\u5199 name=value\uff0c\u4ee5\u9017\u53f7\u5206\u9694");
            String string5 = string4.substring(0, n).trim();
            string3 = string4.substring(n + 1).trim();
            Jdk21TestDeployment.require(APP_OPTION_NAME.matcher(string5).matches() && !Pattern.compile("[\\p{Cntrl}]").matcher(string3).find(), "other-app-params \u4e2d\u7684\u53c2\u6570\u540d\u6216\u503c\u683c\u5f0f\u65e0\u6548");
            String string6 = string5.toLowerCase(Locale.ROOT).replaceAll("[_.-]", "");
            Jdk21TestDeployment.require(!Jdk21ResourceProperties.managedAppOption(string6) && !CREDENTIAL_FIELD.matcher(string5).find() && !Jdk21ResourceProperties.sensitive(string3), "other-app-params \u4e0d\u80fd\u586b\u5199\u4e13\u7528\u8fd0\u884c\u53c2\u6570\u6216\u51ed\u636e");
            Jdk21TestDeployment.require(hashSet.add(string6), "other-app-params \u5b58\u5728\u91cd\u590d\u53c2\u6570\uff1a" + string5);
            list.add("--app-property=" + string5 + "=" + string3);
        }
        HashSet hashSet2 = new HashSet();
        int n = 0;
        for (String string5 : Jdk21ResourceProperties.optionFields(string2)) {
            Jdk21TestDeployment.require(JVM_OPTION.matcher(string5).matches() && !string5.matches(".*[/]\\.\\.([/].*)?"), "other-jvm-params \u4ec5\u652f\u6301\u7ea6\u5b9a\u7684 GC\u3001\u5185\u5b58\u6bd4\u4f8b\u53ca Heap Dump \u53c2\u6570");
            string3 = string5.replaceFirst("^[+-]", "").split("=", 2)[0];
            Jdk21TestDeployment.require(hashSet2.add(string3), "other-jvm-params \u5b58\u5728\u91cd\u590d\u53c2\u6570\uff1a" + string3);
            if (string5.startsWith("+") && GC_COLLECTOR.matcher(string3).matches()) {
                Jdk21TestDeployment.require(n == 0, "other-jvm-params \u53ea\u80fd\u663e\u5f0f\u542f\u7528\u4e00\u79cd\u5783\u573e\u6536\u96c6\u5668");
                n = 1;
            }
            list.add("--jvm-xx=" + string5);
        }
    }

    private static String[] optionFields(String string) {
        return string == null || string.trim().isEmpty() ? new String[]{} : string.trim().split("\\s*[,\uff0c]\\s*", -1);
    }

    private static boolean managedAppOption(String string) {
        if (string.startsWith("springprofiles") || string.startsWith("springconfig") || string.equals("springapplicationjson") || string.equals("serverport") || string.equals("serverservletcontextpath")) {
            return true;
        }
        for (String string2 : PRODUCT_NACOS) {
            if (!string.equals(string2.replaceAll("[.-]", ""))) continue;
            return true;
        }
        return false;
    }

    private static Map<String, String> legacyValues(JdbcTemplate jdbcTemplate, Long l) {
        HashMap<String, String> hashMap = new HashMap<String, String>();
        HashSet<String> hashSet = new HashSet<String>();
        String string = null;
        for (Map<String, Object> object : Jdk21ResourceProperties.properties(jdbcTemplate, l)) {
            String string2 = (String)object.get("prop_name");
            Jdk21TestDeployment.require(hashSet.add(string2), "\u65e7\u7248\u90e8\u7f72\u8d44\u6e90\u5b58\u5728\u91cd\u590d\u53c2\u6570\uff1a" + string2);
            String string3 = (String)object.get("config_value");
            if (Jdk21ResourceProperties.blank(string3)) {
                string3 = (String)object.get("default_value");
            }
            if (LEGACY_NACOS_CONFIG.equalsIgnoreCase(string2)) {
                string = string3;
                continue;
            }
            if (Jdk21ResourceProperties.blank(string3) || !Jdk21ResourceProperties.copyable(string2, string3)) continue;
            hashMap.put(string2, string3);
        }
        for (Map.Entry entry : Jdk21ResourceProperties.legacyNacosParameters(string).entrySet()) {
            if (!Jdk21ResourceProperties.blank((String)hashMap.get(entry.getKey()))) continue;
            hashMap.put((String)entry.getKey(), (String)entry.getValue());
        }
        return hashMap;
    }

    private static String propertyValue(Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        String string = (String)map.get("config_value");
        return string == null ? (String)map.get("default_value") : string;
    }

    private static boolean validNacosParameter(String string, String string2) {
        return string2.matches(string.endsWith(".server-addr") ? "[A-Za-z0-9][A-Za-z0-9:./,_-]{0,511}" : "[A-Za-z0-9_.-]{1,128}");
    }

    private static Map<String, String> legacyNacosParameters(String string) {
        HashMap<String, String> hashMap = new HashMap<String, String>();
        HashSet<String> hashSet = new HashSet<String>();
        if (string == null) {
            return hashMap;
        }
        Matcher matcher = LEGACY_NACOS_OPTION.matcher(string);
        while (matcher.find()) {
            String string2 = matcher.group(1);
            String string3 = matcher.group(2);
            if (!hashSet.add(string2)) {
                hashMap.remove(string2);
                continue;
            }
            if (!Jdk21ResourceProperties.validNacosParameter(string2, string3)) continue;
            hashMap.put(string2, string3);
        }
        return hashMap;
    }

    private static boolean copyable(String string, String string2) {
        String string3 = string.toLowerCase(Locale.ROOT);
        return !string3.equals("dp_username") && !string3.equals("dp_password") && !string3.equals("rsyncpassword") && !string3.equals("dp_params") && !string3.equals("middleware_host") && !Jdk21ResourceProperties.skipLegacyInheritance(string3) && !EMBEDDED_CREDENTIAL.matcher(string2).find();
    }

    private static boolean skipLegacyInheritance(String string) {
        return "dp_jobname".equals(string) || "dp_jenkins_url".equals(string) || "version_code".equals(string) || "other-app-params".equals(string) || "other-jvm-params".equals(string) || "extrajvmopts".equals(string);
    }

    private static List<Map<String, Object>> properties(JdbcTemplate jdbcTemplate, Long l) {
        return jdbcTemplate.queryForList("SELECT p.id AS prop_id,p.prop_name,p.default_value,v.id AS value_id,v.config_value,v.description AS scene_description FROM to_scene_resource r JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id AND p.is_valid='Y' LEFT JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=p.id AND v.is_valid='Y' WHERE r.id=?", new Object[]{l});
    }

    private static void saveMissingValues(JdbcTemplate jdbcTemplate, Long l, Map<String, String> map, Long l2) {
        jdbcTemplate.queryForObject("SELECT id FROM to_scene_resource WHERE id=? FOR UPDATE", Long.class, new Object[]{l});
        List<Map<String, Object>> list = Jdk21ResourceProperties.properties(jdbcTemplate, l);
        HashMap<String, String> hashMap = new HashMap<String, String>();
        for (Map<String, Object> map2 : list) {
            String object = (String)map2.get("prop_name");
            Jdk21TestDeployment.require(!hashMap.containsKey(object), "JDK 21 \u90e8\u7f72\u8d44\u6e90\u5b58\u5728\u91cd\u590d\u53c2\u6570\uff1a" + object);
            hashMap.put(object, (String)map2.get("config_value"));
        }
        HashSet<String> hashSet = new HashSet<String>(Jdk21ResourceProperties.templateNames(jdbcTemplate));
        Jdk21ResourceProperties.checkHeap(hashMap, map);
        for (Map map2 : list) {
            String string;
            String string2 = (String)map2.get("prop_name");
            if (!hashSet.contains(string2) || Jdk21ResourceProperties.blank(string = map.get(string2)) || !Jdk21ResourceProperties.blank((String)hashMap.get(string2))) continue;
            Object v = map2.get("value_id");
            if (v == null) {
                Object v2 = map2.get("prop_id");
                Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_scene_resource_prop WHERE resource_id=? AND prop_id=?", Integer.class, new Object[]{l, v2});
                if (n != 0) continue;
                jdbcTemplate.update("INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,creator_id,create_time,update_time,is_valid) VALUES (?,?,?,?,NOW(),NOW(),'Y')", new Object[]{l, v2, string, l2});
                continue;
            }
            jdbcTemplate.update("UPDATE to_scene_resource_prop SET config_value=?,updater_id=?,update_time=NOW() WHERE id=? AND is_valid='Y' AND (config_value IS NULL OR TRIM(config_value)='')", new Object[]{string, l2, v});
        }
    }

    private static void checkHeap(Map<String, String> map, Map<String, String> map2) {
        long l = Jdk21ResourceProperties.heap(GeneralJdk21.value(map.get("Xms"), map2.get("Xms")));
        long l2 = Jdk21ResourceProperties.heap(GeneralJdk21.value(map.get("Xmx"), map2.get("Xmx")));
        if (l == 0L || l2 == 0L || l > l2) {
            map2.remove("Xms");
        }
        if (l2 == 0L || !Jdk21ResourceProperties.blank(map.get("Xms")) && l > l2) {
            map2.remove("Xmx");
        }
    }

    private static long heap(String string) {
        if (string == null || !string.matches("[1-9][0-9]{0,8}[kKmMgG]")) {
            return 0L;
        }
        char c = Character.toLowerCase(string.charAt(string.length() - 1));
        return Long.parseLong(string.substring(0, string.length() - 1)) << (c == 'g' ? 30 : (c == 'm' ? 20 : 10));
    }

    private static boolean blank(String string) {
        return string == null || string.trim().isEmpty();
    }
}
