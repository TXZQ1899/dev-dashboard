package com.lvmama.ops.jdk21;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.vo.ScriptResult;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * JDK21 部署编排：guard → Jenkins 构建/记录版本 → Salt 下发目标机脚本。
 * 生产不构建：复用原 DevOps 已发布制品与启动参数模板。
 */
public class Jdk21DeployExecutor {

    private static final Logger log = LoggerFactory.getLogger(Jdk21DeployExecutor.class);
    private static final Pattern COMMIT = Pattern.compile("^[0-9a-fA-F]{40}$");
    private static final Pattern PACKAGE_VERSION = Pattern.compile("^[0-9]{14}$");

    private final Jdk21TargetScriptRunner runner = new Jdk21TargetScriptRunner();
    private final Jdk21BuildRecordService builds = new Jdk21BuildRecordService();
    private final Jdk21ParamTemplateService templates = new Jdk21ParamTemplateService();

    public ScriptResult execute(String env, Map<String, String> props, ToVm vm,
                                SceneResourceActionLogFileAppender actionLog) {
        ScriptResult result = new ScriptResult();
        result.setExitStatus(1);
        try {
            String text = run(env, props, vm, actionLog);
            result.setExitStatus(0);
            result.setResultMsg(text);
            if (actionLog != null) {
                actionLog.appendStrongFont(text);
            }
        } catch (IllegalArgumentException e) {
            result.setErrorMsg(e.getMessage());
        } catch (Exception e) {
            log.error("JDK21 部署执行异常", e);
            result.setErrorMsg("JDK21 发布失败：" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " - " + e.getMessage()));
        }
        return result;
    }

    private String run(String env, Map<String, String> props, ToVm vm,
                       SceneResourceActionLogFileAppender actionLog) throws Exception {
        long actionId = actionLog == null || actionLog.getActionTypeId() == null
                ? 0L : actionLog.getActionTypeId().longValue();
        long buildId = number(props.get("_buildId"), "无效的 TheOne 执行编号");
        long resourceId = number(props.get("_sceneResourceId"), "无效的 TheOne 发布资源");
        Map<String, Object> deploy = deploy(resourceId, vm);
        Long appId = toLong(deploy.get("app_id"));
        Long configId = toLong(deploy.get("config_id"));
        String appEnv = String.valueOf(deploy.get("app_env"));
        String normalizedEnv = Jdk21Support.envTypeOf(appEnv);
        OpsAppEntity app = Jdk21Support.app(appId);
        if (app == null) {
            throw new IllegalArgumentException("无法确认 JDK21 发布对应的应用");
        }
        String appName = app.getAppName();
        if (!appName.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}")) {
            throw new IllegalArgumentException("应用名不满足目标机目录规范，无法发布");
        }
        if (Jdk21Const.ACTION_INSTALL == actionId) {
            new Jdk21VersionGuard().check(appId, configId, normalizedEnv);
        }

        if (Jdk21Const.ENV_PRODUCT.equals(normalizedEnv)) {
            return product(actionId, app, configId, buildId, resourceId, deploy, props, vm, actionLog);
        }
        return nonProduction(normalizedEnv, actionId, app, configId, buildId, resourceId, deploy, props, vm, actionLog);
    }

    private String nonProduction(String env, long actionId, OpsAppEntity app, Long configId,
                                 long buildId, long resourceId, Map<String, Object> deploy,
                                 Map<String, String> props, ToVm vm,
                                 SceneResourceActionLogFileAppender actionLog) throws Exception {
        String appName = app.getAppName();
        Map<String, String> templateProps = templates.runtimeArgs(resourceId, app.getId(), env, configId);
        String runtimeOptions = runtimeOptionsEnv(templateProps);

        if (actionId == Jdk21Const.ACTION_INSTALL) {
            return runner.run("install", appName, env, null, runtimeOptions,
                    installArgs(app, templateProps), props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_FLUME) {
            return runner.run("flume", appName, env, String.valueOf(buildId), runtimeOptions, "", props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_ANCHOR) {
            return runner.run("anchor", appName, env, String.valueOf(buildId), runtimeOptions, "", props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_CONFIGURATION) {
            return runner.run("configuration", appName, env, String.valueOf(buildId), runtimeOptions, "", props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_CENTER) {
            return runner.run("center", appName, env, String.valueOf(buildId), runtimeOptions, "", props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_PREFLIGHT) {
            return preflightAndBuild(env, app, configId, buildId, resourceId, props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_SYNC) {
            JSONObject receipt = readReceipt(buildId, resourceId);
            return sync(receipt, env, appName, buildId, props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_STOP || actionId == Jdk21Const.ACTION_START) {
            return stopStart(actionId, appName, env, buildId, resourceId, runtimeOptions, props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_PUSHIN) {
            return pushIn(appName, env, buildId, resourceId, runtimeOptions, props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_PULLOUT) {
            String endpoint = runner.run("kong-info", appName, env, null, runtimeOptions, "", props, vm, actionLog);
            return "JDK21 路由端点：" + firstMatch(endpoint, Jdk21Const.MARK_KONG)
                    + "（Kong 路由沿用原 DevOps 规则，由现有网关流程执行）";
        }
        throw new IllegalArgumentException("无效的 JDK21 " + env + " 发布动作：" + actionId);
    }

    /**
     * 启停动作：部署计划（含同步步骤）内的启停沿用同次构建回执校验；
     * 重启/停止计划按 Lab 生命周期语义执行——只定位应用走生命周期命令，不校验构建回执。
     */
    private String stopStart(long actionId, String appName, String env, long buildId, long resourceId,
                             String runtimeOptions, Map<String, String> props, ToVm vm,
                             SceneResourceActionLogFileAppender actionLog) throws Exception {
        boolean start = actionId == Jdk21Const.ACTION_START;
        if (hasAction(buildId, resourceId, Jdk21Const.ACTION_SYNC)) {
            readReceipt(buildId, resourceId);
            return runner.background(start ? "start" : "stop", appName, env, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog, start ? 840 : 540);
        }
        if (start) {
            if (!hasAction(buildId, resourceId, Jdk21Const.ACTION_STOP)) {
                throw new IllegalArgumentException("当前计划不能启动应用");
            }
            return runner.background("restart-start", appName, env, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog, 840);
        }
        String mode = hasAction(buildId, resourceId, Jdk21Const.ACTION_START) ? "restart-stop" : "stop-current";
        return runner.background(mode, appName, env, String.valueOf(buildId),
                runtimeOptions, "", props, vm, actionLog, 540);
    }

    /** PushIn：部署计划校验回执并走发布收尾；重启计划走 restart-verify/restart-finish，不依赖构建回执。 */
    private String pushIn(String appName, String env, long buildId, long resourceId,
                          String runtimeOptions, Map<String, String> props, ToVm vm,
                          SceneResourceActionLogFileAppender actionLog) throws Exception {
        if (hasAction(buildId, resourceId, Jdk21Const.ACTION_SYNC)) {
            readReceipt(buildId, resourceId);
            String verified = runner.run("verify-release", appName, env, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog);
            requireVerified(verified, "发布任务退出后的健康检查未通过");
            String finished = runner.run("finish", appName, env, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog);
            requireVerified(finished, "发布收尾的健康检查未通过");
            return "JDK21 " + env + " 健康检查 UP，发布收尾完成";
        }
        String verified = runner.run("restart-verify", appName, env, String.valueOf(buildId),
                runtimeOptions, "", props, vm, actionLog);
        requireVerified(verified, "重启任务退出后的健康检查未通过");
        String finished = runner.run("restart-finish", appName, env, String.valueOf(buildId),
                runtimeOptions, "", props, vm, actionLog);
        requireVerified(finished, "重启收尾的健康检查未通过");
        return "JDK21 " + env + " 健康检查 UP，当前版本重启完成";
    }

    private String product(long actionId, OpsAppEntity app, Long configId, long buildId, long resourceId,
                           Map<String, Object> deploy, Map<String, String> props, ToVm vm,
                           SceneResourceActionLogFileAppender actionLog) throws Exception {
        String appName = app.getAppName();
        Map<String, String> templateProps = templates.runtimeArgs(resourceId, app.getId(),
                Jdk21Const.ENV_PRODUCT, configId);
        String runtimeOptions = runtimeOptionsEnv(templateProps);
        if (actionId == Jdk21Const.ACTION_INSTALL) {
            return runner.run("install", appName, Jdk21Const.ENV_PRODUCT, null, runtimeOptions,
                    installArgs(app, templateProps), props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_CONFIGURATION) {
            return runner.run("configuration", appName, Jdk21Const.ENV_PRODUCT, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog);
        }
        if (actionId == Jdk21Const.ACTION_STATUS || actionId == Jdk21Const.ACTION_PUSHIN) {
            if (Jdk21Const.ACTION_PUSHIN == actionId) {
                String verified = runner.run("verify", appName, Jdk21Const.ENV_PRODUCT, null, runtimeOptions,
                        Jdk21Support.shellQuote(currentVersion(buildId, resourceId)), props, vm, actionLog);
                requireVerified(verified, "生产实例 JDK21、制品或健康检查未通过");
            }
            return "生产实例 JDK21 运行时与健康检查通过";
        }
        if (actionId == Jdk21Const.ACTION_STOP) {
            return runner.background("stop", appName, Jdk21Const.ENV_PRODUCT, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog, 540);
        }
        if (actionId == Jdk21Const.ACTION_START) {
            return runner.background("start", appName, Jdk21Const.ENV_PRODUCT, String.valueOf(buildId),
                    runtimeOptions, "", props, vm, actionLog, 840);
        }
        if (actionId == Jdk21Const.ACTION_SYNC) {
            return "生产不构建、不拉取 Jenkins 制品；复用原 DevOps 版本 rsync 产物与 prod 参数模板";
        }
        if (actionId == Jdk21Const.ACTION_PULLOUT) {
            return "生产流量摘除沿用原 DevOps 网关流程";
        }
        throw new IllegalArgumentException("无效的 JDK21 生产发布动作：" + actionId);
    }

    private String preflightAndBuild(String env, OpsAppEntity app, Long configId, long buildId,
                                     long resourceId, Map<String, String> props, ToVm vm,
                                     SceneResourceActionLogFileAppender actionLog) throws Exception {
        String appName = app.getAppName();
        JSONObject existing = readReceiptIfPresent(buildId, resourceId);
        if (existing != null) {
            return String.valueOf(existing.get("jenkinsJob")) + " #" + existing.getLongValue("build")
                    + " 已构建，制品版本 " + existing.getString("packageVersion");
        }
        // 部署前置校验（版本一致性/参数初始化）
        new Jdk21VersionGuard().check(app.getId(), configId, env);
        Map<String, String> templateProps = templates.runtimeArgs(resourceId, app.getId(), env, configId);
        String runtimeOptions = runtimeOptionsEnv(templateProps);
        runner.run("preflight", appName, env, null, runtimeOptions, "", props, vm, actionLog);

        OpsAppInstanceConfig config = Jdk21Support.config(configId);
        String gitUrl = config == null ? app.getDefaultContrVersionUrlMaster() : config.getVersionControlUrl();
        String gitRef = normalizeRef(config == null ? app.getDefaultContrVersionMasterName() : config.getVersionControlName());
        String commit = resolveCommit(app, props, gitUrl, gitRef);
        String job = new Jdk21JobResolver().resolve(env);
        if (job == null) {
            throw new IllegalArgumentException("当前环境不构建 JDK21 制品：" + env);
        }

        Long recordId = builds.create(app.getId(), configId, toLong(props.get("_deployId")), env, job,
                gitUrl, gitRef, commit);
        String queueId = null;
        Long buildNumber = null;
        try {
            Jdk21JenkinsClient client = new Jdk21JenkinsClient();
            queueId = client.submit(job, Jdk21JenkinsClient.params(
                    String.valueOf(app.getId()), gitUrl, gitRef, "", commit));
            builds.submitted(recordId, queueId);
            buildNumber = client.waitQueue(queueId, 180L);
            builds.building(recordId, buildNumber);
            String buildResult = client.waitBuild(job, buildNumber, 1200L);
            if (!"SUCCESS".equals(buildResult)) {
                throw new IllegalStateException("Jenkins 构建 #" + buildNumber + " 结果 " + buildResult);
            }
            String packageVersion = client.packageVersion(job, buildNumber);
            String directory = publishDir(app);
            builds.success(recordId, packageVersion, directory);

            JSONObject receipt = new JSONObject();
            receipt.put("appId", app.getId());
            receipt.put("appName", appName);
            receipt.put("configId", configId);
            receipt.put("environment", env);
            receipt.put("jenkinsJob", job);
            receipt.put("build", buildNumber);
            receipt.put("commit", commit);
            receipt.put("branch", gitRef);
            receipt.put("packageVersion", packageVersion);
            receipt.put("directory", directory);
            receipt.put("jar", jarName(app));
            receipt.put("resource", "");
            receipt.put("sourceRepository", gitUrl);
            receipt.put("sourceRef", gitRef);
            receipt.put("sourcePom", config == null ? app.getRootPom() : config.getRootPom());
            if (Jdk21Const.ENV_SIMULATION.equals(env)) {
                String codeVersion = Jdk21Support.property("jdk21_code_version_" + app.getId(), "");
                if (Jdk21Support.isEmpty(codeVersion)) {
                    codeVersion = simulationCodeVersion(packageVersion, app.getId(), gitRef);
                }
                receipt.put("codeVersion", codeVersion);
            }
            saveReceipt(buildId, resourceId, receipt);
            if (hasAction(buildId, resourceId, Jdk21Const.ACTION_SYNC)) {
                return job + " #" + buildNumber + " 构建成功，制品版本 " + packageVersion;
            }
            return job + " #" + buildNumber + " 构建成功，" + sync(receipt, env, appName, buildId, props, vm, actionLog);
        } catch (Exception e) {
            if (recordId != null) {
                builds.fail(recordId, e.getMessage());
            }
            if (e instanceof IllegalArgumentException) {
                throw (IllegalArgumentException) e;
            }
            throw new IllegalStateException("JDK21 Jenkins 构建失败：" + e.getMessage(), e);
        }
    }

    private String sync(JSONObject receipt, String env, String appName, long buildId,
                        Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender actionLog) {
        // directory/jar 从 receipt 读，但优先用当前数据库配置（重新执行时配置可能已更新）
        Long appId = receipt.getLong("appId");
        String jar = Jdk21Support.property("jdk21_jar_name_" + appId, receipt.getString("jar"));
        String directory = Jdk21Support.property("jdk21_publish_dir_" + appId, receipt.getString("directory"));
        String packageVersion = receipt.getString("packageVersion");
        String codeVersion = receipt.getString("codeVersion");
        String job = receipt.getString("jenkinsJob");
        String args = Jdk21Support.shellQuote(String.valueOf(receipt.getLongValue("appId")))
                + " " + receipt.getLongValue("build")
                + " " + Jdk21Support.shellQuote(receipt.getString("commit"))
                + " " + Jdk21Support.shellQuote(receipt.getString("branch"))
                + " ''"
                + " " + Jdk21Support.shellQuote(directory)
                + " " + Jdk21Support.shellQuote(jar)
                + " " + Jdk21Support.shellQuote(packageVersion == null ? "" : packageVersion)
                + " " + Jdk21Support.shellQuote(codeVersion == null ? "" : codeVersion)
                + " " + Jdk21Support.shellQuote(job == null ? "" : job);
        if (actionLog != null) {
            actionLog.appendStrongFont("开始同步制品 " + jar + "（版本 " + packageVersion
                    + "）：从制品仓库拉取并校验 SHA-256，随后归档到目标机 releases。"
                    + "大文件下载一般需要 1~3 分钟，进度每 5 秒刷新到本日志，请耐心等待。");
        }
        String message;
        try {
            message = runner.background("sync", appName, env, String.valueOf(buildId),
                    runtimeOptionsEnv(props), args, props, vm, actionLog, 900);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("目标机动作被中断（sync）：" + e.getMessage());
        }
        String summary = firstMatch(message, "制品 ");
        return "已拉取并校验 " + job + " #" + receipt.getLongValue("build") + " 的制品；"
                + (summary.isEmpty() ? trim(message) : summary);
    }

    /** 目标机 install 需要 port context xms xmx 四个参数，缺失时由脚本自动创建运行配置。 */
    private String installArgs(OpsAppEntity app, Map<String, String> templateProps) {
        String port = Jdk21Support.isEmpty(app.getHttpPort()) ? "" : app.getHttpPort().trim();
        String context = app.getWebName() == null ? "" : app.getWebName().trim();
        while (context.endsWith("/") && context.length() > 1) {
            context = context.substring(0, context.length() - 1);
        }
        if (!port.matches("[1-9][0-9]{0,4}")) {
            throw new IllegalArgumentException("应用 " + app.getAppName() + " 未配置有效 HTTP 端口，无法创建 JDK21 运行配置");
        }
        String xms = Jdk21Support.isEmpty(templateProps.get("Xms")) ? "" : templateProps.get("Xms").trim();
        String xmx = Jdk21Support.isEmpty(templateProps.get("Xmx")) ? "" : templateProps.get("Xmx").trim();
        return Jdk21Support.shellQuote(port) + " " + Jdk21Support.shellQuote(context)
                + " " + Jdk21Support.shellQuote(xms) + " " + Jdk21Support.shellQuote(xmx);
    }

    private String runtimeOptionsEnv(Map<String, String> templateProps) {
        List<String> options = templates.nonProductionOptions(templateProps);
        String xms = templateProps.get("Xms");
        String xmx = templateProps.get("Xmx");
        StringBuilder sb = new StringBuilder();
        if (!Jdk21Support.isEmpty(xms)) {
            sb.append("THEONE_JDK21_XMS=").append(Jdk21Support.shellQuote(xms.trim())).append(' ');
        }
        if (!Jdk21Support.isEmpty(xmx)) {
            sb.append("THEONE_JDK21_XMX=").append(Jdk21Support.shellQuote(xmx.trim())).append(' ');
        }
        if (!options.isEmpty()) {
            StringBuilder text = new StringBuilder();
            for (String option : options) {
                text.append(option).append('\n');
            }
            String base64 = javax.xml.bind.DatatypeConverter.printBase64Binary(
                    text.toString().getBytes(java.nio.charset.Charset.forName("UTF-8")));
            sb.append("THEONE_JDK21_RUNTIME_OPTIONS=").append(Jdk21Support.shellQuote(base64)).append(' ');
        }
        return sb.toString();
    }

    private Map<String, Object> deploy(long resourceId, ToVm vm) {
        Long vmId = vm == null ? null : vm.getId();
        String sql = "SELECT id,app_id,config_id,app_env,vm_id,ip,app_version_id "
                + "FROM ops_app_deploy WHERE scene_resource_id=? AND vm_id=? ORDER BY id DESC LIMIT 1";
        List<Map<String, Object>> rows = Jdk21Support.jdbc().queryForList(sql, resourceId, vmId);
        if (rows.isEmpty() && vmId != null) {
            rows = deployOfParameterResource(resourceId, vmId);
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("无法确认 JDK21 发布单，请从应用部署页重新发起部署");
        }
        return rows.get(0);
    }

    /** 计划使用 JDK21 TEST 参数资源（JDK21-TEST-config-{configId}-{vmId}），需按命名回查发布单。 */
    private List<Map<String, Object>> deployOfParameterResource(Long resourceId, Long vmId) {
        List<String> names = Jdk21Support.jdbc().queryForList(
                "SELECT resource_name FROM to_scene_resource WHERE id=?", String.class, resourceId);
        if (names.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        String name = names.get(0);
        String prefix = Jdk21Const.RESOURCE_NAME_TEST_PREFIX;
        if (name == null || !name.startsWith(prefix)) {
            return java.util.Collections.emptyList();
        }
        String rest = name.substring(prefix.length());
        int dash = rest.lastIndexOf('-');
        if (dash <= 0 || !rest.substring(dash + 1).matches("[1-9][0-9]{0,17}")
                || !rest.substring(dash + 1).equals(String.valueOf(vmId))) {
            return java.util.Collections.emptyList();
        }
        String configId = rest.substring(0, dash);
        if (!configId.matches("[1-9][0-9]{0,17}")) {
            return java.util.Collections.emptyList();
        }
        return Jdk21Support.jdbc().queryForList(
                "SELECT id,app_id,config_id,app_env,vm_id,ip,app_version_id FROM ops_app_deploy "
                        + "WHERE config_id=? AND vm_id=? AND app_env='TEST' ORDER BY id DESC LIMIT 1",
                Long.valueOf(configId), vmId);
    }


    private String resolveCommit(OpsAppEntity app, Map<String, String> props, String gitUrl, String gitRef) {
        String fromProps = props.get("VALIDATED_COMMIT");
        if (Jdk21Support.isEmpty(fromProps)) {
            fromProps = props.get("validatedCommit");
        }
        if (!Jdk21Support.isEmpty(fromProps) && COMMIT.matcher(fromProps.trim()).matches()) {
            return fromProps.trim().toLowerCase();
        }
        String configured = Jdk21Support.property("jdk21_validated_commit_" + app.getId(), "");
        if (!Jdk21Support.isEmpty(configured) && COMMIT.matcher(configured.trim()).matches()) {
            return configured.trim().toLowerCase();
        }
        String versionCode = latestVersionCode(app.getId());
        if (versionCode != null) {
            Matcher m = Pattern.compile("([0-9a-fA-F]{40})").matcher(versionCode);
            if (m.find()) {
                return m.group(1).toLowerCase();
            }
        }
        // 数据库无 commit 时，对齐 152 副本：在 Jenkins 主机实时解析 url+ref 的 HEAD SHA
        String gitCommit = resolveCommitFromGit(app.getId(), gitUrl, gitRef, props);
        if (gitCommit != null) {
            return gitCommit;
        }
        throw new IllegalArgumentException("缺少已校验的 Git 提交（VALIDATED_COMMIT），无法提交 JDK21 构建");
    }

    /** 在 JDK21 Jenkins 主机（9.227）运行 theone-validate-pom.py，校验 ref 并解析真实 commit SHA。 */
    private String resolveCommitFromGit(Long appId, String gitUrl, String gitRef, Map<String, String> props) {
        try {
            if (Jdk21Support.isEmpty(gitUrl) || !gitUrl.contains("codeup")) {
                log.warn("JDK21 commit 实时解析跳过：非 codeup 仓库 " + gitUrl);
                return null;
            }
            String jenkinsIp = Jdk21Support.property("jdk21_jen_host", "");
            Long jenkinsVmId = Jdk21Support.vmIdByIp(jenkinsIp);
            if (jenkinsVmId == null) {
                log.warn("JDK21 commit 实时解析跳过：Jenkins 主机 " + jenkinsIp + " 未登记到 to_vm");
                return null;
            }
            ToVm jenkinsVm = new ToVm();
            jenkinsVm.setId(jenkinsVmId);
            jenkinsVm.setIp(jenkinsIp);
            // spec 与 152 副本保持一致：base64 urlsafe 的 JSON，由脚本校验 POM/JDK21 并返回 commit
            JSONObject spec = new JSONObject();
            spec.put("url", gitUrl);
            spec.put("ref", gitRef);
            spec.put("pom", "pom.xml");
            spec.put("appId", String.valueOf(appId));
            String b64;
            try {
                b64 = javax.xml.bind.DatatypeConverter.printBase64Binary(spec.toJSONString().getBytes("UTF-8"))
                        .replace('+', '-').replace('/', '_');
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException("UTF-8 不支持", e);
            }
            String cmd = "/sbin/runuser -u jenkins -- /usr/bin/python3 -I /etc/jenkins/theone-validate-pom.py "
                    + Jdk21Support.shellQuote(b64) + " 2>&1 | grep '^THEONE_POM_RESULT'";
            ScriptResult result = new Jdk21TargetScriptRunner().gitResolve(cmd, props, jenkinsVm);
            if (result == null || result.getResultMsg() == null || result.getExitStatus() != 0) {
                String err = result == null ? "null" : (result.getErrorMsg() == null ? "exit=" + result.getExitStatus()
                        + " msg=" + result.getResultMsg() : result.getErrorMsg());
                log.warn("JDK21 commit 实时解析未拿到结果: " + err);
                return null;
            }
            for (String line : result.getResultMsg().split("\\r?\\n")) {
                if (!line.startsWith("THEONE_POM_RESULT ")) {
                    continue;
                }
                JSONObject json = JSONObject.parseObject(line.substring("THEONE_POM_RESULT ".length()));
                String commit = json.getString("commit");
                if (commit != null && COMMIT.matcher(commit.trim()).matches()) {
                    return commit.trim().toLowerCase();
                }
            }
            return null;
        } catch (RuntimeException e) {
            log.warn("JDK21 commit 实时解析失败: " + e.getMessage());
            return null;
        }
    }

    private String latestVersionCode(Long appId) {
        List<String> codes = Jdk21Support.jdbc().queryForList(
                "SELECT app_version_code FROM ops_app_version WHERE app_id=? ORDER BY id DESC LIMIT 1",
                String.class, appId);
        return codes.isEmpty() ? null : codes.get(0);
    }

    private String normalizeRef(String ref) {
        if (Jdk21Support.isEmpty(ref)) {
            throw new IllegalArgumentException("缺少 Git 分支/引用，无法提交 JDK21 构建");
        }
        String value = ref.trim();
        if (!value.startsWith("refs/heads/") && !value.startsWith("refs/tags/")) {
            value = "refs/heads/" + value;
        }
        if (!value.matches("refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}")) {
            throw new IllegalArgumentException("Git 引用不合法：" + ref);
        }
        return value;
    }

    private String publishDir(OpsAppEntity app) {
        String dir = Jdk21Support.property("jdk21_publish_dir_" + app.getId(),
                Jdk21Support.property("jdk21_publish_dir_default", app.getAppName()));
        if (!dir.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*(/[A-Za-z0-9_][A-Za-z0-9_.-]*)*")) {
            throw new IllegalArgumentException("JDK21 制品目录登记不合法：" + dir);
        }
        return dir;
    }

    private String jarName(OpsAppEntity app) {
        String jar = Jdk21Support.property("jdk21_jar_name_" + app.getId(), app.getAppName() + ".jar");
        if (!jar.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*\\.jar")) {
            throw new IllegalArgumentException("JDK21 制品文件名登记不合法：" + jar);
        }
        return jar;
    }

    private String simulationCodeVersion(String packageVersion, Long appId, String ref) {
        if (!PACKAGE_VERSION.matcher(packageVersion).matches()) {
            throw new IllegalArgumentException("Jenkins 未返回合法的制品版本号");
        }
        String branch = ref.substring(ref.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9_.-]", "-");
        return packageVersion.substring(0, 8) + "-" + packageVersion.substring(8, 14) + "-" + appId + "-" + branch;
    }

    /** 判断本次执行计划的步骤里是否包含指定动作；计划内容缺失时仅同步动作按部署计划处理。 */
    private boolean hasAction(long buildId, long resourceId, long actionId) {
        List<String> descriptions = Jdk21Support.jdbc().queryForList(
                "SELECT description FROM to_build WHERE id=?", String.class, buildId);
        if (descriptions.isEmpty() || descriptions.get(0) == null) {
            return actionId == Jdk21Const.ACTION_SYNC;
        }
        return ("," + descriptions.get(0) + ",").contains("," + resourceId + "|" + actionId + ",");
    }

    private String currentVersion(long buildId, long resourceId) {
        JSONObject receipt = readReceipt(buildId, resourceId);
        String job = receipt.getString("jenkinsJob");
        String prefix = Jdk21Const.JOB_TEST.equals(job) ? "jenkins-test-"
                : (Jdk21Const.JOB_SIMULATION.equals(job) ? "jenkins-simulation-" : "");
        return "jenkins-" + prefix + receipt.getLongValue("build") + "-"
                + receipt.getString("commit").substring(0, 12);
    }

    private void requireVerified(String output, String message) {
        if (output == null || !output.contains(Jdk21Const.MARK_VERIFIED)) {
            throw new IllegalArgumentException(message);
        }
    }

    private static String firstMatch(String text, String marker) {
        if (text == null) {
            return "";
        }
        for (String line : text.split("[\\r\\n]+")) {
            if (line.startsWith(marker)) {
                return line.trim();
            }
        }
        return "";
    }

    private static String trim(String message) {
        return message == null ? "" : (message.length() > 300 ? message.substring(0, 300) : message);
    }

    private JSONObject readReceipt(long buildId, long resourceId) {
        JSONObject receipt = readReceiptIfPresent(buildId, resourceId);
        if (receipt == null) {
            throw new IllegalArgumentException("当前发布缺少已校验的构建记录，请先执行构建步骤");
        }
        return receipt;
    }

    private JSONObject readReceiptIfPresent(long buildId, long resourceId) {
        File file = receiptFile(buildId, resourceId);
        if (!file.isFile() || file.length() > 32768) {
            return null;
        }
        try {
            return JSON.parseObject(readAll(file));
        } catch (Exception e) {
            throw new IllegalArgumentException("JDK21 构建记录读取失败：" + e.getMessage());
        }
    }

    private void saveReceipt(long buildId, long resourceId, JSONObject receipt) {
        File file = receiptFile(buildId, resourceId);
        File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalArgumentException("无法创建 JDK21 构建记录目录：" + dir);
        }
        try {
            writeAll(file, receipt.toJSONString());
        } catch (IOException e) {
            throw new IllegalArgumentException("JDK21 构建记录写入失败：" + e.getMessage());
        }
    }

    private File receiptFile(long buildId, long resourceId) {
        String root = Jdk21Support.property(Jdk21Const.PROP_STATE_DIR, Jdk21Const.DEFAULT_STATE_DIR);
        return new File(new File(root, String.valueOf(buildId)), resourceId + ".json");
    }

    private static String readAll(File file) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static void writeAll(File file, String text) throws IOException {
        OutputStream out = new FileOutputStream(file);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    private static long number(String value, String message) {
        if (value == null || !value.matches("[1-9][0-9]{0,17}")) {
            throw new IllegalArgumentException(message);
        }
        return Long.parseLong(value);
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : Long.valueOf(text);
    }
}
