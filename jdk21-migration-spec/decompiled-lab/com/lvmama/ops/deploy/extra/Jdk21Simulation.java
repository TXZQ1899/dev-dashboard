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
import com.lvmama.ops.deploy.extra.Jdk21TestAction;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.deploy.extra.OpsAppDeployFacade;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.theone.build.constant.BuildStatus;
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
import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionCallbackWithoutResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public final class Jdk21Simulation {
    static final String TYPE = "jdk21-managed-jar-simulation";
    static final String PLAN = "jdk21_sim_deploy";
    static final String RESTART = "jdk21_sim_restart";
    static final String STOP = "jdk21_sim_stop";
    static final String ENV = "SIMULATION";
    private static final String PACKAGE_SERVER = "10.179.2.153";
    private static final String JENKINS_SERVER = "10.58.9.227";
    static final String RESOURCE = "JDK21-SIM-deploy-";
    private static final String WAR_ERROR = "\u6682\u4e0d\u652f\u6301 JDK21+War \u7ec4\u5408\u7684\u6784\u5efa";

    private Jdk21Simulation() {
    }

    public static synchronized String save(OpsAppEntity opsAppEntity, OpsAppDeployFacade opsAppDeployFacade) {
        String string = Jdk21Simulation.parameter("simulationDeployId");
        if (!GeneralJdk21.enabled() || string == null) {
            return null;
        }
        try {
            final Long l = Jdk21Simulation.id(string);
            final Long l2 = Jdk21Simulation.id(String.valueOf(opsAppEntity.getId()));
            Jdk21Simulation.deployment(l2, l, "\u65e0\u4eff\u771f\u5b9e\u4f8b\u4fdd\u5b58\u6743\u9650", opsAppDeployFacade);
            final JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
            final String string2 = Jdk21Simulation.lower(opsAppEntity.getAppType());
            final String string3 = GeneralJdk21.selected(opsAppEntity.getJdkVersion()) ? "JDK21" : GeneralJdk21.value(opsAppEntity.getJdkVersion(), "").toUpperCase(Locale.ROOT);
            Jdk21TestDeployment.require(string2.matches("app|war|war8|h5|node|node_backend|go"), "\u4eff\u771f\u5e94\u7528\u7c7b\u578b\u65e0\u6548");
            Jdk21TestDeployment.require(string3.matches("JDK16|JDK17|JDK18|JDK21"), "\u4eff\u771f JDK \u7248\u672c\u65e0\u6548");
            final String string4 = Jdk21Simulation.bounded(opsAppEntity.getDefaultContrVersionUrlMaster(), 512, "\u4ed3\u5e93\u5730\u5740\u8fc7\u957f");
            final String string5 = Jdk21Simulation.lower(opsAppEntity.getDefaultContrVersionType());
            Jdk21TestDeployment.require(string5.matches("git|svn"), "\u4eff\u771f\u4ed3\u5e93\u7c7b\u578b\u65e0\u6548");
            final String string6 = Jdk21Simulation.bounded(opsAppEntity.getRootPom(), 340, "POM \u8def\u5f84\u8fc7\u957f");
            final String string7 = Jdk21Simulation.bounded(opsAppEntity.getGoalOptions(), 512, "\u6784\u5efa\u53c2\u6570\u8fc7\u957f");
            final Long l3 = Jdk21Simulation.user();
            new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute((TransactionCallback)new TransactionCallbackWithoutResult(){

                protected void doInTransactionWithoutResult(TransactionStatus transactionStatus) {
                    List list = jdbcTemplate.queryForList("SELECT vm_id,ip FROM ops_app_deploy WHERE id=? AND app_id=? AND app_env='SIMULATION' FOR UPDATE", new Object[]{l, l2});
                    Jdk21TestDeployment.require(list.size() == 1, "\u4eff\u771f\u5b9e\u4f8b\u4e0d\u5b58\u5728");
                    Jdk21Simulation.requireIdle(jdbcTemplate, l);
                    Map map = Jdk21Simulation.config(jdbcTemplate, l2, l);
                    jdbcTemplate.update("INSERT INTO ops_simulation_instance_config (deploy_id,app_id,app_type,jdk_version,vcs,repository,pom,goals,updated_by) VALUES (?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE app_type=VALUES(app_type),jdk_version=VALUES(jdk_version),vcs=VALUES(vcs),repository=VALUES(repository),pom=VALUES(pom),goals=VALUES(goals),updated_by=VALUES(updated_by)", new Object[]{l, l2, string2, string3, string5, string4, string6, string7, l3});
                    if ("app".equals(string2) && "JDK21".equals(string3)) {
                        String string;
                        Map map2 = (Map)list.get(0);
                        Number number = (Number)map2.get("vm_id");
                        Long l4 = Jdk21Simulation.requireHost(jdbcTemplate, number == null ? null : Long.valueOf(number.longValue()), (String)map2.get("ip"));
                        Long l22 = Jdk21ResourceProperties.scene(jdbcTemplate, Jdk21Simulation.ENV);
                        Long l32 = Jdk21Simulation.resource(jdbcTemplate, l22, Jdk21ResourceProperties.type(jdbcTemplate, Jdk21Simulation.TYPE), l, l4, l3);
                        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l2);
                        Jdk21TestDeployment.require(opsAppEntity != null, "\u672a\u627e\u5230\u4eff\u771f\u5b9e\u4f8b\u6240\u5c5e\u5e94\u7528");
                        String string22 = string = map == null ? opsAppEntity.getJdkVersion() : Jdk21Simulation.string(map, "jdk_version");
                        if (Jdk21ResourceProperties.legacy18(string)) {
                            Jdk21ResourceProperties.inherit(jdbcTemplate, l32, l22, l, l4, l2, opsAppEntity.getAppName(), true, l3);
                        }
                    }
                }
            });
            return Jdk21Simulation.ok("\u4eff\u771f\u5b9e\u4f8b\u5df2\u4fdd\u5b58", null);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Simulation.failure(illegalArgumentException.getMessage());
        }
    }

    public static synchronized String submit(Long l, Long l2, String string, OpsAppDeployFacade opsAppDeployFacade) {
        if (!GeneralJdk21.enabled()) {
            return null;
        }
        try {
            String string2;
            if (l2 == null || l == null) {
                return null;
            }
            JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
            Map<String, Object> map = Jdk21Simulation.config(jdbcTemplate, l2, l);
            OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l2);
            if (opsAppEntity == null) {
                return null;
            }
            String string3 = string2 = map == null ? opsAppEntity.getJdkVersion() : Jdk21Simulation.string(map, "jdk_version");
            if (!GeneralJdk21.selected(string2)) {
                if (map != null) {
                    Jdk21Simulation.deployment(l2, l, "\u65e0\u4eff\u771f\u5b9e\u4f8b\u90e8\u7f72\u6743\u9650", opsAppDeployFacade);
                    Jdk21TestDeployment.require(Jdk21Simulation.idleLegacyConfig(map, opsAppEntity), "\u65e7\u7248\u4eff\u771f\u90e8\u7f72\u8981\u6c42\u5e94\u7528\u7c7b\u578b\u3001JDK \u548c\u6784\u5efa\u914d\u7f6e\u4e0e\u5e94\u7528\u9ed8\u8ba4\u914d\u7f6e\u4e00\u81f4");
                    Jdk21TestDeployment.require(!Jdk21Simulation.hasPriorManagedRun(jdbcTemplate, l), "\u6b64\u4eff\u771f\u5b9e\u4f8b\u5df2\u6709 JDK 21 \u53d1\u5e03\u8bb0\u5f55\uff0c\u8bf7\u5148\u5b8c\u6210\u65e7\u7248\u8fd0\u884c\u73af\u5883\u5207\u6362");
                }
                return null;
            }
            OpsAppDeployEntity opsAppDeployEntity = Jdk21Simulation.deployment(l2, l, "\u65e0\u4eff\u771f\u5b9e\u4f8b\u90e8\u7f72\u6743\u9650", opsAppDeployFacade);
            Long l3 = Jdk21Simulation.user();
            Jdk21Simulation.requireIdle(jdbcTemplate, l);
            String string4 = Jdk21Simulation.lower(map == null ? opsAppEntity.getAppType() : Jdk21Simulation.string(map, "app_type"));
            Jdk21TestDeployment.require(!"war".equals(string4) && !"war8".equals(string4), WAR_ERROR);
            Jdk21TestDeployment.require("app".equals(string4), "JDK 21 \u4eff\u771f\u90e8\u7f72\u9700\u8981 app\uff08JAR\uff09\u7c7b\u578b");
            String string5 = Jdk21Simulation.lower(map == null ? opsAppEntity.getDefaultContrVersionType() : Jdk21Simulation.string(map, "vcs"));
            Jdk21TestDeployment.require("git".equals(string5), "JDK 21 \u4eff\u771f\u90e8\u7f72\u9700\u8981 Git \u4ed3\u5e93");
            String string6 = Jdk21Simulation.bounded(string, 220, "\u5206\u652f\u6216\u6807\u7b7e\u540d\u79f0\u8fc7\u957f");
            Jdk21TestDeployment.require(string6.matches("(?:refs/(?:heads|tags)/)?[A-Za-z0-9][A-Za-z0-9._/-]*") && !string6.contains("..") && !string6.contains("//") && !string6.endsWith("/") && !string6.endsWith(".") && !string6.endsWith(".lock") && !"HEAD".equals(string6), "\u8bf7\u8f93\u5165\u6709\u6548\u7684 Git \u5206\u652f\u6216\u6807\u7b7e");
            String string7 = map == null ? opsAppEntity.getDefaultContrVersionUrlMaster() : Jdk21Simulation.string(map, "repository");
            String string8 = map == null ? opsAppEntity.getRootPom() : Jdk21Simulation.string(map, "pom");
            JSONObject jSONObject = GeneralJdk21.deploymentCheck(string7, string6, string8, l2);
            String string9 = jSONObject == null ? "" : jSONObject.getString("result");
            Jdk21TestDeployment.require(!"PACKAGING_MISMATCH".equals(string9), "\u6240\u9009\u5206\u652f\u7684 POM \u4e0e app\uff08JAR\uff09\u7c7b\u578b\u4e0d\u5339\u914d");
            Jdk21TestDeployment.require(!"PACKAGING_UNCONFIRMED".equals(string9), "\u65e0\u6cd5\u786e\u8ba4\u6240\u9009\u5206\u652f\u7684 POM \u662f\u5426\u4e3a JAR");
            Jdk21TestDeployment.require(GeneralJdk21.validationError(jSONObject) == null, GeneralJdk21.validationError(jSONObject));
            Jdk21TestAction.requireArtifactMapping(jSONObject);
            Long l4 = Jdk21Simulation.requireHost(jdbcTemplate, opsAppDeployEntity.getVmId(), opsAppDeployEntity.getIp());
            Long l5 = Jdk21Simulation.unique(jdbcTemplate, "SELECT id FROM to_scene WHERE scene_type='SIMULATION' AND is_valid='Y'", "\u65e0\u6cd5\u552f\u4e00\u786e\u8ba4\u4eff\u771f\u573a\u666f", new Object[0]);
            Long l6 = Jdk21Simulation.unique(jdbcTemplate, "SELECT t.id FROM to_resource_type t JOIN to_resource_action a ON a.resource_type_id=t.id WHERE t.resource_type_code=? AND t.is_valid='Y' AND a.is_valid='Y' AND a.action_type_id IN (1,8,19,5,20,11,18,25,4,3,24) GROUP BY t.id HAVING COUNT(*)=11 AND COUNT(DISTINCT a.action_type_id)=11", "JDK 21 \u4eff\u771f\u6a21\u677f\u5c1a\u672a\u542f\u7528", TYPE);
            Long l7 = Jdk21Simulation.resource(jdbcTemplate, l5, l6, l, l4, l3);
            boolean bl = Jdk21Simulation.installed(jdbcTemplate, l, l7);
            Long l8 = Jdk21Simulation.record(jdbcTemplate, l, l2, l7, string7, string8, jSONObject);
            ToPlan toPlan = new ToPlan();
            toPlan.setSceneId(l5);
            toPlan.setObjectType(PLAN);
            toPlan.setObjectId(l8);
            String string10 = bl ? "\u91cd\u590d\u90e8\u7f72" : "\u9996\u6b21\u90e8\u7f72";
            toPlan.setPlanName("JDK 21 \u4eff\u771f " + opsAppEntity.getAppName() + " (" + l + ") " + string10);
            toPlan.setPlanContent(Jdk21Simulation.planSteps(l7, bl));
            toPlan = ((ToPlanService)SpringUtil.getBean(ToPlanService.class)).save(toPlan);
            Long l9 = ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).buildPlan((Long)toPlan.getId(), l3);
            Jdk21TestDeployment.require(l9 != null && l9 > 0L, "TheOne \u672a\u80fd\u521b\u5efa\u4eff\u771f\u90e8\u7f72\u8bb0\u5f55");
            JSONObject jSONObject2 = new JSONObject();
            jSONObject2.put("buildId", (Object)l9);
            jSONObject2.put("detailUrl", (Object)Jdk21Simulation.detail((Long)toPlan.getId(), l9));
            return Jdk21Simulation.ok("\u5df2\u63d0\u4ea4 JDK 21 \u4eff\u771f" + string10 + "\uff0c\u8fd0\u884c\u7f16\u53f7 " + l9, jSONObject2);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Simulation.failure(illegalArgumentException.getMessage());
        }
    }

    public static synchronized ResponseObject lifecycle(OpsAppDeployFacade opsAppDeployFacade, Long l, boolean bl) {
        if (!GeneralJdk21.enabled() || l == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT app_id,app_version_id FROM ops_app_deploy WHERE id=? AND app_env='SIMULATION'", new Object[]{l});
        if (list.isEmpty()) {
            return null;
        }
        Map map = (Map)list.get(0);
        Long l2 = ((Number)map.get("app_id")).longValue();
        List list2 = jdbcTemplate.queryForList("SELECT q.id,r.id AS resource_id,r.scene_id,r.vm_id FROM ops_simulation_release_request q JOIN ops_app_deploy d ON d.id=q.deploy_id AND d.app_id=q.app_id JOIN ops_simulation_release_version v ON v.request_id=q.id AND v.app_version_id=d.app_version_id JOIN to_scene_resource r ON r.id=q.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' JOIN to_vm h ON h.id=r.vm_id AND h.ip=d.ip AND h.is_valid='Y' WHERE q.deploy_id=? AND q.app_id=?", new Object[]{TYPE, l, l2});
        Map<String, Object> map2 = Jdk21Simulation.config(jdbcTemplate, l2, l);
        if (!(!list2.isEmpty() || map2 != null && GeneralJdk21.selected(Jdk21Simulation.string(map2, "jdk_version")) && "app".equalsIgnoreCase(Jdk21Simulation.string(map2, "app_type")))) {
            return null;
        }
        try {
            Jdk21Simulation.deployment(l2, l, "\u65e0\u4eff\u771f\u5b9e\u4f8b\u542f\u505c\u6743\u9650", opsAppDeployFacade);
            Long l3 = Jdk21Simulation.user();
            Jdk21Simulation.requireIdle(jdbcTemplate, l);
            Jdk21TestDeployment.require(list2.size() == 1, "\u6b64\u5b9e\u4f8b\u5c1a\u65e0\u53ef\u542f\u505c\u7684 JDK 21 \u4eff\u771f\u7248\u672c\uff0c\u8bf7\u5148\u5b8c\u6210\u90e8\u7f72");
            Map map3 = (Map)list2.get(0);
            Long l4 = ((Number)map3.get("resource_id")).longValue();
            ToPlan toPlan = new ToPlan();
            toPlan.setSceneId(Long.valueOf(((Number)map3.get("scene_id")).longValue()));
            toPlan.setObjectType(bl ? RESTART : STOP);
            toPlan.setObjectId(Long.valueOf(((Number)map3.get("id")).longValue()));
            String string = bl ? "\u91cd\u542f" : "\u505c\u6b62";
            toPlan.setPlanName("JDK 21 \u4eff\u771f" + string + " (" + l + ")");
            toPlan.setPlanContent(Jdk21Simulation.lifecycleSteps(l4, bl));
            toPlan = ((ToPlanService)SpringUtil.getBean(ToPlanService.class)).save(toPlan);
            Long l5 = ((PlanExecutor)SpringUtil.getBean(PlanExecutor.class)).buildPlan((Long)toPlan.getId(), l3);
            Jdk21TestDeployment.require(l5 != null && l5 > 0L, "TheOne \u672a\u80fd\u521b\u5efa\u4eff\u771f" + string + "\u8bb0\u5f55");
            JSONObject jSONObject = new JSONObject();
            jSONObject.put("buildId", (Object)l5);
            jSONObject.put("detailUrl", (Object)Jdk21Simulation.detail((Long)toPlan.getId(), l5));
            return Jdk21Simulation.result(ResponseObject.RESPONSE_CODE.SUCESS200, "\u5df2\u63d0\u4ea4 JDK 21 \u4eff\u771f" + string, jSONObject);
        }
        catch (IllegalArgumentException illegalArgumentException) {
            return Jdk21Simulation.result(ResponseObject.RESPONSE_CODE.FAIL, illegalArgumentException.getMessage(), null);
        }
    }

    static String lifecycleSteps(long l, boolean bl) {
        String string = l + "|25,JOIN," + l + "|4";
        return bl ? string + ",JOIN," + l + "|3,JOIN," + l + "|24" : string;
    }

    static Map<String, Object> action(JdbcTemplate jdbcTemplate, long l, long l2, Long l3, long l4) {
        List list = jdbcTemplate.queryForList("SELECT q.*,p.object_type AS plan_type,b.creator_id AS user_id,b.description AS steps FROM to_build b JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id AND p.object_type IN (?,?,?) JOIN to_scene s ON s.id=p.scene_id AND s.scene_type='SIMULATION' AND s.is_valid='Y' JOIN ops_simulation_release_request q ON q.id=p.object_id JOIN ops_app_deploy d ON d.id=q.deploy_id AND d.app_id=q.app_id AND d.app_env='SIMULATION' JOIN to_scene_resource r ON r.id=q.resource_id AND r.scene_id=p.scene_id AND r.vm_id=d.vm_id AND r.is_valid='Y' JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' JOIN to_vm v ON v.id=r.vm_id AND v.ip=d.ip AND v.is_valid='Y' WHERE b.id=? AND r.id=? AND v.id=? AND FIND_IN_SET(?,b.description)>0 AND (p.object_type=? OR EXISTS (SELECT 1 FROM ops_simulation_release_version rv WHERE rv.request_id=q.id AND rv.app_version_id=d.app_version_id)) AND NOT EXISTS (SELECT 1 FROM ops_simulation_release_request newer JOIN to_plan np ON np.object_id=newer.id JOIN to_build nb ON nb.plan_id=np.id WHERE np.object_type IN (?,?,?) AND newer.deploy_id=q.deploy_id AND nb.id>b.id)", new Object[]{PLAN, RESTART, STOP, TYPE, l, l2, l3, l2 + "|" + l4, PLAN, PLAN, RESTART, STOP});
        if (list.size() != 1) {
            return null;
        }
        Map map = (Map)list.get(0);
        if (!PLAN.equals(map.get("plan_type"))) {
            Long l5 = Jdk21Simulation.lifecycleNext(jdbcTemplate, l, l2, map);
            Jdk21TestDeployment.require(Long.valueOf(l4).equals(l5), "\u8bf7\u4ece\u4eff\u771f\u542f\u505c\u7684\u9996\u4e2a\u672a\u5b8c\u6210\u6b65\u9aa4\u7ee7\u7eed");
        }
        return map;
    }

    private static Long lifecycleNext(JdbcTemplate jdbcTemplate, long l, long l2, Map<String, Object> map) {
        String string = Jdk21Simulation.string(map, "steps");
        Jdk21TestDeployment.require(Jdk21Simulation.lifecycleSteps(l2, RESTART.equals(map.get("plan_type"))).equals(string), "\u4eff\u771f\u542f\u505c\u6b65\u9aa4\u65e0\u6548");
        return Jdk21Simulation.firstIncompleteStep(Jdk21Simulation.actionIds(string, l2), Jdk21Simulation.latestStatuses(jdbcTemplate.queryForList("SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id", new Object[]{l, l2})));
    }

    static String planSteps(long l, boolean bl) {
        if (!bl) {
            return Jdk21TestDeployment.planSteps(l, false, PLAN);
        }
        long[] lArray = new long[]{20L, 11L, 18L, 25L, 4L, 3L, 24L};
        StringBuilder stringBuilder = new StringBuilder();
        for (long l2 : lArray) {
            if (stringBuilder.length() > 0) {
                stringBuilder.append(",JOIN,");
            }
            stringBuilder.append(l).append('|').append(l2);
        }
        return stringBuilder.toString();
    }

    static ToVm artifactRepository(JdbcTemplate jdbcTemplate) {
        return Jdk21Simulation.publishHost(jdbcTemplate, PACKAGE_SERVER);
    }

    static ToVm tagHost(JdbcTemplate jdbcTemplate) {
        return Jdk21Simulation.publishHost(jdbcTemplate, JENKINS_SERVER);
    }

    private static ToVm publishHost(JdbcTemplate jdbcTemplate, String string) {
        Long l = Jdk21Simulation.unique(jdbcTemplate, "SELECT id FROM to_vm WHERE ip=? AND is_valid='Y'", "\u65e0\u6cd5\u552f\u4e00\u786e\u8ba4\u53d1\u5e03\u670d\u52a1\u5668 " + string, string);
        ToVm toVm = (ToVm)((VMService)SpringUtil.getBean(VMService.class)).findOne((Serializable)l);
        Jdk21TestDeployment.require(toVm != null && string.equals(toVm.getIp()), "\u53d1\u5e03\u670d\u52a1\u5668\u7ed1\u5b9a\u5df2\u53d8\u66f4");
        return toVm;
    }

    static String releaseOperator(JdbcTemplate jdbcTemplate, Map<String, Object> map) {
        List list = jdbcTemplate.queryForList("SELECT username FROM sys_user WHERE id=?", String.class, new Object[]{map.get("user_id")});
        Jdk21TestDeployment.require(list.size() == 1 && list.get(0) != null && ((String)list.get(0)).matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}"), "\u65e0\u6cd5\u786e\u8ba4\u53ef\u7528\u4e8e\u65e7\u7248\u53d1\u5e03\u7f16\u53f7\u7684\u64cd\u4f5c\u4eba");
        return (String)list.get(0);
    }

    static String legacyCodeVersion(String string, Long l, String string2, String string3, String string4) {
        Jdk21TestDeployment.require(string2 != null && string2.matches("[0-9]{14}") && l != null && l > 0L && string3 != null && string3.matches("refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}") && string4 != null && string4.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}"), "\u4eff\u771f\u7248\u672c\u4fe1\u606f\u65e0\u6548");
        String string5 = string3.substring(string3.indexOf(47, 5) + 1).replace('/', '_');
        String string6 = string2.substring(0, 8) + "-" + string2.substring(8) + "-" + l + "-" + string5 + "-" + string4;
        Jdk21TestDeployment.require(string.length() + string6.length() + "_zoom".length() <= 255, "\u4eff\u771f\u7248\u672c\u7f16\u53f7\u8d85\u8fc7\u5236\u54c1\u5e93\u76ee\u5f55\u957f\u5ea6\u9650\u5236");
        return string6;
    }

    static Long registerVersion(final JdbcTemplate jdbcTemplate, Map<String, Object> map, final String string, final String string2) {
        final Long l = ((Number)map.get("id")).longValue();
        final Long l2 = ((Number)map.get("app_id")).longValue();
        TransactionTemplate transactionTemplate = new TransactionTemplate((PlatformTransactionManager)new DataSourceTransactionManager(jdbcTemplate.getDataSource()));
        return (Long)transactionTemplate.execute((TransactionCallback)new TransactionCallback<Long>(){

            public Long doInTransaction(TransactionStatus transactionStatus) {
                Jdk21Simulation.unique(jdbcTemplate, "SELECT id FROM ops_simulation_release_request WHERE id=? AND app_id=? FOR UPDATE", "\u5f53\u524d\u4eff\u771f\u53d1\u5e03\u8bf7\u6c42\u5df2\u53d8\u66f4", new Object[]{l, l2});
                List list = jdbcTemplate.queryForList("SELECT r.code_version,r.app_version_id,v.app_id,v.app_version_code FROM ops_simulation_release_version r JOIN ops_app_version v ON v.id=r.app_version_id WHERE r.request_id=?", new Object[]{l});
                if (!list.isEmpty()) {
                    Map map = (Map)list.get(0);
                    Jdk21TestDeployment.require(string.equals(map.get("code_version")) && string.equals(map.get("app_version_code")) && l2.equals(((Number)map.get("app_id")).longValue()), "\u5df2\u767b\u8bb0\u7684\u4eff\u771f\u7248\u672c\u4fe1\u606f\u4e0d\u4e00\u81f4");
                    return ((Number)map.get("app_version_id")).longValue();
                }
                Jdk21TestDeployment.require(jdbcTemplate.queryForList("SELECT id FROM ops_app_version WHERE app_id=? AND app_version_code=?", Long.class, new Object[]{l2, string}).isEmpty(), "\u65e7\u7248\u672c\u76ee\u5f55\u7f16\u53f7\u5df2\u88ab\u5176\u5b83\u53d1\u5e03\u5360\u7528");
                GeneratedKeyHolder generatedKeyHolder = new GeneratedKeyHolder();
                jdbcTemplate.update(new PreparedStatementCreator(){

                    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                        PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_app_version (app_id,publish_code,app_version_code,compile_status,create_time,create_by,update_time,update_by,is_valid,is_online,is_simulation) VALUES (?,'simclick',?,'N',NOW(),?,NOW(),?,'Y',NULL,1)", 1);
                        preparedStatement.setLong(1, l2);
                        preparedStatement.setString(2, string);
                        preparedStatement.setString(3, string2);
                        preparedStatement.setString(4, string2);
                        return preparedStatement;
                    }
                }, (KeyHolder)generatedKeyHolder);
                Jdk21TestDeployment.require(generatedKeyHolder.getKey() != null, "\u65e0\u6cd5\u767b\u8bb0\u4eff\u771f\u5236\u54c1\u7248\u672c");
                Long l3 = generatedKeyHolder.getKey().longValue();
                jdbcTemplate.update("INSERT INTO ops_simulation_release_version (request_id,app_version_id,code_version) VALUES (?,?,?)", new Object[]{l, l3, string});
                return l3;
            }
        });
    }

    static Long versionId(JdbcTemplate jdbcTemplate, Map<String, Object> map, String string) {
        return Jdk21Simulation.unique(jdbcTemplate, "SELECT r.app_version_id FROM ops_simulation_release_version r JOIN ops_app_version v ON v.id=r.app_version_id AND v.app_version_code=r.code_version WHERE r.request_id=? AND r.code_version=? AND v.app_id=? AND v.is_valid='Y' AND v.is_simulation=1", "\u7f3a\u5c11\u672c\u6b21 Deploy \u767b\u8bb0\u7684\u4eff\u771f\u5236\u54c1\u7248\u672c", map.get("id"), string, map.get("app_id"));
    }

    static boolean isRun(Long l, Long l2, Long l3) {
        return !Jdk21TestDeployment.db().queryForList("SELECT b.id FROM to_build b JOIN to_plan p ON p.id=b.plan_id JOIN ops_simulation_release_request q ON q.id=p.object_id WHERE b.id=? AND p.object_type IN (?,?,?) AND q.resource_id=? AND FIND_IN_SET(?,b.description)>0", Long.class, new Object[]{l, PLAN, RESTART, STOP, l2, l2 + "|" + l3}).isEmpty();
    }

    public static String actionLogPath(Long l, Long l2, Long l3) {
        if (!GeneralJdk21.enabled() || l == null || l2 == null || l3 == null || !Jdk21Simulation.isRun(l, l2, l3)) {
            return null;
        }
        return "/opt/devops-jdk21-lab/phase-four/build-logs/" + l + "/" + l2 + "/" + l3;
    }

    public static synchronized String retry(Long l, Long l2, Long l3, Long l4, boolean bl, OpsAppDeployFacade opsAppDeployFacade) {
        if (!GeneralJdk21.enabled() || l2 == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        List list = jdbcTemplate.queryForList("SELECT q.app_id,q.deploy_id,r.vm_id,p.id AS plan_id,p.object_type AS plan_type,b.creator_id,b.end_time,b.status,b.description AS steps,p.plan_content FROM to_build b JOIN to_plan p ON p.id=b.plan_id JOIN ops_simulation_release_request q ON q.id=p.object_id JOIN to_scene_resource r ON r.id=q.resource_id WHERE b.id=? AND p.object_type IN (?,?,?)", new Object[]{l2, PLAN, RESTART, STOP});
        if (list.isEmpty()) {
            return null;
        }
        try {
            Object object;
            Map map = (Map)list.get(0);
            Long l5 = ((Number)map.get("plan_id")).longValue();
            Jdk21TestDeployment.require(l3 != null && l4 != null && (bl || l5.equals(l)), "\u4eff\u771f\u91cd\u8bd5\u53c2\u6570\u4e0e\u8ba1\u5212\u4e0d\u4e00\u81f4");
            Jdk21TestDeployment.require(map.get("end_time") != null, "\u8bf7\u7b49\u5f85\u5f53\u524d\u4eff\u771f\u8fd0\u884c\u7ed3\u675f");
            Long l6 = Jdk21Simulation.user();
            Jdk21TestDeployment.require(l6.equals(((Number)map.get("creator_id")).longValue()), "\u8bf7\u7531\u539f\u53d1\u5e03\u64cd\u4f5c\u4eba\u91cd\u8bd5\u4eff\u771f\u8ba1\u5212");
            Long l7 = ((Number)map.get("deploy_id")).longValue();
            Jdk21Simulation.deployment(((Number)map.get("app_id")).longValue(), l7, "\u65e0\u4eff\u771f\u5b9e\u4f8b\u90e8\u7f72\u6743\u9650", opsAppDeployFacade);
            Jdk21Simulation.requireIdle(jdbcTemplate, l7);
            Jdk21TestDeployment.require(Jdk21Simulation.action(jdbcTemplate, l2, l3, ((Number)map.get("vm_id")).longValue(), l4) != null, "\u4eff\u771f\u91cd\u8bd5\u6b65\u9aa4\u3001\u76ee\u6807\u6216\u8fd0\u884c\u5df2\u53d8\u66f4");
            if (PLAN.equals(map.get("plan_type")) && "SUCCESS".equals(map.get("status"))) {
                object = Jdk21Simulation.string(map, "steps");
                Jdk21TestDeployment.require(((String)object).equals(map.get("plan_content")), "\u4eff\u771f\u91cd\u8bd5\u6b65\u9aa4\u4e0e\u539f\u8ba1\u5212\u4e0d\u4e00\u81f4");
                Long l8 = Jdk21Simulation.firstIncompleteStep((String)object, l3, jdbcTemplate.queryForList("SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id", new Object[]{l2, l3}));
                Jdk21TestDeployment.require(l8 != null, "\u4eff\u771f\u53d1\u5e03\u7684\u5168\u90e8\u6b65\u9aa4\u5df2\u5b8c\u6210");
                if (!l4.equals(l8)) {
                    String string = (String)jdbcTemplate.queryForObject("SELECT action_type FROM to_action_type WHERE id=?", String.class, new Object[]{l8});
                    return "\u8bf7\u4ece\u672a\u5b8c\u6210\u7684\u6b65\u9aa4 " + string + " \u7ee7\u7eed\u6267\u884c";
                }
            }
            Jdk21TestDeployment.require(!(object = (BuildLogService)SpringUtil.getBean(BuildLogService.class)).isPlanPending(l5) && !object.isResourceActionRunning(l3, l4), "\u6b64\u4eff\u771f\u64cd\u4f5c\u6b63\u5728\u6267\u884c");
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

    static Long firstIncompleteStep(String string, Long l, List<Map<String, Object>> list) {
        Jdk21TestDeployment.require(Jdk21Simulation.planSteps(l, false).equals(string) || Jdk21Simulation.planSteps(l, true).equals(string), "\u4eff\u771f\u539f\u8ba1\u5212\u4e2d\u7684\u6b65\u9aa4\u65e0\u6cd5\u8bc6\u522b");
        return Jdk21Simulation.firstIncompleteStep(Jdk21Simulation.actionIds(string, l), Jdk21Simulation.latestStatuses(list));
    }

    private static List<Long> actionIds(String string, Long l) {
        ArrayList<Long> arrayList = new ArrayList<Long>();
        String string2 = l + "|";
        for (String string3 : string.split(",")) {
            if (!string3.startsWith(string2) || !string3.substring(string2.length()).matches("[0-9]{1,18}")) continue;
            arrayList.add(Long.valueOf(string3.substring(string2.length())));
        }
        return arrayList;
    }

    private static Map<Long, String> latestStatuses(List<Map<String, Object>> list) {
        HashMap<Long, String> hashMap = new HashMap<Long, String>();
        for (Map<String, Object> map : list) {
            hashMap.put(((Number)map.get("action_type_id")).longValue(), Jdk21Simulation.string(map, "status"));
        }
        return hashMap;
    }

    private static Long firstIncompleteStep(List<Long> list, Map<Long, String> map) {
        for (Long l : list) {
            if (Jdk21Simulation.successful(map.get(l))) continue;
            return l;
        }
        return null;
    }

    private static boolean successful(String string) {
        return "SUCCESS".equals(string) || "SUCCESS_RERUN_PASS".equals(string);
    }

    static JSONObject cardStatus(Map<String, Object> map, List<Map<String, Object>> list) {
        boolean bl;
        String string;
        Long l6;
        long l2 = ((Number)map.get("id")).longValue();
        long l3 = ((Number)map.get("resource_id")).longValue();
        List<Long> list2 = Jdk21Simulation.actionIds(Jdk21Simulation.string(map, "description"), l3);
        Map<Long, String> map2 = Jdk21Simulation.latestStatuses(list);
        Long l4 = Jdk21Simulation.firstIncompleteStep(list2, map2);
        boolean bl2 = !list2.isEmpty() && l4 == null;
        Long l5 = null;
        boolean bl3 = "FAILED".equals(map.get("status"));
        boolean bl4 = "ABORTED".equals(map.get("status"));
        for (Long l6 : list2) {
            string = map2.get(l6);
            if (l5 == null && ("RUNNING".equals(string) || "INIT".equals(string))) {
                l5 = l6;
            }
            if (string != null && string.startsWith("FAILED")) {
                bl3 = true;
            }
            if (!"ABORTED".equals(string)) continue;
            bl4 = true;
        }
        boolean bl5 = bl = !bl2 && (l5 != null || "RUNNING".equals(map.get("status")) || !bl4 && map.get("end_time") == null);
        l6 = l5 != null ? l5 : (bl2 ? list2.get(list2.size() - 1) : l4);
        String string2 = string = l5 == null ? Jdk21Simulation.string(map, "status") : map2.get(l5);
        String string3 = bl2 ? "SUCCESS" : (bl ? ("INIT".equals(string) ? "INIT" : "RUNNING") : (bl3 ? "FAILED" : (bl4 ? "ABORTED" : null)));
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("running", (Object)bl);
        jSONObject.put("status", (Object)(string3 == null ? "\u5f85\u7ee7\u7eed" : BuildStatus.getBuildStatusStr((String)string3)));
        jSONObject.put("stepId", (Object)l6);
        Object object = map.get("plan_type");
        boolean bl6 = STOP.equals(object) || "jdk21_prod_stop".equals(object);
        boolean bl7 = RESTART.equals(object) || "jdk21_prod_restart".equals(object);
        jSONObject.put("deployStep", (Object)Jdk21EnvironmentStatus.operationStep(bl6, bl7));
        String string4 = bl6 ? "\u505c\u6b62" : (bl7 ? "\u91cd\u542f" : null);
        jSONObject.put("actionType", (Object)(string4 == null ? ActionType.getActionTypeStr((String)Jdk21Simulation.string(map, "last_action_type")) : string4));
        jSONObject.put("mode", (Object)(string4 == null ? (list2.contains(1L) ? "\u9996\u6b21\u90e8\u7f72" : "\u91cd\u590d\u90e8\u7f72") : string4));
        jSONObject.put("detailUrl", (Object)Jdk21Simulation.detail(((Number)map.get("plan_id")).longValue(), l2));
        if (Jdk21Simulation.successful(map2.get(3L)) || bl2) {
            jSONObject.put("httpStatus", (Object)(bl6 ? 3 : 2));
        } else if (Jdk21Simulation.successful(map2.get(4L))) {
            jSONObject.put("httpStatus", (Object)(Long.valueOf(3L).equals(l5) ? 1 : 3));
        } else if (map.get("app_version_id") != null) {
            jSONObject.put("httpStatus", (Object)2);
        }
        return jSONObject;
    }

    public static ResponseObject enrich(ResponseObject responseObject, Long l, String string) {
        if (!GeneralJdk21.enabled() || !ENV.equalsIgnoreCase(string) || responseObject == null || responseObject.getObj() == null || l == null) {
            return responseObject;
        }
        JSONObject jSONObject = (JSONObject)JSON.toJSON((Object)responseObject.getObj());
        JSONArray jSONArray = jSONObject.getJSONArray("deployList");
        if (jSONArray == null || jSONArray.isEmpty()) {
            return responseObject;
        }
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l);
        if (opsAppEntity == null) {
            return responseObject;
        }
        for (int i = 0; i < jSONArray.size(); ++i) {
            List list;
            boolean bl;
            JSONObject jSONObject2 = jSONArray.getJSONObject(i);
            Long l2 = jSONObject2.getLong("deployId");
            if (l2 == null) continue;
            Map<String, Object> map = Jdk21Simulation.config(jdbcTemplate, l, l2);
            JSONObject jSONObject3 = new JSONObject();
            jSONObject3.put("appType", map == null ? opsAppEntity.getAppType() : map.get("app_type"));
            jSONObject3.put("jdkVersion", map == null ? opsAppEntity.getJdkVersion() : map.get("jdk_version"));
            jSONObject3.put("defaultContrVersionType", map == null ? opsAppEntity.getDefaultContrVersionType() : map.get("vcs"));
            jSONObject3.put("defaultContrVersionUrlMaster", map == null ? opsAppEntity.getDefaultContrVersionUrlMaster() : map.get("repository"));
            jSONObject3.put("rootPom", map == null ? opsAppEntity.getRootPom() : map.get("pom"));
            jSONObject3.put("goalOptions", map == null ? opsAppEntity.getGoalOptions() : map.get("goals"));
            jSONObject2.put("simulationConfig", (Object)jSONObject3);
            boolean bl2 = bl = GeneralJdk21.selected(jSONObject3.getString("jdkVersion")) && "app".equalsIgnoreCase(jSONObject3.getString("appType"));
            if (bl) {
                Jdk21DeploymentLinks.attach(jdbcTemplate, opsAppEntity, l2, jSONObject2, true);
            }
            if (!(list = jdbcTemplate.queryForList("SELECT b.id,p.id AS plan_id,p.object_type AS plan_type,b.status,b.end_time,b.description,q.resource_id,d.app_version_id,t.action_type AS last_action_type FROM ops_simulation_release_request q JOIN ops_app_deploy d ON d.id=q.deploy_id AND d.app_id=q.app_id JOIN to_scene_resource r ON r.id=q.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' LEFT JOIN to_action_type t ON t.id=r.last_action_type_id JOIN to_plan p ON p.object_id=q.id AND p.object_type IN (?,?,?) JOIN to_build b ON b.plan_id=p.id WHERE q.deploy_id=? AND q.app_id=? ORDER BY b.id DESC LIMIT 1", new Object[]{PLAN, RESTART, STOP, l2, l})).isEmpty()) {
                Map map2 = (Map)list.get(0);
                List list2 = jdbcTemplate.queryForList("SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id", new Object[]{map2.get("id"), map2.get("resource_id")});
                JSONObject jSONObject4 = Jdk21Simulation.cardStatus(map2, list2);
                jSONObject2.put("simulationRelease", (Object)jSONObject4);
                if (bl) {
                    jSONObject2.put("status", (Object)jSONObject4.getString("status"));
                    jSONObject2.put("actionType", (Object)jSONObject4.getString("actionType"));
                    jSONObject2.put("deployStep", (Object)jSONObject4.getString("deployStep"));
                    if (jSONObject4.containsKey((Object)"httpStatus")) {
                        jSONObject2.put("appHttpStatus", (Object)jSONObject4.getInteger("httpStatus"));
                    }
                }
            }
            if (bl && !list.isEmpty()) continue;
            Jdk21EnvironmentStatus.applyLegacyOperationStep(jdbcTemplate, l, jSONObject2);
        }
        jSONObject.put("deployList", (Object)jSONArray);
        responseObject.setObj((Object)jSONObject);
        return responseObject;
    }

    private static Map<String, Object> config(JdbcTemplate jdbcTemplate, Long l, Long l2) {
        List list = jdbcTemplate.queryForList("SELECT * FROM ops_simulation_instance_config WHERE deploy_id=? AND app_id=?", new Object[]{l2, l});
        return list.isEmpty() ? null : (Map)list.get(0);
    }

    private static boolean idleLegacyConfig(Map<String, Object> map, OpsAppEntity opsAppEntity) {
        return Jdk21Simulation.lower(Jdk21Simulation.string(map, "app_type")).equals(Jdk21Simulation.lower(opsAppEntity.getAppType())) && Jdk21Simulation.lower(Jdk21Simulation.string(map, "jdk_version")).equals(Jdk21Simulation.lower(opsAppEntity.getJdkVersion())) && Jdk21Simulation.lower(Jdk21Simulation.string(map, "vcs")).equals(Jdk21Simulation.lower(opsAppEntity.getDefaultContrVersionType())) && Jdk21Simulation.string(map, "repository").equals(GeneralJdk21.value(opsAppEntity.getDefaultContrVersionUrlMaster(), "")) && Jdk21Simulation.string(map, "pom").equals(GeneralJdk21.value(opsAppEntity.getRootPom(), "")) && Jdk21Simulation.string(map, "goals").equals(GeneralJdk21.value(opsAppEntity.getGoalOptions(), ""));
    }

    private static OpsAppDeployEntity deployment(Long l, Long l2, String string, OpsAppDeployFacade opsAppDeployFacade) {
        Jdk21TestDeployment.require(SecurityUtils.getSubject().getPrincipal() != null, "\u8bf7\u767b\u5f55\u540e\u518d\u64cd\u4f5c\u4eff\u771f\u5b9e\u4f8b");
        OpsAppDeployEntity opsAppDeployEntity = (OpsAppDeployEntity)((OpsAppDeployService)SpringUtil.getBean(OpsAppDeployService.class)).findOne((Serializable)l2);
        Jdk21TestDeployment.require(opsAppDeployEntity != null && ENV.equals(opsAppDeployEntity.getAppEnv()) && l.equals(opsAppDeployEntity.getAppId()), "\u4eff\u771f\u5b9e\u4f8b\u4e0e\u5f53\u524d\u5e94\u7528\u4e0d\u5339\u914d");
        Jdk21TestDeployment.require(opsAppDeployFacade.isPermitted(opsAppDeployEntity, Boolean.TRUE), string);
        return opsAppDeployEntity;
    }

    private static void requireIdle(JdbcTemplate jdbcTemplate, Long l) {
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id LEFT JOIN ops_simulation_release_request q ON q.id=p.object_id AND p.object_type IN (?,?,?) WHERE (q.deploy_id=? OR (p.object_type='deploy_type' AND p.object_id=?)) AND (b.end_time IS NULL OR EXISTS (SELECT 1 FROM to_action_run a WHERE a.build_id=b.id AND a.status='RUNNING' AND a.end_time IS NULL))", Integer.class, new Object[]{PLAN, RESTART, STOP, l, l});
        Jdk21TestDeployment.require(Integer.valueOf(0).equals(n), "\u6b64\u4eff\u771f\u5b9e\u4f8b\u5df2\u6709\u64cd\u4f5c\u6b63\u5728\u6267\u884c");
    }

    private static boolean hasPriorManagedRun(JdbcTemplate jdbcTemplate, Long l) {
        return !jdbcTemplate.queryForList("SELECT q.id FROM ops_simulation_release_request q JOIN to_plan p ON p.object_id=q.id AND p.object_type=? JOIN to_build b ON b.plan_id=p.id WHERE q.deploy_id=? AND b.status='SUCCESS' LIMIT 1", Long.class, new Object[]{PLAN, l}).isEmpty();
    }

    private static boolean installed(JdbcTemplate jdbcTemplate, Long l, Long l2) {
        return !jdbcTemplate.queryForList("SELECT b.id FROM ops_simulation_release_request q JOIN to_plan p ON p.object_id=q.id AND p.object_type=? JOIN to_build b ON b.plan_id=p.id JOIN to_action_run a ON a.build_id=b.id AND a.scene_resource_id=q.resource_id AND a.action_type_id=24 AND a.status IN ('SUCCESS','SUCCESS_RERUN_PASS') WHERE q.deploy_id=? AND q.resource_id=? AND b.status='SUCCESS' LIMIT 1", Long.class, new Object[]{PLAN, l, l2}).isEmpty();
    }

    private static Long requireHost(JdbcTemplate jdbcTemplate, Long l, String string) {
        Jdk21TestDeployment.require(l != null && string != null, "\u4eff\u771f\u5b9e\u4f8b\u7f3a\u5c11\u76ee\u6807\u670d\u52a1\u5668");
        return Jdk21Simulation.unique(jdbcTemplate, "SELECT id FROM to_vm WHERE id=? AND ip=? AND is_valid='Y'", "\u65e0\u6cd5\u786e\u8ba4\u4eff\u771f\u5b9e\u4f8b\u7ed1\u5b9a\u7684\u670d\u52a1\u5668", l, string);
    }

    private static Long resource(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4, Long l5) {
        String string = RESOURCE + l3 + "-" + l4;
        List list = jdbcTemplate.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND resource_type_id=? AND vm_id=? AND resource_name=? AND is_valid='Y'", Long.class, new Object[]{l, l2, l4, string});
        Jdk21TestDeployment.require(list.size() <= 1, "\u4eff\u771f\u5b9e\u4f8b\u5df2\u6709\u91cd\u590d\u7684 JDK 21 \u8d44\u6e90");
        if (!list.isEmpty()) {
            return (Long)list.get(0);
        }
        ToSceneResource toSceneResource = new ToSceneResource();
        toSceneResource.setResourceName(string);
        toSceneResource.setResourceTypeId(l2);
        toSceneResource.setSceneId(l);
        toSceneResource.setVmId(l4);
        toSceneResource.setIsValid("Y");
        toSceneResource.setCreateTime(new Date());
        toSceneResource.setUpdateTime(toSceneResource.getCreateTime());
        toSceneResource.setCreatorId(l5);
        return (Long)((SceneResourceService)SpringUtil.getBean(SceneResourceService.class)).save(toSceneResource).getId();
    }

    private static Long record(JdbcTemplate jdbcTemplate, final Long l, final Long l2, final Long l3, final String string, final String string2, final JSONObject jSONObject) {
        GeneratedKeyHolder generatedKeyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(new PreparedStatementCreator(){

            public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_simulation_release_request (deploy_id,app_id,resource_id,repository,pom,validated_source) VALUES (?,?,?,?,?,?)", 1);
                preparedStatement.setLong(1, l);
                preparedStatement.setLong(2, l2);
                preparedStatement.setLong(3, l3);
                preparedStatement.setString(4, string);
                preparedStatement.setString(5, string2);
                preparedStatement.setString(6, jSONObject.toJSONString());
                return preparedStatement;
            }
        }, (KeyHolder)generatedKeyHolder);
        Jdk21TestDeployment.require(generatedKeyHolder.getKey() != null, "\u65e0\u6cd5\u767b\u8bb0\u672c\u6b21\u4eff\u771f\u53d1\u5e03\u8bf7\u6c42");
        return generatedKeyHolder.getKey().longValue();
    }

    private static Long unique(JdbcTemplate jdbcTemplate, String string, String string2, Object ... objectArray) {
        List list = jdbcTemplate.queryForList(string, Long.class, objectArray);
        Jdk21TestDeployment.require(list.size() == 1, string2);
        return (Long)list.get(0);
    }

    private static String parameter(String string) {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes ? ((ServletRequestAttributes)RequestContextHolder.getRequestAttributes()).getRequest().getParameter(string) : null;
    }

    private static Long user() {
        Long l = UserUtil.getCurrentRequestUserId();
        Jdk21TestDeployment.require(l != null && l > 0L, "\u65e0\u6cd5\u786e\u8ba4\u5f53\u524d\u64cd\u4f5c\u4eba");
        return l;
    }

    private static Long id(String string) {
        Jdk21TestDeployment.require(string != null && string.matches("[1-9][0-9]{0,17}"), "\u4eff\u771f\u5b9e\u4f8b\u7f16\u53f7\u65e0\u6548");
        return Long.valueOf(string);
    }

    private static String bounded(String string, int n, String string2) {
        String string3 = GeneralJdk21.value(string, "");
        Jdk21TestDeployment.require(string3.length() <= n && !string3.matches("(?s).*[\\x00-\\x1f\\x7f].*"), string2);
        return string3;
    }

    static String string(Map<String, Object> map, String string) {
        Object object = map.get(string);
        return object == null ? "" : String.valueOf(object);
    }

    private static String lower(String string) {
        return GeneralJdk21.value(string, "").toLowerCase(Locale.ROOT);
    }

    private static String detail(Long l, Long l2) {
        return "/theone-web/build/" + l + "/" + l2 + "/planRunDetail";
    }

    private static String ok(String string, JSONObject jSONObject) {
        return Jdk21Simulation.response(ResponseObject.RESPONSE_CODE.SUCESS200, string, jSONObject);
    }

    private static String failure(String string) {
        return Jdk21Simulation.response(ResponseObject.RESPONSE_CODE.FAIL, string, null);
    }

    private static String response(ResponseObject.RESPONSE_CODE rESPONSE_CODE, String string, JSONObject jSONObject) {
        return ResponseObject.tojson((ResponseObject)Jdk21Simulation.result(rESPONSE_CODE, string, jSONObject));
    }

    private static ResponseObject result(ResponseObject.RESPONSE_CODE rESPONSE_CODE, String string, JSONObject jSONObject) {
        ResponseObject responseObject = new ResponseObject();
        responseObject.setCode(rESPONSE_CODE.getValue());
        responseObject.setMassage(string);
        if (jSONObject != null) {
            responseObject.setObj((Object)jSONObject);
        }
        return responseObject;
    }
}
