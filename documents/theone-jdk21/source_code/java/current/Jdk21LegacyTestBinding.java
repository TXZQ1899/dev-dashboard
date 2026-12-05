package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.prism.sys.user.entity.User;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the historical TEST binding registered before the generic executor. */
public final class Jdk21LegacyTestBinding {
    static final long APP_ID = 1532L;
    static final long CONFIG_ID = 18557L;
    static final String IP = "10.58.9.227";
    private static final String LAB = "/opt/devops-jdk21-lab";
    private static final String[] OPS = {"deploy", "restart", "stop"};
    private static final int[] RESTART_ACTIONS = {25, 4, 3, 24};
    private static final Pattern EVENT = Pattern.compile("ENV_RESULT (\\{[^\\r\\n}]{0,1500}\\})");

    private Jdk21LegacyTestBinding() {}

    static JSONObject checkedScope(JdbcTemplate db) throws IOException {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        Object user = request == null ? null : request.getAttribute("user", RequestAttributes.SCOPE_REQUEST);
        return checkedScope(user instanceof User ? (User) user : null, db);
    }

    public static JSONObject checkedScope(User user, JdbcTemplate db) throws IOException {
        if (!GeneralJdk21.enabled() || user == null || !SecurityUtils.getSubject().isAuthenticated()
                || !"tangwei1".equals(user.getUsername())) return null;
        Path path=Paths.get(LAB,"environment-controls","scope.json");
        JSONObject config=JSON.parseObject(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));
        JSONObject plans=config.getJSONObject("plans");
        if (!user.getId().equals(config.getLong("operatorId")) || config.getIntValue("resourceId")!=38519
                || config.getIntValue("legacyRestartPlanId")!=17000 || plans==null || plans.size()!=OPS.length) {
            return null;
        }
        Integer target=db.queryForObject("SELECT COUNT(*) FROM to_scene_resource r JOIN to_scene s ON s.id=r.scene_id "
                +"JOIN to_vm v ON v.id=r.vm_id JOIN ops_app_instance_config c ON c.id=18557 "
                +"JOIN ops_app a ON a.id=c.app_id WHERE r.id=38519 AND r.resource_type_id=167 AND r.is_valid='Y' "
                +"AND s.id=283 AND s.scene_type='TEST' AND s.is_valid='Y' AND v.id=2969 AND v.ip='10.58.9.227' "
                +"AND v.is_valid='Y' AND v.vm_group='TEST' AND c.app_id=1532 AND c.app_type='app' "
                +"AND c.jdk_version='JDK21' AND c.version_control_name='release-test-jdk21' "
                +"AND a.jdk_version='JDK18' AND a.app_type='war8'",Integer.class);
        if (!Integer.valueOf(1).equals(target)) { throw new IllegalArgumentException("试点测试实例的资源或计划绑定已变更"); }
        for (String op:OPS) {
            JSONObject plan=plans.getJSONObject(op);
            if (plan==null) { throw new IllegalArgumentException("试点测试实例的资源或计划绑定已变更"); }
            if ("restart".equals(op)) {
                if (!validRestart(db,plan)) { throw new IllegalArgumentException("试点测试实例的资源或计划绑定已变更"); }
                continue;
            }
            Integer count=db.queryForObject("SELECT COUNT(*) FROM to_plan p JOIN to_resource_action x "
                    +"ON x.resource_type_id=167 AND x.action_type_id=? AND x.is_valid='Y' "
                    +"WHERE p.id=? AND p.scene_id=283 AND p.object_id=38519 AND p.object_type=? AND p.plan_content=? "
                    +"AND x.description='phoenix-order JDK21 TEST environment operation'", Integer.class,
                    plan.getLong("actionId"),plan.getLong("planId"),"jdk21_env_"+op,"38519|"+plan.getLong("actionId"));
            if (!Integer.valueOf(1).equals(count)) { throw new IllegalArgumentException("试点测试实例的资源或计划绑定已变更"); }
        }
        return config;
    }

    private static boolean validRestart(JdbcTemplate db,JSONObject plan) {
        long resource=plan.getLongValue("resourceId");
        StringBuilder steps=new StringBuilder();
        for (int action:RESTART_ACTIONS) {
            if (steps.length()>0) steps.append(",JOIN,");
            steps.append(resource).append('|').append(action);
        }
        Integer matches=db.queryForObject("SELECT COUNT(*) FROM to_plan p JOIN to_scene_resource r ON p.object_id=r.id "
                +"JOIN to_resource_type t ON t.id=r.resource_type_id WHERE p.id=? AND p.scene_id=283 "
                +"AND p.object_type='jdk21_env_restart4' AND p.plan_content=? AND r.id=? AND r.scene_id=283 AND r.vm_id=2969 "
                +"AND r.IS_VALID='Y' AND r.resource_name='TEST-phoenix-order-JDK21-RESTART-1532' "
                +"AND t.id=? AND t.resource_type_code='spring-boot-jdk21-test-order-restart' AND t.IS_VALID='Y' "
                +"AND (SELECT COUNT(DISTINCT x.action_type_id) FROM to_resource_action x WHERE x.resource_type_id=t.id "
                +"AND x.action_type_id IN(25,4,3,24) AND x.is_valid='Y' AND x.script_type='GROOVY' "
                +"AND x.description='phoenix-order JDK21 native restart')=4",
                Integer.class,plan.getLong("planId"),steps.toString(),resource,plan.getLong("resourceTypeId"));
        return Integer.valueOf(1).equals(matches);
    }

    public static Object[] planIds(JSONObject config) {
        JSONObject plans=config.getJSONObject("plans");
        return new Object[]{plans.getJSONObject("deploy").getLong("planId"),
                plans.getJSONObject("restart").getLong("planId"),plans.getJSONObject("stop").getLong("planId"),
                config.getLong("legacyRestartPlanId")};
    }

    public static boolean pending(JdbcTemplate db, JSONObject config) {
        Integer pending=db.queryForObject(
                "SELECT COUNT(*) FROM to_build WHERE SCENE_ID=283 AND PLAN_ID IN (16998,?,?,?,?) AND END_TIME IS NULL",
                Integer.class,planIds(config));
        return pending!=null && pending.intValue()>0;
    }

    public static List<Map<String,Object>> history(JdbcTemplate db, JSONObject config) {
        return db.queryForList(
                "SELECT ID id,PLAN_ID planId,STATUS status,START_TIME started,END_TIME ended FROM to_build "
                +"WHERE SCENE_ID=283 AND PLAN_ID IN (?,?,?,?) ORDER BY ID DESC LIMIT 20",planIds(config));
    }

    public static String operation(JSONObject config,Map<String,Object> record) {
        long id=((Number)record.get("planId")).longValue();
        for (String op:OPS) if (config.getJSONObject("plans").getJSONObject(op).getLongValue("planId")==id) return op;
        return id==config.getLongValue("legacyRestartPlanId") ? "restart" : "";
    }

    public static JSONObject runtime(JSONObject config,Map<String,Object> record) throws IOException {
        JSONObject restart=config.getJSONObject("plans").getJSONObject("restart");
        long planId=((Number)record.get("planId")).longValue();
        long resource=planId==restart.getLongValue("planId") ? restart.getLongValue("resourceId") : config.getLongValue("resourceId");
        Path directory=Paths.get(LAB,"phase-four","build-logs",Long.toString(((Number)record.get("id")).longValue()),
                Long.toString(resource));
        if (!Files.isDirectory(directory)) return null;
        try (java.nio.file.DirectoryStream<Path> stream=Files.newDirectoryStream(directory)) {
            for (Path path:stream) {
                if (!path.getFileName().toString().matches("[1-9][0-9]*")) continue;
                Path file=path.resolve("log.out");
                if (!Files.isRegularFile(file) || Files.size(file)>262144) continue;
                Matcher matcher=EVENT.matcher(new String(Files.readAllBytes(file),StandardCharsets.UTF_8));
                while (matcher.find()) {
                    try {
                        JSONObject item=JSON.parseObject(matcher.group(1));
                        if (item!=null && ("UP".equals(item.getString("service"))
                                || "STOPPED".equals(item.getString("service")))) return item;
                    } catch (RuntimeException ignored) { }
                }
            }
        }
        return null;
    }

}
