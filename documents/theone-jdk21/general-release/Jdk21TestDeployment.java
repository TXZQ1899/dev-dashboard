package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.theone.build.entity.ToPlan;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.extra.ResourceActionExecutor;
import com.lvmama.theone.build.service.SceneResourceService;
import com.lvmama.theone.build.service.ToPlanService;
import com.lvmama.theone.build.service.VMService;
import com.lvmama.theone.build.service.log.BuildLogService;
import com.lvmama.theone.build.util.UserUtil;
import org.apache.shiro.SecurityUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.sql.DataSource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Jdk21TestDeployment {
    static final String RESOURCE_TYPE = "jdk21-managed-jar-test";
    static final String PLAN_TYPE = "jdk21_test_deploy";
    static final String RESTART_TYPE = "jdk21_test_restart";
    static final String STOP_TYPE = "jdk21_test_stop";
    static final String RESOURCE_NAME = "JDK21-TEST-config-";
    static final long[] FIRST = {1, 8, 19, 5, 20, 11, 18, 25, 4, 3, 24};
    static final long[] REPEAT = {11, 25, 4, 3, 24};
    private static final long[] RESTART = {25, 4, 3, 24};
    private static final long[] STOP = {25, 4};

    private Jdk21TestDeployment() {}

    // Returning null delegates to the existing facade for other TEST configurations.
    public static synchronized ResponseObject submit(String deployIds, Long configId) {
        if (!GeneralJdk21.enabled()) return null;
        return submitPlan(deployIds, requestParameter("targetIp"), GeneralJdk21.findConfig(configId), PLAN_TYPE);
    }

    // The legacy card sends configId with its existing deployId. Legacy callers can supply deployId alone.
    public static synchronized String submitLifecycle(Long deployId, boolean restart) {
        if (!GeneralJdk21.enabled()) return null;
        String configuredId = requestParameter("configId");
        String targetIp = requestParameter("targetIp");
        if (configuredId != null && !configuredId.isEmpty() && !configuredId.matches("[1-9][0-9]{0,17}")) {
            return ResponseObject.tojson(failure("实例配置编号无效"));
        }
        Long requested = configuredId == null || configuredId.isEmpty() ? null : Long.valueOf(configuredId);
        OpsAppInstanceConfig config = GeneralJdk21.findConfig(requested);
        List<Long> owners = deployId == null ? java.util.Collections.<Long>emptyList() : db().queryForList(
                "SELECT config_id FROM ops_app_deploy WHERE id=? AND app_env='TEST' AND config_id IS NOT NULL",
                Long.class, deployId);
        Long owner = owners.size() == 1 ? owners.get(0) : null;
        if (owner != null && (config == null || !owner.equals(requested))) {
            OpsAppInstanceConfig linked = GeneralJdk21.findConfig(owner);
            if (requested == null) config = linked;
            else if (usesJdk21(config) || usesJdk21(linked)) {
                return ResponseObject.tojson(failure("所选部署与当前测试实例配置不一致"));
            }
        }
        if ((usesJdk21(config) || targetIp != null) && deployId != null && owner == null) {
            return ResponseObject.tojson(failure("所选部署不属于测试实例"));
        }
        if (deployId != null && targetIp == null && isJar21(config)) {
            JdbcTemplate db = db();
            List<String> ips = db.queryForList("SELECT ip FROM ops_app_deploy WHERE id=? AND config_id=? AND app_env='TEST'",
                    String.class, deployId, config.getId());
            if (ips.size() == 1 && Jdk21EnvironmentStatus.latestManagedRun(db, config.getId(), ips.get(0)) == null) {
                return null;
            }
        }
        ResponseObject response = submitPlan(null, targetIp, config, restart ? RESTART_TYPE : STOP_TYPE);
        return response == null ? null : ResponseObject.tojson(response);
    }

    private static String requestParameter(String name) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        return attributes instanceof ServletRequestAttributes
                ? ((ServletRequestAttributes) attributes).getRequest().getParameter(name) : null;
    }

    private static boolean usesJdk21(OpsAppInstanceConfig config) {
        return config != null && GeneralJdk21.selected(config.getJdkVersion());
    }

    private static ResponseObject submitPlan(String deployIds, String targetIp, OpsAppInstanceConfig config, String planType) {
        if (!usesJdk21(config)) return targetIp == null ? null : failure("所选服务器不属于 JDK 21 测试实例");
        if (!isJar21(config)) return failure("JDK 21 部署需要 app（JAR）类型的测试实例");
        if (SecurityUtils.getSubject().getPrincipal() == null) return failure("请登录后再操作测试实例");
        Long userId = UserUtil.getCurrentRequestUserId();
        if (userId == null || userId <= 0) return failure("无法确认当前操作用户");

        try {
            if (config.getId() == Jdk21LegacyTestBinding.CONFIG_ID) {
                return submitHistorical(deployIds, targetIp, userId, planType);
            }
            return launch(deployIds, targetIp, config, config.getId(), userId, planType);
        } catch (IllegalArgumentException error) {
            return failure(error.getMessage());
        } catch (IOException unavailable) {
            return failure("无法读取已有测试实例的资源绑定");
        }
    }

    private static ResponseObject submitHistorical(String deployIds, String targetIp, Long userId, String planType)
            throws IOException {
        require(deployIds == null || deployIds.trim().isEmpty(), "所选部署记录与此测试实例不一致");
        require(targetIp == null || Jdk21LegacyTestBinding.IP.equals(targetIp), "所选服务器不属于此测试实例");
        JdbcTemplate db = db();
        JSONObject scope = Jdk21LegacyTestBinding.checkedScope(db);
        require(scope != null && userId.equals(scope.getLong("operatorId")), "没有操作此测试实例的权限");
        require(!Jdk21LegacyTestBinding.pending(db, scope), "此测试实例已有操作正在运行");
        String operation = STOP_TYPE.equals(planType) ? "stop" : RESTART_TYPE.equals(planType) ? "restart" : "deploy";
        Long plan = scope.getJSONObject("plans").getJSONObject(operation).getLong("planId");
        Long build = SpringUtil.getBean(PlanExecutor.class).buildPlan(plan, userId);
        require(build != null && build > 0, "TheOne 未能创建 JDK 21 执行记录");
        return success("已提交 JDK 21 TEST " + operationLabel(planType) + "，运行编号 " + build);
    }

    // The native endpoint deletes the entire configuration when the card has no ops_app_deploy record.
    public static synchronized ResponseObject deleteConfig(String value) {
        if (!GeneralJdk21.enabled() || value == null || !value.matches("[1-9][0-9]{0,17}")) return null;
        OpsAppInstanceConfig config = GeneralJdk21.findConfig(Long.valueOf(value));
        if (!usesJdk21(config)) return null;
        try {
            require(SecurityUtils.getSubject().isAuthenticated(), "请登录后再删除测试实例");
            JdbcTemplate db = db();
            Long configId = config.getId();
            String targetIp = requestParameter("targetIp");
            Set<String> configured = configuredTargets(config.getIps());
            if (configId != Jdk21LegacyTestBinding.CONFIG_ID && targetIp != null && !configured.contains(targetIp)) {
                deleteDetached(db, configId, targetIp);
                return success("删除成功");
            }
            Integer deployments = db.queryForObject("SELECT COUNT(*) FROM ops_app_deploy WHERE config_id=?",
                    Integer.class, configId);
            require(Integer.valueOf(0).equals(deployments), "此配置已有部署记录，请从对应实例执行缩容");
            if (configId == Jdk21LegacyTestBinding.CONFIG_ID) {
                require(targetIp == null || Jdk21LegacyTestBinding.IP.equals(targetIp), "所选服务器不属于此测试实例");
                JSONObject scope = Jdk21LegacyTestBinding.checkedScope(db);
                require(scope != null, "没有删除此测试实例的权限");
                require(!Jdk21LegacyTestBinding.pending(db, scope), "请等待此测试实例的操作结束后再删除");
                List<Map<String, Object>> history = Jdk21LegacyTestBinding.history(db, scope);
                Map<String, Object> latest = history.isEmpty() ? null : history.get(0);
                JSONObject runtime = latest == null ? null : Jdk21LegacyTestBinding.runtime(scope, latest);
                require(latest != null && "SUCCESS".equals(latest.get("status")) && runtime != null
                        && "STOPPED".equals(runtime.getString("service")), "请先停止此 JDK 21 测试实例，再删除实例配置");
            } else {
                require(configured.size() == 1 && configured.containsAll(detachedTargets(db, configId)),
                        "此配置包含其他测试实例，请先在实例编辑页移除此 IP，再在该卡片上删除");
                String ip = configured.iterator().next();
                require(targetIp == null || ip.equals(targetIp), "所选服务器已不在当前测试实例中，请刷新页面");
                requireStopped(db, configId, ip);
            }
            SpringUtil.getBean(OpsAppInstanceConfigService.class).delete(configId);
            return success("缩容成功");
        } catch (IllegalArgumentException error) {
            return failure(error.getMessage());
        } catch (DataAccessException unavailable) {
            return failure("保存测试实例删除状态失败，请重试");
        } catch (IOException unavailable) {
            return failure("无法确认此测试实例已停止");
        }
    }

    static void deleteDetached(JdbcTemplate db, Long configId, String targetIp) {
        require(isIpv4(targetIp) && detachedTargets(db, configId).contains(targetIp), "所选测试实例不存在，请刷新页面");
        requireStopped(db, configId, targetIp);
        int deleted = db.update("UPDATE ops_jdk21_test_detached_card card JOIN ops_app_instance_config c ON c.id=card.config_id "
                        + "SET card.deleted=1 WHERE card.config_id=? AND card.ip=? AND card.deleted=0 "
                        + "AND FIND_IN_SET(card.ip,REPLACE(COALESCE(c.ips,''),' ',''))=0 "
                        + "AND NOT EXISTS (SELECT 1 FROM ops_app_deploy d WHERE d.config_id=c.id "
                        + "AND d.app_id=c.app_id AND d.app_env='TEST' AND d.ip=card.ip)", configId, targetIp);
        require(deleted == 1, "测试实例状态已变化，请刷新页面");
    }

    public static synchronized ResponseObject guardShrinkage(String deployIds) {
        if (!GeneralJdk21.enabled() || deployIds == null || deployIds.isEmpty()) return null;
        JdbcTemplate db = db();
        try {
            for (String id : deployIds.split(",")) {
                if (!id.matches("[1-9][0-9]{0,17}")) continue;
                List<Map<String, Object>> rows = db.queryForList("SELECT config_id,ip FROM ops_app_deploy WHERE id=? "
                        + "AND app_env='TEST' AND config_id IS NOT NULL", Long.valueOf(id));
                for (Map<String, Object> row : rows) {
                    Long configId = ((Number) row.get("config_id")).longValue();
                    requireStopped(db, configId, (String) row.get("ip"));
                }
            }
            return null;
        } catch (IllegalArgumentException error) {
            return failure(error.getMessage());
        }
    }

    private static void requireStopped(JdbcTemplate db, Long configId, String ip) {
        Map<String, Object> latest = Jdk21EnvironmentStatus.latestManagedRun(db, configId, ip);
        require(latest == null || STOP_TYPE.equals(latest.get("object_type")) && "SUCCESS".equals(latest.get("status")),
                "请先停止此 JDK 21 测试实例，再删除或缩容");
    }

    private static ResponseObject launch(String deployIds, String targetIp, OpsAppInstanceConfig config, Long configId,
                                         Long userId, String planType) {
        OpsAppEntity app = GeneralJdk21.findApp(config.getAppId());
        require(app != null && app.getAppName() != null, "未找到测试实例所属应用");
        JdbcTemplate db = db();
        Set<String> targets = configuredTargets(config.getIps());
        if (deployIds != null && !deployIds.trim().isEmpty()) {
            targets = selectedTargets(db, config, configId, deployIds, targets);
        }
        boolean detachedStop = detachedStop(db, configId, targets, targetIp, planType);
        targets = detachedStop ? java.util.Collections.singleton(targetIp) : cardTargets(targets, targetIp);

        List<Long> configuredTypes = db.queryForList(
                "SELECT t.id FROM to_resource_type t JOIN to_resource_action a ON a.resource_type_id=t.id "
                + "WHERE t.resource_type_code=? AND t.is_valid='Y' AND a.is_valid='Y' "
                + "AND a.action_type_id IN (1,8,19,5,20,11,18,25,4,3,24) "
                + "GROUP BY t.id HAVING COUNT(*)=11 AND COUNT(DISTINCT a.action_type_id)=11",
                Long.class, RESOURCE_TYPE);
        require(configuredTypes.size() == 1, "JDK 21 TEST 发布模板尚未启用");
        List<Long> scenes = db.queryForList("SELECT id FROM to_scene WHERE scene_type='TEST' AND is_valid='Y'", Long.class);
        require(scenes.size() == 1, "无法唯一确认 TheOne TEST 场景");
        Long sceneId = scenes.get(0);
        boolean deployment = PLAN_TYPE.equals(planType);
        String label = operationLabel(planType);
        String planName = "JDK 21 TEST " + app.getAppName() + " (" + configId + ")" + (deployment ? "" : " " + label);
        ToPlanService plans = SpringUtil.getBean(ToPlanService.class);
        ToPlan plan = plans.findBySceneIdAndObjectIdAndObjectType(sceneId, configId, planType);
        Integer running = db.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.end_time IS NULL",
                Integer.class, sceneId, configId, PLAN_TYPE, RESTART_TYPE, STOP_TYPE);
        require(Integer.valueOf(0).equals(running), "此测试实例已有 JDK 21 操作正在运行");

        List<ToVm> hosts = new ArrayList<ToVm>();
        for (String ip : targets) hosts.add(resolveTestVm(ip, userId, deployment));
        StringBuilder content = new StringBuilder();
        for (ToVm host : hosts) {
            if (content.length() > 0) content.append(",JOIN,");
            long resourceId = resource(db, sceneId, configuredTypes.get(0), configId, userId, host, deployment);
            Integer completed = db.queryForObject("SELECT COUNT(*) FROM to_action_run a JOIN to_build b ON b.id=a.build_id "
                    + "JOIN to_plan p ON p.id=b.plan_id WHERE p.scene_id=? AND p.object_type=? AND p.object_id=? "
                    + "AND a.scene_resource_id=? AND a.action_type_id=24 AND a.status='SUCCESS' AND b.status='SUCCESS'",
                    Integer.class, sceneId, PLAN_TYPE, configId, resourceId);
            boolean installed = completed != null && completed > 0;
            require(deployment || installed || detachedStop && Jdk21EnvironmentStatus.latestManagedRun(db, configId, host.getIp()) != null,
                    "目标 " + host.getIp() + " 尚无可操作的 JDK 21 部署记录");
            content.append(planSteps(resourceId, installed, planType));
        }
        if (plan == null) {
            plan = new ToPlan();
            plan.setSceneId(sceneId);
            plan.setObjectType(planType);
            plan.setObjectId(configId);
        }
        plan.setPlanName(planName);
        plan.setPlanContent(content.toString());
        plan = plans.save(plan);
        Long buildId = SpringUtil.getBean(PlanExecutor.class).buildPlan(plan.getId(), userId);
        require(buildId != null && buildId > 0, "TheOne 未能创建 JDK 21 部署记录");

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

    static Set<String> savedTargets(String ips) {
        Set<String> targets = configuredTargets(ips);
        require(!targets.isEmpty(), "请先在测试实例编辑页选择部署服务器");
        return targets;
    }

    static Set<String> configuredTargets(String ips) {
        Set<String> targets = new LinkedHashSet<String>();
        if (ips == null || ips.trim().isEmpty()) return targets;
        for (String ip : ips.trim().split(",")) {
            ip = ip.trim();
            require(isIpv4(ip), "测试实例保存的部署 IP 无效");
            targets.add(ip);
        }
        return targets;
    }

    static List<String> detachedTargets(JdbcTemplate db, Long configId) {
        return db.queryForList("SELECT ip FROM ops_jdk21_test_detached_card WHERE config_id=? AND deleted=0 ORDER BY ip",
                String.class, configId);
    }

    public static void retainRemovedBeforeSave(OpsAppInstanceConfig candidate) {
        if (!GeneralJdk21.enabled() || !usesJdk21(candidate) || candidate.getId() == null
                || candidate.getId() == Jdk21LegacyTestBinding.CONFIG_ID) return;
        OpsAppInstanceConfig previous = GeneralJdk21.findConfig(candidate.getId());
        if (!isJar21(previous)) return;
        retainRemoved(db(), previous.getId(), previous.getAppId(), previous.getIps(), candidate.getIps());
    }

    static void retainRemoved(JdbcTemplate db, Long configId, Long appId, String previous, String next) {
        Set<String> removed = configuredTargets(previous);
        removed.removeAll(configuredTargets(next));
        if (removed.isEmpty()) return;
        removed.removeAll(db.queryForList("SELECT ip FROM ops_app_deploy WHERE config_id=? AND app_id=? AND app_env='TEST'",
                String.class, configId, appId));
        for (String ip : removed) {
            db.update("INSERT INTO ops_jdk21_test_detached_card (config_id,ip) VALUES (?,?) "
                    + "ON DUPLICATE KEY UPDATE deleted=0", configId, ip);
        }
    }

    static boolean detachedStop(JdbcTemplate db, Long configId, Set<String> configured, String targetIp, String planType) {
        return STOP_TYPE.equals(planType) && targetIp != null && !configured.contains(targetIp)
                && detachedTargets(db, configId).contains(targetIp);
    }

    static Set<String> cardTargets(Set<String> configured, String targetIp) {
        if (targetIp == null) {
            require(!configured.isEmpty(), "请先在测试实例编辑页选择部署服务器");
            return configured;
        }
        require(configured.contains(targetIp), "所选服务器已不在当前测试实例中，请刷新页面");
        return java.util.Collections.singleton(targetIp);
    }

    static String planSteps(long resourceId, boolean installed) {
        return planSteps(resourceId, installed, PLAN_TYPE);
    }

    static String planSteps(long resourceId, boolean installed, String planType) {
        long[] actions = RESTART_TYPE.equals(planType) ? RESTART
                : STOP_TYPE.equals(planType) ? STOP : installed ? REPEAT : FIRST;
        StringBuilder steps = new StringBuilder();
        for (long action : actions) {
            if (steps.length() > 0) steps.append(",JOIN,");
            steps.append(resourceId).append('|').append(action);
        }
        return steps.toString();
    }

    static String operationLabel(String planType) {
        return RESTART_TYPE.equals(planType) ? "重启" : STOP_TYPE.equals(planType) ? "停止" : "部署";
    }

    private static boolean isIpv4(String ip) {
        String[] octets = ip.split("\\.", -1);
        if (octets.length != 4) return false;
        for (String octet : octets) {
            if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255) return false;
        }
        return true;
    }

    private static Set<String> selectedTargets(JdbcTemplate db, OpsAppInstanceConfig config, Long configId,
                                                String deployIds, Set<String> configured) {
        Set<String> targets = new LinkedHashSet<String>();
        for (String id : deployIds.trim().split(",")) {
            require(id.matches("[0-9]{1,18}"), "所选部署记录无效");
            List<String> ips = db.queryForList("SELECT ip FROM ops_app_deploy WHERE id=? AND config_id=? "
                    + "AND app_id=? AND app_env='TEST'", String.class, Long.valueOf(id), configId, config.getAppId());
            require(ips.size() == 1 && configured.contains(ips.get(0)), "所选部署记录与当前测试实例保存的服务器不一致");
            targets.add(ips.get(0));
        }
        return targets;
    }

    static ToVm resolveTestVm(String ip, Long userId, boolean create) {
        JSONObject cmdbHost = requireTestHost(ip);
        VMService inventory = SpringUtil.getBean(VMService.class);
        Searchable search = Searchable.newSearchable().addSearchFilter("ip", SearchOperator.eq, ip);
        List<ToVm> matches = inventory.findAllWithNoPageNoSort(search);
        require(matches != null && matches.size() <= 1, "无法唯一确认部署服务器：" + ip);
        if (matches.isEmpty()) {
            require(create, "目标 " + ip + " 尚未登记 JDK 21 部署");
            // The Salt executor addresses hosts by IP. Its VM record does not need SSH credentials.
            ToVm host = new ToVm();
            host.setIp(ip);
            host.setVmName(GeneralJdk21.value(cmdbHost.getString("name"), ip));
            host.setGroup("TEST");
            host.setIsValid("Y");
            host.setDescription("CMDB TEST host for Salt deployment");
            host.setCreateTime(new Date());
            host.setUpdateTime(host.getCreateTime());
            host.setCreatorId(userId);
            return (ToVm) inventory.saveAndFlush(host);
        }
        ToVm host = matches.get(0);
        require(ip.equals(host.getIp()), "部署服务器的 TheOne 环境与 TEST 不一致：" + ip);
        require("Y".equalsIgnoreCase(host.getIsValid()), "部署服务器的 TheOne 环境与 TEST 不一致：" + ip);
        // CMDB already confirmed this IP belongs to TEST via requireTestHost. If the TheOne
        // to_vm ledger simply missed the group tag (NULL or wrong env), auto-correct it to TEST
        // instead of blocking the deployment. This mirrors the auto-create branch above.
        if (!"TEST".equalsIgnoreCase(host.getGroup())) {
            host.setGroup("TEST");
            host.setUpdateTime(new Date());
            host.setDescription(GeneralJdk21.value(host.getDescription(), "CMDB TEST host for Salt deployment"));
            host = (ToVm) inventory.saveAndFlush(host);
        }
        return host;
    }

    static JSONObject requireTestHost(String ip) {
        SimpleClientHttpRequestFactory request = new SimpleClientHttpRequestFactory();
        request.setConnectTimeout(3000);
        request.setReadTimeout(5000);
        try {
            // Match the TEST selector's CMDB view, including TEST hosts without a module assignment.
            String raw = new RestTemplate(request).getForObject(
                    "http://127.0.0.1:18080/cmdb-web/hostbase/listTestHost?moduleId=1"
                    + "&search.hostInnerip_eq={ip}&page.size=2&page.pn=1", String.class, ip);
            JSONObject response = JSON.parseObject(raw);
            JSONObject data = response == null ? null : response.getJSONObject("data");
            JSONArray hosts = data == null ? null : data.getJSONArray("content");
            require(hosts != null && hosts.size() == 1 && data.getIntValue("totalElements") == 1,
                    "CMDB 未能唯一确认此 IP 属于 TEST：" + ip);
            JSONObject host = hosts.getJSONObject(0);
            require(ip.equals(host.getString("hostInnerip")) && "test".equals(host.getString("env")),
                    "CMDB 未能确认此 IP 属于 TEST：" + ip);
            return host;
        } catch (RestClientException e) {
            throw new IllegalArgumentException("CMDB 暂时无法确认服务器环境", e);
        }
    }

    static Long resource(JdbcTemplate db, Long sceneId, Long resourceTypeId, Long configId, Long userId,
                         ToVm host, boolean create) {
        String name = RESOURCE_NAME + configId + "-" + host.getId();
        List<Long> existing = db.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND vm_id=? "
                + "AND resource_type_id=? AND resource_name=? AND is_valid='Y'", Long.class, sceneId, host.getId(),
                resourceTypeId, name);
        require(existing.size() <= 1, "部署服务器已有重复的 JDK 21 TEST 资源：" + host.getIp());
        if (!existing.isEmpty()) return existing.get(0);
        require(create, "目标 " + host.getIp() + " 尚未登记 JDK 21 部署资源");

        ToSceneResource resource = new ToSceneResource();
        resource.setResourceName(name);
        resource.setResourceTypeId(resourceTypeId);
        resource.setSceneId(sceneId);
        resource.setVmId(host.getId());
        resource.setIsValid("Y");
        resource.setCreateTime(new Date());
        resource.setUpdateTime(resource.getCreateTime());
        resource.setCreatorId(userId);
        return SpringUtil.getBean(SceneResourceService.class).save(resource).getId();
    }

    static boolean isJar21(OpsAppInstanceConfig config) {
        return config != null && "app".equalsIgnoreCase(config.getAppType())
                && GeneralJdk21.selected(config.getJdkVersion());
    }

    static JdbcTemplate db() {
        return new JdbcTemplate(SpringUtil.getBean("dataSource", DataSource.class));
    }

    public static synchronized String retry(Long planId, Long buildId, Long resourceId, Long actionId, boolean single) {
        if (!GeneralJdk21.enabled() || buildId == null) return null;
        JdbcTemplate db = db();
        List<Map<String, Object>> matches = db.queryForList(
                "SELECT p.id AS plan_id,p.object_id AS config_id,p.scene_id AS scene_id,p.object_type,b.creator_id AS creator_id,"
                + "b.description AS steps,p.plan_content AS current_steps FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "WHERE b.id=? AND p.object_type IN (?,?,?)", buildId, PLAN_TYPE, RESTART_TYPE, STOP_TYPE);
        if (matches.isEmpty()) return null;
        try {
            Map<String, Object> row = matches.get(0);
            Long existingPlan = ((Number) row.get("plan_id")).longValue();
            Long configId = ((Number) row.get("config_id")).longValue();
            Long sceneId = ((Number) row.get("scene_id")).longValue();
            require(resourceId != null && actionId != null && (single || existingPlan.equals(planId)), "JDK 21 重试参数与原计划不一致");
            String steps = String.valueOf(row.get("steps"));
            require(("," + steps + ",").contains("," + resourceId + "|" + actionId + ",")
                    && (single || steps.equals(row.get("current_steps"))), "JDK 21 重试步骤与原计划不一致");
            Long userId = UserUtil.getCurrentRequestUserId();
            require(SecurityUtils.getSubject().getPrincipal() != null && userId != null
                    && userId.equals(((Number) row.get("creator_id")).longValue()), "请由原发布操作人重试 JDK 21 计划");
            OpsAppInstanceConfig config = GeneralJdk21.findConfig(configId);
            require(isJar21(config), "JDK 21 测试实例配置已变化");
            Set<String> targets = configuredTargets(config.getIps());
            if (STOP_TYPE.equals(row.get("object_type"))) targets.addAll(detachedTargets(db, configId));
            List<Long> newer = db.queryForList("SELECT b.id FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                    + "WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.id>? LIMIT 1",
                    Long.class, sceneId, configId, PLAN_TYPE, RESTART_TYPE, STOP_TYPE, buildId);
            require(newer.isEmpty(), "已有更新的 JDK 21 操作，请重试最新记录");
            Set<Long> resources = new LinkedHashSet<Long>();
            for (String step : steps.split(",")) {
                if (step.matches("[1-9][0-9]{0,17}\\|[1-9][0-9]{0,17}")) {
                    resources.add(Long.valueOf(step.substring(0, step.indexOf('|'))));
                } else {
                    require("JOIN".equals(step), "JDK 21 原计划包含无效步骤");
                }
            }
            for (Long id : resources) {
                List<Long> vms = db.queryForList("SELECT r.vm_id FROM to_scene_resource r "
                        + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' AND t.resource_type_code=? "
                        + "WHERE r.id=? AND r.scene_id=? AND r.is_valid='Y' AND r.resource_name=CONCAT(?,r.vm_id)",
                        Long.class, RESOURCE_TYPE, id, sceneId, RESOURCE_NAME + configId + "-");
                require(vms.size() == 1, "JDK 21 重试资源已变化");
                ToVm vm = SpringUtil.getBean(VMService.class).findOne(vms.get(0));
                require(vm != null && "TEST".equalsIgnoreCase(vm.getGroup()) && targets.contains(vm.getIp()),
                        "JDK 21 重试目标已变化");
            }
            BuildLogService logs = SpringUtil.getBean(BuildLogService.class);
            require(!logs.isPlanPending(existingPlan) && !logs.isResourceActionRunning(resourceId, actionId),
                    "此 JDK 21 操作正在执行");
            if (single) {
                SpringUtil.getBean(ResourceActionExecutor.class).buildResource(resourceId, actionId, userId, buildId);
            } else {
                SpringUtil.getBean(PlanExecutor.class).resumePlan(existingPlan, userId, buildId, resourceId, actionId);
            }
            return String.valueOf(buildId);
        } catch (IllegalArgumentException error) {
            return error.getMessage();
        }
    }

    public static String actionLogPath(Long buildId, Long resourceId, Long actionId) {
        if (!GeneralJdk21.enabled() || buildId == null || resourceId == null || actionId == null) {
            return null;
        }
        boolean known = actionId == 41L;
        for (long action : FIRST) known |= actionId == action;
        if (!known) return null;
        Integer matches = db().queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "JOIN to_scene_resource r ON r.id=? AND r.scene_id=p.scene_id "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? "
                + "WHERE b.id=? AND p.object_type IN (?,?,?) AND FIND_IN_SET(?, b.description)>0", Integer.class,
                resourceId, RESOURCE_TYPE, buildId, PLAN_TYPE, RESTART_TYPE, STOP_TYPE, resourceId + "|" + actionId);
        if (!Integer.valueOf(1).equals(matches)) return null;
        return "/opt/devops-jdk21-lab/phase-four/build-logs/"
                + buildId + "/" + resourceId + "/" + actionId;
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    private static ResponseObject failure(String message) {
        ResponseObject response = new ResponseObject();
        response.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
        response.setMassage(message);
        return response;
    }

    private static ResponseObject success(String message) {
        ResponseObject response = new ResponseObject();
        response.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        response.setMassage(message);
        return response;
    }
}
