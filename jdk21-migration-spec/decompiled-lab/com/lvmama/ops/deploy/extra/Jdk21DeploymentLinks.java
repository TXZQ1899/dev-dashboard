/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.DeployJarAppWithJDK21;
import com.lvmama.ops.deploy.extra.Jdk21Routing;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

final class Jdk21DeploymentLinks {
    private static final String THEONE = "/theone-web";
    private static final Path LOGS = Paths.get("/opt/devops-jdk21-lab/phase-four/build-logs", new String[0]);

    private Jdk21DeploymentLinks() {
    }

    static void attach(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, Long l, JSONObject jSONObject, boolean bl) {
        String string;
        String string2 = jSONObject.getString("ip");
        if (!Jdk21DeploymentLinks.validTarget(string2, string = opsAppEntity.getAppName())) {
            return;
        }
        Long l2 = Jdk21DeploymentLinks.resource(jdbcTemplate, opsAppEntity, l, string2, bl);
        JSONArray jSONArray = jSONObject.getJSONArray("resourceLinks");
        if (l2 == null && jSONArray != null && !jSONArray.isEmpty()) {
            return;
        }
        JSONArray jSONArray2 = new JSONArray();
        String string3 = Jdk21DeploymentLinks.jobs();
        String string4 = l2 == null ? null : Jdk21DeploymentLinks.console(jdbcTemplate, opsAppEntity, l, l2, string3, bl);
        Jdk21DeploymentLinks.addJenkinsLinks(jSONArray2, string3, string4, bl);
        String string5 = (bl ? "/opt/theone-jdk21/simulation/" : "/opt/apps/") + string;
        Jdk21DeploymentLinks.addRuntimeLinks(jSONArray2, string2, string, string5, opsAppEntity.getHttpPort(), opsAppEntity.getWebName());
        if (l2 != null) {
            Jdk21DeploymentLinks.addResourceLinks(jSONArray2, l2);
        }
        jSONObject.put("resourceLinks", (Object)jSONArray2);
    }

    static void attachProduct(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, Long l, JSONObject jSONObject) {
        String string;
        String string2 = jSONObject.getString("ip");
        if (!Jdk21DeploymentLinks.validTarget(string2, string = opsAppEntity.getAppName())) {
            return;
        }
        List list = jdbcTemplate.queryForList("SELECT t.resource_id,t.port,q.version_id FROM ops_app_deploy d JOIN ops_jdk21_product_release q ON q.app_id=d.app_id AND q.version_id=d.app_version_id JOIN ops_jdk21_product_release_target t ON t.release_id=q.id AND t.deploy_id=d.id AND t.published_at IS NOT NULL JOIN to_scene_resource r ON r.id=t.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y' JOIN to_resource_type rt ON rt.id=r.resource_type_id AND rt.resource_type_code=? AND rt.is_valid='Y' WHERE d.id=? AND d.app_id=? AND d.app_env='PRODUCT' AND d.ip=? AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',d.vm_id) ORDER BY t.published_at DESC,q.id DESC LIMIT 1", new Object[]{"jdk21-managed-jar-product", l, opsAppEntity.getId(), string2});
        if (list.isEmpty()) {
            return;
        }
        Map map = (Map)list.get(0);
        Long l2 = ((Number)map.get("resource_id")).longValue();
        Long l3 = ((Number)map.get("version_id")).longValue();
        JSONArray jSONArray = new JSONArray();
        String string3 = Jdk21DeploymentLinks.jobs();
        Jdk21DeploymentLinks.addJenkinsLinks(jSONArray, string3, Jdk21DeploymentLinks.productConsole(jdbcTemplate, opsAppEntity, l3, string3), true);
        Jdk21DeploymentLinks.addRuntimeLinks(jSONArray, string2, string, "/opt/theone-jdk21/product/" + l + "/" + string, String.valueOf(map.get("port")), opsAppEntity.getWebName() == null ? "" : opsAppEntity.getWebName());
        Jdk21DeploymentLinks.addResourceLinks(jSONArray, l2);
        jSONObject.put("resourceLinks", (Object)jSONArray);
    }

    private static boolean validTarget(String string, String string2) {
        return string != null && string.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}") && string2 != null && string2.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}");
    }

    private static String jobs() {
        String string = Jdk21Routing.jenkins();
        return string.matches("https?://[A-Za-z0-9.-]+(?::[0-9]{1,5})?/?") ? string.replaceFirst("/$", "") + "/job/" : null;
    }

    private static void addJenkinsLinks(JSONArray jSONArray, String string, String string2, boolean bl) {
        if (string2 != null) {
            Jdk21DeploymentLinks.add(jSONArray, "Jenkins", string2);
        }
        if (string != null) {
            Jdk21DeploymentLinks.add(jSONArray, "JksJob", string + DeployJarAppWithJDK21.jobFor(bl) + "/");
        }
    }

    private static void addRuntimeLinks(JSONArray jSONArray, String string, String string2, String string3, String string4, String string5) {
        String string6 = "/theone-web/app/catalina?ip=" + string;
        Jdk21DeploymentLinks.add(jSONArray, "Log", string6 + "&logType=tail&file=" + Jdk21DeploymentLinks.encode(string3 + "/logs/stdout.log"));
        Jdk21DeploymentLinks.add(jSONArray, "Port", string6 + "&logType=javaProcess&grep=" + string2);
        if (string4 != null && string4.matches("[1-9][0-9]{0,4}") && Integer.parseInt(string4) <= 65535 && string5 != null && string5.matches("(?:/[A-Za-z0-9_.-]+)*/?")) {
            Jdk21DeploymentLinks.add(jSONArray, "Status", "/theone-web/curl/get?URL=" + Jdk21DeploymentLinks.encode("http://" + string + ":" + string4 + string5.replaceFirst("/$", "") + "/actuator/health"));
        }
    }

    private static void addResourceLinks(JSONArray jSONArray, Long l) {
        Jdk21DeploymentLinks.add(jSONArray, "r", "/theone-web/sceneResource?search.id_eq=" + l);
        Jdk21DeploymentLinks.add(jSONArray, "p", "/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=" + l);
    }

    private static Long resource(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, Long l, String string, boolean bl) {
        String string2 = "SELECT r.id FROM to_scene_resource r JOIN to_scene s ON s.id=r.scene_id AND s.is_valid='Y' JOIN to_vm v ON v.id=r.vm_id AND v.is_valid='Y' JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' WHERE r.is_valid='Y' AND s.scene_type=? AND t.resource_type_code=? AND v.ip=? AND r.resource_name=CONCAT(?,v.id)";
        List list = bl ? jdbcTemplate.queryForList(string2 + " AND EXISTS (SELECT 1 FROM ops_app_deploy d WHERE d.id=? AND d.app_id=? " + "AND d.app_env='SIMULATION' AND d.vm_id=r.vm_id AND d.ip=v.ip)", Long.class, new Object[]{"SIMULATION", "jdk21-managed-jar-simulation", string, "JDK21-SIM-deploy-" + l + "-", l, opsAppEntity.getId()}) : jdbcTemplate.queryForList(string2 + " AND v.vm_group='TEST'", Long.class, new Object[]{"TEST", "jdk21-managed-jar-test", string, "JDK21-TEST-config-" + l + "-"});
        return list.size() == 1 ? (Long)list.get(0) : null;
    }

    private static String console(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, Long l, Long l2, String string, boolean bl) {
        List list;
        String string2 = "SELECT b.id FROM to_build b JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id ";
        String string3 = " AND FIND_IN_SET(?,b.description)>0 ORDER BY b.id DESC LIMIT 1";
        String string4 = l2 + "|11";
        List list2 = list = bl ? jdbcTemplate.queryForList(string2 + "JOIN ops_simulation_release_request q ON q.id=p.object_id " + "WHERE p.object_type=? AND q.deploy_id=? AND q.app_id=? AND q.resource_id=?" + string3, Long.class, new Object[]{"jdk21_sim_deploy", l, opsAppEntity.getId(), l2, string4}) : jdbcTemplate.queryForList(string2 + "WHERE p.object_type=? AND p.object_id=?" + string3, Long.class, new Object[]{"jdk21_test_deploy", l, string4});
        if (list.isEmpty()) {
            return null;
        }
        return Jdk21DeploymentLinks.consoleForBuild(opsAppEntity, string, (Long)list.get(0), l2, bl, null);
    }

    private static String productConsole(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, Long l, String string) {
        List list = jdbcTemplate.queryForList("SELECT b.id AS build_id,q.resource_id,s.code_version FROM ops_simulation_release_version s JOIN ops_simulation_release_request q ON q.id=s.request_id AND q.app_id=? JOIN to_plan p ON p.object_id=q.id AND p.object_type=? JOIN to_build b ON b.plan_id=p.id AND b.scene_id=p.scene_id WHERE s.app_version_id=? AND FIND_IN_SET(CONCAT(q.resource_id,'|11'),b.description)>0 ORDER BY b.id DESC LIMIT 1", new Object[]{opsAppEntity.getId(), "jdk21_sim_deploy", l});
        if (list.isEmpty()) {
            return null;
        }
        Map map = (Map)list.get(0);
        return Jdk21DeploymentLinks.consoleForBuild(opsAppEntity, string, ((Number)map.get("build_id")).longValue(), ((Number)map.get("resource_id")).longValue(), true, (String)map.get("code_version"));
    }

    private static String consoleForBuild(OpsAppEntity opsAppEntity, String string, long l, Long l2, boolean bl, String string2) {
        Path path = LOGS.resolve(Long.toString(l)).resolve(l2.toString()).resolve("jdk21-artifact.json");
        if (string != null) {
            try {
                if (Files.isRegularFile(path, new LinkOption[0]) && Files.size(path) <= 32768L) {
                    String string3;
                    Long l3;
                    JSONObject jSONObject = JSON.parseObject((String)new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
                    Long l4 = l3 = jSONObject == null ? null : jSONObject.getLong("build");
                    if (l3 != null && l3 > 0L && ((Long)opsAppEntity.getId()).equals(jSONObject.getLong("appId")) && (string2 == null || string2.equals(jSONObject.getString("codeVersion"))) && ("JDK_21_Jar".equals(string3 = DeployJarAppWithJDK21.receiptJob(jSONObject)) || DeployJarAppWithJDK21.jobFor(bl).equals(string3))) {
                        return string + string3 + "/" + l3 + "/console";
                    }
                }
            }
            catch (IOException | RuntimeException exception) {
                // empty catch block
            }
        }
        return "/theone-web/build/" + l + "/" + l2 + "/11/viewLog";
    }

    private static String encode(String string) {
        try {
            return URLEncoder.encode(string, "UTF-8");
        }
        catch (UnsupportedEncodingException unsupportedEncodingException) {
            throw new AssertionError((Object)unsupportedEncodingException);
        }
    }

    private static void add(JSONArray jSONArray, String string, String string2) {
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("linkName", (Object)string);
        jSONObject.put("linkUrl", (Object)string2);
        jSONArray.add((Object)jSONObject);
    }
}
