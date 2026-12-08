package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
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
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static com.lvmama.ops.deploy.extra.Jdk21Simulation.string;
import static com.lvmama.ops.deploy.extra.Jdk21TestDeployment.require;

public final class Jdk21Product {
    static final String PLAN = "jdk21_prod_deploy";
    static final String RESTART = "jdk21_prod_restart";
    static final String STOP = "jdk21_prod_stop";
    static final String TYPE = "jdk21-managed-jar-product";
    static final String KONG_NONE = "NONE";
    static final String KONG_CREATE = "CREATE:";
    private static final String RESOURCE = "JDK21-PRODUCT-deploy-";

    private Jdk21Product() {}

    private static final class ReauthenticationRequired extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ReauthenticationRequired() {
            super("生产发布需要重新登录 TheOne，请登录后重新提交");
        }
    }

    public static synchronized ResponseObject route(OpsAppDeployFacade facade, Long appId, EnvTypes env,
                                                    String code, Long deployId) {
        if (!GeneralJdk21.enabled() || env != EnvTypes.PRODUCT || appId == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        try {
            Map<String, Object> version = selectedVersion(db, appId, code);
            if (version == null || version.get("request_id") == null) {
                verifyLegacyHandoff(db, appId, deployId);
                return null;
            }
            Long versionId = number(version, "id");
            Long sourceRequest = number(version, "request_id");
            require(!db.queryForList("SELECT b.id FROM to_plan p JOIN to_build b ON b.plan_id=p.id "
                    + "JOIN ops_simulation_release_request q ON q.id=p.object_id AND q.app_id=? "
                    + "JOIN to_action_run a ON a.build_id=b.id AND a.scene_resource_id=q.resource_id "
                    + "WHERE p.object_type=? AND q.id=? AND a.action_type_id=24 "
                    + "AND a.status IN ('SUCCESS','SUCCESS_RERUN_PASS') LIMIT 1",
                    Long.class, appId, Jdk21Simulation.PLAN, sourceRequest).isEmpty(),
                    "所选 JDK 21 制品尚未完成仿真发布");
            Long user = currentUser();
            ensureIdle(db, appId);
            OpsAppEntity app = GeneralJdk21.findApp(appId);
            require(app != null && app.getAppName() != null && app.getAppName().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}"),
                    "无法确认生产应用名称");
            String versionCode = string(version, "app_version_code");
            require(validCode(versionCode, appId), "JDK 21 生产版本号不合法");
            List<Map<String, Object>> targets = targets(db, appId, deployId);
            require(!targets.isEmpty(), "未找到该应用的生产实例");
            Long scene = Jdk21ResourceProperties.scene(db, "PRODUCT");
            Long type = Jdk21ResourceProperties.type(db, TYPE);
            require(db.queryForObject("SELECT COUNT(*) FROM to_resource_action WHERE resource_type_id=? AND is_valid='Y' "
                    + "AND script_type='GROOVY' AND script_content LIKE '%DeployJarAppWithJDK21.executeProduct(%' "
                    + "AND action_type_id IN (1,3,4,6,18,20,24,25)", Integer.class, type) == 8,
                    "JDK 21 生产动作尚未部署");
            require(db.queryForObject("SELECT COUNT(DISTINCT action_type_id) FROM to_resource_action "
                    + "WHERE resource_type_id=? AND is_valid='Y' AND action_type_id IN (1,3,4,6,18,20,24,25)",
                    Integer.class, type) == 8, "JDK 21 生产动作配置重复或缺失");
            String defaultUpstream = null;
            String managedRoute = null;
            for (Map<String, Object> target : targets) {
                Long id = number(target, "id");
                permitted(facade, appId, id);
                Long vm = number(target, "vm_id");
                require(db.queryForObject("SELECT COUNT(*) FROM to_vm WHERE id=? AND ip=? AND is_valid='Y'",
                        Integer.class, vm, string(target, "ip")) == 1, "生产实例与目标服务器不匹配");
                defaultUpstream = resolveTargetConfig(target, app.getAppName(), app.getHttpPort(), defaultUpstream);
                String kong = string(target, "kong_upstreams").trim();
                if (kong.startsWith(KONG_CREATE)) {
                    String path = kongRoutePath(kong);
                    require(managedRoute == null || managedRoute.equals(path), "同一应用的生产 Kong CREATE 路径必须一致");
                    managedRoute = path;
                } else if (!KONG_NONE.equals(kong)) {
                    upstreams(kong);
                }
                target.put("kong_upstreams", kong);
            }
            List<Long> resources = new ArrayList<Long>();
            for (Map<String, Object> target : targets) {
                resources.add(prepareResource(db, appId, scene, type, number(target, "id"), number(target, "vm_id"), user));
            }
            Long request = record(db, appId, versionId, versionCode, user, targets, resources);
            ToPlan plan = new ToPlan();
            plan.setSceneId(scene);
            plan.setObjectType(PLAN);
            plan.setObjectId(request);
            plan.setPlanName("JDK 21 生产部署 " + app.getAppName() + " " + versionCode);
            plan.setPlanContent(planSteps(resources));
            plan = SpringUtil.getBean(ToPlanService.class).save(plan);
            Long build = SpringUtil.getBean(PlanExecutor.class).buildPlan(plan.getId(), user);
            require(build != null && build > 0, "TheOne 未能创建 JDK 21 生产执行记录");
            JSONObject data = new JSONObject();
            data.put("buildId", build);
            data.put("detailUrl", detail(plan.getId(), build));
            return reply(ResponseObject.RESPONSE_CODE.SUCESS200, "已提交 JDK 21 生产部署，运行编号 " + build, data);
        } catch (ReauthenticationRequired e) {
            JSONObject data = new JSONObject();
            data.put("reauthenticationRequired", true);
            return reply(ResponseObject.RESPONSE_CODE.FAIL, e.getMessage(), data);
        } catch (IllegalArgumentException e) {
            return reply(ResponseObject.RESPONSE_CODE.FAIL, e.getMessage(), null);
        }
    }

    public static ResponseObject batchGuard(List<Long> apps, EnvTypes env, String code, String publishCode) {
        if (!GeneralJdk21.enabled() || env != EnvTypes.PRODUCT || apps == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        try {
            for (Long app : apps) {
                // The legacy batch API can select versions through a publish group instead of a version code.
                require(db.queryForObject("SELECT COUNT(*) FROM ops_app_version v "
                        + "JOIN ops_simulation_release_version s ON s.app_version_id=v.id "
                        + "WHERE v.app_id=? AND v.is_valid='Y' AND (v.publish_code=? OR v.app_version_code=?)",
                        Integer.class, app, publishCode, code) == 0,
                        "批量发布包含 JDK 21 制品，请为对应应用单独选择生产版本");
                verifyLegacyHandoff(db, app, null);
            }
            return null;
        } catch (IllegalArgumentException e) {
            return reply(ResponseObject.RESPONSE_CODE.FAIL, e.getMessage(), null);
        }
    }

    public static ResponseObject legacyLifecycle(Long deployId) {
        if (!GeneralJdk21.enabled() || deployId == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Long> apps = db.queryForList("SELECT app_id FROM ops_app_deploy WHERE id=? AND app_env='PRODUCT'",
                Long.class, deployId);
        if (apps.isEmpty()) return null;
        try {
            verifyLegacyHandoff(db, apps.get(0), deployId);
            return null;
        } catch (IllegalArgumentException e) {
            return reply(ResponseObject.RESPONSE_CODE.FAIL, e.getMessage(), null);
        }
    }

    public static synchronized ResponseObject lifecycle(OpsAppDeployFacade facade, Long deployId, boolean restart) {
        if (!GeneralJdk21.enabled() || deployId == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Long> apps = db.queryForList("SELECT app_id FROM ops_app_deploy WHERE id=? AND app_env='PRODUCT'",
                Long.class, deployId);
        if (apps.isEmpty()) return null;
        Long app = apps.get(0);
        try {
            Map<String, Object> release = publishedTarget(db, deployId);
            if (release == null) {
                verifyLegacyHandoff(db, app, deployId);
                return null;
            }
            Long user = currentUser();
            permitted(facade, app, deployId);
            ensureIdle(db, app);
            require(string(release, "sha256").matches("[a-f0-9]{64}"), "生产版本缺少已登记的制品校验和");
            String operation = restart ? "重启" : "停止";
            ToPlan plan = new ToPlan();
            plan.setSceneId(number(release, "scene_id"));
            plan.setObjectType(restart ? RESTART : STOP);
            plan.setObjectId(number(release, "id"));
            plan.setPlanName("JDK 21 生产" + operation + " (" + deployId + ")");
            plan.setPlanContent(Jdk21Simulation.lifecycleSteps(number(release, "resource_id"), restart));
            plan = SpringUtil.getBean(ToPlanService.class).save(plan);
            Long build = SpringUtil.getBean(PlanExecutor.class).buildPlan(plan.getId(), user);
            require(build != null && build > 0, "TheOne 未能创建生产" + operation + "记录");
            JSONObject result = new JSONObject();
            result.put("buildId", build);
            result.put("detailUrl", detail(plan.getId(), build));
            return reply(ResponseObject.RESPONSE_CODE.SUCESS200, "已提交 JDK 21 生产" + operation, result);
        } catch (IllegalArgumentException e) {
            return reply(ResponseObject.RESPONSE_CODE.FAIL, e.getMessage(), null);
        }
    }

    static Map<String, Object> publishedTarget(JdbcTemplate db, Long deploy) {
        List<Map<String, Object>> rows = db.queryForList("SELECT q.id,q.version_id,q.sha256,t.resource_id,r.scene_id "
                + "FROM ops_app_deploy d JOIN ops_jdk21_product_release_target t "
                + "ON t.deploy_id=d.id AND t.published_at IS NOT NULL "
                + "JOIN ops_jdk21_product_release q ON q.id=t.release_id AND q.app_id=d.app_id AND q.version_id=d.app_version_id "
                + "JOIN to_scene_resource r ON r.id=t.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                + "JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y' "
                + "JOIN to_resource_type rt ON rt.id=r.resource_type_id AND rt.resource_type_code=? AND rt.is_valid='Y' "
                + "JOIN to_vm h ON h.id=d.vm_id AND h.ip=d.ip AND h.is_valid='Y' "
                + "WHERE d.id=? AND d.app_env='PRODUCT' ORDER BY t.published_at DESC,q.id DESC LIMIT 1", TYPE, deploy);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Map<String, Object> selectedVersion(JdbcTemplate db, Long app, String code) {
        String sql = "SELECT v.id,v.app_version_code,s.request_id FROM ops_app_version v "
                + "LEFT JOIN ops_simulation_release_version s ON s.app_version_id=v.id AND s.code_version=v.app_version_code "
                + "WHERE v.app_id=? AND v.is_valid='Y'";
        List<Map<String, Object>> rows;
        if (code == null || code.isEmpty()) {
            rows = db.queryForList(sql + " ORDER BY v.create_time DESC,v.id DESC LIMIT 1", app);
        } else {
            rows = db.queryForList(sql + " AND v.app_version_code=? ORDER BY s.request_id IS NULL,v.id DESC", app, code);
        }
        if (rows.isEmpty() && code != null && !code.isEmpty()) {
            require(db.queryForObject("SELECT COUNT(*) FROM ops_simulation_release_version WHERE code_version=?",
                    Integer.class, code) == 0, "所选 JDK 21 制品不属于此生产应用");
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static List<Map<String, Object>> targets(JdbcTemplate db, Long app, Long deploy) {
        String sql = "SELECT d.id,d.vm_id,d.ip,c.port,c.kong_upstreams FROM ops_app_deploy d "
                + "LEFT JOIN ops_jdk21_product_config c ON c.deploy_id=d.id WHERE d.app_env='PRODUCT' AND d.app_id=?";
        return deploy == null ? db.queryForList(sql + " ORDER BY COALESCE(d.buid_seq,0),d.id", app)
                : db.queryForList(sql + " AND d.id=?", app, deploy);
    }

    private static void verifyLegacyHandoff(JdbcTemplate db, Long app, Long deploy) {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM ops_app_deploy d "
                + "JOIN ops_jdk21_product_release_target t ON t.deploy_id=d.id AND t.published_at IS NOT NULL "
                + "JOIN ops_jdk21_product_release q ON q.id=t.release_id AND q.app_id=d.app_id AND q.version_id=d.app_version_id "
                + "WHERE d.app_env='PRODUCT' AND d.app_id=? AND (? IS NULL OR d.id=?)",
                Integer.class, app, deploy, deploy);
        require(count == 0, "生产实例已使用 JDK 21 管理进程，回退旧版前须切换至旧启动方式");
        require(db.queryForObject("SELECT COUNT(*) FROM ops_jdk21_product_release q "
                + "JOIN to_plan p ON p.object_id=q.id AND p.object_type IN (?,?,?) JOIN to_build b ON b.plan_id=p.id "
                + "WHERE q.app_id=? AND b.status IN ('INIT','RUNNING') AND b.end_time IS NULL",
                Integer.class, PLAN, RESTART, STOP, app) == 0, "该应用已有 JDK 21 生产操作在运行");
    }

    private static void ensureIdle(JdbcTemplate db, Long app) {
        require(db.queryForObject("SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "LEFT JOIN ops_jdk21_product_release q ON p.object_type IN (?,?,?) AND q.id=p.object_id "
                + "LEFT JOIN ops_app_deploy d ON p.object_type='deploy_type' AND d.id=p.object_id AND d.app_env='PRODUCT' "
                + "WHERE p.scene_id IN (SELECT id FROM to_scene WHERE scene_type='PRODUCT' AND is_valid='Y') "
                + "AND b.status IN ('INIT','RUNNING') AND b.end_time IS NULL "
                + "AND (q.app_id=? OR d.app_id=? OR (p.object_type='app_type' AND p.object_id=?))",
                Integer.class, PLAN, RESTART, STOP, app, app, app) == 0, "该应用已有生产操作在运行");
    }

    static boolean validCode(String code, Long app) {
        return code != null && app != null && code.length() <= 168
                && code.matches("[0-9]{8}-[0-9]{6}-" + app + "-[A-Za-z0-9_.-]+");
    }

    static String resolveTargetConfig(Map<String, Object> target, String appName, String declaredPort, String defaultUpstream) {
        if (target.get("port") == null) target.put("port", applicationPort(declaredPort));
        long port = number(target, "port");
        require(port > 0 && port <= 65535, "生产实例端口无效");
        if (target.get("kong_upstreams") == null) {
            if (defaultUpstream == null) defaultUpstream = Jdk21TestKong.production().productionUpstream(appName);
            target.put("kong_upstreams", defaultUpstream);
        }
        return defaultUpstream;
    }

    private static int applicationPort(String declaredPort) {
        require(declaredPort != null && declaredPort.matches("[1-9][0-9]{0,4}"), "应用信息缺少有效的 HTTP 端口");
        int port = Integer.parseInt(declaredPort);
        require(port <= 65535, "应用信息的 HTTP 端口超出有效范围");
        return port;
    }

    static List<String> upstreams(String config) {
        List<String> names = new ArrayList<String>(Arrays.asList(config.split(",", -1)));
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i).trim();
            require(name.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,125}-upstream"), "生产 Kong upstream 名称无效");
            names.set(i, name);
        }
        require(names.size() <= 12 && new LinkedHashSet<String>(names).size() == names.size(),
                "生产 Kong upstream 配置过多或有重复");
        return names;
    }

    static String kongRoutePath(String config) {
        String path = config.substring(KONG_CREATE.length());
        require(path.length() <= 255 && path.matches("(?:/[A-Za-z0-9_-][A-Za-z0-9_.-]*)+"),
                "生产 Kong CREATE 需要明确的非根路由路径，例如 CREATE:/my-app");
        return path;
    }

    static String planSteps(List<Long> resources) {
        require(!resources.isEmpty(), "生产部署计划没有目标");
        List<String> actions = new ArrayList<String>();
        actions.add(resources.get(0) + "|20");
        for (Long target : resources) actions.addAll(Arrays.asList(target + "|1", target + "|18"));
        for (Long target : resources) {
            for (int action : new int[] {25,4,3,6,24}) actions.add(target + "|" + action);
        }
        return org.apache.commons.lang3.StringUtils.join(actions, ",JOIN,");
    }

    private static Long findResource(JdbcTemplate db, Long scene, Long type, Long deploy, Long vm) {
        List<Long> rows = db.queryForList("SELECT id FROM to_scene_resource WHERE scene_id=? AND resource_type_id=? "
                + "AND vm_id=? AND resource_name=? AND is_valid='Y'", Long.class, scene, type, vm, RESOURCE + deploy + "-" + vm);
        require(rows.size() <= 1, "生产实例的 JDK 21 资源重复");
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Long prepareResource(final JdbcTemplate db, final Long app, final Long scene, final Long type,
                                        final Long deploy, final Long vm, final Long user) {
        return new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute(new TransactionCallback<Long>() {
            public Long doInTransaction(TransactionStatus status) {
                require(db.queryForList("SELECT id FROM ops_app_deploy WHERE id=? AND app_id=? AND vm_id=? "
                        + "AND app_env='PRODUCT' FOR UPDATE", Long.class, deploy, app, vm).size() == 1,
                        "生产实例绑定已变化");
                Long resource = findResource(db, scene, type, deploy, vm);
                if (resource == null) resource = createResource(scene, type, deploy, vm, user);
                Jdk21ResourceProperties.inheritProduct(db, resource, scene, deploy, vm, app, user);
                Jdk21ResourceProperties.recordProductionVersion(db, resource,
                        Jdk21ResourceProperties.latestProductionVersion(db, app), user);
                return resource;
            }
        });
    }

    private static Long createResource(Long scene, Long type, Long deploy, Long vm, Long user) {
        ToSceneResource resource = new ToSceneResource();
        resource.setSceneId(scene);
        resource.setResourceTypeId(type);
        resource.setVmId(vm);
        resource.setResourceName(RESOURCE + deploy + "-" + vm);
        resource.setIsValid("Y");
        resource.setCreateTime(new Date());
        resource.setUpdateTime(resource.getCreateTime());
        resource.setCreatorId(user);
        return SpringUtil.getBean(SceneResourceService.class).save(resource).getId();
    }

    public static void initializeScaledNodes(List<OpsAppDeployEntity> nodes, OpsAppEntity app, EnvTypes env) {
        if (!GeneralJdk21.enabled() || env != EnvTypes.PRODUCT || nodes == null || nodes.isEmpty()
                || app == null || app.getId() == null || RequestContextHolder.getRequestAttributes() == null) return;
        Long user = UserUtil.getCurrentRequestUserId();
        if (user == null || user <= 0) return;
        Long appId = app.getId();
        JdbcTemplate db = Jdk21TestDeployment.db();
        if (!hasJdk21Archive(db, appId)) return;
        Long scene = Jdk21ResourceProperties.scene(db, "PRODUCT");
        Long type = Jdk21ResourceProperties.type(db, TYPE);
        for (OpsAppDeployEntity node : nodes) {
            require(node != null && node.getId() != null && node.getVmId() != null && appId.equals(node.getAppId())
                    && "PRODUCT".equals(node.getAppEnv()), "无法确认新增生产节点的参数绑定");
            prepareResource(db, appId, scene, type, node.getId(), node.getVmId(), user);
        }
    }

    public static Long configuration(Long app, Long deploy, boolean create) {
        require(GeneralJdk21.enabled() && app != null && deploy != null && app > 0 && deploy > 0,
                "无效的 JDK 21 生产实例");
        Long user = currentUser();
        permitted(SpringUtil.getBean(OpsAppDeployFacade.class), app, deploy);
        JdbcTemplate db = Jdk21TestDeployment.db();
        require(hasJdk21Archive(db, app), "该应用尚无 JDK 21 仿真归档");
        List<Map<String, Object>> targets = targets(db, app, deploy);
        require(targets.size() == 1, "未找到该应用的生产实例");
        Long vm = number(targets.get(0), "vm_id");
        Long scene = Jdk21ResourceProperties.scene(db, "PRODUCT");
        Long type = Jdk21ResourceProperties.type(db, TYPE);
        return create ? prepareResource(db, app, scene, type, deploy, vm, user) : findResource(db, scene, type, deploy, vm);
    }

    private static boolean hasJdk21Archive(JdbcTemplate db, Long app) {
        return !db.queryForList("SELECT v.id FROM ops_app_version v JOIN ops_simulation_release_version s "
                + "ON s.app_version_id=v.id AND s.code_version=v.app_version_code "
                + "WHERE v.app_id=? AND v.is_valid='Y' LIMIT 1", Long.class, app).isEmpty();
    }

    private static Long record(final JdbcTemplate db, final Long app, final Long version, final String code,
                               final Long user, final List<Map<String, Object>> targets, final List<Long> resources) {
        return new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute(new TransactionCallback<Long>() {
            public Long doInTransaction(TransactionStatus status) {
                GeneratedKeyHolder key = new GeneratedKeyHolder();
                db.update(new PreparedStatementCreator() {
                    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                        PreparedStatement insert = connection.prepareStatement("INSERT INTO ops_jdk21_product_release "
                                + "(app_id,version_id,code_version,user_id) VALUES (?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
                        insert.setLong(1, app);
                        insert.setLong(2, version);
                        insert.setString(3, code);
                        insert.setLong(4, user);
                        return insert;
                    }
                }, key);
                require(key.getKey() != null, "无法登记生产发布请求");
                Long id = key.getKey().longValue();
                for (int i = 0; i < targets.size(); i++) {
                    Map<String, Object> target = targets.get(i);
                    db.update("INSERT INTO ops_jdk21_product_release_target "
                            + "(release_id,deploy_id,resource_id,port,kong_upstreams) VALUES (?,?,?,?,?)",
                            id, target.get("id"), resources.get(i), target.get("port"), target.get("kong_upstreams"));
                }
                return id;
            }
        });
    }

    public static String actionLogPath(Long build, Long resource, Long action) {
        if (!GeneralJdk21.enabled() || build == null || resource == null || action == null) return null;
        return actionLogPath(Jdk21TestDeployment.db(), build, resource, action);
    }

    static String actionLogPath(JdbcTemplate db, Long build, Long resource, Long action) {
        Integer matches = db.queryForObject("SELECT COUNT(*) FROM to_build b "
                + "JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id "
                + "JOIN ops_jdk21_product_release_target t ON t.release_id=p.object_id AND t.resource_id=? "
                + "WHERE b.id=? AND p.object_type IN (?,?,?) AND FIND_IN_SET(?,b.description)>0",
                Integer.class, resource, build, PLAN, RESTART, STOP, resource + "|" + action);
        if (!Integer.valueOf(1).equals(matches)) return null;
        return "/opt/devops-jdk21-lab/phase-four/build-logs/" + build + "/" + resource + "/" + action;
    }

    static Map<String, Object> action(JdbcTemplate db, long build, long resource, Long vm, long action) {
        List<Map<String, Object>> rows = db.queryForList("SELECT q.*,t.deploy_id,t.port,t.kong_upstreams,b.description AS steps,p.object_type AS plan_type "
                + "FROM to_build b JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id "
                + "JOIN to_scene s ON s.id=p.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y' "
                + "JOIN ops_jdk21_product_release q ON q.id=p.object_id "
                + "JOIN ops_jdk21_product_release_target t ON t.release_id=q.id "
                + "JOIN ops_app_deploy d ON d.id=t.deploy_id AND d.app_id=q.app_id AND d.app_env='PRODUCT' "
                + "JOIN to_scene_resource r ON r.id=t.resource_id AND r.scene_id=s.id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                + "JOIN to_resource_type rt ON rt.id=r.resource_type_id AND rt.resource_type_code=? AND rt.is_valid='Y' "
                + "JOIN to_vm host ON host.id=r.vm_id AND host.ip=d.ip AND host.is_valid='Y' "
                + "JOIN ops_app_version v ON v.id=q.version_id AND v.app_id=q.app_id AND v.is_valid='Y' AND v.app_version_code=q.code_version "
                + "JOIN ops_simulation_release_version sv ON sv.app_version_id=v.id AND sv.code_version=v.app_version_code "
                + "WHERE p.object_type IN (?,?,?) AND b.id=? AND r.id=? AND host.id=? "
                + "AND ((p.object_type=? AND b.creator_id=q.user_id) OR (p.object_type<>? "
                + "AND t.published_at IS NOT NULL AND d.app_version_id=q.version_id)) "
                + "AND FIND_IN_SET(?,b.description)>0 "
                + "AND NOT EXISTS (SELECT 1 FROM ops_jdk21_product_release newer "
                + "JOIN to_plan np ON np.object_id=newer.id AND np.object_type IN (?,?,?) JOIN to_build nb ON nb.plan_id=np.id "
                + "WHERE newer.app_id=q.app_id AND nb.id>b.id "
                + "AND (np.object_type=? OR FIND_IN_SET(CONCAT(r.id,'|25'),nb.description)>0))",
                TYPE, PLAN, RESTART, STOP, build, resource, vm, PLAN, PLAN, resource + "|" + action,
                PLAN, RESTART, STOP, PLAN);
        require(rows.size() == 1, "此动作不属于目标实例当前的 JDK 21 生产计划");
        Map<String, Object> row = rows.get(0);
        if (!PLAN.equals(row.get("plan_type"))) {
            Map<String, Object> published = publishedTarget(db, number(row, "deploy_id"));
            require(published != null && number(row, "id").equals(number(published, "id")),
                    "生产实例已发布版本发生变化，请重新提交启停");
        }
        String expected = nextStep(db, build, string(row, "steps"));
        require((resource + "|" + action).equals(expected), "请从生产计划的第一个未完成步骤继续");
        return row;
    }

    static String nextStep(JdbcTemplate db, long build, String steps) {
        return nextStep(steps, db.queryForList("SELECT scene_resource_id,action_type_id,status "
                + "FROM to_action_run WHERE build_id=? ORDER BY id", build));
    }

    static String nextStep(String steps, List<Map<String, Object>> runs) {
        Map<String, String> latest = new HashMap<String, String>();
        for (Map<String, Object> run : runs) {
            latest.put(string(run, "scene_resource_id") + "|" + string(run, "action_type_id"), string(run, "status"));
        }
        for (String step : steps.split(",JOIN,", -1)) {
            require(step.matches("[1-9][0-9]*\\|[1-9][0-9]*"), "生产计划步骤无效");
            String status = latest.get(step);
            if (!"SUCCESS".equals(status) && !"SUCCESS_RERUN_PASS".equals(status)) return step;
        }
        return null;
    }

    public static synchronized String retry(Long planId, Long buildId, Long resourceId, Long actionId, boolean single,
                                            OpsAppDeployFacade facade) {
        if (!GeneralJdk21.enabled() || buildId == null) return null;
        JdbcTemplate db = Jdk21TestDeployment.db();
        List<Map<String, Object>> rows = db.queryForList("SELECT b.creator_id,b.end_time,p.id AS plan_id,r.vm_id "
                + "FROM to_build b JOIN to_plan p ON p.id=b.plan_id "
                + "LEFT JOIN to_scene_resource r ON r.id=? WHERE b.id=? AND p.object_type IN (?,?,?)",
                resourceId, buildId, PLAN, RESTART, STOP);
        if (rows.isEmpty()) return null;
        try {
            Map<String, Object> run = rows.get(0);
            Long actualPlan = number(run, "plan_id");
            require(resourceId != null && actionId != null && (single || actualPlan.equals(planId)), "生产重试参数无效");
            require(run.get("end_time") != null, "请等待当前生产运行结束");
            Long user = currentUser();
            require(user.equals(number(run, "creator_id")), "请由原生产发布操作人继续执行");
            Map<String, Object> target = action(db, buildId, resourceId, number(run, "vm_id"), actionId);
            permitted(facade, number(target, "app_id"), number(target, "deploy_id"));
            ensureIdle(db, number(target, "app_id"));
            BuildLogService logs = SpringUtil.getBean(BuildLogService.class);
            require(!logs.isPlanPending(actualPlan) && !logs.isResourceActionRunning(resourceId, actionId), "生产操作正在运行");
            if (single) SpringUtil.getBean(ResourceActionExecutor.class).buildResource(resourceId, actionId, user, buildId);
            else SpringUtil.getBean(PlanExecutor.class).resumePlan(actualPlan, user, buildId, resourceId, actionId);
            return String.valueOf(buildId);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    static void published(final JdbcTemplate db, final Map<String, Object> release, final Long vm) {
        new TransactionTemplate(Jdk21ResourceProperties.transactions()).execute(new TransactionCallback<Void>() {
            public Void doInTransaction(TransactionStatus status) {
                Long id = number(release, "id"), version = number(release, "version_id");
                require(db.queryForObject("SELECT id FROM ops_jdk21_product_release WHERE id=? FOR UPDATE", Long.class, id) != null,
                        "生产发布记录已变更");
                require(db.update("UPDATE ops_app_deploy SET app_version_id=?,app_last_deploy_time=NOW() "
                        + "WHERE id=? AND app_id=? AND vm_id=? AND app_env='PRODUCT'",
                        version, number(release, "deploy_id"), number(release, "app_id"), vm) == 1,
                        "生产实例版本记录更新失败");
                db.update("UPDATE ops_jdk21_product_release_target SET published_at=COALESCE(published_at,NOW()) "
                        + "WHERE release_id=? AND deploy_id=?", id, number(release, "deploy_id"));
                Jdk21ResourceProperties.refreshProductionVersions(db, number(release, "app_id"), number(release, "user_id"));
                if (db.queryForObject("SELECT COUNT(*) FROM ops_jdk21_product_release_target "
                        + "WHERE release_id=? AND published_at IS NULL", Integer.class, id) == 0) {
                    SpringUtil.getBean(OpsAppVersionService.class).changeVersionStatus(version, "product");
                }
                return null;
            }
        });
    }

    public static ResponseObject enrich(ResponseObject result, Long appId, String env) {
        if (!GeneralJdk21.enabled() || !"PRODUCT".equalsIgnoreCase(env) || result == null
                || result.getObj() == null || appId == null) return result;
        JSONObject data = (JSONObject) JSON.toJSON(result.getObj());
        JSONArray rows = data.getJSONArray("deployList");
        if (rows == null) return result;
        JdbcTemplate db = Jdk21TestDeployment.db();
        boolean hasArchive = hasJdk21Archive(db, appId);
        OpsAppEntity app = hasArchive ? GeneralJdk21.findApp(appId) : null;
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            Long deploy = row.getLong("deployId");
            if (hasArchive && deploy != null && deploy > 0) {
                if (app != null) Jdk21DeploymentLinks.attachProduct(db, app, deploy, row);
                JSONArray links = row.getJSONArray("resourceLinks");
                if (links == null) links = new JSONArray();
                JSONObject link = new JSONObject();
                link.put("linkName", "JDK 21 参数");
                link.put("linkUrl", "/theone-web/ops/jdk21/product/config?appId=" + appId + "&deployId=" + deploy);
                links.add(link);
                row.put("resourceLinks", links);
            }
            List<Map<String, Object>> builds = db.queryForList("SELECT b.id,p.id AS plan_id,p.object_type AS plan_type,b.status,b.end_time,"
                    + "b.description,t.resource_id,CASE WHEN t.published_at IS NOT NULL AND d.app_version_id=q.version_id "
                    + "THEN d.app_version_id ELSE NULL END AS app_version_id,at.action_type AS last_action_type,"
                    + "CAST(EXISTS (SELECT 1 FROM ops_jdk21_product_release_target pt "
                    + "JOIN ops_jdk21_product_release pq ON pq.id=pt.release_id "
                    + "WHERE pt.deploy_id=d.id AND pq.version_id=d.app_version_id AND pt.published_at IS NOT NULL) AS UNSIGNED) AS managed "
                    + "FROM ops_jdk21_product_release_target t JOIN ops_jdk21_product_release q ON q.id=t.release_id "
                    + "JOIN ops_app_deploy d ON d.id=t.deploy_id AND d.app_id=q.app_id AND d.app_env='PRODUCT' "
                    + "JOIN to_scene_resource r ON r.id=t.resource_id AND r.is_valid='Y' AND r.vm_id=d.vm_id "
                    + "LEFT JOIN to_action_type at ON at.id=r.last_action_type_id "
                    + "JOIN to_plan p ON p.object_id=q.id AND p.object_type IN (?,?,?) JOIN to_build b ON b.plan_id=p.id "
                    + "WHERE q.app_id=? AND t.deploy_id=? AND FIND_IN_SET(CONCAT(t.resource_id,'|25'),b.description)>0 "
                    + "ORDER BY b.id DESC LIMIT 1", PLAN, RESTART, STOP, appId, deploy);
            if (builds.isEmpty()) {
                Jdk21EnvironmentStatus.applyLegacyOperationStep(db, appId, row);
                continue;
            }
            Map<String, Object> build = builds.get(0);
            JSONObject release = Jdk21Simulation.cardStatus(build, db.queryForList(
                    "SELECT action_type_id,status FROM to_action_run WHERE build_id=? AND scene_resource_id=? ORDER BY id",
                    build.get("id"), build.get("resource_id")));
            release.put("managed", ((Number) build.get("managed")).intValue() != 0);
            row.put("productionRelease", release);
            for (String key : new String[]{"status","actionType","deployStep"}) row.put(key, release.getString(key));
            if (release.containsKey("httpStatus")) row.put("appHttpStatus", release.getInteger("httpStatus"));
        }
        result.setObj(data);
        return result;
    }

    static Long number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        require(value instanceof Number && ((Number) value).longValue() > 0, "生产发布绑定无效");
        return ((Number) value).longValue();
    }

    private static Long currentUser() {
        if (!SecurityUtils.getSubject().isAuthenticated()) throw new ReauthenticationRequired();
        require(RequestContextHolder.getRequestAttributes() != null, "无法确认当前生产发布操作人");
        Long user = UserUtil.getCurrentRequestUserId();
        require(user != null && user > 0, "无法确认当前生产发布操作人");
        return user;
    }

    private static void permitted(OpsAppDeployFacade facade, Long app, Long id) {
        OpsAppDeployEntity target = (OpsAppDeployEntity) SpringUtil.getBean(OpsAppDeployService.class).findOne(id);
        require(target != null && app.equals(target.getAppId()) && "PRODUCT".equals(target.getAppEnv())
                && facade.isPermitted(target, Boolean.TRUE), "无生产实例部署权限");
    }

    private static String detail(Long plan, Long build) {
        return "/theone-web/build/" + plan + "/" + build + "/planRunDetail";
    }

    private static ResponseObject reply(ResponseObject.RESPONSE_CODE code, String message, JSONObject data) {
        ResponseObject response = new ResponseObject();
        response.setCode(code.getValue());
        response.setMassage(message);
        if (data != null) response.setObj(data);
        return response;
    }
}
