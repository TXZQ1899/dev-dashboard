package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.service.RemoteService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.theone.build.entity.ToPlan;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.service.SceneResourceService;
import com.lvmama.theone.build.service.ToPlanService;
import com.lvmama.theone.build.util.UserUtil;
import org.apache.shiro.SecurityUtils;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class Jdk21TestDeployment {
    static final String RESOURCE_TYPE = "jdk21-managed-jar-test";
    static final String PLAN_TYPE = "jdk21_test_deploy";
    static final String RESOURCE_NAME = "JDK21-TEST-config-";
    static final long ACTION = 41L;

    private Jdk21TestDeployment() {}

    // Returning null delegates to the existing facade for other TEST configurations.
    public static synchronized ResponseObject submit(String deployIds, Long configId) {
        if (!GeneralJdk21.enabled() || configId == null) return null;
        OpsAppInstanceConfig config = GeneralJdk21.findConfig(configId);
        if (config == null || !GeneralJdk21.selected(config.getJdkVersion())) return null;
        if (!isJar21(config)) return failure("JDK 21 部署需要 app（JAR）类型的测试实例");
        if (SecurityUtils.getSubject().getPrincipal() == null) return failure("请登录后再部署测试实例");
        Long userId = UserUtil.getCurrentRequestUserId();
        if (userId == null || userId <= 0) return failure("无法确认当前部署用户");

        try {
            return launch(deployIds, config, configId, userId);
        } catch (IllegalArgumentException error) {
            return failure(error.getMessage());
        }
    }

    private static ResponseObject launch(String deployIds, OpsAppInstanceConfig config, Long configId, Long userId) {
        OpsAppEntity app = GeneralJdk21.findApp(config.getAppId());
        require(app != null && app.getAppName() != null, "未找到测试实例所属应用");
        Set<String> targets = savedTargets(config.getIps());
        JdbcTemplate db = db();
        if (deployIds != null && !deployIds.trim().isEmpty()) {
            targets = selectedTargets(db, config, configId, deployIds, targets);
        }

        List<Long> configuredTypes = db.queryForList(
                "SELECT t.id FROM to_resource_type t JOIN to_resource_action a ON a.resource_type_id=t.id "
                + "WHERE t.resource_type_code=? AND t.is_valid='Y' AND a.action_type_id=? AND a.is_valid='Y'",
                Long.class, RESOURCE_TYPE, ACTION);
        require(configuredTypes.size() == 1, "JDK 21 TEST 发布模板尚未启用");
        List<Long> scenes = db.queryForList("SELECT id FROM to_scene WHERE scene_type='TEST' AND is_valid='Y'", Long.class);
        require(scenes.size() == 1, "无法唯一确认 TheOne TEST 场景");
        Long sceneId = scenes.get(0);
        String planName = "JDK 21 TEST " + app.getAppName() + " (" + configId + ")";
        ToPlanService plans = SpringUtil.getBean(ToPlanService.class);
        ToPlan plan = plans.findBySceneIdAndObjectIdAndObjectType(sceneId, configId, PLAN_TYPE);
        if (plan != null) {
            Integer running = db.queryForObject("SELECT COUNT(*) FROM to_build WHERE plan_id=? AND end_time IS NULL",
                    Integer.class, plan.getId());
            require(Integer.valueOf(0).equals(running), "此测试实例已有 JDK 21 部署正在运行");
        }

        List<ToVm> hosts = new ArrayList<ToVm>();
        for (String ip : targets) hosts.add(resolveTestVm(ip));
        StringBuilder content = new StringBuilder();
        for (ToVm host : hosts) {
            if (content.length() > 0) content.append(",JOIN,");
            content.append(resource(db, sceneId, configuredTypes.get(0), configId, userId, host))
                    .append('|').append(ACTION);
        }
        if (plan == null) {
            plan = new ToPlan();
            plan.setSceneId(sceneId);
            plan.setObjectType(PLAN_TYPE);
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
        details.put("objectType", PLAN_TYPE);
        ResponseObject response = new ResponseObject();
        response.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        response.setMassage("已提交 JDK 21 TEST 部署，运行编号 " + buildId);
        response.setObj(details);
        return response;
    }

    static Set<String> savedTargets(String ips) {
        require(ips != null && !ips.trim().isEmpty(), "请先在测试实例编辑页选择部署服务器");
        Set<String> targets = new LinkedHashSet<String>();
        for (String ip : ips.trim().split(",")) {
            ip = ip.trim();
            require(isIpv4(ip), "测试实例保存的部署 IP 无效");
            targets.add(ip);
        }
        require(!targets.isEmpty(), "请先在测试实例编辑页选择部署服务器");
        return targets;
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

    private static ToVm resolveTestVm(String ip) {
        requireTestHost(ip);
        List<ToVm> matches = SpringUtil.getBean(RemoteService.class).queryRemoteVmList(ip);
        require(matches != null && matches.size() == 1, "无法唯一确认部署服务器：" + ip);
        ToVm host = matches.get(0);
        require(ip.equals(host.getIp()) && "Y".equals(host.getIsValid()) && "TEST".equalsIgnoreCase(host.getGroup()),
                "部署服务器的 TheOne 环境与 TEST 不一致：" + ip);
        return host;
    }

    static void requireTestHost(String ip) {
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
        } catch (RestClientException e) {
            throw new IllegalArgumentException("CMDB 暂时无法确认服务器环境", e);
        }
    }

    private static Long resource(JdbcTemplate db, Long sceneId, Long resourceTypeId, Long configId, Long userId,
                                 ToVm host) {
        String name = RESOURCE_NAME + configId + "-" + host.getId();
        List<Long> existing = db.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND vm_id=? "
                + "AND resource_type_id=? AND resource_name=? AND is_valid='Y'", Long.class, sceneId, host.getId(),
                resourceTypeId, name);
        require(existing.size() <= 1, "部署服务器已有重复的 JDK 21 TEST 资源：" + host.getIp());
        if (!existing.isEmpty()) return existing.get(0);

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

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    private static ResponseObject failure(String message) {
        ResponseObject response = new ResponseObject();
        response.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
        response.setMassage(message);
        return response;
    }
}
