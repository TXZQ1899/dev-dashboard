/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21DeploymentLinks;
import com.lvmama.ops.deploy.extra.Jdk21LegacyTestBinding;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.prism.common.entity.http.ResponseObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

public final class Jdk21EnvironmentStatus {
    private Jdk21EnvironmentStatus() {
    }

    public static ResponseObject enrich(ResponseObject responseObject, Long l, String string) {
        if (!GeneralJdk21.enabled() || !"TEST".equalsIgnoreCase(string) || l == null || responseObject == null) {
            return responseObject;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        ResponseObject responseObject2 = Jdk21EnvironmentStatus.enrich(responseObject, l, jdbcTemplate);
        if (responseObject2.getObj() == null) {
            return responseObject2;
        }
        JSONObject jSONObject = (JSONObject)JSON.toJSON((Object)responseObject2.getObj());
        JSONArray jSONArray = jSONObject.getJSONArray("deployList");
        if (jSONArray == null) {
            return responseObject2;
        }
        for (int i = 0; i < jSONArray.size(); ++i) {
            JSONObject jSONObject2 = jSONArray.getJSONObject(i);
            if (jSONObject2.containsKey((Object)"jdk21")) continue;
            Jdk21EnvironmentStatus.applyLegacyOperationStep(jdbcTemplate, l, jSONObject2);
        }
        responseObject2.setObj((Object)jSONObject);
        return responseObject2;
    }

    static ResponseObject enrich(ResponseObject responseObject, Long l, JdbcTemplate jdbcTemplate) {
        JSONObject jSONObject;
        List list = jdbcTemplate.queryForList("SELECT c.id,c.ips,c.project_id,p.project_name FROM ops_app_instance_config c LEFT JOIN ops_project p ON p.id=c.project_id WHERE c.app_id=? AND LOWER(c.app_type)='app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21') ORDER BY c.id", new Object[]{l});
        JSONObject jSONObject2 = jSONObject = 1532L == l ? Jdk21EnvironmentStatus.historicalCard(jdbcTemplate) : null;
        if (list.isEmpty() && jSONObject == null) {
            return responseObject;
        }
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l);
        if (opsAppEntity == null) {
            return responseObject;
        }
        JSONObject jSONObject3 = responseObject.getObj() == null ? new JSONObject() : (JSONObject)JSON.toJSON((Object)responseObject.getObj());
        JSONArray jSONArray = jSONObject3.getJSONArray("deployList");
        if (jSONArray == null) {
            jSONArray = new JSONArray();
        }
        Jdk21EnvironmentStatus.mergeConfiguredTargets(jdbcTemplate, opsAppEntity, jSONArray, list);
        if (jSONObject != null) {
            JSONObject jSONObject4 = Jdk21EnvironmentStatus.matchingRow(jSONArray, 18557L, "10.58.9.227");
            if (jSONObject4 == null) {
                jSONArray.add((Object)jSONObject);
            } else {
                jSONObject4.putAll((Map)jSONObject);
            }
        }
        if (responseObject.getObj() == null) {
            jSONObject3.put("appId", (Object)l);
            jSONObject3.put("appEnv", (Object)"TEST");
            jSONObject3.put("appName", (Object)opsAppEntity.getAppName());
            jSONObject3.put("appType", (Object)opsAppEntity.getAppType());
        }
        jSONObject3.put("deployList", (Object)jSONArray);
        responseObject.setObj((Object)jSONObject3);
        return responseObject;
    }

    static void mergeConfiguredTargets(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, JSONArray jSONArray, List<Map<String, Object>> list) {
        for (Map<String, Object> map : list) {
            Long l = ((Number)map.get("id")).longValue();
            if (l == 18557L) continue;
            Set<String> set = Jdk21TestDeployment.configuredTargets((String)map.get("ips"));
            LinkedHashSet<String> linkedHashSet = new LinkedHashSet<String>(set);
            linkedHashSet.addAll(Jdk21TestDeployment.detachedTargets(jdbcTemplate, l));
            for (String string : linkedHashSet) {
                JSONObject jSONObject = Jdk21EnvironmentStatus.matchingRow(jSONArray, l, string);
                Map<String, Object> map2 = Jdk21EnvironmentStatus.latestManagedRun(jdbcTemplate, l, string);
                if (map2 == null && jSONObject != null && jSONObject.getLong("deployId") != null) continue;
                if (jSONObject == null) {
                    jSONObject = new JSONObject();
                    jSONObject.put("configId", (Object)l);
                    jSONObject.put("projectId", map.get("project_id"));
                    jSONObject.put("projectName", map.get("project_name"));
                    jSONObject.put("ip", (Object)string);
                    jSONArray.add((Object)jSONObject);
                }
                JSONObject jSONObject2 = Jdk21EnvironmentStatus.status(jdbcTemplate, string, map2);
                if (!set.contains(string)) {
                    jSONObject2.put("removedFromConfig", (Object)true);
                }
                jSONObject.put("jdk21", (Object)jSONObject2);
                Jdk21DeploymentLinks.attach(jdbcTemplate, opsAppEntity, l, jSONObject, false);
            }
        }
    }

    private static JSONObject matchingRow(JSONArray jSONArray, Long l, String string) {
        for (int i = 0; i < jSONArray.size(); ++i) {
            JSONObject jSONObject = jSONArray.getJSONObject(i);
            if (!l.equals(jSONObject.getLong("configId")) || !string.equals(jSONObject.getString("ip"))) continue;
            return jSONObject;
        }
        return null;
    }

    static Map<String, Object> latestManagedRun(JdbcTemplate jdbcTemplate, Long l, String string) {
        List list = jdbcTemplate.queryForList("SELECT p.id AS plan_id,p.object_type,b.id AS build_id,b.status,b.end_time,b.description,r.id AS resource_id FROM to_plan p JOIN to_build b ON b.plan_id=p.id JOIN to_scene_resource r ON r.scene_id=p.scene_id JOIN to_vm v ON v.id=r.vm_id AND v.ip=? WHERE p.object_type IN (?,?,?) AND p.object_id=? AND r.resource_name=CONCAT(?,p.object_id,'-',v.id) AND b.description REGEXP CONCAT('(^|,)',r.id,'[|][0-9]+(,|$)') ORDER BY b.id DESC LIMIT 1", new Object[]{string, "jdk21_test_deploy", "jdk21_test_restart", "jdk21_test_stop", l, "JDK21-TEST-config-"});
        return list.isEmpty() ? null : (Map)list.get(0);
    }

    private static JSONObject status(JdbcTemplate jdbcTemplate, String string, Map<String, Object> map) {
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("ip", (Object)string);
        jSONObject.put("ips", Collections.singletonList(string));
        jSONObject.put("status", (Object)"\u5f85\u90e8\u7f72");
        jSONObject.put("health", (Object)"\u5f85\u68c0\u67e5");
        jSONObject.put("step", (Object)"\u5f85\u90e8\u7f72");
        if (map == null) {
            return jSONObject;
        }
        long l = ((Number)map.get("plan_id")).longValue();
        long l2 = ((Number)map.get("build_id")).longValue();
        long l3 = ((Number)map.get("resource_id")).longValue();
        String string2 = String.valueOf(map.get("object_type"));
        String string3 = String.valueOf(map.get("description"));
        LinkedHashMap<Long, Map<String, Object>> linkedHashMap = new LinkedHashMap<Long, Map<String, Object>>();
        for (Map map2 : jdbcTemplate.queryForList("SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id", new Object[]{l2, l3})) {
            linkedHashMap.put(((Number)map2.get("action_type_id")).longValue(), map2);
        }
        List<Long> list = Jdk21EnvironmentStatus.stepsForResource(string3, l3);
        boolean bl = "SUCCESS".equals(map.get("status")) || Jdk21EnvironmentStatus.completed(list, linkedHashMap);
        boolean bl2 = map.get("end_time") == null && !bl;
        jSONObject.put("running", (Object)bl2);
        jSONObject.put("buildId", (Object)l2);
        jSONObject.put("detailUrl", (Object)("/theone-web/build/" + l + "/" + l2 + "/planRunDetail"));
        jSONObject.put("mode", (Object)("jdk21_test_deploy".equals(string2) ? Jdk21EnvironmentStatus.mode(list) : Jdk21TestDeployment.operationLabel(string2)));
        jSONObject.put("status", (Object)(bl2 ? "\u6267\u884c\u4e2d" : (bl ? "\u6267\u884c\u6210\u529f" : "\u6267\u884c\u5931\u8d25")));
        boolean bl3 = "jdk21_test_stop".equals(string2);
        jSONObject.put("health", (Object)(bl2 ? (bl3 ? "\u6b63\u5728\u505c\u6b62" : "\u7b49\u5f85\u5065\u5eb7\u68c0\u67e5") : (bl ? (bl3 ? "\u5df2\u505c\u6b62" : "\u53d1\u5e03\u5065\u5eb7\u68c0\u67e5\u901a\u8fc7") : "\u8bf7\u67e5\u770b\u8fd0\u884c\u8be6\u60c5")));
        jSONObject.put("step", (Object)Jdk21EnvironmentStatus.operationStep(bl3, "jdk21_test_restart".equals(string2)));
        jSONObject.put("healthy", (Object)(bl && !bl3 ? 1 : 0));
        jSONObject.put("stopped", (Object)(bl && bl3 ? 1 : 0));
        return jSONObject;
    }

    private static JSONObject historicalCard(JdbcTemplate jdbcTemplate) {
        try {
            JSONObject jSONObject = Jdk21LegacyTestBinding.checkedScope(jdbcTemplate);
            if (jSONObject == null) {
                return null;
            }
            List<Map<String, Object>> list = Jdk21LegacyTestBinding.history(jdbcTemplate, jSONObject);
            Map<String, Object> map = list.isEmpty() ? null : list.get(0);
            boolean bl = Jdk21LegacyTestBinding.pending(jdbcTemplate, jSONObject);
            Object object = map == null ? null : map.get("status");
            boolean bl2 = "SUCCESS".equals(object);
            JSONObject jSONObject2 = bl2 ? Jdk21LegacyTestBinding.runtime(jSONObject, map) : null;
            boolean bl3 = jSONObject2 != null && "UP".equals(jSONObject2.getString("service"));
            boolean bl4 = jSONObject2 != null && "STOPPED".equals(jSONObject2.getString("service"));
            String string = map == null ? "" : Jdk21LegacyTestBinding.operation(jSONObject, map);
            JSONObject jSONObject3 = new JSONObject();
            String string2 = "10.58.9.227";
            jSONObject3.put("ip", (Object)string2);
            jSONObject3.put("ips", Collections.singletonList(string2));
            jSONObject3.put("running", (Object)bl);
            jSONObject3.put("healthy", (Object)(bl3 && !bl ? 1 : 0));
            jSONObject3.put("stopped", (Object)(bl4 && !bl ? 1 : 0));
            jSONObject3.put("health", (Object)(bl ? "\u7b49\u5f85\u5065\u5eb7\u68c0\u67e5" : (bl3 ? "\u5065\u5eb7 UP" : (bl4 ? "\u5df2\u505c\u6b62" : "\u672a\u68c0\u6d4b"))));
            jSONObject3.put("status", (Object)(bl ? "\u6267\u884c\u4e2d" : (bl2 ? "\u6267\u884c\u6210\u529f" : (map == null ? "\u5f85\u90e8\u7f72" : "\u6267\u884c\u5931\u8d25"))));
            jSONObject3.put("step", (Object)(map == null ? "\u5f85\u90e8\u7f72" : Jdk21EnvironmentStatus.operationStep("stop".equals(string), "restart".equals(string))));
            if (jSONObject2 != null) {
                jSONObject3.put("version", (Object)jSONObject2.getString("version"));
            }
            if (map != null) {
                jSONObject3.put("detailUrl", (Object)("/theone-web/build/" + map.get("planId") + "/" + map.get("id") + "/planRunDetail"));
            }
            JSONObject jSONObject4 = new JSONObject();
            jSONObject4.put("configId", (Object)18557L);
            jSONObject4.put("ip", (Object)string2);
            jSONObject4.put("viewFrameColor", (Object)(!bl && (bl4 || "FAILED".equals(object)) ? 3 : 2));
            jSONObject4.put("jdk21", (Object)jSONObject3);
            return jSONObject4;
        }
        catch (IOException | IllegalArgumentException exception) {
            return null;
        }
    }

    private static String mode(List<Long> list) {
        if (list.contains(1L)) {
            return "\u9996\u6b21\u90e8\u7f72";
        }
        if (list.contains(11L)) {
            return "\u91cd\u590d\u90e8\u7f72";
        }
        return "JDK 21 \u90e8\u7f72";
    }

    private static List<Long> stepsForResource(String string, long l) {
        ArrayList<Long> arrayList = new ArrayList<Long>();
        String string2 = l + "|";
        for (String string3 : string.split(",")) {
            if (!string3.startsWith(string2) || !string3.substring(string2.length()).matches("[0-9]{1,18}")) continue;
            arrayList.add(Long.valueOf(string3.substring(string2.length())));
        }
        return arrayList;
    }

    private static boolean completed(List<Long> list, Map<Long, Map<String, Object>> map) {
        if (list.isEmpty()) {
            return false;
        }
        for (Long l : list) {
            Map<String, Object> map2 = map.get(l);
            if (map2 != null && ("SUCCESS".equals(map2.get("status")) || "SUCCESS_RERUN_PASS".equals(map2.get("status")))) continue;
            return false;
        }
        return true;
    }

    static String operationStep(boolean bl, boolean bl2) {
        return bl ? "\u505c\u6b62\u5e94\u7528" : (bl2 ? "\u91cd\u542f\u5e94\u7528" : "\u90e8\u7f72\u73af\u5883");
    }

    static void applyLegacyOperationStep(JdbcTemplate jdbcTemplate, Long l, JSONObject jSONObject) {
        Long l2 = jSONObject.getLong("sceneResourceId");
        Long l3 = jSONObject.getLong("deployId");
        if (l2 == null || l2 <= 0L || l3 == null || l3 <= 0L) {
            return;
        }
        List list = jdbcTemplate.queryForList("SELECT b.build_name FROM to_plan p JOIN to_build b ON b.plan_id=p.id JOIN to_scene_resource r ON r.id=? AND r.scene_id=b.scene_id WHERE ((p.object_type='deploy_type' AND p.object_id=?) OR (p.object_type='app_type' AND p.object_id=?)) AND b.description REGEXP CONCAT('(^|,)',r.id,'[|][0-9]+(,|$)') ORDER BY b.id DESC LIMIT 1", String.class, new Object[]{l2, l3, l});
        if (list.isEmpty() || list.get(0) == null) {
            return;
        }
        String string = (String)list.get(0);
        boolean bl = "\u505c\u6b62".equals(string);
        boolean bl2 = "\u91cd\u542f".equals(string);
        if (bl || bl2 || "\u90e8\u7f72".equals(string) || string.startsWith("\u6d4b\u8bd5\u90e8\u7f72") || string.startsWith("\u4eff\u771f\u90e8\u7f72") || string.startsWith("\u751f\u4ea7\u90e8\u7f72")) {
            jSONObject.put("deployStep", (Object)Jdk21EnvironmentStatus.operationStep(bl, bl2));
        }
    }
}
