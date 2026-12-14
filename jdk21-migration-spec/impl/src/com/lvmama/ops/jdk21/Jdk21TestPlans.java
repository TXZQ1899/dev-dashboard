package com.lvmama.ops.jdk21;

import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.theone.build.entity.ToPlan;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.service.ToPlanService;
import com.lvmama.theone.build.util.UserUtil;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.shiro.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * TEST 卡片“部署/重启/停止”的 JDK21 计划入口。
 * 卡片只提交 configId + targetIp，原生 deployTest 会忽略 targetIp 并为配置下所有
 * 部署记录生成计划，且会复用同名 legacy 资源，导致 JDK21 实例走到 legacy 动作。
 * 这里按所选服务器生成 JDK21 TEST 资源上的专属计划，其余情况返回 null 交回原生流程。
 */
public final class Jdk21TestPlans {

    private static final Logger log = LoggerFactory.getLogger(Jdk21TestPlans.class);

    static final String PLAN_TYPE = "jdk21_test_deploy";
    static final String RESTART_TYPE = "jdk21_test_restart";
    static final String STOP_TYPE = "jdk21_test_stop";

    private static final long[] FIRST = {1L, 8L, 19L, 5L, 20L, 11L, 18L, 25L, 4L, 3L, 24L};
    private static final long[] REPEAT = {11L, 25L, 4L, 3L, 24L};
    private static final long[] RESTART = {25L, 4L, 3L, 24L};
    private static final long[] STOP = {25L, 4L};

    private Jdk21TestPlans() {
    }

    /** 部署：返回 null 表示非 JDK21 实例，交回原生 deployTest。 */
    public static ResponseObject submit(String deployIds, Long configId) {
        try {
            String selected = Jdk21Support.isEmpty(deployIds) ? requestParameter("deployId") : deployIds;
            return submitPlan(selected, requestParameter("targetIp"),
                    Jdk21Support.config(configId), PLAN_TYPE);
        } catch (RuntimeException e) {
            log.error("JDK21 TEST 部署计划提交失败 configId=" + configId, e);
            return failure(messageOf(e));
        }
    }

    /** 重启/停止：卡片带 configId + deployId（可能是逗号分隔的多个部署记录）。 */
    public static String lifecycle(String deployId, boolean restart) {
        try {
            String configured = requestParameter("configId");
            String targetIp = requestParameter("targetIp");
            if (configured != null && !configured.isEmpty() && !configured.matches("[1-9][0-9]{0,17}")) {
                return ResponseObject.tojson(failure("实例配置编号无效"));
            }
            Long configId = Jdk21Support.isEmpty(configured) ? null : Long.valueOf(configured);
            OpsAppInstanceConfig config = Jdk21Support.config(configId);
            String selected = Jdk21Support.isEmpty(deployId) ? null : deployId.trim();
            if (config == null && selected != null) {
                for (String part : selected.split(",")) {
                    if (!part.trim().matches("[1-9][0-9]{0,17}")) {
                        continue;
                    }
                    List<Long> owners = Jdk21Support.jdbc().queryForList(
                            "SELECT config_id FROM ops_app_deploy WHERE id=? AND app_env='TEST' AND config_id IS NOT NULL",
                            Long.class, Long.valueOf(part.trim()));
                    if (owners.size() == 1) {
                        config = Jdk21Support.config(owners.get(0));
                        break;
                    }
                }
            }
            ResponseObject response = submitPlan(selected, targetIp, config,
                    restart ? RESTART_TYPE : STOP_TYPE);
            return response == null ? null : ResponseObject.tojson(response);
        } catch (RuntimeException e) {
            log.error("JDK21 TEST 生命周期计划提交失败 deployId=" + deployId, e);
            return ResponseObject.tojson(failure(messageOf(e)));
        }
    }

    /**
     * 重新执行入口按 scene_resource_id 查不到发布单时，JDK21 TEST 参数资源
     * （JDK21-TEST-config-{configId}-{vmId}）按命名回查发布单。
     */
    public static OpsAppDeployEntity findDeployForJdk21Resource(Long resourceId) {
        try {
            List<String> names = Jdk21Support.jdbc().queryForList(
                    "SELECT resource_name FROM to_scene_resource WHERE id=?", String.class, resourceId);
            if (names.isEmpty()) {
                return null;
            }
            String name = names.get(0);
            String prefix = Jdk21Const.RESOURCE_NAME_TEST_PREFIX;
            if (name == null || !name.startsWith(prefix)) {
                return null;
            }
            String rest = name.substring(prefix.length());
            int dash = rest.lastIndexOf('-');
            if (dash <= 0 || !rest.substring(dash + 1).matches("[1-9][0-9]{0,17}")) {
                return null;
            }
            String configId = rest.substring(0, dash);
            if (!configId.matches("[1-9][0-9]{0,17}")) {
                return null;
            }
            Long vmId = Long.valueOf(rest.substring(dash + 1));
            List<Long> ids = Jdk21Support.jdbc().queryForList(
                    "SELECT id FROM ops_app_deploy WHERE config_id=? AND vm_id=? AND app_env='TEST' "
                            + "ORDER BY id DESC LIMIT 1",
                    Long.class, Long.valueOf(configId), vmId);
            if (ids.isEmpty()) {
                return null;
            }
            Object found = SpringUtil.getBean(OpsAppDeployService.class).findOne(ids.get(0));
            return (OpsAppDeployEntity) found;
        } catch (RuntimeException e) {
            log.warn("JDK21 资源回查发布单失败 resourceId=" + resourceId + ": " + e.getMessage());
            return null;
        }
    }

    private static ResponseObject submitPlan(String deployIds, String targetIp,
                                             OpsAppInstanceConfig config, String planType) {
        if (config == null || !Jdk21Support.isJdk21(config.getJdkVersion())) {
            return targetIp == null ? null : failure("所选服务器不属于 JDK 21 测试实例");
        }
        if (!"app".equalsIgnoreCase(config.getAppType())) {
            return failure("JDK 21 部署需要 app（JAR）类型的测试实例");
        }
        if (SecurityUtils.getSubject() == null || SecurityUtils.getSubject().getPrincipal() == null) {
            return failure("请登录后再操作测试实例");
        }
        Long userId = UserUtil.getCurrentRequestUserId();
        if (userId == null || userId <= 0L) {
            return failure("无法确认当前操作用户");
        }
        return launch(deployIds, targetIp, config, config.getId(), userId, planType);
    }

    private static ResponseObject launch(String deployIds, String targetIp, OpsAppInstanceConfig config,
                                         Long configId, Long userId, String planType) {
        OpsAppEntity app = Jdk21Support.app(config.getAppId());
        require(app != null && !Jdk21Support.isEmpty(app.getAppName()), "未找到测试实例所属应用");
        JdbcTemplate db = Jdk21Support.jdbc();

        Set<String> targets = savedTargets(config.getIps());
        if (!Jdk21Support.isEmpty(deployIds)) {
            targets = selectedTargets(config, configId, deployIds, targets);
        }
        targets = cardTargets(targets, targetIp);

        Long sceneId = Jdk21Support.sceneId(Jdk21Const.ENV_TEST);
        require(sceneId != null, "无法确认 TheOne TEST 场景");
        Long typeId = publishTemplate();
        String label = operationLabel(planType);
        boolean deployment = PLAN_TYPE.equals(planType);

        Integer running = db.queryForObject(
                "SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                        + "WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.end_time IS NULL",
                Integer.class, sceneId, configId, PLAN_TYPE, RESTART_TYPE, STOP_TYPE);
        require(running == null || running.intValue() == 0, "此测试实例已有 JDK 21 操作正在运行");

        StringBuilder content = new StringBuilder();
        for (String ip : targets) {
            Long vmId = vmOf(ip);
            require(vmId != null, "目标 " + ip + " 尚未在 TheOne 登记 TEST 服务器");
            if (content.length() > 0) {
                content.append(",JOIN,");
            }
            Long resourceId = resource(sceneId, typeId, configId, config.getAppId(), vmId, ip);
            boolean installed = hasDeployed(sceneId, configId, resourceId);
            require(deployment || installed, "目标 " + ip + " 尚无成功的 JDK 21 部署，请先部署应用");
            content.append(planSteps(resourceId, installed, planType));
        }

        ToPlanService plans = SpringUtil.getBean(ToPlanService.class);
        ToPlan plan = plans.findBySceneIdAndObjectIdAndObjectType(sceneId, configId, planType);
        if (plan == null) {
            plan = new ToPlan();
            plan.setSceneId(sceneId);
            plan.setObjectType(planType);
            plan.setObjectId(configId);
        }
        plan.setPlanName("JDK 21 TEST " + app.getAppName() + " (" + configId + ")"
                + (deployment ? "" : " " + label));
        plan.setPlanContent(content.toString());
        plan = plans.save(plan);
        Long buildId = ((PlanExecutor) SpringUtil.getBean(PlanExecutor.class)).buildPlan(plan.getId(), userId);
        require(buildId != null && buildId.longValue() > 0L, "TheOne 未能创建 JDK 21 部署记录");

        JSONObject details = new JSONObject();
        details.put("buildId", buildId);
        details.put("sceneId", sceneId);
        details.put("objectId", configId);
        details.put("objectType", planType);
        ResponseObject response = new ResponseObject();
        response.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        response.setMassage("已提交 JDK 21 TEST " + label + "，运行编号 " + buildId);
        response.setObj(details);
        return response;
    }

    /** JDK21 TEST 发布模板必须已登记完整动作集，否则计划会缺步骤。 */
    private static Long publishTemplate() {
        List<Long> types = Jdk21Support.jdbc().queryForList(
                "SELECT t.id FROM to_resource_type t JOIN to_resource_action a ON a.resource_type_id=t.id "
                        + "WHERE t.resource_type_code=? AND t.is_valid='Y' AND a.is_valid='Y' "
                        + "AND a.action_type_id IN (1,8,19,5,20,11,18,25,4,3,24) "
                        + "GROUP BY t.id HAVING COUNT(*)=11 AND COUNT(DISTINCT a.action_type_id)=11",
                Long.class, Jdk21Const.TYPE_TEST);
        require(types.size() == 1, "JDK 21 TEST 发布模板尚未启用");
        return types.get(0);
    }

    private static Long vmOf(String ip) {
        List<Long> ids = Jdk21Support.jdbc().queryForList(
                "SELECT id FROM to_vm WHERE ip=? AND is_valid='Y' AND vm_group='TEST' ORDER BY id DESC LIMIT 1",
                Long.class, ip);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private static Long resource(Long sceneId, Long typeId, Long configId, Long appId, Long vmId, String ip) {
        String name = Jdk21Const.RESOURCE_NAME_TEST_PREFIX + configId + "-" + vmId;
        Long resourceId = Jdk21Support.findResource(sceneId, vmId, typeId, name);
        if (resourceId == null) {
            Jdk21Support.jdbc().update(
                    "INSERT INTO to_scene_resource(scene_id,vm_id,resource_type_id,resource_name,description,"
                            + "create_time,update_time,is_valid) VALUES(?,?,?,?,?,?,?,'Y')",
                    sceneId, vmId, typeId, name, "JDK21 TEST 部署资源", new Date(), new Date());
            resourceId = Jdk21Support.jdbc().queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            log.info("JDK21 TEST 资源已创建 ip=" + ip + " resourceId=" + resourceId);
        }
        new Jdk21ParamTemplateService().ensureForDeployResource(resourceId, appId, Jdk21Const.ENV_TEST, configId);
        return resourceId;
    }

    private static boolean hasDeployed(Long sceneId, Long configId, Long resourceId) {
        Integer completed = Jdk21Support.jdbc().queryForObject(
                "SELECT COUNT(*) FROM to_action_run a JOIN to_build b ON b.id=a.build_id "
                        + "JOIN to_plan p ON p.id=b.plan_id WHERE p.scene_id=? AND p.object_type=? AND p.object_id=? "
                        + "AND a.scene_resource_id=? AND a.action_type_id=24 AND a.status='SUCCESS' AND b.status='SUCCESS'",
                Integer.class, sceneId, PLAN_TYPE, configId, resourceId);
        return completed != null && completed.intValue() > 0;
    }

    private static String planSteps(long resourceId, boolean installed, String planType) {
        long[] actions = RESTART_TYPE.equals(planType) ? RESTART
                : STOP_TYPE.equals(planType) ? STOP : installed ? REPEAT : FIRST;
        StringBuilder steps = new StringBuilder();
        for (long action : actions) {
            if (steps.length() > 0) {
                steps.append(",JOIN,");
            }
            steps.append(resourceId).append('|').append(action);
        }
        return steps.toString();
    }

    private static String operationLabel(String planType) {
        return RESTART_TYPE.equals(planType) ? "重启" : STOP_TYPE.equals(planType) ? "停止" : "部署";
    }

    private static Set<String> savedTargets(String ips) {
        require(!Jdk21Support.isEmpty(ips), "请先在测试实例编辑页选择部署服务器");
        Set<String> targets = new LinkedHashSet<String>();
        for (String ip : ips.trim().split(",")) {
            String value = ip.trim();
            if (value.isEmpty()) {
                continue;
            }
            require(isIpv4(value), "测试实例保存的部署 IP 无效");
            targets.add(value);
        }
        require(!targets.isEmpty(), "请先在测试实例编辑页选择部署服务器");
        return targets;
    }

    private static Set<String> selectedTargets(OpsAppInstanceConfig config, Long configId, String deployIds,
                                               Set<String> configured) {
        Set<String> targets = new LinkedHashSet<String>();
        for (String id : deployIds.trim().split(",")) {
            require(id.matches("[0-9]{1,18}"), "所选部署记录无效");
            List<String> ips = Jdk21Support.jdbc().queryForList(
                    "SELECT ip FROM ops_app_deploy WHERE id=? AND config_id=? AND app_id=? AND app_env='TEST'",
                    String.class, Long.valueOf(id), configId, config.getAppId());
            require(ips.size() == 1 && configured.contains(ips.get(0)),
                    "所选部署记录与当前测试实例保存的服务器不一致");
            targets.add(ips.get(0));
        }
        return targets;
    }

    private static Set<String> cardTargets(Set<String> configured, String targetIp) {
        if (targetIp == null) {
            return configured;
        }
        require(configured.contains(targetIp), "所选服务器已不在当前测试实例中，请刷新页面");
        return java.util.Collections.singleton(targetIp);
    }

    private static boolean isIpv4(String ip) {
        String[] octets = ip.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        for (String octet : octets) {
            if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        return true;
    }

    private static String requestParameter(String name) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes)) {
            return null;
        }
        String value = ((ServletRequestAttributes) attributes).getRequest().getParameter(name);
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static String messageOf(RuntimeException e) {
        String message = e.getMessage();
        return Jdk21Support.isEmpty(message) ? "JDK 21 TEST 计划提交失败：" + e.getClass().getSimpleName() : message;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static ResponseObject failure(String message) {
        ResponseObject response = new ResponseObject();
        response.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
        response.setMassage(message);
        return response;
    }
}
