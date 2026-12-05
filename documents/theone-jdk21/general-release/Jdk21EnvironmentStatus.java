package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.prism.common.entity.http.ResponseObject;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Jdk21EnvironmentStatus {
    private Jdk21EnvironmentStatus() {}

    public static ResponseObject enrich(ResponseObject response, Long appId, String environment) {
        if (!GeneralJdk21.enabled() || !"TEST".equalsIgnoreCase(environment) || appId == null || response == null) {
            return response;
        }
        JdbcTemplate db = Jdk21TestDeployment.db();
        ResponseObject enriched = enrich(response, appId, db);
        if (enriched.getObj() == null) return enriched;
        JSONObject data = (JSONObject) JSON.toJSON(enriched.getObj());
        JSONArray rows = data.getJSONArray("deployList");
        if (rows == null) return enriched;
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (!row.containsKey("jdk21")) applyLegacyOperationStep(db, appId, row);
        }
        enriched.setObj(data);
        return enriched;
    }

    static ResponseObject enrich(ResponseObject response, Long appId, JdbcTemplate db) {
        List<Map<String, Object>> configs = db.queryForList("SELECT c.id,c.ips,c.project_id,p.project_name "
                + "FROM ops_app_instance_config c LEFT JOIN ops_project p ON p.id=c.project_id "
                + "WHERE c.app_id=? AND LOWER(c.app_type)='app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21') "
                + "ORDER BY c.id", appId);
        JSONObject historical = Jdk21LegacyTestBinding.APP_ID == appId ? historicalCard(db) : null;
        if (configs.isEmpty() && historical == null) return response;
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        if (app == null) return response;

        JSONObject result = response.getObj() == null ? new JSONObject() : (JSONObject) JSON.toJSON(response.getObj());
        JSONArray deployments = result.getJSONArray("deployList");
        if (deployments == null) deployments = new JSONArray();
        mergeConfiguredTargets(db, app, deployments, configs);
        if (historical != null) {
            JSONObject existing = matchingRow(deployments, Jdk21LegacyTestBinding.CONFIG_ID, Jdk21LegacyTestBinding.IP);
            if (existing == null) deployments.add(historical);
            else existing.putAll(historical);
        }
        if (response.getObj() == null) {
            result.put("appId", appId);
            result.put("appEnv", "TEST");
            result.put("appName", app.getAppName());
            result.put("appType", app.getAppType());
        }
        result.put("deployList", deployments);
        response.setObj(result);
        return response;
    }

    static void mergeConfiguredTargets(JdbcTemplate db, OpsAppEntity app, JSONArray deployments,
                                       List<Map<String, Object>> configs) {
        for (Map<String, Object> config : configs) {
            Long configId = ((Number) config.get("id")).longValue();
            if (configId == Jdk21LegacyTestBinding.CONFIG_ID) continue;
            Set<String> configured = Jdk21TestDeployment.configuredTargets((String) config.get("ips"));
            Set<String> visible = new LinkedHashSet<String>(configured);
            visible.addAll(Jdk21TestDeployment.detachedTargets(db, configId));
            for (String ip : visible) {
                JSONObject row = matchingRow(deployments, configId, ip);
                Map<String, Object> run = latestManagedRun(db, configId, ip);
                // Saving the next JDK does not change the runtime of an existing deployment.
                if (run == null && row != null && row.getLong("deployId") != null) continue;
                if (row == null) {
                    row = new JSONObject();
                    row.put("configId", configId);
                    row.put("projectId", config.get("project_id"));
                    row.put("projectName", config.get("project_name"));
                    row.put("ip", ip);
                    deployments.add(row);
                }
                JSONObject state = status(db, ip, run);
                if (!configured.contains(ip)) state.put("removedFromConfig", true);
                row.put("jdk21", state);
                Jdk21DeploymentLinks.attach(db, app, configId, row, false);
            }
        }
    }

    private static JSONObject matchingRow(JSONArray rows, Long configId, String ip) {
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (configId.equals(row.getLong("configId")) && ip.equals(row.getString("ip"))) return row;
        }
        return null;
    }

    static Map<String, Object> latestManagedRun(JdbcTemplate db, Long configId, String ip) {
        // A build description records the targets at submission time. The plan can be edited by later runs.
        List<Map<String, Object>> runs = db.queryForList("SELECT p.id AS plan_id,p.object_type,b.id AS build_id,"
                + "b.status,b.end_time,b.description,r.id AS resource_id FROM to_plan p JOIN to_build b ON b.plan_id=p.id "
                + "JOIN to_scene_resource r ON r.scene_id=p.scene_id "
                + "JOIN to_vm v ON v.id=r.vm_id AND v.ip=? "
                + "WHERE p.object_type IN (?,?,?) AND p.object_id=? AND r.resource_name=CONCAT(?,p.object_id,'-',v.id) "
                + "AND b.description REGEXP CONCAT('(^|,)',r.id,'[|][0-9]+(,|$)') "
                + "ORDER BY b.id DESC LIMIT 1", ip, Jdk21TestDeployment.PLAN_TYPE, Jdk21TestDeployment.RESTART_TYPE,
                Jdk21TestDeployment.STOP_TYPE, configId, Jdk21TestDeployment.RESOURCE_NAME);
        return runs.isEmpty() ? null : runs.get(0);
    }

    private static JSONObject status(JdbcTemplate db, String ip, Map<String, Object> run) {
        JSONObject result = new JSONObject();
        result.put("ip", ip);
        result.put("ips", Collections.singletonList(ip));
        result.put("status", "待部署");
        result.put("health", "待检查");
        result.put("step", "待部署");
        if (run == null) return result;

        long planId = ((Number) run.get("plan_id")).longValue();
        long buildId = ((Number) run.get("build_id")).longValue();
        long resourceId = ((Number) run.get("resource_id")).longValue();
        String planType = String.valueOf(run.get("object_type"));
        String description = String.valueOf(run.get("description"));
        Map<Long, Map<String, Object>> steps = new LinkedHashMap<Long, Map<String, Object>>();
        for (Map<String, Object> step : db.queryForList("SELECT action_type_id,status FROM to_action_run "
                + "WHERE build_id=? AND scene_resource_id=? ORDER BY id", buildId, resourceId)) {
            steps.put(((Number) step.get("action_type_id")).longValue(), step);
        }
        List<Long> targetSteps = stepsForResource(description, resourceId);
        boolean success = "SUCCESS".equals(run.get("status")) || completed(targetSteps, steps);
        boolean running = run.get("end_time") == null && !success;
        result.put("running", running);
        result.put("buildId", buildId);
        result.put("detailUrl", "/theone-web/build/" + planId + "/" + buildId + "/planRunDetail");
        result.put("mode", Jdk21TestDeployment.PLAN_TYPE.equals(planType)
                ? mode(targetSteps) : Jdk21TestDeployment.operationLabel(planType));
        result.put("status", running ? "执行中" : success ? "执行成功" : "执行失败");
        boolean stop = Jdk21TestDeployment.STOP_TYPE.equals(planType);
        result.put("health", running ? stop ? "正在停止" : "等待健康检查"
                : success ? stop ? "已停止" : "发布健康检查通过" : "请查看运行详情");
        result.put("step", operationStep(stop, Jdk21TestDeployment.RESTART_TYPE.equals(planType)));
        result.put("healthy", success && !stop);
        result.put("stopped", success && stop);
        return result;
    }

    private static JSONObject historicalCard(JdbcTemplate db) {
        try {
            JSONObject scope = Jdk21LegacyTestBinding.checkedScope(db);
            if (scope == null) return null;
            List<Map<String, Object>> runs = Jdk21LegacyTestBinding.history(db, scope);
            Map<String, Object> latest = runs.isEmpty() ? null : runs.get(0);
            boolean busy = Jdk21LegacyTestBinding.pending(db, scope);
            Object state = latest == null ? null : latest.get("status");
            boolean success = "SUCCESS".equals(state);
            JSONObject runtime = success ? Jdk21LegacyTestBinding.runtime(scope, latest) : null;
            boolean up = runtime != null && "UP".equals(runtime.getString("service"));
            boolean stopped = runtime != null && "STOPPED".equals(runtime.getString("service"));
            String operation = latest == null ? "" : Jdk21LegacyTestBinding.operation(scope, latest);

            JSONObject status = new JSONObject();
            String ip = Jdk21LegacyTestBinding.IP;
            status.put("ip", ip);
            status.put("ips", Collections.singletonList(ip));
            status.put("running", busy);
            status.put("healthy", up && !busy);
            status.put("stopped", stopped && !busy);
            status.put("health", busy ? "等待健康检查" : up ? "健康 UP" : stopped ? "已停止" : "未检测");
            status.put("status", busy ? "执行中" : success ? "执行成功" : latest == null ? "待部署" : "执行失败");
            status.put("step", latest == null ? "待部署" : operationStep("stop".equals(operation), "restart".equals(operation)));
            if (runtime != null) status.put("version", runtime.getString("version"));
            if (latest != null) {
                status.put("detailUrl", "/theone-web/build/" + latest.get("planId") + "/" + latest.get("id") + "/planRunDetail");
            }

            JSONObject row = new JSONObject();
            row.put("configId", Jdk21LegacyTestBinding.CONFIG_ID);
            row.put("ip", ip);
            row.put("viewFrameColor", !busy && (stopped || "FAILED".equals(state)) ? 3 : 2);
            row.put("jdk21", status);
            return row;
        } catch (IOException | IllegalArgumentException unavailable) {
            // The native rows remain available when the historical binding cannot be read or verified.
            return null;
        }
    }

    private static String mode(List<Long> steps) {
        if (steps.contains(1L)) return "首次部署";
        if (steps.contains(11L)) return "重复部署";
        return "JDK 21 部署";
    }

    private static List<Long> stepsForResource(String description, long resourceId) {
        List<Long> result = new ArrayList<Long>();
        String prefix = resourceId + "|";
        for (String token : description.split(",")) {
            if (token.startsWith(prefix) && token.substring(prefix.length()).matches("[0-9]{1,18}")) {
                result.add(Long.valueOf(token.substring(prefix.length())));
            }
        }
        return result;
    }

    private static boolean completed(List<Long> targetSteps, Map<Long, Map<String, Object>> steps) {
        if (targetSteps.isEmpty()) return false;
        for (Long actionId : targetSteps) {
            Map<String, Object> step = steps.get(actionId);
            if (step == null || !("SUCCESS".equals(step.get("status")) || "SUCCESS_RERUN_PASS".equals(step.get("status")))) {
                return false;
            }
        }
        return true;
    }

    static String operationStep(boolean stop, boolean restart) {
        return stop ? "停止应用" : restart ? "重启应用" : "部署环境";
    }

    static void applyLegacyOperationStep(JdbcTemplate db, Long appId, JSONObject row) {
        Long resource = row.getLong("sceneResourceId");
        Long deploy = row.getLong("deployId");
        if (resource == null || resource <= 0 || deploy == null || deploy <= 0) return;
        // The build keeps its submitted name and targets when the mutable plan is reused.
        List<String> names = db.queryForList("SELECT b.build_name FROM to_plan p JOIN to_build b ON b.plan_id=p.id "
                + "JOIN to_scene_resource r ON r.id=? AND r.scene_id=b.scene_id "
                + "WHERE ((p.object_type='deploy_type' AND p.object_id=?) OR (p.object_type='app_type' AND p.object_id=?)) "
                + "AND b.description REGEXP CONCAT('(^|,)',r.id,'[|][0-9]+(,|$)') ORDER BY b.id DESC LIMIT 1",
                String.class, resource, deploy, appId);
        if (names.isEmpty() || names.get(0) == null) return;
        String name = names.get(0);
        boolean stop = "停止".equals(name);
        boolean restart = "重启".equals(name);
        if (stop || restart || "部署".equals(name) || name.startsWith("测试部署")
                || name.startsWith("仿真部署") || name.startsWith("生产部署")) {
            row.put("deployStep", operationStep(stop, restart));
        }
    }
}
