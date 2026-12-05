package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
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
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionCallbackWithoutResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.lvmama.ops.deploy.extra.Jdk21TestDeployment.require;

public final class Jdk21Simulation {
    static final String TYPE = "jdk21-managed-jar-simulation";
    static final String PLAN = "jdk21_sim_deploy";
    static final String RESTART = "jdk21_sim_restart";
    static final String STOP = "jdk21_sim_stop";
    static final String ENV = "SIMULATION";
    private static final String PACKAGE_SERVER = "10.179.2.153";
    private static final String JENKINS_SERVER = "10.58.9.227";
    static final String RESOURCE = "JDK21-SIM-deploy-";
    private static final String WAR_ERROR = "暂不支持 JDK21+War 组合的构建";

    private Jdk21Simulation() {}

    public static synchronized String save(OpsAppEntity form, OpsAppDeployFacade facade) {
        String target = parameter("simulationDeployId");
        if (!GeneralJdk21.enabled() || target == null) return null;
        try {
            final Long deployId = id(target);
            final Long appId = id(String.valueOf(form.getId()));
            deployment(appId, deployId, "无仿真实例保存权限", facade);
            final JdbcTemplate db = Jdk21TestDeployment.db();
            final String type = lower(form.getAppType());
            final String jdk = GeneralJdk21.selected(form.getJdkVersion()) ? "JDK21"
                    : GeneralJdk21.value(form.getJdkVersion(), "").toUpperCase(Locale.ROOT);
            require(type.matches("app|war|war8|h5|node|node_backend|go"), "仿真应用类型无效");
            require(jdk.matches("JDK16|JDK17|JDK18|JDK21"), "仿真 JDK 版本无效");
            final String repository = bounded(form.getDefaultContrVersionUrlMaster(), 512, "仓库地址过长");
            final String vcs = lower(form.getDefaultContrVersionType());
            require(vcs.matches("git|svn"), "仿真仓库类型无效");
            final String pom = bounded(form.getRootPom(), 340, "POM 路径过长");
            final String goals = bounded(form.getGoalOptions(), 512, "构建参数过长");
            final Long userId = user();
            new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute(new TransactionCallbackWithoutResult() {
                protected void doInTransactionWithoutResult(TransactionStatus status) {
                    List<Map<String, Object>> targets = db.queryForList("SELECT vm_id,ip FROM ops_app_deploy "
                            + "WHERE id=? AND app_id=? AND app_env='SIMULATION' FOR UPDATE", deployId, appId);
                    require(targets.size() == 1, "仿真实例不存在");
                    requireIdle(db, deployId);
                    Map<String, Object> previous = config(db, appId, deployId);
                    db.update("INSERT INTO ops_simulation_instance_config (deploy_id,app_id,app_type,jdk_version,"
                            + "vcs,repository,pom,goals,updated_by) VALUES (?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE "
                            + "app_type=VALUES(app_type),jdk_version=VALUES(jdk_version),vcs=VALUES(vcs),repository=VALUES(repository),"
                            + "pom=VALUES(pom),goals=VALUES(goals),updated_by=VALUES(updated_by)",
                            deployId, appId, type, jdk, vcs, repository, pom, goals, userId);
                    if ("app".equals(type) && "JDK21".equals(jdk)) {
                        Map<String, Object> target = targets.get(0);
                        Number vm = (Number) target.get("vm_id");
                        Long vmId = requireHost(db, vm == null ? null : vm.longValue(), (String) target.get("ip"));
                        Long scene = Jdk21ResourceProperties.scene(db, ENV);
                        Long resourceId = resource(db, scene, Jdk21ResourceProperties.type(db, TYPE), deployId, vmId, userId);
                        OpsAppEntity app = GeneralJdk21.findApp(appId);
                        require(app != null, "未找到仿真实例所属应用");
                        String oldJdk = previous == null ? app.getJdkVersion() : string(previous, "jdk_version");
                        if (Jdk21ResourceProperties.legacy18(oldJdk)) {
                            Jdk21ResourceProperties.inherit(db, resourceId, scene, deployId, vmId, appId,
                                    app.getAppName(), true, userId);
                        }
                        Jdk21ResourceProperties.recordProductionVersion(db, resourceId,
                                Jdk21ResourceProperties.latestProductionVersion(db, appId), userId);
                    }
                }
            });
            return ok("仿真实例已保存", null);
        } catch (IllegalArgumentException e) {
            return failure(e.getMessage());
        }
    }

    public static synchronized String submit(Long deployId, Long appId, String ref, OpsAppDeployFacade facade) {
        if (!GeneralJdk21.enabled()) return null;
        try {
            if (appId == null || deployId == null) return null;
            JdbcTemplate db = Jdk21TestDeployment.db();
            Map<String, Object> saved = config(db, appId, deployId);
            OpsAppEntity app = GeneralJdk21.findApp(appId);
            if (app == null) return null;
            String jdk = saved == null ? app.getJdkVersion() : string(saved, "jdk_version");
            if (!GeneralJdk21.selected(jdk)) {
                if (saved != null) {
                    deployment(appId, deployId, "无仿真实例部署权限", facade);
                    require(idleLegacyConfig(saved, app), "旧版仿真部署要求应用类型、JDK 和构建配置与应用默认配置一致");
                    require(!hasPriorManagedRun(db, deployId), "此仿真实例已有 JDK 21 发布记录，请先完成旧版运行环境切换");
                }
                return null;
            }
            OpsAppDeployEntity target = deployment(appId, deployId, "无仿真实例部署权限", facade);
            Long userId = user();
            requireIdle(db, deployId);
            String type = lower(saved == null ? app.getAppType() : string(saved, "app_type"));
            require(!"war".equals(type) && !"war8".equals(type), WAR_ERROR);
            require("app".equals(type), "JDK 21 仿真部署需要 app（JAR）类型");
            String vcs = lower(saved == null ? app.getDefaultContrVersionType() : string(saved, "vcs"));
            require("git".equals(vcs), "JDK 21 仿真部署需要 Git 仓库");
            String selected = bounded(ref, 220, "分支或标签名称过长");
            require(selected.matches("(?:refs/(?:heads|tags)/)?[A-Za-z0-9][A-Za-z0-9._/-]*")
                    && !selected.contains("..") && !selected.contains("//") && !selected.endsWith("/")
                    && !selected.endsWith(".") && !selected.endsWith(".lock")
                    && !"HEAD".equals(selected), "请输入有效的 Git 分支或标签");
            String repository = saved == null ? app.getDefaultContrVersionUrlMaster() : string(saved, "repository");
            String pom = saved == null ? app.getRootPom() : string(saved, "pom");
            JSONObject source = GeneralJdk21.deploymentCheck(repository, selected, pom, appId);
            String outcome = source == null ? "" : source.getString("result");
            require(!"PACKAGING_MISMATCH".equals(outcome), "所选分支的 POM 与 app（JAR）类型不匹配");
            require(!"PACKAGING_UNCONFIRMED".equals(outcome), "无法确认所选分支的 POM 是否为 JAR");
            require(GeneralJdk21.validationError(source) == null, GeneralJdk21.validationError(source));
            Jdk21TestAction.requireArtifactMapping(source);
            Long vmId = requireHost(db, target.getVmId(), target.getIp());
            Long sceneId = unique(db, "SELECT id FROM to_scene WHERE scene_type='SIMULATION' AND is_valid='Y'",
                    "无法唯一确认仿真场景");
            Long typeId = unique(db, "SELECT t.id FROM to_resource_type t JOIN to_resource_action a "
                    + "ON a.resource_type_id=t.id WHERE t.resource_type_code=? AND t.is_valid='Y' AND a.is_valid='Y' "
                    + "AND a.action_type_id IN (1,8,19,5,20,11,18,25,4,3,24) "
                    + "GROUP BY t.id HAVING COUNT(*)=11 AND COUNT(DISTINCT a.action_type_id)=11",
                    "JDK 21 仿真模板尚未启用", TYPE);
            Long resourceId = resource(db, sceneId, typeId, deployId, vmId, userId);
            boolean installed = installed(db, deployId, resourceId);
            Long releaseId = record(db, deployId, appId, resourceId, repository, pom, source);

            ToPlan plan = new ToPlan();
            plan.setSceneId(sceneId);
            plan.setObjectType(PLAN);
            plan.setObjectId(releaseId);
            String mode = installed ? "重复部署" : "首次部署";
            plan.setPlanName("JDK 21 仿真 " + app.getAppName() + " (" + deployId + ") " + mode);
            plan.setPlanContent(planSteps(resourceId, installed));
            plan = SpringUtil.getBean(ToPlanService.class).save(plan);
            Long buildId = SpringUtil.getBean(PlanExecutor.class).buildPlan(plan.getId(), userId);
            require(buildId != null && buildId > 0, "TheOne 未能创建仿真部署记录");
            JSONObject result = new JSONObject();
            result.put("buildId", buildId);
            result.put("detailUrl", detail(plan.getId(), buildId));
            return ok("已提交 JDK 21 仿真" + mode + "，运行编号 " + buildId, result);
        } catch (IllegalArgumentException e) {
            return failure(e.getMessage());
        }
    }

    public static synchronized ResponseObject lifecycle(OpsAppDeployFacade facade, Long deployId, boolean restart) {
        if (!GeneralJdk21.enabled() || deployId == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Map<String, Object>> instances = db.queryForList(
                "SELECT app_id,app_version_id FROM ops_app_deploy WHERE id=? AND app_env='SIMULATION'", deployId);
        if (instances.isEmpty()) return null;
        Map<String, Object> instance = instances.get(0);
        Long appId = ((Number) instance.get("app_id")).longValue();
        List<Map<String, Object>> releases = db.queryForList(
                "SELECT q.id,r.id AS resource_id,r.scene_id,r.vm_id FROM ops_simulation_release_request q "
                + "JOIN ops_app_deploy d ON d.id=q.deploy_id AND d.app_id=q.app_id "
                + "JOIN ops_simulation_release_version v ON v.request_id=q.id AND v.app_version_id=d.app_version_id "
                + "JOIN to_scene_resource r ON r.id=q.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' "
                + "JOIN to_vm h ON h.id=r.vm_id AND h.ip=d.ip AND h.is_valid='Y' "
                + "WHERE q.deploy_id=? AND q.app_id=?", TYPE, deployId, appId);
        Map<String, Object> saved = config(db, appId, deployId);
        if (releases.isEmpty() && (saved == null || !GeneralJdk21.selected(string(saved, "jdk_version"))
                || !"app".equalsIgnoreCase(string(saved, "app_type")))) return null;
        try {
            deployment(appId, deployId, "无仿真实例启停权限", facade);
            Long userId = user();
            requireIdle(db, deployId);
            require(releases.size() == 1, "此实例尚无可启停的 JDK 21 仿真版本，请先完成部署");
            Map<String, Object> release = releases.get(0);
            Long resource = ((Number) release.get("resource_id")).longValue();
            ToPlan plan = new ToPlan();
            plan.setSceneId(((Number) release.get("scene_id")).longValue());
            plan.setObjectType(restart ? RESTART : STOP);
            plan.setObjectId(((Number) release.get("id")).longValue());
            String operation = restart ? "重启" : "停止";
            plan.setPlanName("JDK 21 仿真" + operation + " (" + deployId + ")");
            plan.setPlanContent(lifecycleSteps(resource, restart));
            plan = SpringUtil.getBean(ToPlanService.class).save(plan);
            Long build = SpringUtil.getBean(PlanExecutor.class).buildPlan(plan.getId(), userId);
            require(build != null && build > 0, "TheOne 未能创建仿真" + operation + "记录");
            JSONObject data = new JSONObject();
            data.put("buildId", build);
            data.put("detailUrl", detail(plan.getId(), build));
            return result(ResponseObject.RESPONSE_CODE.SUCESS200, "已提交 JDK 21 仿真" + operation, data);
        } catch (IllegalArgumentException e) {
            return result(ResponseObject.RESPONSE_CODE.FAIL, e.getMessage(), null);
        }
    }

    static String lifecycleSteps(long resource, boolean restart) {
        String stop = resource + "|25,JOIN," + resource + "|4";
        return restart ? stop + ",JOIN," + resource + "|3,JOIN," + resource + "|24" : stop;
    }

    static Map<String, Object> action(JdbcTemplate db, long executionId, long resourceId, Long vmId, long step) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT q.*,p.object_type AS plan_type,b.creator_id AS user_id,b.description AS steps FROM to_build b "
                + "JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id AND p.object_type IN (?,?,?) "
                + "JOIN to_scene s ON s.id=p.scene_id AND s.scene_type='SIMULATION' AND s.is_valid='Y' "
                + "JOIN ops_simulation_release_request q ON q.id=p.object_id "
                + "JOIN ops_app_deploy d ON d.id=q.deploy_id AND d.app_id=q.app_id AND d.app_env='SIMULATION' "
                + "JOIN to_scene_resource r ON r.id=q.resource_id AND r.scene_id=p.scene_id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' "
                + "JOIN to_vm v ON v.id=r.vm_id AND v.ip=d.ip AND v.is_valid='Y' "
                + "WHERE b.id=? AND r.id=? AND v.id=? AND FIND_IN_SET(?,b.description)>0 "
                + "AND (p.object_type=? OR EXISTS (SELECT 1 FROM ops_simulation_release_version rv "
                + "WHERE rv.request_id=q.id AND rv.app_version_id=d.app_version_id)) "
                + "AND NOT EXISTS (SELECT 1 FROM ops_simulation_release_request newer "
                + "JOIN to_plan np ON np.object_id=newer.id JOIN to_build nb ON nb.plan_id=np.id "
                + "WHERE np.object_type IN (?,?,?) AND newer.deploy_id=q.deploy_id AND nb.id>b.id)",
                PLAN, RESTART, STOP, TYPE, executionId, resourceId, vmId, resourceId + "|" + step,
                PLAN, PLAN, RESTART, STOP);
        if (rows.size() != 1) return null;
        Map<String, Object> row = rows.get(0);
        if (!PLAN.equals(row.get("plan_type"))) {
            Long next = lifecycleNext(db, executionId, resourceId, row);
            require(Long.valueOf(step).equals(next), "请从仿真启停的首个未完成步骤继续");
        }
        return row;
    }

    private static Long lifecycleNext(JdbcTemplate db, long build, long resource, Map<String, Object> row) {
        String steps = string(row, "steps");
        require(lifecycleSteps(resource, RESTART.equals(row.get("plan_type"))).equals(steps), "仿真启停步骤无效");
        return firstIncompleteStep(actionIds(steps, resource), latestStatuses(db.queryForList(
                "SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id",
                build, resource)));
    }

    static String planSteps(long resourceId, boolean installed) {
        if (!installed) return Jdk21TestDeployment.planSteps(resourceId, false, PLAN);
        long[] steps = {20, 11, 18, 25, 4, 3, 24};
        StringBuilder result = new StringBuilder();
        for (long step : steps) {
            if (result.length() > 0) result.append(",JOIN,");
            result.append(resourceId).append('|').append(step);
        }
        return result.toString();
    }

    static ToVm artifactRepository(JdbcTemplate db) {
        return publishHost(db, PACKAGE_SERVER);
    }

    static ToVm tagHost(JdbcTemplate db) {
        return publishHost(db, JENKINS_SERVER);
    }

    private static ToVm publishHost(JdbcTemplate db, String address) {
        Long id = unique(db, "SELECT id FROM to_vm WHERE ip=? AND is_valid='Y'",
                "无法唯一确认发布服务器 " + address, address);
        ToVm vm = (ToVm) SpringUtil.getBean(VMService.class).findOne(id);
        require(vm != null && address.equals(vm.getIp()), "发布服务器绑定已变更");
        return vm;
    }

    static String releaseOperator(JdbcTemplate db, Map<String, Object> record) {
        List<String> users = db.queryForList("SELECT username FROM sys_user WHERE id=?", String.class, record.get("user_id"));
        require(users.size() == 1 && users.get(0) != null && users.get(0).matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}"),
                "无法确认可用于旧版发布编号的操作人");
        return users.get(0);
    }

    static String legacyCodeVersion(String appName, Long appId, String stamp, String ref, String operator) {
        require(stamp != null && stamp.matches("[0-9]{14}") && appId != null && appId > 0
                && ref != null && ref.matches("refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}")
                && operator != null && operator.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}"), "仿真版本信息无效");
        String branch = ref.substring(ref.indexOf('/', 5) + 1).replace('/', '_');
        String code = stamp.substring(0, 8) + "-" + stamp.substring(8) + "-" + appId + "-" + branch + "-" + operator;
        require(appName.length() + code.length() + "_zoom".length() <= 255, "仿真版本编号超过制品库目录长度限制");
        return code;
    }

    static Long registerVersion(final JdbcTemplate db, final Map<String, Object> record,
                                final String code, final String operator) {
        final Long requestId = ((Number) record.get("id")).longValue();
        final Long appId = ((Number) record.get("app_id")).longValue();
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        return transaction.execute(new TransactionCallback<Long>() {
            public Long doInTransaction(TransactionStatus status) {
                unique(db, "SELECT id FROM ops_simulation_release_request WHERE id=? AND app_id=? FOR UPDATE",
                        "当前仿真发布请求已变更", requestId, appId);
                List<Map<String, Object>> versions = db.queryForList("SELECT r.code_version,r.app_version_id,v.app_id,"
                        + "v.app_version_code FROM ops_simulation_release_version r JOIN ops_app_version v ON v.id=r.app_version_id "
                        + "WHERE r.request_id=?", requestId);
                if (!versions.isEmpty()) {
                    Map<String, Object> version = versions.get(0);
                    require(code.equals(version.get("code_version")) && code.equals(version.get("app_version_code"))
                            && appId.equals(((Number) version.get("app_id")).longValue()), "已登记的仿真版本信息不一致");
                    return ((Number) version.get("app_version_id")).longValue();
                }
                require(db.queryForList("SELECT id FROM ops_app_version WHERE app_id=? AND app_version_code=?",
                        Long.class, appId, code).isEmpty(), "旧版本目录编号已被其它发布占用");
                KeyHolder key = new GeneratedKeyHolder();
                db.update(new PreparedStatementCreator() {
                    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                        PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO ops_app_version (app_id,publish_code,app_version_code,compile_status,"
                                + "create_time,create_by,update_time,update_by,is_valid,is_online,is_simulation) "
                                + "VALUES (?,'simclick',?,'N',NOW(),?,NOW(),?,'Y',NULL,1)", Statement.RETURN_GENERATED_KEYS);
                        insert.setLong(1, appId);
                        insert.setString(2, code);
                        insert.setString(3, operator);
                        insert.setString(4, operator);
                        return insert;
                    }
                }, key);
                require(key.getKey() != null, "无法登记仿真制品版本");
                Long versionId = key.getKey().longValue();
                db.update("INSERT INTO ops_simulation_release_version (request_id,app_version_id,code_version) VALUES (?,?,?)",
                        requestId, versionId, code);
                return versionId;
            }
        });
    }

    static Long versionId(JdbcTemplate db, Map<String, Object> record, String code) {
        return unique(db, "SELECT r.app_version_id FROM ops_simulation_release_version r "
                        + "JOIN ops_app_version v ON v.id=r.app_version_id AND v.app_version_code=r.code_version "
                        + "WHERE r.request_id=? AND r.code_version=? AND v.app_id=? AND v.is_valid='Y' AND v.is_simulation=1",
                "缺少本次 Deploy 登记的仿真制品版本", record.get("id"), code, record.get("app_id"));
    }

    static boolean isRun(Long buildId, Long resourceId, Long actionId) {
        return !Jdk21TestDeployment.db().queryForList("SELECT b.id FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "JOIN ops_simulation_release_request q ON q.id=p.object_id "
                + "WHERE b.id=? AND p.object_type IN (?,?,?) AND q.resource_id=? AND FIND_IN_SET(?,b.description)>0",
                Long.class, buildId, PLAN, RESTART, STOP, resourceId, resourceId + "|" + actionId).isEmpty();
    }

    public static String actionLogPath(Long buildId, Long resourceId, Long actionId) {
        if (!GeneralJdk21.enabled() || buildId == null || resourceId == null || actionId == null
                || !isRun(buildId, resourceId, actionId)) return null;
        return "/opt/devops-jdk21-lab/phase-four/build-logs/" + buildId + "/" + resourceId + "/" + actionId;
    }

    public static synchronized String retry(Long planId, Long buildId, Long resourceId, Long actionId, boolean single,
                                            OpsAppDeployFacade facade) {
        if (!GeneralJdk21.enabled() || buildId == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Map<String, Object>> rows = db.queryForList("SELECT q.app_id,q.deploy_id,r.vm_id,p.id AS plan_id,p.object_type AS plan_type,"
                + "b.creator_id,b.end_time,b.status,b.description AS steps,p.plan_content "
                + "FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "JOIN ops_simulation_release_request q ON q.id=p.object_id JOIN to_scene_resource r ON r.id=q.resource_id "
                + "WHERE b.id=? AND p.object_type IN (?,?,?)", buildId, PLAN, RESTART, STOP);
        if (rows.isEmpty()) return null;
        try {
            Map<String, Object> row = rows.get(0);
            Long actualPlan = ((Number) row.get("plan_id")).longValue();
            require(resourceId != null && actionId != null && (single || actualPlan.equals(planId)), "仿真重试参数与计划不一致");
            require(row.get("end_time") != null, "请等待当前仿真运行结束");
            Long userId = user();
            require(userId.equals(((Number) row.get("creator_id")).longValue()), "请由原发布操作人重试仿真计划");
            Long deployId = ((Number) row.get("deploy_id")).longValue();
            deployment(((Number) row.get("app_id")).longValue(), deployId, "无仿真实例部署权限", facade);
            requireIdle(db, deployId);
            require(action(db, buildId, resourceId, ((Number) row.get("vm_id")).longValue(), actionId) != null,
                    "仿真重试步骤、目标或运行已变更");
            if (PLAN.equals(row.get("plan_type")) && "SUCCESS".equals(row.get("status"))) {
                // A standalone action can mark the build successful while the plan still has pending steps.
                String steps = string(row, "steps");
                require(steps.equals(row.get("plan_content")), "仿真重试步骤与原计划不一致");
                Long next = firstIncompleteStep(steps, resourceId, db.queryForList(
                        "SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id",
                        buildId, resourceId));
                require(next != null, "仿真发布的全部步骤已完成");
                if (!actionId.equals(next)) {
                    String name = db.queryForObject("SELECT action_type FROM to_action_type WHERE id=?", String.class, next);
                    return "请从未完成的步骤 " + name + " 继续执行";
                }
            }
            BuildLogService logs = SpringUtil.getBean(BuildLogService.class);
            require(!logs.isPlanPending(actualPlan) && !logs.isResourceActionRunning(resourceId, actionId),
                    "此仿真操作正在执行");
            if (single) SpringUtil.getBean(ResourceActionExecutor.class).buildResource(resourceId, actionId, userId, buildId);
            else SpringUtil.getBean(PlanExecutor.class).resumePlan(actualPlan, userId, buildId, resourceId, actionId);
            return String.valueOf(buildId);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    static Long firstIncompleteStep(String steps, Long resourceId, List<Map<String, Object>> runs) {
        require(planSteps(resourceId, false).equals(steps) || planSteps(resourceId, true).equals(steps),
                "仿真原计划中的步骤无法识别");
        return firstIncompleteStep(actionIds(steps, resourceId), latestStatuses(runs));
    }

    private static List<Long> actionIds(String steps, Long resourceId) {
        List<Long> actions = new ArrayList<Long>();
        String prefix = resourceId + "|";
        for (String step : steps.split(",")) {
            if (step.startsWith(prefix) && step.substring(prefix.length()).matches("[0-9]{1,18}")) {
                actions.add(Long.valueOf(step.substring(prefix.length())));
            }
        }
        return actions;
    }

    private static Map<Long, String> latestStatuses(List<Map<String, Object>> runs) {
        Map<Long, String> latest = new HashMap<Long, String>();
        for (Map<String, Object> run : runs) {
            latest.put(((Number) run.get("action_type_id")).longValue(), string(run, "status"));
        }
        return latest;
    }

    private static Long firstIncompleteStep(List<Long> actions, Map<Long, String> latest) {
        for (Long id : actions) {
            if (!successful(latest.get(id))) return id;
        }
        return null;
    }

    private static boolean successful(String status) {
        return "SUCCESS".equals(status) || "SUCCESS_RERUN_PASS".equals(status);
    }

    static JSONObject cardStatus(Map<String, Object> build, List<Map<String, Object>> runs) {
        long buildId = ((Number) build.get("id")).longValue();
        long resourceId = ((Number) build.get("resource_id")).longValue();
        List<Long> actions = actionIds(string(build, "description"), resourceId);
        Map<Long, String> latest = latestStatuses(runs);
        Long next = firstIncompleteStep(actions, latest);
        boolean complete = !actions.isEmpty() && next == null;
        Long active = null;
        boolean failed = "FAILED".equals(build.get("status"));
        boolean aborted = "ABORTED".equals(build.get("status"));
        for (Long id : actions) {
            String status = latest.get(id);
            if (active == null && ("RUNNING".equals(status) || "INIT".equals(status))) active = id;
            if (status != null && status.startsWith("FAILED")) failed = true;
            if ("ABORTED".equals(status)) aborted = true;
        }
        boolean running = !complete && (active != null || "RUNNING".equals(build.get("status"))
                || (!aborted && build.get("end_time") == null));
        Long step = active != null ? active : complete ? actions.get(actions.size() - 1) : next;
        String runningStatus = active == null ? string(build, "status") : latest.get(active);
        String status = complete ? "SUCCESS" : running ? ("INIT".equals(runningStatus) ? "INIT" : "RUNNING")
                : failed ? "FAILED" : aborted ? "ABORTED" : null;
        JSONObject result = new JSONObject();
        result.put("running", running);
        result.put("status", status == null ? "待继续" : BuildStatus.getBuildStatusStr(status));
        result.put("stepId", step);
        Object plan = build.get("plan_type");
        boolean stop = STOP.equals(plan) || Jdk21Product.STOP.equals(plan);
        boolean restart = RESTART.equals(plan) || Jdk21Product.RESTART.equals(plan);
        result.put("deployStep", Jdk21EnvironmentStatus.operationStep(stop, restart));
        String lifecycle = stop ? "停止" : restart ? "重启" : null;
        result.put("actionType", lifecycle == null ? ActionType.getActionTypeStr(string(build, "last_action_type")) : lifecycle);
        result.put("mode", lifecycle == null ? (actions.contains(1L) ? "首次部署" : "重复部署") : lifecycle);
        result.put("detailUrl", detail(((Number) build.get("plan_id")).longValue(), buildId));
        if (successful(latest.get(3L)) || complete) {
            result.put("httpStatus", stop ? 3 : 2);
        } else if (successful(latest.get(4L))) {
            result.put("httpStatus", Long.valueOf(3L).equals(active) ? 1 : 3);
        } else if (build.get("app_version_id") != null) {
            result.put("httpStatus", 2);
        }
        return result;
    }

    public static ResponseObject enrich(ResponseObject response, Long appId, String environment) {
        if (!GeneralJdk21.enabled() || !ENV.equalsIgnoreCase(environment) || response == null
                || response.getObj() == null || appId == null) return response;
        JSONObject result = (JSONObject) JSON.toJSON(response.getObj());
        JSONArray rows = result.getJSONArray("deployList");
        if (rows == null || rows.isEmpty()) return response;
        JdbcTemplate db = Jdk21TestDeployment.db();
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        if (app == null) return response;
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            Long deployId = row.getLong("deployId");
            if (deployId == null) continue;
            Map<String, Object> saved = config(db, appId, deployId);
            JSONObject form = new JSONObject();
            form.put("appType", saved == null ? app.getAppType() : saved.get("app_type"));
            form.put("jdkVersion", saved == null ? app.getJdkVersion() : saved.get("jdk_version"));
            form.put("defaultContrVersionType", saved == null ? app.getDefaultContrVersionType() : saved.get("vcs"));
            form.put("defaultContrVersionUrlMaster", saved == null ? app.getDefaultContrVersionUrlMaster() : saved.get("repository"));
            form.put("rootPom", saved == null ? app.getRootPom() : saved.get("pom"));
            form.put("goalOptions", saved == null ? app.getGoalOptions() : saved.get("goals"));
            row.put("simulationConfig", form);
            boolean managed = GeneralJdk21.selected(form.getString("jdkVersion")) && "app".equalsIgnoreCase(form.getString("appType"));
            if (managed) {
                Jdk21DeploymentLinks.attach(db, app, deployId, row, true);
            }
            List<Map<String, Object>> builds = db.queryForList(
                    "SELECT b.id,p.id AS plan_id,p.object_type AS plan_type,b.status,b.end_time,b.description,q.resource_id,d.app_version_id,"
                    + "t.action_type AS last_action_type "
                    + "FROM ops_simulation_release_request q "
                    + "JOIN ops_app_deploy d ON d.id=q.deploy_id AND d.app_id=q.app_id "
                    + "JOIN to_scene_resource r ON r.id=q.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                    + "LEFT JOIN to_action_type t ON t.id=r.last_action_type_id "
                    + "JOIN to_plan p ON p.object_id=q.id AND p.object_type IN (?,?,?) "
                    + "JOIN to_build b ON b.plan_id=p.id WHERE q.deploy_id=? AND q.app_id=? ORDER BY b.id DESC LIMIT 1",
                    PLAN, RESTART, STOP, deployId, appId);
            if (!builds.isEmpty()) {
                Map<String, Object> build = builds.get(0);
                List<Map<String, Object>> runs = db.queryForList(
                        "SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id",
                        build.get("id"), build.get("resource_id"));
                JSONObject status = cardStatus(build, runs);
                row.put("simulationRelease", status);
                if (managed) {
                    row.put("status", status.getString("status"));
                    row.put("actionType", status.getString("actionType"));
                    row.put("deployStep", status.getString("deployStep"));
                    if (status.containsKey("httpStatus")) row.put("appHttpStatus", status.getInteger("httpStatus"));
                }
            }
            if (!managed || builds.isEmpty()) Jdk21EnvironmentStatus.applyLegacyOperationStep(db, appId, row);
        }
        result.put("deployList", rows);
        response.setObj(result);
        return response;
    }

    private static Map<String, Object> config(JdbcTemplate db, Long appId, Long deployId) {
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM ops_simulation_instance_config WHERE deploy_id=? AND app_id=?",
                deployId, appId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static boolean idleLegacyConfig(Map<String, Object> saved, OpsAppEntity app) {
        return lower(string(saved, "app_type")).equals(lower(app.getAppType()))
                && lower(string(saved, "jdk_version")).equals(lower(app.getJdkVersion()))
                && lower(string(saved, "vcs")).equals(lower(app.getDefaultContrVersionType()))
                && string(saved, "repository").equals(GeneralJdk21.value(app.getDefaultContrVersionUrlMaster(), ""))
                && string(saved, "pom").equals(GeneralJdk21.value(app.getRootPom(), ""))
                && string(saved, "goals").equals(GeneralJdk21.value(app.getGoalOptions(), ""));
    }

    private static OpsAppDeployEntity deployment(Long appId, Long deployId, String error, OpsAppDeployFacade facade) {
        require(SecurityUtils.getSubject().getPrincipal() != null, "请登录后再操作仿真实例");
        OpsAppDeployEntity d = (OpsAppDeployEntity) SpringUtil.getBean(OpsAppDeployService.class).findOne(deployId);
        require(d != null && ENV.equals(d.getAppEnv()) && appId.equals(d.getAppId()), "仿真实例与当前应用不匹配");
        require(facade.isPermitted(d, Boolean.TRUE), error);
        return d;
    }

    private static void requireIdle(JdbcTemplate db, Long deployId) {
        Integer active = db.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "LEFT JOIN ops_simulation_release_request q ON q.id=p.object_id AND p.object_type IN (?,?,?) "
                + "WHERE (q.deploy_id=? OR (p.object_type='deploy_type' AND p.object_id=?)) "
                + "AND (b.end_time IS NULL OR EXISTS (SELECT 1 FROM to_action_run a WHERE a.build_id=b.id "
                + "AND a.status='RUNNING' AND a.end_time IS NULL))",
                Integer.class, PLAN, RESTART, STOP, deployId, deployId);
        require(Integer.valueOf(0).equals(active), "此仿真实例已有操作正在执行");
    }

    private static boolean hasPriorManagedRun(JdbcTemplate db, Long deployId) {
        return !db.queryForList("SELECT q.id FROM ops_simulation_release_request q JOIN to_plan p "
                + "ON p.object_id=q.id AND p.object_type=? JOIN to_build b ON b.plan_id=p.id "
                + "WHERE q.deploy_id=? AND b.status='SUCCESS' LIMIT 1", Long.class, PLAN, deployId).isEmpty();
    }

    private static boolean installed(JdbcTemplate db, Long deployId, Long resourceId) {
        return !db.queryForList("SELECT b.id FROM ops_simulation_release_request q JOIN to_plan p ON p.object_id=q.id "
                + "AND p.object_type=? JOIN to_build b ON b.plan_id=p.id JOIN to_action_run a ON a.build_id=b.id "
                + "AND a.scene_resource_id=q.resource_id AND a.action_type_id=24 AND a.status IN ('SUCCESS','SUCCESS_RERUN_PASS') "
                + "WHERE q.deploy_id=? AND q.resource_id=? AND b.status='SUCCESS' LIMIT 1",
                Long.class, PLAN, deployId, resourceId).isEmpty();
    }

    private static Long requireHost(JdbcTemplate db, Long vmId, String ip) {
        require(vmId != null && ip != null, "仿真实例缺少目标服务器");
        return unique(db, "SELECT id FROM to_vm WHERE id=? AND ip=? AND is_valid='Y'",
                "无法确认仿真实例绑定的服务器", vmId, ip);
    }

    private static Long resource(JdbcTemplate db, Long sceneId, Long typeId, Long deployId, Long vmId, Long userId) {
        String name = RESOURCE + deployId + "-" + vmId;
        List<Long> ids = db.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND resource_type_id=? "
                + "AND vm_id=? AND resource_name=? AND is_valid='Y'", Long.class, sceneId, typeId, vmId, name);
        require(ids.size() <= 1, "仿真实例已有重复的 JDK 21 资源");
        if (!ids.isEmpty()) return ids.get(0);
        ToSceneResource resource = new ToSceneResource();
        resource.setResourceName(name);
        resource.setResourceTypeId(typeId);
        resource.setSceneId(sceneId);
        resource.setVmId(vmId);
        resource.setIsValid("Y");
        resource.setCreateTime(new Date());
        resource.setUpdateTime(resource.getCreateTime());
        resource.setCreatorId(userId);
        return SpringUtil.getBean(SceneResourceService.class).save(resource).getId();
    }

    private static Long record(JdbcTemplate db, final Long deployId, final Long appId, final Long resourceId,
                               final String repository, final String pom, final JSONObject source) {
        KeyHolder key = new GeneratedKeyHolder();
        db.update(new PreparedStatementCreator() {
            public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO ops_simulation_release_request (deploy_id,app_id,resource_id,repository,pom,validated_source) "
                        + "VALUES (?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
                statement.setLong(1, deployId);
                statement.setLong(2, appId);
                statement.setLong(3, resourceId);
                statement.setString(4, repository);
                statement.setString(5, pom);
                statement.setString(6, source.toJSONString());
                return statement;
            }
        }, key);
        require(key.getKey() != null, "无法登记本次仿真发布请求");
        return key.getKey().longValue();
    }

    private static Long unique(JdbcTemplate db, String sql, String error, Object... args) {
        List<Long> values = db.queryForList(sql, Long.class, args);
        require(values.size() == 1, error);
        return values.get(0);
    }

    private static String parameter(String name) {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes
                ? ((ServletRequestAttributes) RequestContextHolder.getRequestAttributes()).getRequest().getParameter(name)
                : null;
    }

    private static Long user() {
        Long user = UserUtil.getCurrentRequestUserId();
        require(user != null && user > 0, "无法确认当前操作人");
        return user;
    }

    private static Long id(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,17}"), "仿真实例编号无效");
        return Long.valueOf(value);
    }

    private static String bounded(String value, int max, String error) {
        String trimmed = GeneralJdk21.value(value, "");
        require(trimmed.length() <= max && !trimmed.matches("(?s).*[\\x00-\\x1f\\x7f].*"), error);
        return trimmed;
    }

    static String string(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static String lower(String value) {
        return GeneralJdk21.value(value, "").toLowerCase(Locale.ROOT);
    }

    private static String detail(Long plan, Long build) {
        return "/theone-web/build/" + plan + "/" + build + "/planRunDetail";
    }

    private static String ok(String message, JSONObject result) {
        return response(ResponseObject.RESPONSE_CODE.SUCESS200, message, result);
    }

    private static String failure(String message) {
        return response(ResponseObject.RESPONSE_CODE.FAIL, message, null);
    }

    private static String response(ResponseObject.RESPONSE_CODE code, String message, JSONObject data) {
        return ResponseObject.tojson(result(code, message, data));
    }

    private static ResponseObject result(ResponseObject.RESPONSE_CODE code, String message, JSONObject result) {
        ResponseObject response = new ResponseObject();
        response.setCode(code.getValue());
        response.setMassage(message);
        if (result != null) response.setObj(result);
        return response;
    }
}
