package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.SaltExecScriptExecutor;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.vo.ScriptResult;
import org.springframework.jdbc.core.JdbcTemplate;


import javax.xml.bind.DatatypeConverter;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.lvmama.ops.deploy.extra.Jdk21TestDeployment.require;

public final class DeployJarAppWithJDK21 {
    static final String TEST_JOB = "JDK_21_Jar_TEST";
    static final String SIMULATION_JOB = "JDK_21_Jar_SIMULATION";
    private static final Path ROOT = Paths.get("/opt/devops-jdk21-lab");
    private static final Path STATE = ROOT.resolve("phase-three-state");
    private static final Path LOGS = ROOT.resolve("phase-four/build-logs");
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String SIMULATION_PUBLISHER = "/usr/local/libexec/theone-jdk21/publish-simulation-artifact.py";
    private static final String PRODUCT_PUBLISHER = "/usr/local/libexec/theone-jdk21/promote-product-artifact.py";
    private static final String SIMULATION_TAGGER = "/etc/jenkins/theone-jdk21-simulation-tag.py";

    private DeployJarAppWithJDK21() {}

    public static ScriptResult executeTest(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        return execute(props, vm, log, "TEST");
    }

    public static ScriptResult executeSimulation(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        return execute(props, vm, log, "SIMULATION");
    }

    public static ScriptResult executeProduct(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        return execute(props, vm, log, "PRODUCT");
    }

    private static ScriptResult execute(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log,
                                        String environment) {
        ScriptResult result = new ScriptResult();
        result.setExitStatus(1);
        try {
            String message;
            switch (environment) {
                case "PRODUCT": message = deployProduct(props, vm, log); break;
                case "SIMULATION": message = deploySimulation(props, vm, log); break;
                default: message = deploy(props, vm, log);
            }
            result.setExitStatus(0);
            result.setResultMsg(message);
            log.appendStrongFont(message);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.setErrorMsg("JDK 21 发布等待被中断，请核对目标机运行状态");
        } catch (IllegalArgumentException e) {
            result.setErrorMsg(e.getMessage());
        } catch (Exception e) {
            result.setErrorMsg("JDK 21 发布失败：" + e.getClass().getSimpleName());
        }
        return result;
    }

    private static String deployProduct(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log)
            throws IOException, InterruptedException {
        require(GeneralJdk21.enabled() && vm != null, "无法确认 JDK 21 生产目标");
        long action = log.getActionTypeId();
        long execution = number(props.get("_buildId"), "无效的 TheOne 执行编号");
        long resource = number(props.get("_sceneResourceId"), "无效的 TheOne 发布资源");
        JdbcTemplate db = Jdk21TestDeployment.db();
        Map<String, Object> release = Jdk21Product.action(db, execution, resource, vm.getId(), action);
        Long appId = Jdk21Product.number(release, "app_id");
        Long releaseId = Jdk21Product.number(release, "id");
        String code = Jdk21Simulation.string(release, "code_version");
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        String name = app == null ? null : app.getAppName();
        require(name != null && name.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}") && Jdk21Product.validCode(code, appId),
                "生产应用或制品编号无效");
        SaltExecScriptExecutor salt = SpringUtil.getBean(SaltExecScriptExecutor.class);
        String planType = Jdk21Simulation.string(release, "plan_type");
        boolean lifecycle = !Jdk21Product.PLAN.equals(planType);
        String runner = "/bin/echo " + quote(targetScript()) + " | base64 -d | THEONE_DEPLOY_ENV=PRODUCT "
                + "THEONE_JDK21_PRODUCT_DEPLOY_ID=" + Jdk21Product.number(release, "deploy_id")
                + (lifecycle ? " THEONE_JDK21_PRODUCT_LIFECYCLE=1" : "") + " /bin/bash -s -- ";
        String target = quote(name) + " " + execution;
        Long port = Jdk21Product.number(release, "port");
        String sha = Jdk21Simulation.string(release, "sha256");
        if (lifecycle) {
            return productLifecycle(planType, action, release, salt, runner, target, execution,
                    resource, props, vm, log, app);
        }
        switch ((int) action) {
            case 20:
                List<String> registered = db.queryForList("SELECT DISTINCT sha256 FROM ops_jdk21_product_release "
                        + "WHERE app_id=? AND version_id=? AND sha256 IS NOT NULL",
                        String.class, appId, release.get("version_id"));
                require(registered.size() <= 1 && (registered.isEmpty() || registered.get(0).matches("[a-f0-9]{64}")),
                        "这个生产版本的已登记 SHA-256 不一致");
                String pin = registered.isEmpty() ? "" : " " + quote(registered.get(0));
                String output = background(salt, "", "/usr/bin/python3 " + PRODUCT_PUBLISHER + " promote-product "
                                + appId + " " + quote(name) + " " + quote(code) + pin + " && echo JDK21_TARGET_SUCCESS",
                        execution, resource, "product-package", props, Jdk21Simulation.artifactRepository(db), log);
                Matcher digest = Pattern.compile("(?m)^JDK21_PRODUCT_ARTIFACT ([a-f0-9]{64})$").matcher(output);
                require(digest.find(), "制品服务器未确认生产归档");
                String expected = digest.group(1);
                db.update("UPDATE ops_jdk21_product_release SET sha256=? WHERE id=? AND sha256 IS NULL", expected, releaseId);
                require(expected.equals(db.queryForObject("SELECT sha256 FROM ops_jdk21_product_release WHERE id=?",
                        String.class, releaseId)), "生产归档 SHA-256 与本次发布不一致");
                return "生产归档已校验，可复用制品 " + code;
            case 1:
                return remote(salt, runner, productInstallArguments(target, port, app.getWebName(),
                        Jdk21ResourceProperties.productRuntime(db, resource)), props, vm, log);
            case 18:
                require(sha.matches("[a-f0-9]{64}"), "生产制品尚未完成归档校验");
                background(salt, runner, "product-sync " + target + " " + appId + " "
                                + Jdk21Product.number(release, "version_id") + " " + quote(code) + " " + quote(sha) + " " + port,
                        execution, resource, "product-sync", props, vm, log);
                remote(salt, runner, "pre-cutover " + target, props, vm, log);
                return productKong(release, vm, app, "check", true) + "，生产制品和 prod 启动配置已就绪";
            case 25:
                remote(salt, runner, "pre-cutover " + target, props, vm, log);
                return productKong(release, vm, app, "pull-out", true);
            case 4:
                return background(salt, runner, "stop " + target, execution, resource, "stop", props, vm, log);
            case 3:
                try {
                    return background(salt, runner, "start " + target, execution, resource, "start", props, vm, log);
                } catch (IllegalArgumentException failure) {
                    try {
                        require(remote(salt, runner, "product-rollback-verified " + target, props, vm, log)
                                .contains("JDK21_TARGET_VERIFIED"), "回滚版本健康检查未通过");
                        log.appendStrongFont(productKong(release, vm, app, "push-in", false) + "，已恢复原 JDK 21 生产版本。请重新提交发布");
                    } catch (RuntimeException rollback) {
                        throw new IllegalArgumentException(failure.getMessage() + "。未确认旧版本恢复，请检查节点状态", failure);
                    }
                    throw failure;
                }
            case 6:
                return verifyProduct(salt, runner, target, props, vm, log);
            case 24:
                verifyProduct(salt, runner, target, props, vm, log);
                String restored = productKong(release, vm, app, "push-in", true);
                require(remote(salt, runner, "finish " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "生产发布完成前的健康检查未通过");
                Jdk21Product.published(db, release, vm.getId());
                return restored + "；JDK 21 / prod " + code + " 发布完成";
            default: throw new IllegalArgumentException("无效的 JDK 21 生产动作");
        }
    }

    static String productInstallArguments(String target, Long port, String webName, List<String> properties) {
        StringBuilder command = new StringBuilder("install ").append(target).append(' ').append(port)
                .append(' ').append(quote(productContext(webName)));
        for (String value : properties) command.append(' ').append(quote(value));
        return command.toString();
    }

    private static String productContext(String webName) {
        String context = GeneralJdk21.value(webName, "").trim().replaceFirst("/$", "");
        require(context.matches("(?:/[A-Za-z0-9_.-]+)*"), "生产应用的访问路径无效");
        return context;
    }

    private static String productLifecycle(String plan, long action, Map<String, Object> release,
                                           SaltExecScriptExecutor salt, String runner, String target,
                                           long execution, long resource, Map<String, String> props, ToVm vm,
                                           SceneResourceActionLogFileAppender log, OpsAppEntity app) throws InterruptedException {
        boolean restart = Jdk21Product.RESTART.equals(plan);
        require(restart || Jdk21Product.STOP.equals(plan), "无效的生产启停计划");
        String sha = Jdk21Simulation.string(release, "sha256");
        require(sha.matches("[a-f0-9]{64}"), "生产版本缺少已登记的制品校验和");
        remote(salt, runner, "product-lifecycle-preflight " + target + " " + Jdk21Product.number(release, "version_id")
                + " " + sha + " " + Jdk21Product.number(release, "port") + (restart ? " restart" : " stop"), props, vm, log);
        switch ((int) action) {
            case 25:
                return productKong(release, vm, app, "pull-out", false);
            case 4:
                return background(salt, runner, (restart ? "restart-stop " : "stop-current ") + target,
                        execution, resource, "stop", props, vm, log);
            case 3:
                require(restart, "当前计划不能启动生产实例");
                return background(salt, runner, "restart-start " + target, execution, resource, "start", props, vm, log);
            case 24:
                require(restart, "当前计划不能挂回生产流量");
                require(remote(salt, runner, "restart-verify " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "生产实例重启后的健康检查未通过");
                String restored = productKong(release, vm, app, "push-in", false);
                require(remote(salt, runner, "restart-finish " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "生产实例重启完成前的健康检查未通过");
                return restored + "；当前 JDK 21 版本已重启";
            default:
                throw new IllegalArgumentException("无效的 JDK 21 生产启停动作");
        }
    }

    private static String verifyProduct(SaltExecScriptExecutor salt, String runner, String target,
                                        Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        require(remote(salt, runner, "verify-release " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                "生产实例的 JDK、制品或健康检查未通过");
        return "生产实例 JDK 21、制品和健康检查均已通过";
    }

    private static String productKong(Map<String, Object> release, ToVm vm, OpsAppEntity app, String action,
                                      boolean provision) {
        String config = Jdk21Simulation.string(release, "kong_upstreams");
        if (Jdk21Product.KONG_NONE.equals(config)) return "生产实例已配置为跳过 Kong";
        Jdk21TestKong kong = Jdk21TestKong.production();
        int port = Jdk21Product.number(release, "port").intValue();
        if (config.startsWith(Jdk21Product.KONG_CREATE)) {
            String context = productContext(app.getWebName());
            return kong.updateManagedProduction(app.getAppName(), context.isEmpty() ? "/" : context,
                    Jdk21Product.kongRoutePath(config), vm.getIp(), port, action, provision);
        }
        return kong.updateProduction(Jdk21Product.upstreams(config), vm.getIp(), port, action);
    }

    private static String deploy(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log)
            throws IOException, InterruptedException {
        require(GeneralJdk21.enabled() && vm != null, "无法确认 JDK 21 发布目标");
        long action = log.getActionTypeId();
        long executionId = number(props.get("_buildId"), "无效的 TheOne 执行编号");
        long resourceId = number(props.get("_sceneResourceId"), "无效的 TheOne 发布资源");
        require("TEST".equalsIgnoreCase(vm.getGroup()), "JDK 21 TEST 发布目标不属于 TEST");
        List<Map<String, Object>> records = Jdk21TestDeployment.db().queryForList(
                "SELECT p.object_id AS config_id,p.object_type AS plan_type,b.creator_id AS user_id,b.description AS steps FROM to_build b "
                + "JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id "
                + "JOIN to_scene_resource r ON r.id=? AND r.scene_id=p.scene_id AND r.vm_id=? AND r.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' "
                + "WHERE b.id=? AND p.object_type IN (?,?,?) AND FIND_IN_SET(?, b.description)>0 "
                + "AND r.resource_name=CONCAT(?,p.object_id,'-',r.vm_id)",
                resourceId, vm.getId(), Jdk21TestDeployment.RESOURCE_TYPE, executionId, Jdk21TestDeployment.PLAN_TYPE,
                Jdk21TestDeployment.RESTART_TYPE, Jdk21TestDeployment.STOP_TYPE,
                resourceId + "|" + action, Jdk21TestDeployment.RESOURCE_NAME);
        require(records.size() == 1, "此动作必须由当前测试实例的 JDK 21 部署计划执行");
        Map<String, Object> record = records.get(0);
        Long configId = ((Number) record.get("config_id")).longValue();
        OpsAppInstanceConfig config = GeneralJdk21.findConfig(configId);
        require(matchesTarget(config, vm), "发布目标已变化，请按新配置重新部署");
        Long appId = config.getAppId();
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        String appName = app == null ? "" : app.getAppName();
        require(appName != null && appName.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}"), "应用名不能映射到目标机的发布目录");
        String script = targetScript();
        SaltExecScriptExecutor salt = SpringUtil.getBean(SaltExecScriptExecutor.class);
        String runner = "/bin/echo " + quote(script) + " | base64 -d | "
                + nonProductionRuntimeProperties(props, Jdk21TestDeployment.db(), resourceId, false) + "/bin/bash -s -- ";
        String appArg = quote(appName);
        String target = appArg + " " + executionId;
        String planType = String.valueOf(record.get("plan_type"));
        if (!Jdk21TestDeployment.PLAN_TYPE.equals(planType)) {
            return lifecycle(planType, action, appName, salt, runner, target, executionId, resourceId, props, vm, log);
        }
        Path receipt = LOGS.resolve(Long.toString(executionId)).resolve(Long.toString(resourceId)).resolve("jdk21-artifact.json");

        switch ((int) action) {
            case 1: return remote(salt, runner, nonProductionInstallArguments(app, "", ""), props, vm, log);
            case 8: return remote(salt, runner, "flume " + target, props, vm, log);
            case 19: return remote(salt, runner, "anchor " + target, props, vm, log);
            case 5: return remote(salt, runner, "configuration " + target, props, vm, log);
            case 20: return remote(salt, runner, "center " + target, props, vm, log);
            case 11:
                JSONObject artifact;
                if (Files.isRegularFile(receipt)) {
                    artifact = readReceipt(receipt, config);
                } else {
                    remote(salt, runner, "preflight " + appArg, props, vm, log);
                    artifact = build(record, config, configId, appId, vm, log);
                    saveReceipt(receipt, artifact);
                }
                if (!hasAction(String.valueOf(record.get("steps")), resourceId, 18)) {
                    sync(salt, runner, target, artifact, executionId, resourceId, props, vm, log);
                }
                String packageVersion = artifact.getString("packageVersion");
                return receiptJob(artifact) + " #" + artifact.getLongValue("build") + " 构建成功，Git " + artifact.getString("commit")
                        + (packageVersion == null ? "" : "，制品目录 " + artifact.getString("directory") + "/" + packageVersion);
            case 18:
                JSONObject staged = readReceipt(receipt, config);
                sync(salt, runner, target, staged, executionId, resourceId, props, vm, log);
                return "已拉取并核验 Jenkins #" + staged.getLongValue("build") + " 的制品";
            case 25:
                readReceipt(receipt, config);
                return kong(appName, false, salt, runner, props, vm, log);
            case 4:
                readReceipt(receipt, config);
                return background(salt, runner, "stop " + target, executionId, resourceId, "stop", props, vm, log);
            case 3:
                readReceipt(receipt, config);
                return background(salt, runner, "start " + target, executionId, resourceId, "start", props, vm, log);
            case 24:
                JSONObject installed = readReceipt(receipt, config);
                String version = releaseName(installed);
                require(remote(salt, runner, "verify-release " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "发布任务退出后的健康检查未通过");
                String message = kong(appName, true, salt, runner, props, vm, log);
                String verified = remote(salt, runner, "finish " + target, props, vm, log);
                require(verified.contains("JDK21_TARGET_VERIFIED"), "发布任务退出后的健康检查未通过");
                return message + "；JDK 21 TEST " + version + " 健康检查 UP";
            default: throw new IllegalArgumentException("无效的 JDK 21 原生发布动作：" + action);
        }
    }

    private static String deploySimulation(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log)
            throws IOException, InterruptedException {
        require(GeneralJdk21.enabled() && vm != null, "无法确认 JDK 21 仿真目标");
        long action = log.getActionTypeId();
        long execution = number(props.get("_buildId"), "无效的 TheOne 执行编号");
        long resource = number(props.get("_sceneResourceId"), "无效的 TheOne 发布资源");
        JdbcTemplate db = Jdk21TestDeployment.db();
        Map<String, Object> record = Jdk21Simulation.action(db, execution, resource, vm.getId(), action);
        require(record != null, "此动作必须由绑定该目标的 JDK 21 仿真计划执行");
        JSONObject source = JSON.parseObject(Jdk21Simulation.string(record, "validated_source"));
        requireArtifactMapping(source);
        Long appId = ((Number) record.get("app_id")).longValue();
        Long deployId = ((Number) record.get("deploy_id")).longValue();
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        String appName = app == null ? "" : app.getAppName();
        require(appName != null && appName.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}"), "仿真应用名无效");
        SaltExecScriptExecutor salt = SpringUtil.getBean(SaltExecScriptExecutor.class);
        String runner = "/bin/echo " + quote(targetScript()) + " | base64 -d | THEONE_DEPLOY_ENV=SIMULATION "
                + nonProductionRuntimeProperties(props, db, resource, true) + "/bin/bash -s -- ";
        String target = quote(appName) + " " + execution;
        String planType = Jdk21Simulation.string(record, "plan_type");
        if (!Jdk21Simulation.PLAN.equals(planType)) {
            return lifecycle(planType, action, appName, salt, runner, target, execution, resource, props, vm, log);
        }
        Path receipt = LOGS.resolve(Long.toString(execution)).resolve(Long.toString(resource)).resolve("jdk21-artifact.json");
        String repository = Jdk21Simulation.string(record, "repository"), pom = Jdk21Simulation.string(record, "pom");
        String ref = source.getString("ref");
        switch ((int) action) {
            case 1: return remote(salt, runner, simulationInstallArguments(db, app, appId), props, vm, log);
            case 8: return remote(salt, runner, "flume " + target, props, vm, log);
            case 19: return remote(salt, runner, "anchor " + target, props, vm, log);
            case 5: return remote(salt, runner, "configuration " + target, props, vm, log);
            case 20: return remote(salt, runner, "center " + target, props, vm, log);
            case 11:
                if (!Files.isRegularFile(receipt)) {
                    remote(salt, runner, "preflight " + quote(appName), props, vm, log);
                    JSONObject artifact = build(source, record, deployId, appId, vm, log, repository, ref, pom, "SIMULATION");
                    require(Jdk21Simulation.action(db, execution, resource, vm.getId(), action) != null,
                            "构建期间仿真目标已变化");
                    saveReceipt(receipt, artifact);
                }
                JSONObject built = readReceipt(receipt, appId, repository, ref, pom, true);
                require(source.getString("commit").equals(built.getString("commit")), "仿真制品提交与本次校验不一致");
                String code = built.getString("codeVersion");
                String operator = built.getString("operator");
                if (code == null) {
                    operator = Jdk21Simulation.releaseOperator(db, record);
                    code = Jdk21Simulation.legacyCodeVersion(appName, appId, built.getString("packageVersion"), ref, operator);
                    built.put("codeVersion", code);
                    built.put("operator", operator);
                    saveReceipt(receipt, built);
                }
                built.put("appName", appName);
                String argument = DatatypeConverter.printBase64Binary(built.toJSONString().getBytes(UTF8))
                        .replace('+', '-').replace('/', '_');
                String published = remote(salt, "", "/usr/bin/python3 " + SIMULATION_PUBLISHER + " " + quote(argument),
                        props, Jdk21Simulation.artifactRepository(db), log);
                String folder = "/data/devops/buildpkg/sim/" + appName + code + "_zoom";
                require(published.contains("JDK21_SIMULATION_ARTIFACT " + folder), "制品服务器未确认仿真归档");
                publishTag(db, salt, props, log, execution, resource, appId, ref, code, built.getString("commit"));
                Long versionId = Jdk21Simulation.registerVersion(db, record, code, operator);
                return receiptJob(built) + " #" + built.getLongValue("build") + " code_version=" + code
                        + " Codeup tag 已确认，版本记录 " + versionId + " 制品 " + folder + "/" + appName + "/" + appName + "-exec.jar";
            case 18:
                JSONObject artifact = readReceipt(receipt, appId, repository, ref, pom, true);
                Jdk21Simulation.versionId(db, record, artifact.getString("codeVersion"));
                sync(salt, runner, target, artifact, execution, resource, props, vm, log);
                return "已拉取并核验 Jenkins #" + artifact.getLongValue("build") + " 的仿真制品";
            case 25:
                remote(salt, runner, "pre-cutover " + target, props, vm, log);
                return kong(appName, false, salt, runner, props, vm, log, true);
            case 4: return background(salt, runner, "stop " + target, execution, resource, "stop", props, vm, log);
            case 3: return background(salt, runner, "start " + target, execution, resource, "start", props, vm, log);
            case 24:
                JSONObject activated = readReceipt(receipt, appId, repository, ref, pom, true);
                Long activeVersion = Jdk21Simulation.versionId(db, record, activated.getString("codeVersion"));
                require(remote(salt, runner, "verify-release " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "仿真发布健康检查未通过");
                String message = kong(appName, true, salt, runner, props, vm, log, true);
                require(remote(salt, runner, "finish " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "仿真发布健康检查未通过");
                db.update("UPDATE ops_app_deploy SET app_version_id=? WHERE id=? AND app_id=? AND app_env='SIMULATION' AND vm_id=?",
                        activeVersion, deployId, appId, vm.getId());
                return message + "；JDK 21 仿真健康检查 UP";
            default: throw new IllegalArgumentException("无效的 JDK 21 仿真发布动作");
        }
    }

    private static String simulationInstallArguments(JdbcTemplate db, OpsAppEntity app, Long appId) {
        List<Map<String, Object>> heap = db.queryForList(
                "SELECT p.prop_name,LOWER(TRIM(v.config_value)) AS heap FROM ops_app_instance_config c "
                + "JOIN to_scene_resource r ON r.resource_name=CONCAT(?,c.id,'-',r.vm_id) AND r.is_valid='Y' "
                + "AND FIND_IN_SET(CAST(r.vm_id AS CHAR),c.vm_id)>0 "
                + "JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='TEST' AND s.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' "
                + "JOIN to_resource_prop p ON p.resource_type_id=t.id AND p.is_valid='Y' AND p.prop_name IN ('Xms','Xmx') "
                + "JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=p.id AND v.is_valid='Y' "
                + "WHERE c.app_id=? AND c.app_type='app' AND c.jdk_version IN ('JDK21','21') AND TRIM(v.config_value)<>'' "
                + "GROUP BY p.prop_name,LOWER(TRIM(v.config_value))", Jdk21TestDeployment.RESOURCE_NAME,
                Jdk21TestDeployment.RESOURCE_TYPE, appId);
        return nonProductionInstallArguments(app, sharedTestHeap(heap, "Xms"), sharedTestHeap(heap, "Xmx"));
    }

    private static String nonProductionInstallArguments(OpsAppEntity app, String xms, String xmx) {
        String port = GeneralJdk21.value(app.getHttpPort(), "");
        String context = GeneralJdk21.value(app.getWebName(), "").replaceFirst("/$", "");
        return "install " + quote(app.getAppName()) + " " + quote(port) + " " + quote(context)
                + " " + quote(xms) + " " + quote(xmx);
    }

    private static String sharedTestHeap(List<Map<String, Object>> rows, String field) {
        String value = "";
        for (Map<String, Object> row : rows) {
            if (!field.equalsIgnoreCase((String) row.get("prop_name"))) continue;
            String size = Jdk21Simulation.string(row, "heap");
            if (!size.matches("[1-9][0-9]{0,8}[kmg]") || (!value.isEmpty() && !value.equals(size))) return "";
            value = size;
        }
        return value;
    }

    private static void publishTag(JdbcTemplate db, SaltExecScriptExecutor salt, Map<String, String> props,
                                   SceneResourceActionLogFileAppender log, long execution, long resource,
                                   Long appId, String ref, String code, String commit) throws InterruptedException {
        JSONObject request = new JSONObject();
        request.put("appId", appId);
        request.put("ref", ref);
        request.put("codeVersion", code);
        request.put("commit", commit);
        String argument = DatatypeConverter.printBase64Binary(request.toJSONString().getBytes(UTF8))
                .replace('+', '-').replace('/', '_');
        String result = background(salt, "", "/sbin/runuser -u jenkins -- /usr/bin/python3 " + SIMULATION_TAGGER
                        + " " + quote(argument) + " && echo JDK21_TARGET_SUCCESS",
                execution, resource, "tag", props, Jdk21Simulation.tagHost(db), log);
        require(result.contains("JDK21_SIMULATION_TAG " + code + " " + commit + " "),
                "Jenkins 未确认 Codeup 仿真发布 tag");
    }

    private static String lifecycle(String planType, long action, String appName, SaltExecScriptExecutor salt,
                                    String runner, String target, long executionId, long resourceId,
                                    Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log)
            throws InterruptedException {
        boolean restart = Jdk21TestDeployment.RESTART_TYPE.equals(planType) || Jdk21Simulation.RESTART.equals(planType);
        boolean simulation = Jdk21Simulation.RESTART.equals(planType) || Jdk21Simulation.STOP.equals(planType);
        switch ((int) action) {
            case 25:
                if (simulation) remote(salt, runner, "lifecycle-preflight " + quote(appName), props, vm, log);
                return kong(appName, false, salt, runner, props, vm, log, simulation);
            case 4:
                return background(salt, runner, (restart ? "restart-stop " : "stop-current ") + target,
                        executionId, resourceId, "stop", props, vm, log);
            case 3:
                require(restart, "当前计划不能启动应用");
                return background(salt, runner, "restart-start " + target, executionId, resourceId, "start", props, vm, log);
            case 24:
                require(restart, "当前计划不能执行 PushIn");
                require(remote(salt, runner, "restart-verify " + target, props, vm, log).contains("JDK21_TARGET_VERIFIED"),
                        "重启任务退出后的健康检查未通过");
                String message = kong(appName, true, salt, runner, props, vm, log, simulation);
                String verified = remote(salt, runner, "restart-finish " + target, props, vm, log);
                require(verified.contains("JDK21_TARGET_VERIFIED"), "重启任务退出后的健康检查未通过");
                return message + "；当前 JDK 21 版本健康检查 UP";
            default: throw new IllegalArgumentException("无效的 JDK 21 启停动作：" + action);
        }
    }

    private static boolean hasAction(String steps, long resourceId, long action) {
        return ("," + steps + ",").contains("," + resourceId + "|" + action + ",");
    }

    private static JSONObject build(Map<String, Object> record, OpsAppInstanceConfig config, Long configId,
                                    Long appId, ToVm vm, SceneResourceActionLogFileAppender log)
            throws IOException, InterruptedException {
        String repository = config.getVersionControlUrl();
        String ref = config.getVersionControlName();
        String pom = config.getRootPom();
        JSONObject source = GeneralJdk21.testDeploymentCheck(repository, ref, pom, appId);
        String error = GeneralJdk21.validationError(source);
        require(error == null, error);
        JSONObject artifact = build(source, record, configId, appId, vm, log, repository, ref, pom, "TEST");
        OpsAppInstanceConfig current = GeneralJdk21.findConfig(configId);
        require(matchesTarget(current, vm) && appId.equals(current.getAppId())
                && same(repository, current.getVersionControlUrl()) && same(ref, current.getVersionControlName())
                && same(pom, current.getRootPom()), "构建期间测试实例配置已变更，请按新配置重新部署");
        Jdk21TestDeployment.requireTestHost(vm.getIp());
        return artifact;
    }

    static void requireArtifactMapping(JSONObject source) {
        require(source != null, "缺少已校验的构建配置");
        String archive = source.getString("artifact"), directory = source.getString("artifactDirectory");
        require(safePath(archive) && archive.endsWith(".jar") && safePath(directory),
                "该应用、仓库和分支尚未登记 JDK 21 Jenkins 制品");
        String commit = source.getString("commit");
        String branch = source.getString("ref");
        require(commit != null && commit.matches("[0-9a-f]{40}") && branch != null
                && branch.matches("refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}"), "无法确认 Jenkins 构建所用的 Git 提交");
    }

    private static JSONObject build(JSONObject source, Map<String, Object> record, Long configId, Long appId,
                                    ToVm vm, SceneResourceActionLogFileAppender log, String repository,
                                    String ref, String pom, String environment) throws IOException, InterruptedException {
        requireArtifactMapping(source);
        String archive = source.getString("artifact"), directory = source.getString("artifactDirectory");
        String commit = source.getString("commit"), branch = source.getString("ref");
        JSONObject payload = new JSONObject();
        boolean simulation = "SIMULATION".equals(environment);
        String job = jobFor(simulation);
        payload.put("operator", "theone-" + environment.toLowerCase(java.util.Locale.ROOT) + "-"
                + number(String.valueOf(record.get("user_id")), "无效的发布用户"));
        payload.put("appId", appId);
        long buildConfig = simulation ? 0L : configId;
        payload.put("configId", buildConfig);
        payload.put("environment", environment);
        payload.put("artifact", archive);
        payload.put("repository", source.getString("repository"));
        payload.put("ref", branch);
        payload.put("validatedCommit", commit);
        String run = submitBuild(payload);
        log.appendStrongFont("Jenkins " + job + " 构建提交 " + run + "，目标 " + vm.getIp());
        JSONObject built = waitForBuild(run, appId, buildConfig, archive, branch, job);
        long buildNumber = number(built.getString("buildNumber"), "无效的 Jenkins 构建编号");
        String buildResource = built.getString("resourceId");
        require(buildResource != null && buildResource.matches("[0-9]{0,18}"), "无效的 Jenkins 构建资源标识");
        String packageVersion = built.getString("packageVersion");
        require(packageVersion != null && packageVersion.matches("[0-9]{14}"), "Jenkins 未返回本次构建的制品时间目录");

        JSONObject artifact = new JSONObject();
        artifact.put("appId", appId);
        artifact.put("jenkinsJob", job);
        artifact.put("build", buildNumber);
        artifact.put("commit", commit);
        artifact.put("branch", branch);
        artifact.put("directory", directory);
        artifact.put("packageVersion", packageVersion);
        artifact.put("jar", archive.substring(archive.lastIndexOf('/') + 1));
        artifact.put("resource", buildResource);
        artifact.put("sourceRepository", repository);
        artifact.put("sourceRef", ref);
        artifact.put("sourcePom", pom);
        return artifact;
    }

    static String jobFor(boolean simulation) {
        return simulation ? SIMULATION_JOB : TEST_JOB;
    }

    static String receiptJob(JSONObject artifact) {
        String job = artifact.getString("jenkinsJob");
        require(job == null || Jdk21Routing.JOB.equals(job) || TEST_JOB.equals(job) || SIMULATION_JOB.equals(job),
                "无法确认 Jenkins 构建作业");
        return job == null ? Jdk21Routing.JOB : job;
    }

    static String releaseName(JSONObject artifact) {
        String job = receiptJob(artifact);
        String prefix = TEST_JOB.equals(job) ? "test-" : SIMULATION_JOB.equals(job) ? "simulation-" : "";
        return "jenkins-" + prefix + artifact.getLongValue("build") + "-" + artifact.getString("commit").substring(0, 12);
    }

    private static JSONObject readReceipt(Path file, OpsAppInstanceConfig config) throws IOException {
        return readReceipt(file, config.getAppId(), config.getVersionControlUrl(), config.getVersionControlName(),
                config.getRootPom(), false);
    }

    private static JSONObject readReceipt(Path file, Long appId, String repository, String ref, String pom,
                                          boolean simulation) throws IOException {
        require(Files.isRegularFile(file) && Files.size(file) <= 32 * 1024, "当前运行缺少已验证的 Jenkins 构建记录");
        JSONObject artifact = JSON.parseObject(new String(Files.readAllBytes(file), UTF8));
        String job = receiptJob(artifact);
        require(Jdk21Routing.JOB.equals(job) || jobFor(simulation).equals(job), "构建作业与部署环境不一致");
        require(appId.equals(artifact.getLong("appId"))
                && same(repository, artifact.getString("sourceRepository"))
                && same(ref, artifact.getString("sourceRef"))
                && same(pom, artifact.getString("sourcePom")), "部署期间应用配置已改变");
        return artifact;
    }

    private static void saveReceipt(Path file, JSONObject artifact) throws IOException {
        Path staged = Files.createTempFile(file.getParent(), "jdk21-", ".json");
        try {
            Files.write(staged, artifact.toJSONString().getBytes(UTF8));
            Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(staged); }
    }

    private static void sync(SaltExecScriptExecutor salt, String runner, String target, JSONObject artifact,
                             long executionId, long resourceId, Map<String, String> props, ToVm vm,
                             SceneResourceActionLogFileAppender log) throws InterruptedException {
        String version = artifact.getString("packageVersion");
        String args = "sync " + target + " " + artifact.getLongValue("appId") + " " + artifact.getLongValue("build")
                + " " + quote(artifact.getString("commit")) + " " + quote(artifact.getString("branch"))
                + " " + quote(artifact.getString("resource")) + " " + quote(artifact.getString("directory"))
                + " " + quote(artifact.getString("jar")) + " " + quote(version == null ? "" : version);
        String code = artifact.getString("codeVersion");
        String job = receiptJob(artifact);
        args += " " + quote(code == null ? "" : code)
                + " " + quote(Jdk21Routing.JOB.equals(job) ? "" : job);
        background(salt, runner, args, executionId, resourceId, "sync", props, vm, log);
    }

    private static String remote(SaltExecScriptExecutor salt, String runner, String args, Map<String, String> props,
                                 ToVm vm, SceneResourceActionLogFileAppender log) {
        ScriptResult result = salt.doExecute("set -o pipefail; " + runner + args, props, vm, log);
        require(Integer.valueOf(0).equals(result.getExitStatus()), "目标机动作失败，详见当前动作日志");
        String output = result.getResultMsg();
        return output == null ? "" : output.trim();
    }

    private static String background(SaltExecScriptExecutor salt, String runner, String args, long executionId,
                                     long resourceId, String name, Map<String, String> props, ToVm vm,
                                     SceneResourceActionLogFileAppender log) throws InterruptedException {
        String unit = "theone-jdk21-" + executionId + "-" + resourceId + "-" + name + "-" + UUID.randomUUID();
        String command = "set -o pipefail; " + runner + args;
        int runtimeSeconds = name.endsWith("sync") ? 660 : ("start".equals(name) ? 840 : 540);
        // Some Jenkins and deployment hosts run systemd 219, which does not accept RuntimeMaxSec.
        ScriptResult result = salt.doExecute("/usr/bin/systemd-run --unit=" + unit
                + " --property=KillMode=process /usr/bin/timeout --kill-after=10s " + runtimeSeconds + "s"
                + " /bin/bash -c " + quote(command), props, vm, log);
        require(Integer.valueOf(0).equals(result.getExitStatus()), "Salt 未能启动目标机动作 " + name);
        return awaitTarget(salt, unit, runtimeSeconds + 60, props, vm, log);
    }

    private static String kong(String app, boolean pushIn, SaltExecScriptExecutor salt, String runner,
                               Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        return kong(app, pushIn, salt, runner, props, vm, log, false);
    }

    private static String kong(String app, boolean pushIn, SaltExecScriptExecutor salt, String runner,
                               Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log,
                               boolean simulation) {
        String endpoint = remote(salt, runner, "kong-info " + quote(app), props, vm, log);
        Matcher match = Pattern.compile("(?m)^JDK21_KONG_ENDPOINT ([0-9]{1,5}) (/[A-Za-z0-9_./-]*)$").matcher(endpoint);
        require(match.find(), "无法确认目标机的 Kong 端口和 context");
        return new Jdk21TestKong("http://devops.folidaymall.com/kong_api_test", simulation ? "uat-" : "test-")
                .update(app, vm.getIp(), Integer.parseInt(match.group(1)), match.group(2), pushIn);
    }

    private static boolean matchesTarget(OpsAppInstanceConfig config, ToVm vm) {
        return Jdk21TestDeployment.isJar21(config) && Jdk21TestDeployment.savedTargets(config.getIps()).contains(vm.getIp());
    }

    private static boolean same(String first, String second) {
        return first == null ? second == null : first.equals(second);
    }

    private static long number(String value, String error) {
        require(value != null && value.matches("[1-9][0-9]{0,17}"), error);
        return Long.parseLong(value);
    }

    private static boolean safePath(String path) {
        return path != null && path.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*(/[A-Za-z0-9_][A-Za-z0-9_.-]*)*");
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    static String runtimeProperties(Map<String, String> properties) {
        StringBuilder assignments = new StringBuilder();
        for (String field : new String[] {"Xms", "Xmx"}) {
            String size = GeneralJdk21.value(properties.get(field), "");
            if (size.isEmpty()) continue;
            require(size.matches("[1-9][0-9]{0,8}[kKmMgG]"), field + " 必须是带 k、m 或 g 的正整数，例如 256m");
            assignments.append("THEONE_JDK21_").append(field.toUpperCase(java.util.Locale.ROOT))
                    .append('=').append(quote(size)).append(' ');
        }
        return assignments.toString();
    }

    private static String nonProductionRuntimeProperties(Map<String, String> properties, JdbcTemplate db,
                                                         long resource, boolean simulation) {
        String heap = runtimeProperties(properties);
        List<String> args = Jdk21ResourceProperties.nonProductionRuntime(db, resource, simulation);
        if (args.isEmpty()) return heap;
        StringBuilder options = new StringBuilder();
        for (String arg : args) options.append(arg).append('\n');
        String encoded = DatatypeConverter.printBase64Binary(options.toString().getBytes(UTF8));
        return heap + "THEONE_JDK21_RUNTIME_OPTIONS=" + quote(encoded) + " ";
    }

    private static String targetScript() throws IOException {
        try (InputStream input = DeployJarAppWithJDK21.class.getResourceAsStream("jdk21-test-target.sh")) {
            if (input == null) throw new IOException("JDK 21 target script is missing from the application");
            ByteArrayOutputStream script = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int size; (size = input.read(buffer)) >= 0;) script.write(buffer, 0, size);
            return DatatypeConverter.printBase64Binary(script.toByteArray());
        }
    }

    private static String submitBuild(JSONObject payload) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("/bin/python3", ROOT.resolve("phase-three/submit.py").toString(),
                "--general", payload.toJSONString()).redirectErrorStream(true).start();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(process.getInputStream(), UTF8))) {
            String run = input.readLine();
            require(process.waitFor() == 0 && run != null && run.matches("[0-9a-f-]{36}"), "Jenkins 构建提交服务暂不可用");
            return run;
        } finally {
            process.destroy();
        }
    }

    private static JSONObject waitForBuild(String run, Long appId, Long configId, String archive, String ref, String job)
            throws IOException, InterruptedException {
        Path statusFile = STATE.resolve(run).resolve("status.json");
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(16);
        while (System.nanoTime() < deadline) {
            if (Files.isRegularFile(statusFile) && Files.size(statusFile) <= 32 * 1024) {
                JSONObject status = JSON.parseObject(new String(Files.readAllBytes(statusFile), UTF8));
                String stage = status.getString("status");
                if ("BUILT".equals(stage)) {
                    require(appId.equals(status.getLong("appId")) && configId.equals(status.getLong("configId"))
                            && ref.equals(status.getString("gitRef")) && archive.equals(status.getString("jenkinsArchive"))
                            && job.equals(status.getString("job")) && "SUCCESS".equals(status.getString("buildResult")),
                            "Jenkins 构建记录与当前部署实例不一致");
                    return status;
                }
                require(!"FAILED".equals(stage) && !"BUSY".equals(stage), "Jenkins 构建未完成：" + status.getString("error"));
            }
            Thread.sleep(4000);
        }
        throw new IllegalArgumentException("等待 " + job + " 构建超时");
    }

    private static String awaitTarget(SaltExecScriptExecutor salt, String unit, int timeoutSeconds, Map<String, String> props, ToVm vm,
                                    SceneResourceActionLogFileAppender log) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            Thread.sleep(5000);
            String check = "systemctl show " + unit + " -p ActiveState -p Result; journalctl -q -u " + unit
                    + " -o cat --no-pager | grep -vE '^Started (/bin/bash|/usr/bin/timeout)' | tail -12";
            ScriptResult status = salt.doExecute(check, props, vm, log);
            String output = status.getResultMsg();
            if (output == null) continue;
            if (output.contains("JDK21_TARGET_FAILED") || output.contains("ActiveState=failed")) {
                Matcher curl = Pattern.compile("(?m)^(curl: \\(\\d{1,3}\\) [^\\r\\n]{1,240})$").matcher(output);
                throw new IllegalArgumentException((curl.find() ? curl.group(1) : "目标机部署失败") + "，发布单元 " + unit);
            }
            if (output.contains("JDK21_TARGET_SUCCESS") && output.contains("ActiveState=inactive")) return output.trim();
        }
        throw new IllegalArgumentException("等待目标机部署结果超时：" + unit);
    }
}
