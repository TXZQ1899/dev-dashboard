package com.lvmama.ops.jdk21;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.prism.common.entity.http.ResponseObject;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 应用详情页 JDK21 实例卡片：TEST 环境按实例配置 + 目标 IP 补齐原本缺失的 JDK21 卡片。
 * 字段语义与状态计算对齐 lab 副本的 Jdk21EnvironmentStatus，数据全部取自共享库。
 */
public final class Jdk21InstanceCards {

    private static final Logger log = LoggerFactory.getLogger(Jdk21InstanceCards.class);

    private static final String PLAN_DEPLOY = "jdk21_test_deploy";
    private static final String PLAN_RESTART = "jdk21_test_restart";
    private static final String PLAN_STOP = "jdk21_test_stop";

    private static final String PLAN_SIM_DEPLOY = "jdk21_sim_deploy";
    private static final String PLAN_SIM_RESTART = "jdk21_sim_restart";
    private static final String PLAN_SIM_STOP = "jdk21_sim_stop";

    private static final String PLAN_PROD_DEPLOY = "jdk21_prod_deploy";
    private static final String PLAN_PROD_RESTART = "jdk21_prod_restart";
    private static final String PLAN_PROD_STOP = "jdk21_prod_stop";

    private static final String TEST_LOG_DIR = "/opt/apps/";
    private static final String SIM_LOG_DIR = "/opt/theone-jdk21/simulation/";

    private Jdk21InstanceCards() {
    }

    public static void enrich(ResponseObject response, Long appId, String envtype) {
        if (response == null || appId == null || envtype == null) {
            return;
        }
        try {
            if (Jdk21Const.ENV_TEST.equalsIgnoreCase(envtype)) {
                doEnrich(response, appId, envtype);
            } else if (Jdk21Const.ENV_SIMULATION.equalsIgnoreCase(envtype)) {
                doEnrichSimulation(response, appId);
            } else if (Jdk21Const.ENV_PRODUCT.equalsIgnoreCase(envtype)) {
                doEnrichProduct(response, appId);
            }
        } catch (Exception e) {
            log.warn("JDK21 实例卡片补齐失败 appId=" + appId + " env=" + envtype, e);
        }
    }

    /**
     * 仿真环境：已切到 JDK21 的仿真实例按 TEST 同一套新逻辑展示卡片，
     * 资源链接改指 JDK21 仿真资源。
     */
    private static void doEnrichSimulation(ResponseObject response, Long appId) {
        OpsAppEntity app = Jdk21Support.app(appId);
        if (app == null || response.getObj() == null) {
            return;
        }
        JSONObject obj = (JSONObject) JSON.toJSON(response.getObj());
        JSONArray deployList = obj.getJSONArray("deployList");
        if (deployList == null || deployList.isEmpty()) {
            return;
        }
        Long sceneId = Jdk21Support.sceneId(Jdk21Const.ENV_SIMULATION);
        Long typeId = Jdk21Support.resourceTypeId(Jdk21Const.TYPE_SIMULATION);
        boolean changed = false;
        for (int i = 0; i < deployList.size(); i++) {
            JSONObject row = deployList.getJSONObject(i);
            if (row == null) {
                continue;
            }
            Long deployId = row.getLong("deployId");
            String ip = row.getString("ip");
            if (deployId == null || Jdk21Support.isEmpty(ip)) {
                continue;
            }
            Long vmId = Jdk21Support.vmIdByIp(ip);
            if (vmId == null) {
                continue;
            }
            Long resourceId = Jdk21Support.findResource(sceneId, vmId, typeId,
                    Jdk21Const.RESOURCE_NAME_SIM_PREFIX + deployId + "-" + vmId);
            if (resourceId == null) {
                continue;
            }
            Map<String, Object> run = latestRun(ip, resourceId, PLAN_SIM_DEPLOY, PLAN_SIM_RESTART, PLAN_SIM_STOP);
            JSONObject jdk21 = status(ip, run);
            row.put("jdk21", jdk21);
            row.put("resourceLinks", links(app, ip, resourceId, SIM_LOG_DIR + app.getAppName()));
            if (run != null) {
                applyManagedState(row, jdk21, string(run.get("object_type")), "simulationRelease");
            }
            changed = true;
        }
        if (changed) {
            response.setObj(obj);
        }
    }

    /** 仿真/线上卡片沿用原生模板，用 JDK21 构建结果覆盖状态字段。 */
    private static void applyManagedState(JSONObject row, JSONObject jdk21, String planType, String releaseKey) {
        boolean stopped = planType.endsWith("_stop");
        boolean restart = planType.endsWith("_restart");
        row.put("status", jdk21.getString("status"));
        row.put("actionType", stopped ? "停止" : (restart ? "重启" : "部署"));
        row.put("deployStep", jdk21.getString("step"));
        if (Boolean.TRUE.equals(jdk21.getBoolean("healthy"))) {
            row.put("appHttpStatus", Integer.valueOf(2));
        } else if (Boolean.TRUE.equals(jdk21.getBoolean("stopped"))) {
            row.put("appHttpStatus", Integer.valueOf(3));
        } else if (Boolean.TRUE.equals(jdk21.getBoolean("running"))) {
            row.put("appHttpStatus", Integer.valueOf(1));
        }
        // 必须是独立副本：同一对象重复引用会被 fastjson 序列化成 $ref，前端取不到 detailUrl
        row.put(releaseKey, JSON.parseObject(jdk21.toJSONString()));
    }

    /**
     * 生产环境沿用原生部署行，把资源的 r/p 链接改指 JDK21 生产资源，
     * 并在存在 JDK21 生产构建时用其结果覆盖卡片状态。
     */
    private static void doEnrichProduct(ResponseObject response, Long appId) {
        OpsAppEntity app = Jdk21Support.app(appId);
        if (app == null || response.getObj() == null) {
            return;
        }
        JSONObject obj = (JSONObject) JSON.toJSON(response.getObj());
        JSONArray deployList = obj.getJSONArray("deployList");
        if (deployList == null) {
            return;
        }
        boolean changed = false;
        for (int i = 0; i < deployList.size(); i++) {
            JSONObject row = deployList.getJSONObject(i);
            if (row == null) {
                continue;
            }
            Long deployId = row.getLong("deployId");
            String ip = row.getString("ip");
            if (deployId == null || Jdk21Support.isEmpty(ip)) {
                continue;
            }
            Long vmId = Jdk21Support.vmIdByIp(ip);
            if (vmId == null) {
                continue;
            }
            Long resourceId = Jdk21Support.findResource(Jdk21Support.sceneId(Jdk21Const.ENV_PRODUCT), vmId,
                    Jdk21Support.resourceTypeId(Jdk21Const.TYPE_PRODUCT),
                    Jdk21Const.RESOURCE_NAME_PRODUCT_PREFIX + deployId + "-" + vmId);
            if (resourceId == null) {
                continue;
            }
            row.put("resourceLinks", relink(row.getJSONArray("resourceLinks"), resourceId));
            Map<String, Object> run = latestRun(ip, resourceId, PLAN_PROD_DEPLOY, PLAN_PROD_RESTART, PLAN_PROD_STOP);
            if (run != null) {
                JSONObject jdk21 = status(ip, run);
                row.put("jdk21", jdk21);
                applyManagedState(row, jdk21, string(run.get("object_type")), "productionRelease");
            }
            changed = true;
        }
        if (changed) {
            response.setObj(obj);
        }
    }

    private static JSONArray relink(JSONArray existing, Long resourceId) {
        JSONArray result = new JSONArray();
        boolean r = false;
        boolean p = false;
        if (existing != null) {
            for (int i = 0; i < existing.size(); i++) {
                JSONObject link = existing.getJSONObject(i);
                if (link == null) {
                    continue;
                }
                String name = link.getString("linkName");
                if ("r".equals(name)) {
                    result.add(link("r", "/theone-web/sceneResource?search.id_eq=" + resourceId));
                    r = true;
                } else if ("p".equals(name)) {
                    result.add(link("p", "/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=" + resourceId));
                    p = true;
                } else {
                    result.add(link);
                }
            }
        }
        if (!r) {
            result.add(link("r", "/theone-web/sceneResource?search.id_eq=" + resourceId));
        }
        if (!p) {
            result.add(link("p", "/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=" + resourceId));
        }
        return result;
    }

    private static void doEnrich(ResponseObject response, Long appId, String envtype) {
        List<Map<String, Object>> configs = Jdk21Support.jdbc().queryForList(
                "SELECT c.id,c.ips,c.project_id,p.project_name FROM ops_app_instance_config c "
                        + "LEFT JOIN ops_project p ON p.id=c.project_id "
                        + "WHERE c.app_id=? AND LOWER(c.app_type)='app' "
                        + "AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21') ORDER BY c.id",
                appId);
        if (configs.isEmpty()) {
            return;
        }
        OpsAppEntity app = Jdk21Support.app(appId);
        if (app == null) {
            return;
        }
        JSONObject obj = response.getObj() == null
                ? new JSONObject() : (JSONObject) JSON.toJSON(response.getObj());
        JSONArray deployList = obj.getJSONArray("deployList");
        if (deployList == null) {
            deployList = new JSONArray();
        }
        for (Map<String, Object> config : configs) {
            Long configId = number(config.get("id"));
            Set<String> targets = targets(config.get("ips") == null ? "" : String.valueOf(config.get("ips")));
            for (String ip : targets) {
                JSONObject row = matchingRow(deployList, configId, ip);
                Map<String, Object> run = latestManagedRun(ip, configId);
                if (run == null && row != null && row.getLong("deployId") != null) {
                    continue;
                }
                if (row == null) {
                    row = new JSONObject();
                    row.put("configId", configId);
                    row.put("projectId", config.get("project_id"));
                    row.put("projectName", config.get("project_name"));
                    row.put("ip", ip);
                    deployList.add(row);
                }
                row.put("jdk21", status(ip, run));
                Long resourceId = resourceId(configId, ip);
                row.put("resourceLinks", links(app, ip, resourceId, TEST_LOG_DIR + app.getAppName()));
            }
        }
        if (response.getObj() == null) {
            obj.put("appId", appId);
            obj.put("appEnv", envtype);
            obj.put("appName", app.getAppName());
            obj.put("appType", app.getAppType());
        }
        obj.put("deployList", deployList);
        response.setObj(obj);
    }

    private static Set<String> targets(String ips) {
        Set<String> result = new LinkedHashSet<String>();
        for (String part : ips.split(",")) {
            String ip = part.trim();
            if (!ip.isEmpty()) {
                result.add(ip);
            }
        }
        return result;
    }

    private static JSONObject matchingRow(JSONArray deployList, Long configId, String ip) {
        for (int i = 0; i < deployList.size(); i++) {
            JSONObject row = deployList.getJSONObject(i);
            if (row == null || !configId.equals(row.getLong("configId"))) {
                continue;
            }
            if (ip.equals(row.getString("ip"))) {
                return row;
            }
        }
        return null;
    }

    private static Long resourceId(Long configId, String ip) {
        Long vmId = Jdk21Support.vmIdByIp(ip);
        if (vmId == null) {
            return null;
        }
        return Jdk21Support.findResource(Jdk21Support.sceneId(Jdk21Const.ENV_TEST), vmId,
                Jdk21Support.resourceTypeId(Jdk21Const.TYPE_TEST),
                Jdk21Const.RESOURCE_NAME_TEST_PREFIX + configId + "-" + vmId);
    }

    /** 目标 IP 上最近一次 JDK21 托管动作（部署/重启/停止）的构建。 */
    private static Map<String, Object> latestManagedRun(String ip, Long configId) {
        List<Map<String, Object>> rows = Jdk21Support.jdbc().queryForList(
                "SELECT p.id AS plan_id,p.object_type,b.id AS build_id,b.status,b.end_time,b.description,"
                        + "r.id AS resource_id FROM to_plan p JOIN to_build b ON b.plan_id=p.id "
                        + "JOIN to_scene_resource r ON r.scene_id=p.scene_id "
                        + "JOIN to_vm v ON v.id=r.vm_id AND v.ip=? "
                        + "WHERE p.object_type IN (?,?,?) AND p.object_id=? "
                        + "AND r.resource_name=CONCAT(?,p.object_id,'-',v.id) "
                        + "AND b.description REGEXP CONCAT('(^|,)',r.id,'[|][0-9]+(,|$)') "
                        + "ORDER BY b.id DESC LIMIT 1",
                ip, PLAN_DEPLOY, PLAN_RESTART, PLAN_STOP, configId, Jdk21Const.RESOURCE_NAME_TEST_PREFIX);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 指定资源上最近一次 JDK21 托管动作的构建。 */
    private static Map<String, Object> latestRun(String ip, Long resourceId, String... planTypes) {
        if (resourceId == null) {
            return null;
        }
        StringBuilder sql = new StringBuilder(
                "SELECT p.id AS plan_id,p.object_type,b.id AS build_id,b.status,b.end_time,b.description,"
                        + "r.id AS resource_id FROM to_plan p JOIN to_build b ON b.plan_id=p.id "
                        + "JOIN to_scene_resource r ON r.id=? AND r.scene_id=p.scene_id "
                        + "JOIN to_vm v ON v.id=r.vm_id AND v.ip=? WHERE p.object_type IN (");
        for (int i = 0; i < planTypes.length; i++) {
            sql.append(i == 0 ? "?" : ",?");
        }
        sql.append(") AND b.description REGEXP CONCAT('(^|,)',r.id,'[|][0-9]+(,|$)') ORDER BY b.id DESC LIMIT 1");
        List<Object> args = new ArrayList<Object>();
        args.add(resourceId);
        args.add(ip);
        for (String planType : planTypes) {
            args.add(planType);
        }
        List<Map<String, Object>> rows = Jdk21Support.jdbc().queryForList(sql.toString(), args.toArray());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static JSONObject status(String ip, Map<String, Object> run) {
        JSONObject status = new JSONObject();
        status.put("ip", ip);
        JSONArray ips = new JSONArray();
        ips.add(ip);
        status.put("ips", ips);
        status.put("status", "待部署");
        status.put("health", "待检查");
        status.put("step", "待部署");
        if (run == null) {
            return status;
        }
        Long planId = number(run.get("plan_id"));
        Long buildId = number(run.get("build_id"));
        Long resourceId = number(run.get("resource_id"));
        String planType = string(run.get("object_type"));
        String description = string(run.get("description"));
        Map<Long, String> runs = new LinkedHashMap<Long, String>();
        for (Map<String, Object> row : Jdk21Support.jdbc().queryForList(
                "SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id",
                buildId, resourceId)) {
            runs.put(number(row.get("action_type_id")), string(row.get("status")));
        }
        List<Long> steps = stepsForResource(description, resourceId);
        boolean success = "SUCCESS".equals(string(run.get("status"))) || completed(steps, runs);
        boolean running = run.get("end_time") == null && !success;
        boolean stopped = planType.endsWith("_stop");
        boolean restart = planType.endsWith("_restart");
        status.put("running", running);
        status.put("buildId", buildId);
        if (planId != null) {
            status.put("detailUrl", "/theone-web/build/" + planId + "/" + buildId + "/planRunDetail");
        }
        status.put("mode", planType.endsWith("_deploy") ? mode(steps) : operationLabel(stopped, restart));
        status.put("status", running ? "执行中" : (success ? "执行成功" : "执行失败"));
        status.put("health", running ? (stopped ? "正在停止" : "等待健康检查")
                : (success ? (stopped ? "已停止" : "发布健康检查通过") : "请查看运行详情"));
        status.put("step", operationStep(stopped, restart));
        status.put("healthy", success && !stopped ? 1 : 0);
        status.put("stopped", success && stopped ? 1 : 0);
        return status;
    }

    private static List<Long> stepsForResource(String description, Long resourceId) {
        List<Long> steps = new ArrayList<Long>();
        if (description == null || resourceId == null) {
            return steps;
        }
        String prefix = resourceId + "|";
        for (String item : description.split(",")) {
            if (!item.startsWith(prefix)) {
                continue;
            }
            String action = item.substring(prefix.length());
            if (action.matches("[0-9]{1,18}")) {
                steps.add(Long.valueOf(action));
            }
        }
        return steps;
    }

    private static boolean completed(List<Long> steps, Map<Long, String> runs) {
        if (steps.isEmpty()) {
            return false;
        }
        for (Long step : steps) {
            String value = runs.get(step);
            if (!"SUCCESS".equals(value) && !"SUCCESS_RERUN_PASS".equals(value)) {
                return false;
            }
        }
        return true;
    }

    private static String mode(List<Long> steps) {
        if (steps.contains(Long.valueOf(1L))) {
            return "首次部署";
        }
        if (steps.contains(Long.valueOf(11L))) {
            return "重复部署";
        }
        return "JDK 21 部署";
    }

    private static String operationLabel(boolean stopped, boolean restart) {
        if (restart) {
            return "重启";
        }
        return stopped ? "停止" : "部署";
    }

    private static String operationStep(boolean stopped, boolean restart) {
        if (stopped) {
            return "停止应用";
        }
        return restart ? "重启应用" : "部署环境";
    }

    private static JSONArray links(OpsAppEntity app, String ip, Long resourceId, String logDir) {
        JSONArray links = new JSONArray();
        String job = Jdk21Support.property(Jdk21Const.PROP_JOB_TEST, Jdk21Const.JOB_TEST);
        String jenkins = Jdk21Support.property(Jdk21Const.PROP_JENKINS_URL, Jdk21Const.DEFAULT_JENKINS_URL);
        while (jenkins.endsWith("/")) {
            jenkins = jenkins.substring(0, jenkins.length() - 1);
        }
        String appName = app.getAppName();
        String context = app.getWebName() == null ? "" : app.getWebName().trim();
        while (context.endsWith("/") && context.length() > 1) {
            context = context.substring(0, context.length() - 1);
        }
        if (Jdk21Support.isEmpty(context) || "/".equals(context)) {
            context = "";
        }
        String port = portOf(resourceId, app);
        links.add(link("JksJob", jenkins + "/job/" + job + "/"));
        links.add(link("Log", "/theone-web/app/catalina?ip=" + ip
                + "&logType=tail&file=" + encode(logDir + "/logs/stdout.log")));
        links.add(link("Port", "/theone-web/app/catalina?ip=" + ip
                + "&logType=javaProcess&grep=" + encode(appName)));
        if (!Jdk21Support.isEmpty(port)) {
            links.add(link("Status", "/theone-web/curl/get?URL="
                    + encode("http://" + ip + ":" + port + context + "/actuator/health")));
        }
        if (resourceId != null) {
            links.add(link("r", "/theone-web/sceneResource?search.id_eq=" + resourceId));
            links.add(link("p", "/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=" + resourceId));
        }
        return links;
    }

    private static JSONObject link(String name, String url) {
        JSONObject link = new JSONObject();
        link.put("linkName", name);
        link.put("linkUrl", url);
        return link;
    }

    private static String portOf(Long resourceId, OpsAppEntity app) {
        if (resourceId != null) {
            String port = Jdk21Support.resourceProps(resourceId).get("http1.1_port");
            if (!Jdk21Support.isEmpty(port)) {
                return port.trim();
            }
        }
        return Jdk21Support.isEmpty(app.getHttpPort()) ? "" : app.getHttpPort().trim();
    }

    private static Long number(Object value) {
        return value instanceof Number ? Long.valueOf(((Number) value).longValue()) : null;
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
