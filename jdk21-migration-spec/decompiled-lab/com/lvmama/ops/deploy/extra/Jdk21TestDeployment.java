/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21EnvironmentStatus;
import com.lvmama.ops.deploy.extra.Jdk21LegacyTestBinding;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.prism.common.entity.AbstractEntity;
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
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.shiro.SecurityUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public final class Jdk21TestDeployment {
    static final String RESOURCE_TYPE = "jdk21-managed-jar-test";
    static final String PLAN_TYPE = "jdk21_test_deploy";
    static final String RESTART_TYPE = "jdk21_test_restart";
    static final String STOP_TYPE = "jdk21_test_stop";
    static final String RESOURCE_NAME = "JDK21-TEST-config-";
    static final long[] FIRST = new long[]{1L, 8L, 19L, 5L, 20L, 11L, 18L, 25L, 4L, 3L, 24L};
    static final long[] REPEAT = new long[]{11L, 25L, 4L, 3L, 24L};
    private static final long[] RESTART = new long[]{25L, 4L, 3L, 24L};
    private static final long[] STOP = new long[]{25L, 4L};

    private Jdk21TestDeployment() {
    }

    public static synchronized ResponseObject submit(String string, Long l) {
        if (!GeneralJdk21.enabled()) {
            return null;
        }
        return Jdk21TestDeployment.submitPlan(string, Jdk21TestDeployment.requestParameter("targetIp"), GeneralJdk21.findConfig(l), PLAN_TYPE);
    }

    public static synchronized String submitLifecycle(Long l, boolean bl) {
        List list;
        OpsAppInstanceConfig opsAppInstanceConfig;
        Long l2;
        if (!GeneralJdk21.enabled()) {
            return null;
        }
        String string = Jdk21TestDeployment.requestParameter("configId");
        String string2 = Jdk21TestDeployment.requestParameter("targetIp");
        if (string != null && !string.isEmpty() && !string.matches("[1-9][0-9]{0,17}")) {
            return ResponseObject.tojson((ResponseObject)Jdk21TestDeployment.failure("\u5b9e\u4f8b\u914d\u7f6e\u7f16\u53f7\u65e0\u6548"));
        }
        Long l3 = string == null || string.isEmpty() ? null : Long.valueOf(string);
        OpsAppInstanceConfig opsAppInstanceConfig2 = GeneralJdk21.findConfig(l3);
        List list2 = l == null ? Collections.emptyList() : Jdk21TestDeployment.db().queryForList("SELECT config_id FROM ops_app_deploy WHERE id=? AND app_env='TEST' AND config_id IS NOT NULL", Long.class, new Object[]{l});
        Long l4 = l2 = list2.size() == 1 ? (Long)list2.get(0) : null;
        if (!(l2 == null || opsAppInstanceConfig2 != null && l2.equals(l3))) {
            opsAppInstanceConfig = GeneralJdk21.findConfig(l2);
            if (l3 == null) {
                opsAppInstanceConfig2 = opsAppInstanceConfig;
            } else if (Jdk21TestDeployment.usesJdk21(opsAppInstanceConfig2) || Jdk21TestDeployment.usesJdk21(opsAppInstanceConfig)) {
                return ResponseObject.tojson((ResponseObject)Jdk21TestDeployment.failure("\u6240\u9009\u90e8\u7f72\u4e0e\u5f53\u524d\u6d4b\u8bd5\u5b9e\u4f8b\u914d\u7f6e\u4e0d\u4e00\u81f4"));
            }
        }
        if ((Jdk21TestDeployment.usesJdk21(opsAppInstanceConfig2) || string2 != null) && l != null && l2 == null) {
            return ResponseObject.tojson((ResponseObject)Jdk21TestDeployment.failure("\u6240\u9009\u90e8\u7f72\u4e0d\u5c5e\u4e8e\u6d4b\u8bd5\u5b9e\u4f8b"));
        }
        if (l != null && string2 == null && Jdk21TestDeployment.isJar21(opsAppInstanceConfig2) && (list = (opsAppInstanceConfig = Jdk21TestDeployment.db()).queryForList("SELECT ip FROM ops_app_deploy WHERE id=? AND config_id=? AND app_env='TEST'", String.class, new Object[]{l, opsAppInstanceConfig2.getId()})).size() == 1 && Jdk21EnvironmentStatus.latestManagedRun((JdbcTemplate)opsAppInstanceConfig, (Long)opsAppInstanceConfig2.getId(), (String)list.get(0)) == null) {
            return null;
        }
        opsAppInstanceConfig = Jdk21TestDeployment.submitPlan(null, string2, opsAppInstanceConfig2, bl ? RESTART_TYPE : STOP_TYPE);
        return opsAppInstanceConfig == null ? null : ResponseObject.tojson((ResponseObject)opsAppInstanceConfig);
    }

    private static String requestParameter(String string) {
        RequestAttributes requestAttributes = RequestContextHolder.getRequestAttributes();
        return requestAttributes instanceof ServletRequestAttributes ? ((ServletRequestAttributes)requestAttributes).getRequest().getParameter(string) : null;
    }

    private static boolean usesJdk21(OpsAppInstanceConfig opsAppInstanceConfig) {
        return opsAppInstanceConfig != null && GeneralJdk21.selected(opsAppInstanceConfig.getJdkVersion());
    }

    private static ResponseObject submitPlan(String string, String string2, OpsAppInstanceConfig opsAppInstanceConfig, String string3) {
        if (!Jdk21TestDeployment.usesJdk21(opsAppInstanceConfig)) {
            return string2 == null ? null : Jdk21TestDeployment.failure("\u6240\u9009\u670d\u52a1\u5668\u4e0d\u5c5e\u4e8e JDK 21 \u6d4b\u8bd5\u5b9e\u4f8b");
        }
        if (!Jdk21TestDeployment.isJar21(opsAppInstanceConfig)) {
            return Jdk21TestDeployment.failure("JDK 21 \u90e8\u7f72\u9700\u8981 app\uff08JAR\uff09\u7c7b\u578b\u7684\u6d4b\u8bd5\u5b9e\u4f8b");
        }
        if (SecurityUtils.getSubject().getPrincipal() == null) {
            return Jdk21TestDeployment.failure("\u8bf7\u767b\u5f55\u540e\u518d\u64cd\u4f5c\u6d4b\u8bd5\u5b9e\u4f8b");
        }
        Long l = UserUtil.getCurrentRequestUserId();
        if (l == null || l <= 0L) {
            return Jdk21TestDeployment.failure("\u65e0\u6cd5\u786e\u8ba4\u5f53\u524d\u64cd\u4f5c\u7528\u6237");
        }
        try {
            if ((Long)opsAppInstanceConfig.getId() == 18557L) {
                return Jdk21TestDeployment.submitHistorical(string, string2, l, string3);
            }
            return Jdk21TestDeployment.launch(string, string2, opsAppInstanceConfig, (Long)opsAppInstanceConfig.getId(), l, string3);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21TestDeployment.failure(illegalArgumentException.getMessage());
        }
        catch (IOException iOException) {
            return Jdk21TestDeployment.failure("\u65e0\u6cd5\u8bfb\u53d6\u5df2\u6709\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u8d44\u6e90\u7ed1\u5b9a");
        }
    }

    private static ResponseObject submitHistorical(String string, String string2, Long l, String string3) throws IOException {
        Jdk21TestDeployment.require(string == null || string.trim().isEmpty(), "\u6240\u9009\u90e8\u7f72\u8bb0\u5f55\u4e0e\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u4e0d\u4e00\u81f4");
        Jdk21TestDeployment.require(string2 == null || "10.58.9.227".equals(string2), "\u6240\u9009\u670d\u52a1\u5668\u4e0d\u5c5e\u4e8e\u6b64\u6d4b\u8bd5\u5b9e\u4f8b");
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        JSONObject jSONObject = Jdk21LegacyTestBinding.checkedScope(jdbcTemplate);
        Jdk21TestDeployment.require(jSONObject != null && l.equals(jSONObject.getLong("operatorId")), "\u6ca1\u6709\u64cd\u4f5c\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u6743\u9650");
        Jdk21TestDeployment.require(!Jdk21LegacyTestBinding.pending(jdbcTemplate, jSONObject), "\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u5df2\u6709\u64cd\u4f5c\u6b63\u5728\u8fd0\u884c");
        String string4 = STOP_TYPE.equals(string3) ? "stop" : (RESTART_TYPE.equals(string3) ? "restart" : "deploy");
        Long l2 = jSONObject.getJSONObject("plans").getJSONObject(string4).getLong("planId");
        Long l3 = ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).buildPlan(l2, l);
        Jdk21TestDeployment.require(l3 != null && l3 > 0L, "TheOne \u672a\u80fd\u521b\u5efa JDK 21 \u6267\u884c\u8bb0\u5f55");
        return Jdk21TestDeployment.success("\u5df2\u63d0\u4ea4 JDK 21 TEST " + Jdk21TestDeployment.operationLabel(string3) + "\uff0c\u8fd0\u884c\u7f16\u53f7 " + l3);
    }

    public static synchronized ResponseObject deleteConfig(String string) {
        if (!GeneralJdk21.enabled() || string == null || !string.matches("[1-9][0-9]{0,17}")) {
            return null;
        }
        OpsAppInstanceConfig opsAppInstanceConfig = GeneralJdk21.findConfig(Long.valueOf(string));
        if (!Jdk21TestDeployment.usesJdk21(opsAppInstanceConfig)) {
            return null;
        }
        try {
            Jdk21TestDeployment.require(SecurityUtils.getSubject().isAuthenticated(), "\u8bf7\u767b\u5f55\u540e\u518d\u5220\u9664\u6d4b\u8bd5\u5b9e\u4f8b");
            JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
            Long l = (Long)opsAppInstanceConfig.getId();
            String string2 = Jdk21TestDeployment.requestParameter("targetIp");
            Set<String> set = Jdk21TestDeployment.configuredTargets(opsAppInstanceConfig.getIps());
            if (l != 18557L && string2 != null && !set.contains(string2)) {
                Jdk21TestDeployment.deleteDetached(jdbcTemplate, l, string2);
                return Jdk21TestDeployment.success("\u5220\u9664\u6210\u529f");
            }
            Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_app_deploy WHERE config_id=?", Integer.class, new Object[]{l});
            Jdk21TestDeployment.require(Integer.valueOf(0).equals(n), "\u6b64\u914d\u7f6e\u5df2\u6709\u90e8\u7f72\u8bb0\u5f55\uff0c\u8bf7\u4ece\u5bf9\u5e94\u5b9e\u4f8b\u6267\u884c\u7f29\u5bb9");
            if (l == 18557L) {
                Jdk21TestDeployment.require(string2 == null || "10.58.9.227".equals(string2), "\u6240\u9009\u670d\u52a1\u5668\u4e0d\u5c5e\u4e8e\u6b64\u6d4b\u8bd5\u5b9e\u4f8b");
                JSONObject jSONObject = Jdk21LegacyTestBinding.checkedScope(jdbcTemplate);
                Jdk21TestDeployment.require(jSONObject != null, "\u6ca1\u6709\u5220\u9664\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u6743\u9650");
                Jdk21TestDeployment.require(!Jdk21LegacyTestBinding.pending(jdbcTemplate, jSONObject), "\u8bf7\u7b49\u5f85\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u7684\u64cd\u4f5c\u7ed3\u675f\u540e\u518d\u5220\u9664");
                List<Map<String, Object>> list = Jdk21LegacyTestBinding.history(jdbcTemplate, jSONObject);
                Map<String, Object> map = list.isEmpty() ? null : list.get(0);
                JSONObject jSONObject2 = map == null ? null : Jdk21LegacyTestBinding.runtime(jSONObject, map);
                Jdk21TestDeployment.require(map != null && "SUCCESS".equals(map.get("status")) && jSONObject2 != null && "STOPPED".equals(jSONObject2.getString("service")), "\u8bf7\u5148\u505c\u6b62\u6b64 JDK 21 \u6d4b\u8bd5\u5b9e\u4f8b\uff0c\u518d\u5220\u9664\u5b9e\u4f8b\u914d\u7f6e");
            } else {
                Jdk21TestDeployment.require(set.size() == 1 && set.containsAll(Jdk21TestDeployment.detachedTargets(jdbcTemplate, l)), "\u6b64\u914d\u7f6e\u5305\u542b\u5176\u4ed6\u6d4b\u8bd5\u5b9e\u4f8b\uff0c\u8bf7\u5148\u5728\u5b9e\u4f8b\u7f16\u8f91\u9875\u79fb\u9664\u6b64 IP\uff0c\u518d\u5728\u8be5\u5361\u7247\u4e0a\u5220\u9664");
                String string3 = set.iterator().next();
                Jdk21TestDeployment.require(string2 == null || string3.equals(string2), "\u6240\u9009\u670d\u52a1\u5668\u5df2\u4e0d\u5728\u5f53\u524d\u6d4b\u8bd5\u5b9e\u4f8b\u4e2d\uff0c\u8bf7\u5237\u65b0\u9875\u9762");
                Jdk21TestDeployment.requireStopped(jdbcTemplate, l, string3);
            }
            ((OpsAppInstanceConfigService)SpringUtil.getBean(OpsAppInstanceConfigService.class)).delete((Serializable)l);
            return Jdk21TestDeployment.success("\u7f29\u5bb9\u6210\u529f");
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21TestDeployment.failure(illegalArgumentException.getMessage());
        }
        catch (DataAccessException dataAccessException) {
            return Jdk21TestDeployment.failure("\u4fdd\u5b58\u6d4b\u8bd5\u5b9e\u4f8b\u5220\u9664\u72b6\u6001\u5931\u8d25\uff0c\u8bf7\u91cd\u8bd5");
        }
        catch (IOException iOException) {
            return Jdk21TestDeployment.failure("\u65e0\u6cd5\u786e\u8ba4\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u5df2\u505c\u6b62");
        }
    }

    static void deleteDetached(JdbcTemplate jdbcTemplate, Long l, String string) {
        Jdk21TestDeployment.require(Jdk21TestDeployment.isIpv4(string) && Jdk21TestDeployment.detachedTargets(jdbcTemplate, l).contains(string), "\u6240\u9009\u6d4b\u8bd5\u5b9e\u4f8b\u4e0d\u5b58\u5728\uff0c\u8bf7\u5237\u65b0\u9875\u9762");
        Jdk21TestDeployment.requireStopped(jdbcTemplate, l, string);
        int n = jdbcTemplate.update("UPDATE ops_jdk21_test_detached_card card JOIN ops_app_instance_config c ON c.id=card.config_id SET card.deleted=1 WHERE card.config_id=? AND card.ip=? AND card.deleted=0 AND FIND_IN_SET(card.ip,REPLACE(COALESCE(c.ips,''),' ',''))=0 AND NOT EXISTS (SELECT 1 FROM ops_app_deploy d WHERE d.config_id=c.id AND d.app_id=c.app_id AND d.app_env='TEST' AND d.ip=card.ip)", new Object[]{l, string});
        Jdk21TestDeployment.require(n == 1, "\u6d4b\u8bd5\u5b9e\u4f8b\u72b6\u6001\u5df2\u53d8\u5316\uff0c\u8bf7\u5237\u65b0\u9875\u9762");
    }

    public static synchronized ResponseObject guardShrinkage(String string) {
        if (!GeneralJdk21.enabled() || string == null || string.isEmpty()) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        try {
            for (String string2 : string.split(",")) {
                if (!string2.matches("[1-9][0-9]{0,17}")) continue;
                List list = jdbcTemplate.queryForList("SELECT config_id,ip FROM ops_app_deploy WHERE id=? AND app_env='TEST' AND config_id IS NOT NULL", new Object[]{Long.valueOf(string2)});
                for (Map map : list) {
                    Long l = ((Number)map.get("config_id")).longValue();
                    Jdk21TestDeployment.requireStopped(jdbcTemplate, l, (String)map.get("ip"));
                }
            }
            return null;
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21TestDeployment.failure(illegalArgumentException.getMessage());
        }
    }

    private static void requireStopped(JdbcTemplate jdbcTemplate, Long l, String string) {
        Map<String, Object> map = Jdk21EnvironmentStatus.latestManagedRun(jdbcTemplate, l, string);
        Jdk21TestDeployment.require(map == null || STOP_TYPE.equals(map.get("object_type")) && "SUCCESS".equals(map.get("status")), "\u8bf7\u5148\u505c\u6b62\u6b64 JDK 21 \u6d4b\u8bd5\u5b9e\u4f8b\uff0c\u518d\u5220\u9664\u6216\u7f29\u5bb9");
    }

    private static ResponseObject launch(String string, String string2, OpsAppInstanceConfig opsAppInstanceConfig, Long l, Long l2, String string3) {
        ToVm toVm2;
        boolean bl;
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(opsAppInstanceConfig.getAppId());
        Jdk21TestDeployment.require(opsAppEntity != null && opsAppEntity.getAppName() != null, "\u672a\u627e\u5230\u6d4b\u8bd5\u5b9e\u4f8b\u6240\u5c5e\u5e94\u7528");
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        Set<String> set = Jdk21TestDeployment.configuredTargets(opsAppInstanceConfig.getIps());
        if (string != null && !string.trim().isEmpty()) {
            set = Jdk21TestDeployment.selectedTargets(jdbcTemplate, opsAppInstanceConfig, l, string, set);
        }
        set = (bl = Jdk21TestDeployment.detachedStop(jdbcTemplate, l, set, string2, string3)) ? Collections.singleton(string2) : Jdk21TestDeployment.cardTargets(set, string2);
        List list = jdbcTemplate.queryForList("SELECT t.id FROM to_resource_type t JOIN to_resource_action a ON a.resource_type_id=t.id WHERE t.resource_type_code=? AND t.is_valid='Y' AND a.is_valid='Y' AND a.action_type_id IN (1,8,19,5,20,11,18,25,4,3,24) GROUP BY t.id HAVING COUNT(*)=11 AND COUNT(DISTINCT a.action_type_id)=11", Long.class, new Object[]{RESOURCE_TYPE});
        Jdk21TestDeployment.require(list.size() == 1, "JDK 21 TEST \u53d1\u5e03\u6a21\u677f\u5c1a\u672a\u542f\u7528");
        List list2 = jdbcTemplate.queryForList("SELECT id FROM to_scene WHERE scene_type='TEST' AND is_valid='Y'", Long.class);
        Jdk21TestDeployment.require(list2.size() == 1, "\u65e0\u6cd5\u552f\u4e00\u786e\u8ba4 TheOne TEST \u573a\u666f");
        Long l3 = (Long)list2.get(0);
        boolean bl2 = PLAN_TYPE.equals(string3);
        String string4 = Jdk21TestDeployment.operationLabel(string3);
        String string5 = "JDK 21 TEST " + opsAppEntity.getAppName() + " (" + l + ")" + (bl2 ? "" : " " + string4);
        ToPlanService toPlanService = (ToPlanService)SpringUtil.getBean(ToPlanService.class);
        ToPlan toPlan = toPlanService.findBySceneIdAndObjectIdAndObjectType(l3, l, string3);
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.end_time IS NULL", Integer.class, new Object[]{l3, l, PLAN_TYPE, RESTART_TYPE, STOP_TYPE});
        Jdk21TestDeployment.require(Integer.valueOf(0).equals(n), "\u6b64\u6d4b\u8bd5\u5b9e\u4f8b\u5df2\u6709 JDK 21 \u64cd\u4f5c\u6b63\u5728\u8fd0\u884c");
        ArrayList<ToVm> arrayList = new ArrayList<ToVm>();
        for (String object2 : set) {
            arrayList.add(Jdk21TestDeployment.resolveTestVm(object2, l2, bl2));
        }
        StringBuilder stringBuilder = new StringBuilder();
        for (ToVm toVm2 : arrayList) {
            if (stringBuilder.length() > 0) {
                stringBuilder.append(",JOIN,");
            }
            long l4 = Jdk21TestDeployment.resource(jdbcTemplate, l3, (Long)list.get(0), l, l2, toVm2, bl2);
            Integer n2 = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_action_run a JOIN to_build b ON b.id=a.build_id JOIN to_plan p ON p.id=b.plan_id WHERE p.scene_id=? AND p.object_type=? AND p.object_id=? AND a.scene_resource_id=? AND a.action_type_id=24 AND a.status='SUCCESS' AND b.status='SUCCESS'", Integer.class, new Object[]{l3, PLAN_TYPE, l, l4});
            boolean bl3 = n2 != null && n2 > 0;
            Jdk21TestDeployment.require(bl2 || bl3 || bl && Jdk21EnvironmentStatus.latestManagedRun(jdbcTemplate, l, toVm2.getIp()) != null, "\u76ee\u6807 " + toVm2.getIp() + " \u5c1a\u65e0\u53ef\u64cd\u4f5c\u7684 JDK 21 \u90e8\u7f72\u8bb0\u5f55");
            stringBuilder.append(Jdk21TestDeployment.planSteps(l4, bl3, string3));
        }
        if (toPlan == null) {
            toPlan = new ToPlan();
            toPlan.setSceneId(l3);
            toPlan.setObjectType(string3);
            toPlan.setObjectId(l);
        }
        toPlan.setPlanName(string5);
        toPlan.setPlanContent(stringBuilder.toString());
        toPlan = toPlanService.save(toPlan);
        Long l5 = ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).buildPlan((Long)toPlan.getId(), l2);
        Jdk21TestDeployment.require(l5 != null && l5 > 0L, "TheOne \u672a\u80fd\u521b\u5efa JDK 21 \u90e8\u7f72\u8bb0\u5f55");
        toVm2 = new JSONObject();
        toVm2.put("buildId", (Object)l5);
        toVm2.put("sceneId", (Object)l3);
        toVm2.put("objectId", (Object)l);
        toVm2.put("objectType", (Object)string3);
        ResponseObject responseObject = new ResponseObject();
        responseObject.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        responseObject.setMassage("\u5df2\u63d0\u4ea4 JDK 21 TEST " + string4 + "\uff0c\u8fd0\u884c\u7f16\u53f7 " + l5);
        responseObject.setObj((Object)toVm2);
        return responseObject;
    }

    static Set<String> savedTargets(String string) {
        Set<String> set = Jdk21TestDeployment.configuredTargets(string);
        Jdk21TestDeployment.require(!set.isEmpty(), "\u8bf7\u5148\u5728\u6d4b\u8bd5\u5b9e\u4f8b\u7f16\u8f91\u9875\u9009\u62e9\u90e8\u7f72\u670d\u52a1\u5668");
        return set;
    }

    static Set<String> configuredTargets(String string) {
        LinkedHashSet<String> linkedHashSet = new LinkedHashSet<String>();
        if (string == null || string.trim().isEmpty()) {
            return linkedHashSet;
        }
        for (String string2 : string.trim().split(",")) {
            string2 = string2.trim();
            Jdk21TestDeployment.require(Jdk21TestDeployment.isIpv4(string2), "\u6d4b\u8bd5\u5b9e\u4f8b\u4fdd\u5b58\u7684\u90e8\u7f72 IP \u65e0\u6548");
            linkedHashSet.add(string2);
        }
        return linkedHashSet;
    }

    static List<String> detachedTargets(JdbcTemplate jdbcTemplate, Long l) {
        return jdbcTemplate.queryForList("SELECT ip FROM ops_jdk21_test_detached_card WHERE config_id=? AND deleted=0 ORDER BY ip", String.class, new Object[]{l});
    }

    public static void retainRemovedBeforeSave(OpsAppInstanceConfig opsAppInstanceConfig) {
        if (!GeneralJdk21.enabled() || !Jdk21TestDeployment.usesJdk21(opsAppInstanceConfig) || opsAppInstanceConfig.getId() == null || (Long)opsAppInstanceConfig.getId() == 18557L) {
            return;
        }
        OpsAppInstanceConfig opsAppInstanceConfig2 = GeneralJdk21.findConfig(opsAppInstanceConfig.getId());
        if (!Jdk21TestDeployment.isJar21(opsAppInstanceConfig2)) {
            return;
        }
        Jdk21TestDeployment.retainRemoved(Jdk21TestDeployment.db(), (Long)opsAppInstanceConfig2.getId(), opsAppInstanceConfig2.getAppId(), opsAppInstanceConfig2.getIps(), opsAppInstanceConfig.getIps());
    }

    static void retainRemoved(JdbcTemplate jdbcTemplate, Long l, Long l2, String string, String string2) {
        Set<String> set = Jdk21TestDeployment.configuredTargets(string);
        set.removeAll(Jdk21TestDeployment.configuredTargets(string2));
        if (set.isEmpty()) {
            return;
        }
        set.removeAll(jdbcTemplate.queryForList("SELECT ip FROM ops_app_deploy WHERE config_id=? AND app_id=? AND app_env='TEST'", String.class, new Object[]{l, l2}));
        for (String string3 : set) {
            jdbcTemplate.update("INSERT INTO ops_jdk21_test_detached_card (config_id,ip) VALUES (?,?) ON DUPLICATE KEY UPDATE deleted=0", new Object[]{l, string3});
        }
    }

    static boolean detachedStop(JdbcTemplate jdbcTemplate, Long l, Set<String> set, String string, String string2) {
        return STOP_TYPE.equals(string2) && string != null && !set.contains(string) && Jdk21TestDeployment.detachedTargets(jdbcTemplate, l).contains(string);
    }

    static Set<String> cardTargets(Set<String> set, String string) {
        if (string == null) {
            Jdk21TestDeployment.require(!set.isEmpty(), "\u8bf7\u5148\u5728\u6d4b\u8bd5\u5b9e\u4f8b\u7f16\u8f91\u9875\u9009\u62e9\u90e8\u7f72\u670d\u52a1\u5668");
            return set;
        }
        Jdk21TestDeployment.require(set.contains(string), "\u6240\u9009\u670d\u52a1\u5668\u5df2\u4e0d\u5728\u5f53\u524d\u6d4b\u8bd5\u5b9e\u4f8b\u4e2d\uff0c\u8bf7\u5237\u65b0\u9875\u9762");
        return Collections.singleton(string);
    }

    static String planSteps(long l, boolean bl) {
        return Jdk21TestDeployment.planSteps(l, bl, PLAN_TYPE);
    }

    static String planSteps(long l, boolean bl, String string) {
        long[] lArray = RESTART_TYPE.equals(string) ? RESTART : (STOP_TYPE.equals(string) ? STOP : (bl ? REPEAT : FIRST));
        StringBuilder stringBuilder = new StringBuilder();
        for (long l2 : lArray) {
            if (stringBuilder.length() > 0) {
                stringBuilder.append(",JOIN,");
            }
            stringBuilder.append(l).append('|').append(l2);
        }
        return stringBuilder.toString();
    }

    static String operationLabel(String string) {
        return RESTART_TYPE.equals(string) ? "\u91cd\u542f" : (STOP_TYPE.equals(string) ? "\u505c\u6b62" : "\u90e8\u7f72");
    }

    private static boolean isIpv4(String string) {
        String[] stringArray = string.split("\\.", -1);
        if (stringArray.length != 4) {
            return false;
        }
        for (String string2 : stringArray) {
            if (string2.matches("0|[1-9][0-9]{0,2}") && Integer.parseInt(string2) <= 255) continue;
            return false;
        }
        return true;
    }

    private static Set<String> selectedTargets(JdbcTemplate jdbcTemplate, OpsAppInstanceConfig opsAppInstanceConfig, Long l, String string, Set<String> set) {
        LinkedHashSet<String> linkedHashSet = new LinkedHashSet<String>();
        for (String string2 : string.trim().split(",")) {
            Jdk21TestDeployment.require(string2.matches("[0-9]{1,18}"), "\u6240\u9009\u90e8\u7f72\u8bb0\u5f55\u65e0\u6548");
            List list = jdbcTemplate.queryForList("SELECT ip FROM ops_app_deploy WHERE id=? AND config_id=? AND app_id=? AND app_env='TEST'", String.class, new Object[]{Long.valueOf(string2), l, opsAppInstanceConfig.getAppId()});
            Jdk21TestDeployment.require(list.size() == 1 && set.contains(list.get(0)), "\u6240\u9009\u90e8\u7f72\u8bb0\u5f55\u4e0e\u5f53\u524d\u6d4b\u8bd5\u5b9e\u4f8b\u4fdd\u5b58\u7684\u670d\u52a1\u5668\u4e0d\u4e00\u81f4");
            linkedHashSet.add((String)list.get(0));
        }
        return linkedHashSet;
    }

    static ToVm resolveTestVm(String string, Long l, boolean bl) {
        Searchable searchable;
        JSONObject jSONObject = Jdk21TestDeployment.requireTestHost(string);
        VMService vMService = (VMService)SpringUtil.getBean(VMService.class);
        List list = vMService.findAllWithNoPageNoSort(searchable = Searchable.newSearchable().addSearchFilter("ip", SearchOperator.eq, (Object)string));
        Jdk21TestDeployment.require(list != null && list.size() <= 1, "\u65e0\u6cd5\u552f\u4e00\u786e\u8ba4\u90e8\u7f72\u670d\u52a1\u5668\uff1a" + string);
        if (list.isEmpty()) {
            Jdk21TestDeployment.require(bl, "\u76ee\u6807 " + string + " \u5c1a\u672a\u767b\u8bb0 JDK 21 \u90e8\u7f72");
            ToVm toVm = new ToVm();
            toVm.setIp(string);
            toVm.setVmName(GeneralJdk21.value(jSONObject.getString("name"), string));
            toVm.setGroup("TEST");
            toVm.setIsValid("Y");
            toVm.setDescription("CMDB TEST host for Salt deployment");
            toVm.setCreateTime(new Date());
            toVm.setUpdateTime(toVm.getCreateTime());
            toVm.setCreatorId(l);
            return (ToVm)vMService.saveAndFlush((AbstractEntity)toVm);
        }
        ToVm toVm = (ToVm)list.get(0);
        Jdk21TestDeployment.require(string.equals(toVm.getIp()), "\u90e8\u7f72\u670d\u52a1\u5668\u7684 TheOne \u73af\u5883\u4e0e TEST \u4e0d\u4e00\u81f4\uff1a" + string);
        Jdk21TestDeployment.require("Y".equalsIgnoreCase(toVm.getIsValid()), "\u90e8\u7f72\u670d\u52a1\u5668\u7684 TheOne \u73af\u5883\u4e0e TEST \u4e0d\u4e00\u81f4\uff1a" + string);
        if (!"TEST".equalsIgnoreCase(toVm.getGroup())) {
            toVm.setGroup("TEST");
            toVm.setUpdateTime(new Date());
            toVm.setDescription(GeneralJdk21.value(toVm.getDescription(), "CMDB TEST host for Salt deployment"));
            toVm = (ToVm)vMService.saveAndFlush((AbstractEntity)toVm);
        }
        return toVm;
    }

    static JSONObject requireTestHost(String string) {
        SimpleClientHttpRequestFactory simpleClientHttpRequestFactory = new SimpleClientHttpRequestFactory();
        simpleClientHttpRequestFactory.setConnectTimeout(3000);
        simpleClientHttpRequestFactory.setReadTimeout(5000);
        try {
            String string2 = (String)new RestTemplate((ClientHttpRequestFactory)simpleClientHttpRequestFactory).getForObject("http://127.0.0.1:18080/cmdb-web/hostbase/listTestHost?moduleId=1&search.hostInnerip_eq={ip}&page.size=2&page.pn=1", String.class, new Object[]{string});
            JSONObject jSONObject = JSON.parseObject((String)string2);
            JSONObject jSONObject2 = jSONObject == null ? null : jSONObject.getJSONObject("data");
            JSONArray jSONArray = jSONObject2 == null ? null : jSONObject2.getJSONArray("content");
            Jdk21TestDeployment.require(jSONArray != null && jSONArray.size() == 1 && jSONObject2.getIntValue("totalElements") == 1, "CMDB \u672a\u80fd\u552f\u4e00\u786e\u8ba4\u6b64 IP \u5c5e\u4e8e TEST\uff1a" + string);
            JSONObject jSONObject3 = jSONArray.getJSONObject(0);
            Jdk21TestDeployment.require(string.equals(jSONObject3.getString("hostInnerip")) && "test".equals(jSONObject3.getString("env")), "CMDB \u672a\u80fd\u786e\u8ba4\u6b64 IP \u5c5e\u4e8e TEST\uff1a" + string);
            return jSONObject3;
        }
        catch (RestClientException restClientException) {
            throw new IllegalArgumentException("CMDB \u6682\u65f6\u65e0\u6cd5\u786e\u8ba4\u670d\u52a1\u5668\u73af\u5883", restClientException);
        }
    }

    static Long resource(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4, ToVm toVm, boolean bl) {
        String string = RESOURCE_NAME + l3 + "-" + toVm.getId();
        List list = jdbcTemplate.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND vm_id=? AND resource_type_id=? AND resource_name=? AND is_valid='Y'", Long.class, new Object[]{l, toVm.getId(), l2, string});
        Jdk21TestDeployment.require(list.size() <= 1, "\u90e8\u7f72\u670d\u52a1\u5668\u5df2\u6709\u91cd\u590d\u7684 JDK 21 TEST \u8d44\u6e90\uff1a" + toVm.getIp());
        if (!list.isEmpty()) {
            return (Long)list.get(0);
        }
        Jdk21TestDeployment.require(bl, "\u76ee\u6807 " + toVm.getIp() + " \u5c1a\u672a\u767b\u8bb0 JDK 21 \u90e8\u7f72\u8d44\u6e90");
        ToSceneResource toSceneResource = new ToSceneResource();
        toSceneResource.setResourceName(string);
        toSceneResource.setResourceTypeId(l2);
        toSceneResource.setSceneId(l);
        toSceneResource.setVmId((Long)toVm.getId());
        toSceneResource.setIsValid("Y");
        toSceneResource.setCreateTime(new Date());
        toSceneResource.setUpdateTime(toSceneResource.getCreateTime());
        toSceneResource.setCreatorId(l4);
        return (Long)((SceneResourceService)SpringUtil.getBean(SceneResourceService.class)).save(toSceneResource).getId();
    }

    static boolean isJar21(OpsAppInstanceConfig opsAppInstanceConfig) {
        return opsAppInstanceConfig != null && "app".equalsIgnoreCase(opsAppInstanceConfig.getAppType()) && GeneralJdk21.selected(opsAppInstanceConfig.getJdkVersion());
    }

    static JdbcTemplate db() {
        return new JdbcTemplate((DataSource)SpringUtil.getBean((String)"dataSource", DataSource.class));
    }

    public static synchronized String retry(Long l, Long l2, Long l3, Long l4, boolean bl) {
        if (!GeneralJdk21.enabled() || l2 == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT p.id AS plan_id,p.object_id AS config_id,p.scene_id AS scene_id,p.object_type,b.creator_id AS creator_id,b.description AS steps,p.plan_content AS current_steps FROM to_build b JOIN to_plan p ON p.id=b.plan_id WHERE b.id=? AND p.object_type IN (?,?,?)", new Object[]{l2, PLAN_TYPE, RESTART_TYPE, STOP_TYPE});
        if (list.isEmpty()) {
            return null;
        }
        try {
            Map map = (Map)list.get(0);
            Long l5 = ((Number)map.get("plan_id")).longValue();
            Long l6 = ((Number)map.get("config_id")).longValue();
            Long l7 = ((Number)map.get("scene_id")).longValue();
            Jdk21TestDeployment.require(l3 != null && l4 != null && (bl || l5.equals(l)), "JDK 21 \u91cd\u8bd5\u53c2\u6570\u4e0e\u539f\u8ba1\u5212\u4e0d\u4e00\u81f4");
            String string = String.valueOf(map.get("steps"));
            Jdk21TestDeployment.require(("," + string + ",").contains("," + l3 + "|" + l4 + ",") && (bl || string.equals(map.get("current_steps"))), "JDK 21 \u91cd\u8bd5\u6b65\u9aa4\u4e0e\u539f\u8ba1\u5212\u4e0d\u4e00\u81f4");
            Long l8 = UserUtil.getCurrentRequestUserId();
            Jdk21TestDeployment.require(SecurityUtils.getSubject().getPrincipal() != null && l8 != null && l8.equals(((Number)map.get("creator_id")).longValue()), "\u8bf7\u7531\u539f\u53d1\u5e03\u64cd\u4f5c\u4eba\u91cd\u8bd5 JDK 21 \u8ba1\u5212");
            OpsAppInstanceConfig opsAppInstanceConfig = GeneralJdk21.findConfig(l6);
            Jdk21TestDeployment.require(Jdk21TestDeployment.isJar21(opsAppInstanceConfig), "JDK 21 \u6d4b\u8bd5\u5b9e\u4f8b\u914d\u7f6e\u5df2\u53d8\u5316");
            Set<String> set = Jdk21TestDeployment.configuredTargets(opsAppInstanceConfig.getIps());
            if (STOP_TYPE.equals(map.get("object_type"))) {
                set.addAll(Jdk21TestDeployment.detachedTargets(jdbcTemplate, l6));
            }
            List list2 = jdbcTemplate.queryForList("SELECT b.id FROM to_build b JOIN to_plan p ON p.id=b.plan_id WHERE p.scene_id=? AND p.object_id=? AND p.object_type IN (?,?,?) AND b.id>? LIMIT 1", Long.class, new Object[]{l7, l6, PLAN_TYPE, RESTART_TYPE, STOP_TYPE, l2});
            Jdk21TestDeployment.require(list2.isEmpty(), "\u5df2\u6709\u66f4\u65b0\u7684 JDK 21 \u64cd\u4f5c\uff0c\u8bf7\u91cd\u8bd5\u6700\u65b0\u8bb0\u5f55");
            LinkedHashSet<Long> linkedHashSet = new LinkedHashSet<Long>();
            for (String string2 : string.split(",")) {
                if (string2.matches("[1-9][0-9]{0,17}\\|[1-9][0-9]{0,17}")) {
                    linkedHashSet.add(Long.valueOf(string2.substring(0, string2.indexOf(124))));
                    continue;
                }
                Jdk21TestDeployment.require("JOIN".equals(string2), "JDK 21 \u539f\u8ba1\u5212\u5305\u542b\u65e0\u6548\u6b65\u9aa4");
            }
            for (Long l9 : linkedHashSet) {
                String string2;
                List list3 = jdbcTemplate.queryForList("SELECT r.vm_id FROM to_scene_resource r JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' AND t.resource_type_code=? WHERE r.id=? AND r.scene_id=? AND r.is_valid='Y' AND r.resource_name=CONCAT(?,r.vm_id)", Long.class, new Object[]{RESOURCE_TYPE, l9, l7, RESOURCE_NAME + l6 + "-"});
                Jdk21TestDeployment.require(list3.size() == 1, "JDK 21 \u91cd\u8bd5\u8d44\u6e90\u5df2\u53d8\u5316");
                string2 = (ToVm)((VMService)SpringUtil.getBean(VMService.class)).findOne((Serializable)list3.get(0));
                Jdk21TestDeployment.require(string2 != null && "TEST".equalsIgnoreCase(string2.getGroup()) && set.contains(string2.getIp()), "JDK 21 \u91cd\u8bd5\u76ee\u6807\u5df2\u53d8\u5316");
            }
            BuildLogService buildLogService = (BuildLogService)SpringUtil.getBean(BuildLogService.class);
            Jdk21TestDeployment.require(!buildLogService.isPlanPending(l5) && !buildLogService.isResourceActionRunning(l3, l4), "\u6b64 JDK 21 \u64cd\u4f5c\u6b63\u5728\u6267\u884c");
            if (bl) {
                ((ResourceActionExecutor)SpringUtil.getBean(ResourceActionExecutor.class)).buildResource(l3, l4, l8, l2);
            } else {
                ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).resumePlan(l5, l8, l2, l3, l4);
            }
            return String.valueOf(l2);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return illegalArgumentException.getMessage();
        }
    }

    public static String actionLogPath(Long l, Long l2, Long l3) {
        if (!GeneralJdk21.enabled() || l == null || l2 == null || l3 == null) {
            return null;
        }
        boolean bl = l3 == 41L;
        for (long l4 : FIRST) {
            bl |= l3 == l4;
        }
        if (!bl) {
            return null;
        }
        Integer n = (Integer)Jdk21TestDeployment.db().queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id JOIN to_scene_resource r ON r.id=? AND r.scene_id=p.scene_id JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? WHERE b.id=? AND p.object_type IN (?,?,?) AND FIND_IN_SET(?, b.description)>0", Integer.class, new Object[]{l2, RESOURCE_TYPE, l, PLAN_TYPE, RESTART_TYPE, STOP_TYPE, l2 + "|" + l3});
        if (!Integer.valueOf(1).equals(n)) {
            return null;
        }
        return "/opt/devops-jdk21-lab/phase-four/build-logs/" + l + "/" + l2 + "/" + l3;
    }

    static void require(boolean bl, String string) {
        if (!bl) {
            throw new IllegalArgumentException(string);
        }
    }

    private static ResponseObject failure(String string) {
        ResponseObject responseObject = new ResponseObject();
        responseObject.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
        responseObject.setMassage(string);
        return responseObject;
    }

    private static ResponseObject success(String string) {
        ResponseObject responseObject = new ResponseObject();
        responseObject.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        responseObject.setMassage(string);
        return responseObject;
    }
}
