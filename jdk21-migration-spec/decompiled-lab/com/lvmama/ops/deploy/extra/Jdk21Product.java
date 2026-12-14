/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21DeploymentLinks;
import com.lvmama.ops.deploy.extra.Jdk21EnvironmentStatus;
import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.ops.deploy.extra.Jdk21Simulation;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.deploy.extra.Jdk21TestKong;
import com.lvmama.ops.deploy.extra.OpsAppDeployFacade;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.ops.version.service.OpsAppVersionService;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.theone.build.entity.ToPlan;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.extra.ResourceActionExecutor;
import com.lvmama.theone.build.service.SceneResourceService;
import com.lvmama.theone.build.service.ToPlanService;
import com.lvmama.theone.build.service.log.BuildLogService;
import com.lvmama.theone.build.util.UserUtil;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;

public final class Jdk21Product {
    static final String PLAN = "jdk21_prod_deploy";
    static final String RESTART = "jdk21_prod_restart";
    static final String STOP = "jdk21_prod_stop";
    static final String TYPE = "jdk21-managed-jar-product";
    static final String KONG_NONE = "NONE";
    static final String KONG_CREATE = "CREATE:";
    private static final String RESOURCE = "JDK21-PRODUCT-deploy-";

    private Jdk21Product() {
    }

    public static synchronized ResponseObject route(OpsAppDeployFacade opsAppDeployFacade, Long l, EnvTypes envTypes, String string, Long l2) {
        if (!GeneralJdk21.enabled() || envTypes != EnvTypes.PRODUCT || l == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        try {
            String string2;
            Long l3;
            Map<String, Object> map = Jdk21Product.selectedVersion(jdbcTemplate, l, string);
            if (map == null || map.get("request_id") == null) {
                Jdk21Product.verifyLegacyHandoff(jdbcTemplate, l, l2);
                return null;
            }
            Long l4 = Jdk21Product.number(map, "id");
            Long l5 = Jdk21Product.number(map, "request_id");
            Jdk21TestDeployment.require(!jdbcTemplate.queryForList("SELECT b.id FROM to_plan p JOIN to_build b ON b.plan_id=p.id JOIN ops_simulation_release_request q ON q.id=p.object_id AND q.app_id=? JOIN to_action_run a ON a.build_id=b.id AND a.scene_resource_id=q.resource_id WHERE p.object_type=? AND q.id=? AND a.action_type_id=24 AND a.status IN ('SUCCESS','SUCCESS_RERUN_PASS') LIMIT 1", Long.class, new Object[]{l, "jdk21_sim_deploy", l5}).isEmpty(), "\u6240\u9009 JDK 21 \u5236\u54c1\u5c1a\u672a\u5b8c\u6210\u4eff\u771f\u53d1\u5e03");
            Long l6 = Jdk21Product.currentUser();
            Jdk21Product.ensureIdle(jdbcTemplate, l);
            OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l);
            Jdk21TestDeployment.require(opsAppEntity != null && opsAppEntity.getAppName() != null && opsAppEntity.getAppName().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}"), "\u65e0\u6cd5\u786e\u8ba4\u751f\u4ea7\u5e94\u7528\u540d\u79f0");
            String string3 = Jdk21Simulation.string(map, "app_version_code");
            Jdk21TestDeployment.require(Jdk21Product.validCode(string3, l), "JDK 21 \u751f\u4ea7\u7248\u672c\u53f7\u4e0d\u5408\u6cd5");
            List<Map<String, Object>> list = Jdk21Product.targets(jdbcTemplate, l, l2);
            Jdk21TestDeployment.require(!list.isEmpty(), "\u672a\u627e\u5230\u8be5\u5e94\u7528\u7684\u751f\u4ea7\u5b9e\u4f8b");
            Long l7 = Jdk21ResourceProperties.scene(jdbcTemplate, "PRODUCT");
            Long l8 = Jdk21ResourceProperties.type(jdbcTemplate, TYPE);
            Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_resource_action WHERE resource_type_id=? AND is_valid='Y' AND script_type='GROOVY' AND script_content LIKE '%DeployJarAppWithJDK21.executeProduct(%' AND action_type_id IN (1,3,4,6,18,20,24,25)", Integer.class, new Object[]{l8}) == 8, "JDK 21 \u751f\u4ea7\u52a8\u4f5c\u5c1a\u672a\u90e8\u7f72");
            Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT action_type_id) FROM to_resource_action WHERE resource_type_id=? AND is_valid='Y' AND action_type_id IN (1,3,4,6,18,20,24,25)", Integer.class, new Object[]{l8}) == 8, "JDK 21 \u751f\u4ea7\u52a8\u4f5c\u914d\u7f6e\u91cd\u590d\u6216\u7f3a\u5931");
            String string4 = null;
            String string5 = null;
            for (Map<String, Object> object22 : list) {
                Long l9 = Jdk21Product.number(object22, "id");
                Jdk21Product.permitted(opsAppDeployFacade, l, l9);
                l3 = Jdk21Product.number(object22, "vm_id");
                Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_vm WHERE id=? AND ip=? AND is_valid='Y'", Integer.class, new Object[]{l3, Jdk21Simulation.string(object22, "ip")}) == 1, "\u751f\u4ea7\u5b9e\u4f8b\u4e0e\u76ee\u6807\u670d\u52a1\u5668\u4e0d\u5339\u914d");
                string4 = Jdk21Product.resolveTargetConfig(object22, opsAppEntity.getAppName(), opsAppEntity.getHttpPort(), string4);
                string2 = Jdk21Simulation.string(object22, "kong_upstreams").trim();
                if (string2.startsWith(KONG_CREATE)) {
                    String string6 = Jdk21Product.kongRoutePath(string2);
                    Jdk21TestDeployment.require(string5 == null || string5.equals(string6), "\u540c\u4e00\u5e94\u7528\u7684\u751f\u4ea7 Kong CREATE \u8def\u5f84\u5fc5\u987b\u4e00\u81f4");
                    string5 = string6;
                } else if (!KONG_NONE.equals(string2)) {
                    Jdk21Product.upstreams(string2);
                }
                object22.put("kong_upstreams", string2);
            }
            ArrayList arrayList = new ArrayList();
            for (Map<String, Object> map2 : list) {
                arrayList.add(Jdk21Product.prepareResource(jdbcTemplate, l, l7, l8, Jdk21Product.number(map2, "id"), Jdk21Product.number(map2, "vm_id"), l6));
            }
            Long l10 = Jdk21Product.record(jdbcTemplate, l, l4, string3, l6, list, arrayList);
            ToPlan toPlan = new ToPlan();
            toPlan.setSceneId(l7);
            toPlan.setObjectType(PLAN);
            toPlan.setObjectId(l10);
            toPlan.setPlanName("JDK 21 \u751f\u4ea7\u90e8\u7f72 " + opsAppEntity.getAppName() + " " + string3);
            toPlan.setPlanContent(Jdk21Product.planSteps(arrayList));
            ToPlan toPlan2 = ((ToPlanService)SpringUtil.getBean(ToPlanService.class)).save(toPlan);
            l3 = ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).buildPlan((Long)toPlan2.getId(), l6);
            Jdk21TestDeployment.require(l3 != null && l3 > 0L, "TheOne \u672a\u80fd\u521b\u5efa JDK 21 \u751f\u4ea7\u6267\u884c\u8bb0\u5f55");
            string2 = new JSONObject();
            string2.put("buildId", (Object)l3);
            string2.put("detailUrl", (Object)Jdk21Product.detail((Long)toPlan2.getId(), l3));
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.SUCESS200, "\u5df2\u63d0\u4ea4 JDK 21 \u751f\u4ea7\u90e8\u7f72\uff0c\u8fd0\u884c\u7f16\u53f7 " + l3, (JSONObject)string2);
        }
        catch (ReauthenticationRequired reauthenticationRequired) {
            JSONObject jSONObject = new JSONObject();
            jSONObject.put("reauthenticationRequired", (Object)true);
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.FAIL, reauthenticationRequired.getMessage(), jSONObject);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.FAIL, illegalArgumentException.getMessage(), null);
        }
    }

    public static ResponseObject batchGuard(List<Long> list, EnvTypes envTypes, String string, String string2) {
        if (!GeneralJdk21.enabled() || envTypes != EnvTypes.PRODUCT || list == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        try {
            for (Long l : list) {
                Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_app_version v JOIN ops_simulation_release_version s ON s.app_version_id=v.id WHERE v.app_id=? AND v.is_valid='Y' AND (v.publish_code=? OR v.app_version_code=?)", Integer.class, new Object[]{l, string2, string}) == 0, "\u6279\u91cf\u53d1\u5e03\u5305\u542b JDK 21 \u5236\u54c1\uff0c\u8bf7\u4e3a\u5bf9\u5e94\u5e94\u7528\u5355\u72ec\u9009\u62e9\u751f\u4ea7\u7248\u672c");
                Jdk21Product.verifyLegacyHandoff(jdbcTemplate, l, null);
            }
            return null;
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.FAIL, illegalArgumentException.getMessage(), null);
        }
    }

    public static ResponseObject legacyLifecycle(Long l) {
        if (!GeneralJdk21.enabled() || l == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT app_id FROM ops_app_deploy WHERE id=? AND app_env='PRODUCT'", Long.class, new Object[]{l});
        if (list.isEmpty()) {
            return null;
        }
        try {
            Jdk21Product.verifyLegacyHandoff(jdbcTemplate, (Long)list.get(0), l);
            return null;
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.FAIL, illegalArgumentException.getMessage(), null);
        }
    }

    public static synchronized ResponseObject lifecycle(OpsAppDeployFacade opsAppDeployFacade, Long l, boolean bl) {
        if (!GeneralJdk21.enabled() || l == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT app_id FROM ops_app_deploy WHERE id=? AND app_env='PRODUCT'", Long.class, new Object[]{l});
        if (list.isEmpty()) {
            return null;
        }
        Long l2 = (Long)list.get(0);
        try {
            Map<String, Object> map = Jdk21Product.publishedTarget(jdbcTemplate, l);
            if (map == null) {
                Jdk21Product.verifyLegacyHandoff(jdbcTemplate, l2, l);
                return null;
            }
            Long l3 = Jdk21Product.currentUser();
            Jdk21Product.permitted(opsAppDeployFacade, l2, l);
            Jdk21Product.ensureIdle(jdbcTemplate, l2);
            Jdk21TestDeployment.require(Jdk21Simulation.string(map, "sha256").matches("[a-f0-9]{64}"), "\u751f\u4ea7\u7248\u672c\u7f3a\u5c11\u5df2\u767b\u8bb0\u7684\u5236\u54c1\u6821\u9a8c\u548c");
            String string = bl ? "\u91cd\u542f" : "\u505c\u6b62";
            ToPlan toPlan = new ToPlan();
            toPlan.setSceneId(Jdk21Product.number(map, "scene_id"));
            toPlan.setObjectType(bl ? RESTART : STOP);
            toPlan.setObjectId(Jdk21Product.number(map, "id"));
            toPlan.setPlanName("JDK 21 \u751f\u4ea7" + string + " (" + l + ")");
            toPlan.setPlanContent(Jdk21Simulation.lifecycleSteps(Jdk21Product.number(map, "resource_id"), bl));
            toPlan = ((ToPlanService)SpringUtil.getBean(ToPlanService.class)).save(toPlan);
            Long l4 = ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).buildPlan((Long)toPlan.getId(), l3);
            Jdk21TestDeployment.require(l4 != null && l4 > 0L, "TheOne \u672a\u80fd\u521b\u5efa\u751f\u4ea7" + string + "\u8bb0\u5f55");
            JSONObject jSONObject = new JSONObject();
            jSONObject.put("buildId", (Object)l4);
            jSONObject.put("detailUrl", (Object)Jdk21Product.detail((Long)toPlan.getId(), l4));
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.SUCESS200, "\u5df2\u63d0\u4ea4 JDK 21 \u751f\u4ea7" + string, jSONObject);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Product.reply(ResponseObject.RESPONSE_CODE.FAIL, illegalArgumentException.getMessage(), null);
        }
    }

    static Map<String, Object> publishedTarget(JdbcTemplate jdbcTemplate, Long l) {
        List list = jdbcTemplate.queryForList("SELECT q.id,q.version_id,q.sha256,t.resource_id,r.scene_id FROM ops_app_deploy d JOIN ops_jdk21_product_release_target t ON t.deploy_id=d.id AND t.published_at IS NOT NULL JOIN ops_jdk21_product_release q ON q.id=t.release_id AND q.app_id=d.app_id AND q.version_id=d.app_version_id JOIN to_scene_resource r ON r.id=t.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y' JOIN to_resource_type rt ON rt.id=r.resource_type_id AND rt.resource_type_code=? AND rt.is_valid='Y' JOIN to_vm h ON h.id=d.vm_id AND h.ip=d.ip AND h.is_valid='Y' WHERE d.id=? AND d.app_env='PRODUCT' ORDER BY t.published_at DESC,q.id DESC LIMIT 1", new Object[]{TYPE, l});
        return list.isEmpty() ? null : (Map)list.get(0);
    }

    private static Map<String, Object> selectedVersion(JdbcTemplate jdbcTemplate, Long l, String string) {
        String string2 = "SELECT v.id,v.app_version_code,s.request_id FROM ops_app_version v LEFT JOIN ops_simulation_release_version s ON s.app_version_id=v.id AND s.code_version=v.app_version_code WHERE v.app_id=? AND v.is_valid='Y'";
        List list = string == null || string.isEmpty() ? jdbcTemplate.queryForList(string2 + " ORDER BY v.create_time DESC,v.id DESC LIMIT 1", new Object[]{l}) : jdbcTemplate.queryForList(string2 + " AND v.app_version_code=? ORDER BY s.request_id IS NULL,v.id DESC", new Object[]{l, string});
        if (list.isEmpty() && string != null && !string.isEmpty()) {
            Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_simulation_release_version WHERE code_version=?", Integer.class, new Object[]{string}) == 0, "\u6240\u9009 JDK 21 \u5236\u54c1\u4e0d\u5c5e\u4e8e\u6b64\u751f\u4ea7\u5e94\u7528");
        }
        return list.isEmpty() ? null : (Map)list.get(0);
    }

    private static List<Map<String, Object>> targets(JdbcTemplate jdbcTemplate, Long l, Long l2) {
        String string = "SELECT d.id,d.vm_id,d.ip,c.port,c.kong_upstreams FROM ops_app_deploy d LEFT JOIN ops_jdk21_product_config c ON c.deploy_id=d.id WHERE d.app_env='PRODUCT' AND d.app_id=?";
        return l2 == null ? jdbcTemplate.queryForList(string + " ORDER BY COALESCE(d.buid_seq,0),d.id", new Object[]{l}) : jdbcTemplate.queryForList(string + " AND d.id=?", new Object[]{l, l2});
    }

    private static void verifyLegacyHandoff(JdbcTemplate jdbcTemplate, Long l, Long l2) {
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_app_deploy d JOIN ops_jdk21_product_release_target t ON t.deploy_id=d.id AND t.published_at IS NOT NULL JOIN ops_jdk21_product_release q ON q.id=t.release_id AND q.app_id=d.app_id AND q.version_id=d.app_version_id WHERE d.app_env='PRODUCT' AND d.app_id=? AND (? IS NULL OR d.id=?)", Integer.class, new Object[]{l, l2, l2});
        Jdk21TestDeployment.require(n == 0, "\u751f\u4ea7\u5b9e\u4f8b\u5df2\u4f7f\u7528 JDK 21 \u7ba1\u7406\u8fdb\u7a0b\uff0c\u56de\u9000\u65e7\u7248\u524d\u987b\u5207\u6362\u81f3\u65e7\u542f\u52a8\u65b9\u5f0f");
        Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_jdk21_product_release q JOIN to_plan p ON p.object_id=q.id AND p.object_type IN (?,?,?) JOIN to_build b ON b.plan_id=p.id WHERE q.app_id=? AND b.status IN ('INIT','RUNNING') AND b.end_time IS NULL", Integer.class, new Object[]{PLAN, RESTART, STOP, l}) == 0, "\u8be5\u5e94\u7528\u5df2\u6709 JDK 21 \u751f\u4ea7\u64cd\u4f5c\u5728\u8fd0\u884c");
    }

    private static void ensureIdle(JdbcTemplate jdbcTemplate, Long l) {
        Jdk21TestDeployment.require((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id LEFT JOIN ops_jdk21_product_release q ON p.object_type IN (?,?,?) AND q.id=p.object_id LEFT JOIN ops_app_deploy d ON p.object_type='deploy_type' AND d.id=p.object_id AND d.app_env='PRODUCT' WHERE p.scene_id IN (SELECT id FROM to_scene WHERE scene_type='PRODUCT' AND is_valid='Y') AND b.status IN ('INIT','RUNNING') AND b.end_time IS NULL AND (q.app_id=? OR d.app_id=? OR (p.object_type='app_type' AND p.object_id=?))", Integer.class, new Object[]{PLAN, RESTART, STOP, l, l, l}) == 0, "\u8be5\u5e94\u7528\u5df2\u6709\u751f\u4ea7\u64cd\u4f5c\u5728\u8fd0\u884c");
    }

    static boolean validCode(String string, Long l) {
        return string != null && l != null && string.length() <= 168 && string.matches("[0-9]{8}-[0-9]{6}-" + l + "-[A-Za-z0-9_.-]+");
    }

    static String resolveTargetConfig(Map<String, Object> map, String string, String string2, String string3) {
        long l;
        if (map.get("port") == null) {
            map.put("port", Jdk21Product.applicationPort(string2));
        }
        Jdk21TestDeployment.require((l = Jdk21Product.number(map, "port").longValue()) > 0L && l <= 65535L, "\u751f\u4ea7\u5b9e\u4f8b\u7aef\u53e3\u65e0\u6548");
        if (map.get("kong_upstreams") == null) {
            if (string3 == null) {
                string3 = Jdk21TestKong.production().productionUpstream(string);
            }
            map.put("kong_upstreams", string3);
        }
        return string3;
    }

    private static int applicationPort(String string) {
        Jdk21TestDeployment.require(string != null && string.matches("[1-9][0-9]{0,4}"), "\u5e94\u7528\u4fe1\u606f\u7f3a\u5c11\u6709\u6548\u7684 HTTP \u7aef\u53e3");
        int n = Integer.parseInt(string);
        Jdk21TestDeployment.require(n <= 65535, "\u5e94\u7528\u4fe1\u606f\u7684 HTTP \u7aef\u53e3\u8d85\u51fa\u6709\u6548\u8303\u56f4");
        return n;
    }

    static List<String> upstreams(String string) {
        ArrayList<String> arrayList = new ArrayList<String>(Arrays.asList(string.split(",", -1)));
        for (int i = 0; i < arrayList.size(); ++i) {
            String string2 = ((String)arrayList.get(i)).trim();
            Jdk21TestDeployment.require(string2.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,125}-upstream"), "\u751f\u4ea7 Kong upstream \u540d\u79f0\u65e0\u6548");
            arrayList.set(i, string2);
        }
        Jdk21TestDeployment.require(arrayList.size() <= 12 && new LinkedHashSet<String>(arrayList).size() == arrayList.size(), "\u751f\u4ea7 Kong upstream \u914d\u7f6e\u8fc7\u591a\u6216\u6709\u91cd\u590d");
        return arrayList;
    }

    static String kongRoutePath(String string) {
        String string2 = string.substring(KONG_CREATE.length());
        Jdk21TestDeployment.require(string2.length() <= 255 && string2.matches("(?:/[A-Za-z0-9_-][A-Za-z0-9_.-]*)+"), "\u751f\u4ea7 Kong CREATE \u9700\u8981\u660e\u786e\u7684\u975e\u6839\u8def\u7531\u8def\u5f84\uff0c\u4f8b\u5982 CREATE:/my-app");
        return string2;
    }

    static String planSteps(List<Long> list) {
        Jdk21TestDeployment.require(!list.isEmpty(), "\u751f\u4ea7\u90e8\u7f72\u8ba1\u5212\u6ca1\u6709\u76ee\u6807");
        ArrayList<String> arrayList = new ArrayList<String>();
        arrayList.add(list.get(0) + "|20");
        for (Long l : list) {
            arrayList.addAll(Arrays.asList(l + "|1", l + "|18"));
        }
        for (Long l : list) {
            for (int n : new int[]{25, 4, 3, 6, 24}) {
                arrayList.add(l + "|" + n);
            }
        }
        return StringUtils.join(arrayList, (String)",JOIN,");
    }

    private static Long findResource(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4) {
        List list = jdbcTemplate.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND resource_type_id=? AND vm_id=? AND resource_name=? AND is_valid='Y'", Long.class, new Object[]{l, l2, l4, RESOURCE + l3 + "-" + l4});
        Jdk21TestDeployment.require(list.size() <= 1, "\u751f\u4ea7\u5b9e\u4f8b\u7684 JDK 21 \u8d44\u6e90\u91cd\u590d");
        return list.isEmpty() ? null : (Long)list.get(0);
    }

    private static Long prepareResource(final JdbcTemplate jdbcTemplate, final Long l, final Long l2, final Long l3, final Long l4, final Long l5, final Long l6) {
        return (Long)new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute((TransactionCallback)new TransactionCallback<Long>(){

            public Long doInTransaction(TransactionStatus transactionStatus) {
                Jdk21TestDeployment.require(jdbcTemplate.queryForList("SELECT id FROM ops_app_deploy WHERE id=? AND app_id=? AND vm_id=? AND app_env='PRODUCT' FOR UPDATE", Long.class, new Object[]{l4, l, l5}).size() == 1, "\u751f\u4ea7\u5b9e\u4f8b\u7ed1\u5b9a\u5df2\u53d8\u5316");
                Long l7 = Jdk21Product.findResource(jdbcTemplate, l2, l3, l4, l5);
                if (l7 == null) {
                    l7 = Jdk21Product.createResource(l2, l3, l4, l5, l6);
                }
                Jdk21ResourceProperties.inheritProduct(jdbcTemplate, l7, l2, l4, l5, l, l6);
                return l7;
            }
        });
    }

    private static Long createResource(Long l, Long l2, Long l3, Long l4, Long l5) {
        ToSceneResource toSceneResource = new ToSceneResource();
        toSceneResource.setSceneId(l);
        toSceneResource.setResourceTypeId(l2);
        toSceneResource.setVmId(l4);
        toSceneResource.setResourceName(RESOURCE + l3 + "-" + l4);
        toSceneResource.setIsValid("Y");
        toSceneResource.setCreateTime(new Date());
        toSceneResource.setUpdateTime(toSceneResource.getCreateTime());
        toSceneResource.setCreatorId(l5);
        return (Long)((SceneResourceService)SpringUtil.getBean(SceneResourceService.class)).save(toSceneResource).getId();
    }

    public static void initializeScaledNodes(List<OpsAppDeployEntity> list, OpsAppEntity opsAppEntity, EnvTypes envTypes) {
        if (!GeneralJdk21.enabled() || envTypes != EnvTypes.PRODUCT || list == null || list.isEmpty() || opsAppEntity == null || opsAppEntity.getId() == null || RequestContextHolder.getRequestAttributes() == null) {
            return;
        }
        Long l = UserUtil.getCurrentRequestUserId();
        if (l == null || l <= 0L) {
            return;
        }
        Long l2 = (Long)opsAppEntity.getId();
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        if (!Jdk21Product.hasJdk21Archive(jdbcTemplate, l2)) {
            return;
        }
        Long l3 = Jdk21ResourceProperties.scene(jdbcTemplate, "PRODUCT");
        Long l4 = Jdk21ResourceProperties.type(jdbcTemplate, TYPE);
        for (OpsAppDeployEntity opsAppDeployEntity : list) {
            Jdk21TestDeployment.require(opsAppDeployEntity != null && opsAppDeployEntity.getId() != null && opsAppDeployEntity.getVmId() != null && l2.equals(opsAppDeployEntity.getAppId()) && "PRODUCT".equals(opsAppDeployEntity.getAppEnv()), "\u65e0\u6cd5\u786e\u8ba4\u65b0\u589e\u751f\u4ea7\u8282\u70b9\u7684\u53c2\u6570\u7ed1\u5b9a");
            Jdk21Product.prepareResource(jdbcTemplate, l2, l3, l4, (Long)opsAppDeployEntity.getId(), opsAppDeployEntity.getVmId(), l);
        }
    }

    public static Long configuration(Long l, Long l2, boolean bl) {
        Jdk21TestDeployment.require(GeneralJdk21.enabled() && l != null && l2 != null && l > 0L && l2 > 0L, "\u65e0\u6548\u7684 JDK 21 \u751f\u4ea7\u5b9e\u4f8b");
        Long l3 = Jdk21Product.currentUser();
        Jdk21Product.permitted((OpsAppDeployFacade)SpringUtil.getBean(OpsAppDeployFacade.class), l, l2);
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        Jdk21TestDeployment.require(Jdk21Product.hasJdk21Archive(jdbcTemplate, l), "\u8be5\u5e94\u7528\u5c1a\u65e0 JDK 21 \u4eff\u771f\u5f52\u6863");
        List<Map<String, Object>> list = Jdk21Product.targets(jdbcTemplate, l, l2);
        Jdk21TestDeployment.require(list.size() == 1, "\u672a\u627e\u5230\u8be5\u5e94\u7528\u7684\u751f\u4ea7\u5b9e\u4f8b");
        Long l4 = Jdk21Product.number(list.get(0), "vm_id");
        Long l5 = Jdk21ResourceProperties.scene(jdbcTemplate, "PRODUCT");
        Long l6 = Jdk21ResourceProperties.type(jdbcTemplate, TYPE);
        return bl ? Jdk21Product.prepareResource(jdbcTemplate, l, l5, l6, l2, l4, l3) : Jdk21Product.findResource(jdbcTemplate, l5, l6, l2, l4);
    }

    private static boolean hasJdk21Archive(JdbcTemplate jdbcTemplate, Long l) {
        return !jdbcTemplate.queryForList("SELECT v.id FROM ops_app_version v JOIN ops_simulation_release_version s ON s.app_version_id=v.id AND s.code_version=v.app_version_code WHERE v.app_id=? AND v.is_valid='Y' LIMIT 1", Long.class, new Object[]{l}).isEmpty();
    }

    private static Long record(final JdbcTemplate jdbcTemplate, final Long l, final Long l2, final String string, final Long l3, final List<Map<String, Object>> list, final List<Long> list2) {
        return (Long)new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute((TransactionCallback)new TransactionCallback<Long>(){

            public Long doInTransaction(TransactionStatus transactionStatus) {
                GeneratedKeyHolder generatedKeyHolder = new GeneratedKeyHolder();
                jdbcTemplate.update(new PreparedStatementCreator(){

                    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                        PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_jdk21_product_release (app_id,version_id,code_version,user_id) VALUES (?,?,?,?)", 1);
                        preparedStatement.setLong(1, l);
                        preparedStatement.setLong(2, l2);
                        preparedStatement.setString(3, string);
                        preparedStatement.setLong(4, l3);
                        return preparedStatement;
                    }
                }, (KeyHolder)generatedKeyHolder);
                Jdk21TestDeployment.require(generatedKeyHolder.getKey() != null, "\u65e0\u6cd5\u767b\u8bb0\u751f\u4ea7\u53d1\u5e03\u8bf7\u6c42");
                Long l4 = generatedKeyHolder.getKey().longValue();
                for (int i = 0; i < list.size(); ++i) {
                    Map map = (Map)list.get(i);
                    jdbcTemplate.update("INSERT INTO ops_jdk21_product_release_target (release_id,deploy_id,resource_id,port,kong_upstreams) VALUES (?,?,?,?,?)", new Object[]{l4, map.get("id"), list2.get(i), map.get("port"), map.get("kong_upstreams")});
                }
                return l4;
            }
        });
    }

    public static String actionLogPath(Long l, Long l2, Long l3) {
        if (!GeneralJdk21.enabled() || l == null || l2 == null || l3 == null) {
            return null;
        }
        return Jdk21Product.actionLogPath(Jdk21TestDeployment.db(), l, l2, l3);
    }

    static String actionLogPath(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3) {
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id JOIN ops_jdk21_product_release_target t ON t.release_id=p.object_id AND t.resource_id=? WHERE b.id=? AND p.object_type IN (?,?,?) AND FIND_IN_SET(?,b.description)>0", Integer.class, new Object[]{l2, l, PLAN, RESTART, STOP, l2 + "|" + l3});
        if (!Integer.valueOf(1).equals(n)) {
            return null;
        }
        return "/opt/devops-jdk21-lab/phase-four/build-logs/" + l + "/" + l2 + "/" + l3;
    }

    static Map<String, Object> action(JdbcTemplate jdbcTemplate, long l, long l2, Long l3, long l4) {
        Map<String, Object> map;
        List list = jdbcTemplate.queryForList("SELECT q.*,t.deploy_id,t.port,t.kong_upstreams,b.description AS steps,p.object_type AS plan_type FROM to_build b JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id JOIN to_scene s ON s.id=p.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y' JOIN ops_jdk21_product_release q ON q.id=p.object_id JOIN ops_jdk21_product_release_target t ON t.release_id=q.id JOIN ops_app_deploy d ON d.id=t.deploy_id AND d.app_id=q.app_id AND d.app_env='PRODUCT' JOIN to_scene_resource r ON r.id=t.resource_id AND r.scene_id=s.id AND r.vm_id=d.vm_id AND r.is_valid='Y' JOIN to_resource_type rt ON rt.id=r.resource_type_id AND rt.resource_type_code=? AND rt.is_valid='Y' JOIN to_vm host ON host.id=r.vm_id AND host.ip=d.ip AND host.is_valid='Y' JOIN ops_app_version v ON v.id=q.version_id AND v.app_id=q.app_id AND v.is_valid='Y' AND v.app_version_code=q.code_version JOIN ops_simulation_release_version sv ON sv.app_version_id=v.id AND sv.code_version=v.app_version_code WHERE p.object_type IN (?,?,?) AND b.id=? AND r.id=? AND host.id=? AND ((p.object_type=? AND b.creator_id=q.user_id) OR (p.object_type<>? AND t.published_at IS NOT NULL AND d.app_version_id=q.version_id)) AND FIND_IN_SET(?,b.description)>0 AND NOT EXISTS (SELECT 1 FROM ops_jdk21_product_release newer JOIN to_plan np ON np.object_id=newer.id AND np.object_type IN (?,?,?) JOIN to_build nb ON nb.plan_id=np.id WHERE newer.app_id=q.app_id AND nb.id>b.id AND (np.object_type=? OR FIND_IN_SET(CONCAT(r.id,'|25'),nb.description)>0))", new Object[]{TYPE, PLAN, RESTART, STOP, l, l2, l3, PLAN, PLAN, l2 + "|" + l4, PLAN, RESTART, STOP, PLAN});
        Jdk21TestDeployment.require(list.size() == 1, "\u6b64\u52a8\u4f5c\u4e0d\u5c5e\u4e8e\u76ee\u6807\u5b9e\u4f8b\u5f53\u524d\u7684 JDK 21 \u751f\u4ea7\u8ba1\u5212");
        Map map2 = (Map)list.get(0);
        if (!PLAN.equals(map2.get("plan_type"))) {
            map = Jdk21Product.publishedTarget(jdbcTemplate, Jdk21Product.number(map2, "deploy_id"));
            Jdk21TestDeployment.require(map != null && Jdk21Product.number(map2, "id").equals(Jdk21Product.number(map, "id")), "\u751f\u4ea7\u5b9e\u4f8b\u5df2\u53d1\u5e03\u7248\u672c\u53d1\u751f\u53d8\u5316\uff0c\u8bf7\u91cd\u65b0\u63d0\u4ea4\u542f\u505c");
        }
        map = Jdk21Product.nextStep(jdbcTemplate, l, Jdk21Simulation.string(map2, "steps"));
        Jdk21TestDeployment.require((l2 + "|" + l4).equals(map), "\u8bf7\u4ece\u751f\u4ea7\u8ba1\u5212\u7684\u7b2c\u4e00\u4e2a\u672a\u5b8c\u6210\u6b65\u9aa4\u7ee7\u7eed");
        return map2;
    }

    static String nextStep(JdbcTemplate jdbcTemplate, long l, String string) {
        return Jdk21Product.nextStep(string, jdbcTemplate.queryForList("SELECT scene_resource_id,action_type_id,status FROM to_action_run WHERE build_id=? ORDER BY id", new Object[]{l}));
    }

    static String nextStep(String string, List<Map<String, Object>> list) {
        HashMap<String, String> hashMap = new HashMap<String, String>();
        for (Map<String, Object> map : list) {
            hashMap.put(Jdk21Simulation.string(map, "scene_resource_id") + "|" + Jdk21Simulation.string(map, "action_type_id"), Jdk21Simulation.string(map, "status"));
        }
        for (String string2 : string.split(",JOIN,", -1)) {
            Jdk21TestDeployment.require(string2.matches("[1-9][0-9]*\\|[1-9][0-9]*"), "\u751f\u4ea7\u8ba1\u5212\u6b65\u9aa4\u65e0\u6548");
            String string3 = (String)hashMap.get(string2);
            if ("SUCCESS".equals(string3) || "SUCCESS_RERUN_PASS".equals(string3)) continue;
            return string2;
        }
        return null;
    }

    public static synchronized String retry(Long l, Long l2, Long l3, Long l4, boolean bl, OpsAppDeployFacade opsAppDeployFacade) {
        if (!GeneralJdk21.enabled() || l2 == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT b.creator_id,b.end_time,p.id AS plan_id,r.vm_id FROM to_build b JOIN to_plan p ON p.id=b.plan_id LEFT JOIN to_scene_resource r ON r.id=? WHERE b.id=? AND p.object_type IN (?,?,?)", new Object[]{l3, l2, PLAN, RESTART, STOP});
        if (list.isEmpty()) {
            return null;
        }
        try {
            Map map = (Map)list.get(0);
            Long l5 = Jdk21Product.number(map, "plan_id");
            Jdk21TestDeployment.require(l3 != null && l4 != null && (bl || l5.equals(l)), "\u751f\u4ea7\u91cd\u8bd5\u53c2\u6570\u65e0\u6548");
            Jdk21TestDeployment.require(map.get("end_time") != null, "\u8bf7\u7b49\u5f85\u5f53\u524d\u751f\u4ea7\u8fd0\u884c\u7ed3\u675f");
            Long l6 = Jdk21Product.currentUser();
            Jdk21TestDeployment.require(l6.equals(Jdk21Product.number(map, "creator_id")), "\u8bf7\u7531\u539f\u751f\u4ea7\u53d1\u5e03\u64cd\u4f5c\u4eba\u7ee7\u7eed\u6267\u884c");
            Map<String, Object> map2 = Jdk21Product.action(jdbcTemplate, l2, l3, Jdk21Product.number(map, "vm_id"), l4);
            Jdk21Product.permitted(opsAppDeployFacade, Jdk21Product.number(map2, "app_id"), Jdk21Product.number(map2, "deploy_id"));
            Jdk21Product.ensureIdle(jdbcTemplate, Jdk21Product.number(map2, "app_id"));
            BuildLogService buildLogService = (BuildLogService)SpringUtil.getBean(BuildLogService.class);
            Jdk21TestDeployment.require(!buildLogService.isPlanPending(l5) && !buildLogService.isResourceActionRunning(l3, l4), "\u751f\u4ea7\u64cd\u4f5c\u6b63\u5728\u8fd0\u884c");
            if (bl) {
                ((ResourceActionExecutor)SpringUtil.getBean(ResourceActionExecutor.class)).buildResource(l3, l4, l6, l2);
            } else {
                ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).resumePlan(l5, l6, l2, l3, l4);
            }
            return String.valueOf(l2);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return illegalArgumentException.getMessage();
        }
    }

    static void published(final JdbcTemplate jdbcTemplate, final Map<String, Object> map, final Long l) {
        new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute((TransactionCallback)new TransactionCallback<Void>(){

            public Void doInTransaction(TransactionStatus transactionStatus) {
                Long l3 = Jdk21Product.number(map, "id");
                Long l2 = Jdk21Product.number(map, "version_id");
                Jdk21TestDeployment.require(jdbcTemplate.queryForObject("SELECT id FROM ops_jdk21_product_release WHERE id=? FOR UPDATE", Long.class, new Object[]{l3}) != null, "\u751f\u4ea7\u53d1\u5e03\u8bb0\u5f55\u5df2\u53d8\u66f4");
                Jdk21TestDeployment.require(jdbcTemplate.update("UPDATE ops_app_deploy SET app_version_id=?,app_last_deploy_time=NOW() WHERE id=? AND app_id=? AND vm_id=? AND app_env='PRODUCT'", new Object[]{l2, Jdk21Product.number(map, "deploy_id"), Jdk21Product.number(map, "app_id"), l}) == 1, "\u751f\u4ea7\u5b9e\u4f8b\u7248\u672c\u8bb0\u5f55\u66f4\u65b0\u5931\u8d25");
                jdbcTemplate.update("UPDATE ops_jdk21_product_release_target SET published_at=COALESCE(published_at,NOW()) WHERE release_id=? AND deploy_id=?", new Object[]{l3, Jdk21Product.number(map, "deploy_id")});
                if ((Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_jdk21_product_release_target WHERE release_id=? AND published_at IS NULL", Integer.class, new Object[]{l3}) == 0) {
                    ((OpsAppVersionService)SpringUtil.getBean(OpsAppVersionService.class)).changeVersionStatus(l2, "product");
                }
                return null;
            }
        });
    }

    public static ResponseObject enrich(ResponseObject responseObject, Long l, String string) {
        if (!GeneralJdk21.enabled() || !"PRODUCT".equalsIgnoreCase(string) || responseObject == null || responseObject.getObj() == null || l == null) {
            return responseObject;
        }
        JSONObject jSONObject = (JSONObject)JSON.toJSON((Object)responseObject.getObj());
        JSONArray jSONArray = jSONObject.getJSONArray("deployList");
        if (jSONArray == null) {
            return responseObject;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        boolean bl = Jdk21Product.hasJdk21Archive(jdbcTemplate, l);
        OpsAppEntity opsAppEntity = bl ? GeneralJdk21.findApp(l) : null;
        for (int i = 0; i < jSONArray.size(); ++i) {
            Object object;
            Object object2;
            JSONObject jSONObject2 = jSONArray.getJSONObject(i);
            Long l2 = jSONObject2.getLong("deployId");
            if (bl && l2 != null && l2 > 0L) {
                if (opsAppEntity != null) {
                    Jdk21DeploymentLinks.attachProduct(jdbcTemplate, opsAppEntity, l2, jSONObject2);
                }
                if ((object2 = jSONObject2.getJSONArray("resourceLinks")) == null) {
                    object2 = new JSONArray();
                }
                object = new JSONObject();
                object.put("linkName", (Object)"JDK 21 \u53c2\u6570");
                object.put("linkUrl", (Object)("/theone-web/ops/jdk21/product/config?appId=" + l + "&deployId=" + l2));
                object2.add(object);
                jSONObject2.put("resourceLinks", object2);
            }
            if ((object2 = jdbcTemplate.queryForList("SELECT b.id,p.id AS plan_id,p.object_type AS plan_type,b.status,b.end_time,b.description,t.resource_id,CASE WHEN t.published_at IS NOT NULL AND d.app_version_id=q.version_id THEN d.app_version_id ELSE NULL END AS app_version_id,at.action_type AS last_action_type,CAST(EXISTS (SELECT 1 FROM ops_jdk21_product_release_target pt JOIN ops_jdk21_product_release pq ON pq.id=pt.release_id WHERE pt.deploy_id=d.id AND pq.version_id=d.app_version_id AND pt.published_at IS NOT NULL) AS UNSIGNED) AS managed FROM ops_jdk21_product_release_target t JOIN ops_jdk21_product_release q ON q.id=t.release_id JOIN ops_app_deploy d ON d.id=t.deploy_id AND d.app_id=q.app_id AND d.app_env='PRODUCT' JOIN to_scene_resource r ON r.id=t.resource_id AND r.is_valid='Y' AND r.vm_id=d.vm_id LEFT JOIN to_action_type at ON at.id=r.last_action_type_id JOIN to_plan p ON p.object_id=q.id AND p.object_type IN (?,?,?) JOIN to_build b ON b.plan_id=p.id WHERE q.app_id=? AND t.deploy_id=? AND FIND_IN_SET(CONCAT(t.resource_id,'|25'),b.description)>0 ORDER BY b.id DESC LIMIT 1", new Object[]{PLAN, RESTART, STOP, l, l2})).isEmpty()) {
                Jdk21EnvironmentStatus.applyLegacyOperationStep(jdbcTemplate, l, jSONObject2);
                continue;
            }
            object = (Map)object2.get(0);
            JSONObject jSONObject3 = Jdk21Simulation.cardStatus((Map<String, Object>)object, jdbcTemplate.queryForList("SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id", new Object[]{object.get("id"), object.get("resource_id")}));
            jSONObject3.put("managed", (Object)(((Number)object.get("managed")).intValue() != 0 ? 1 : 0));
            jSONObject2.put("productionRelease", (Object)jSONObject3);
            for (String string2 : new String[]{"status", "actionType", "deployStep"}) {
                jSONObject2.put(string2, (Object)jSONObject3.getString(string2));
            }
            if (!jSONObject3.containsKey((Object)"httpStatus")) continue;
            jSONObject2.put("appHttpStatus", (Object)jSONObject3.getInteger("httpStatus"));
        }
        responseObject.setObj((Object)jSONObject);
        return responseObject;
    }

    static Long number(Map<String, Object> map, String string) {
        Object object = map.get(string);
        Jdk21TestDeployment.require(object instanceof Number && ((Number)object).longValue() > 0L, "\u751f\u4ea7\u53d1\u5e03\u7ed1\u5b9a\u65e0\u6548");
        return ((Number)object).longValue();
    }

    private static Long currentUser() {
        if (!SecurityUtils.getSubject().isAuthenticated()) {
            throw new ReauthenticationRequired();
        }
        Jdk21TestDeployment.require(RequestContextHolder.getRequestAttributes() != null, "\u65e0\u6cd5\u786e\u8ba4\u5f53\u524d\u751f\u4ea7\u53d1\u5e03\u64cd\u4f5c\u4eba");
        Long l = UserUtil.getCurrentRequestUserId();
        Jdk21TestDeployment.require(l != null && l > 0L, "\u65e0\u6cd5\u786e\u8ba4\u5f53\u524d\u751f\u4ea7\u53d1\u5e03\u64cd\u4f5c\u4eba");
        return l;
    }

    private static void permitted(OpsAppDeployFacade opsAppDeployFacade, Long l, Long l2) {
        OpsAppDeployEntity opsAppDeployEntity = (OpsAppDeployEntity)((OpsAppDeployService)SpringUtil.getBean(OpsAppDeployService.class)).findOne((Serializable)l2);
        Jdk21TestDeployment.require(opsAppDeployEntity != null && l.equals(opsAppDeployEntity.getAppId()) && "PRODUCT".equals(opsAppDeployEntity.getAppEnv()) && opsAppDeployFacade.isPermitted(opsAppDeployEntity, Boolean.TRUE), "\u65e0\u751f\u4ea7\u5b9e\u4f8b\u90e8\u7f72\u6743\u9650");
    }

    private static String detail(Long l, Long l2) {
        return "/theone-web/build/" + l + "/" + l2 + "/planRunDetail";
    }

    private static ResponseObject reply(ResponseObject.RESPONSE_CODE rESPONSE_CODE, String string, JSONObject jSONObject) {
        ResponseObject responseObject = new ResponseObject();
        responseObject.setCode(rESPONSE_CODE.getValue());
        responseObject.setMassage(string);
        if (jSONObject != null) {
            responseObject.setObj((Object)jSONObject);
        }
        return responseObject;
    }

    private static final class ReauthenticationRequired
    extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ReauthenticationRequired() {
            super("\u751f\u4ea7\u53d1\u5e03\u9700\u8981\u91cd\u65b0\u767b\u5f55 TheOne\uff0c\u8bf7\u767b\u5f55\u540e\u91cd\u65b0\u63d0\u4ea4");
        }
    }
}
