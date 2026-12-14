/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.prism.sys.user.entity.User;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

public final class Jdk21LegacyTestBinding {
    static final long APP_ID = 1532L;
    static final long CONFIG_ID = 18557L;
    static final String IP = "10.58.9.227";
    private static final String LAB = "/opt/devops-jdk21-lab";
    private static final String[] OPS = new String[]{"deploy", "restart", "stop"};
    private static final int[] RESTART_ACTIONS = new int[]{25, 4, 3, 24};
    private static final Pattern EVENT = Pattern.compile("ENV_RESULT (\\{[^\\r\\n}]{0,1500}\\})");

    private Jdk21LegacyTestBinding() {
    }

    static JSONObject checkedScope(JdbcTemplate jdbcTemplate) throws IOException {
        RequestAttributes requestAttributes = RequestContextHolder.getRequestAttributes();
        Object object = requestAttributes == null ? null : requestAttributes.getAttribute("user", 0);
        return Jdk21LegacyTestBinding.checkedScope(object instanceof User ? (User)object : null, jdbcTemplate);
    }

    public static JSONObject checkedScope(User user, JdbcTemplate jdbcTemplate) throws IOException {
        if (!(GeneralJdk21.enabled() && user != null && SecurityUtils.getSubject().isAuthenticated() && "tangwei1".equals(user.getUsername()))) {
            return null;
        }
        Path path = Paths.get(LAB, "environment-controls", "scope.json");
        JSONObject jSONObject = JSON.parseObject((String)new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
        JSONObject jSONObject2 = jSONObject.getJSONObject("plans");
        if (!((Long)user.getId()).equals(jSONObject.getLong("operatorId")) || jSONObject.getIntValue("resourceId") != 38519 || jSONObject.getIntValue("legacyRestartPlanId") != 17000 || jSONObject2 == null || jSONObject2.size() != OPS.length) {
            return null;
        }
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_scene_resource r JOIN to_scene s ON s.id=r.scene_id JOIN to_vm v ON v.id=r.vm_id JOIN ops_app_instance_config c ON c.id=18557 JOIN ops_app a ON a.id=c.app_id WHERE r.id=38519 AND r.resource_type_id=167 AND r.is_valid='Y' AND s.id=283 AND s.scene_type='TEST' AND s.is_valid='Y' AND v.id=2969 AND v.ip='10.58.9.227' AND v.is_valid='Y' AND v.vm_group='TEST' AND c.app_id=1532 AND c.app_type='app' AND c.jdk_version='JDK21' AND c.version_control_name='release-test-jdk21' AND a.jdk_version='JDK18' AND a.app_type='war8'", Integer.class);
        if (!Integer.valueOf(1).equals(n)) {
            throw new IllegalArgumentException("\u8bd5\u70b9\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u8d44\u6e90\u6216\u8ba1\u5212\u7ed1\u5b9a\u5df2\u53d8\u66f4");
        }
        for (String string : OPS) {
            JSONObject jSONObject3 = jSONObject2.getJSONObject(string);
            if (jSONObject3 == null) {
                throw new IllegalArgumentException("\u8bd5\u70b9\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u8d44\u6e90\u6216\u8ba1\u5212\u7ed1\u5b9a\u5df2\u53d8\u66f4");
            }
            if ("restart".equals(string)) {
                if (Jdk21LegacyTestBinding.validRestart(jdbcTemplate, jSONObject3)) continue;
                throw new IllegalArgumentException("\u8bd5\u70b9\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u8d44\u6e90\u6216\u8ba1\u5212\u7ed1\u5b9a\u5df2\u53d8\u66f4");
            }
            Integer n2 = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_plan p JOIN to_resource_action x ON x.resource_type_id=167 AND x.action_type_id=? AND x.is_valid='Y' WHERE p.id=? AND p.scene_id=283 AND p.object_id=38519 AND p.object_type=? AND p.plan_content=? AND x.description='phoenix-order JDK21 TEST environment operation'", Integer.class, new Object[]{jSONObject3.getLong("actionId"), jSONObject3.getLong("planId"), "jdk21_env_" + string, "38519|" + jSONObject3.getLong("actionId")});
            if (Integer.valueOf(1).equals(n2)) continue;
            throw new IllegalArgumentException("\u8bd5\u70b9\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u8d44\u6e90\u6216\u8ba1\u5212\u7ed1\u5b9a\u5df2\u53d8\u66f4");
        }
        return jSONObject;
    }

    private static boolean validRestart(JdbcTemplate jdbcTemplate, JSONObject jSONObject) {
        long l = jSONObject.getLongValue("resourceId");
        StringBuilder stringBuilder = new StringBuilder();
        for (int n : RESTART_ACTIONS) {
            if (stringBuilder.length() > 0) {
                stringBuilder.append(",JOIN,");
            }
            stringBuilder.append(l).append('|').append(n);
        }
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_plan p JOIN to_scene_resource r ON p.object_id=r.id JOIN to_resource_type t ON t.id=r.resource_type_id WHERE p.id=? AND p.scene_id=283 AND p.object_type='jdk21_env_restart4' AND p.plan_content=? AND r.id=? AND r.scene_id=283 AND r.vm_id=2969 AND r.IS_VALID='Y' AND r.resource_name='TEST-phoenix-order-JDK21-RESTART-1532' AND t.id=? AND t.resource_type_code='spring-boot-jdk21-test-order-restart' AND t.IS_VALID='Y' AND (SELECT COUNT(DISTINCT x.action_type_id) FROM to_resource_action x WHERE x.resource_type_id=t.id AND x.action_type_id IN(25,4,3,24) AND x.is_valid='Y' AND x.script_type='GROOVY' AND x.description='phoenix-order JDK21 native restart')=4", Integer.class, new Object[]{jSONObject.getLong("planId"), stringBuilder.toString(), l, jSONObject.getLong("resourceTypeId")});
        return Integer.valueOf(1).equals(n);
    }

    public static Object[] planIds(JSONObject jSONObject) {
        JSONObject jSONObject2 = jSONObject.getJSONObject("plans");
        return new Object[]{jSONObject2.getJSONObject("deploy").getLong("planId"), jSONObject2.getJSONObject("restart").getLong("planId"), jSONObject2.getJSONObject("stop").getLong("planId"), jSONObject.getLong("legacyRestartPlanId")};
    }

    public static boolean pending(JdbcTemplate jdbcTemplate, JSONObject jSONObject) {
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build WHERE SCENE_ID=283 AND PLAN_ID IN (16998,?,?,?,?) AND END_TIME IS NULL", Integer.class, Jdk21LegacyTestBinding.planIds(jSONObject));
        return n != null && n > 0;
    }

    public static List<Map<String, Object>> history(JdbcTemplate jdbcTemplate, JSONObject jSONObject) {
        return jdbcTemplate.queryForList("SELECT ID id,PLAN_ID planId,STATUS status,START_TIME started,END_TIME ended FROM to_build WHERE SCENE_ID=283 AND PLAN_ID IN (?,?,?,?) ORDER BY ID DESC LIMIT 20", Jdk21LegacyTestBinding.planIds(jSONObject));
    }

    public static String operation(JSONObject jSONObject, Map<String, Object> map) {
        long l = ((Number)map.get("planId")).longValue();
        for (String string : OPS) {
            if (jSONObject.getJSONObject("plans").getJSONObject(string).getLongValue("planId") != l) continue;
            return string;
        }
        return l == jSONObject.getLongValue("legacyRestartPlanId") ? "restart" : "";
    }

    public static JSONObject runtime(JSONObject jSONObject, Map<String, Object> map) throws IOException {
        JSONObject jSONObject2 = jSONObject.getJSONObject("plans").getJSONObject("restart");
        long l = ((Number)map.get("planId")).longValue();
        long l2 = l == jSONObject2.getLongValue("planId") ? jSONObject2.getLongValue("resourceId") : jSONObject.getLongValue("resourceId");
        Path path = Paths.get(LAB, "phase-four", "build-logs", Long.toString(((Number)map.get("id")).longValue()), Long.toString(l2));
        if (!Files.isDirectory(path, new LinkOption[0])) {
            return null;
        }
        try (DirectoryStream<Path> directoryStream = Files.newDirectoryStream(path);){
            for (Path path2 : directoryStream) {
                Path path3;
                if (!path2.getFileName().toString().matches("[1-9][0-9]*") || !Files.isRegularFile(path3 = path2.resolve("log.out"), new LinkOption[0]) || Files.size(path3) > 262144L) continue;
                Matcher matcher = EVENT.matcher(new String(Files.readAllBytes(path3), StandardCharsets.UTF_8));
                while (matcher.find()) {
                    try {
                        JSONObject jSONObject3 = JSON.parseObject((String)matcher.group(1));
                        if (jSONObject3 == null || !"UP".equals(jSONObject3.getString("service")) && !"STOPPED".equals(jSONObject3.getString("service"))) continue;
                        JSONObject jSONObject4 = jSONObject3;
                        return jSONObject4;
                    }
                    catch (RuntimeException runtimeException) {}
                }
            }
        }
        return null;
    }
}
