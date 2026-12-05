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

import javax.xml.bind.DatatypeConverter;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.lvmama.ops.deploy.extra.Jdk21TestDeployment.require;

public final class Jdk21TestAction {
    private static final Path ROOT = Paths.get("/opt/devops-jdk21-lab");
    private static final Path STATE = ROOT.resolve("phase-three-state");
    private static final Path RUNNER = ROOT.resolve("releases/jdk21-test-deployment/target.sh");
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private Jdk21TestAction() {}

    public static ScriptResult execute(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        ScriptResult result = new ScriptResult();
        result.setExitStatus(1);
        try {
            String message = deploy(props, vm, log);
            result.setExitStatus(0);
            result.setResultMsg(message);
            log.appendStrongFont(message);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.setErrorMsg("JDK 21 TEST 发布等待被中断，请核对目标机运行状态");
        } catch (IllegalArgumentException e) {
            result.setErrorMsg(e.getMessage());
        } catch (Exception e) {
            result.setErrorMsg("JDK 21 TEST 发布失败：" + e.getClass().getSimpleName());
        }
        return result;
    }

    private static String deploy(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log)
            throws IOException, InterruptedException {
        require(GeneralJdk21.enabled() && vm != null && "TEST".equalsIgnoreCase(vm.getGroup()),
                "JDK 21 发布动作仅可用于 TheOne TEST 场景");
        long executionId = number(props.get("_buildId"), "无效的 TheOne 执行编号");
        long resourceId = number(props.get("_sceneResourceId"), "无效的 TheOne 发布资源");
        List<Map<String, Object>> records = Jdk21TestDeployment.db().queryForList(
                "SELECT p.object_id AS config_id, b.creator_id AS user_id FROM to_build b "
                + "JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id "
                + "JOIN to_scene_resource r ON r.id=? AND r.scene_id=p.scene_id AND r.vm_id=? AND r.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' "
                + "WHERE b.id=? AND p.object_type=? AND FIND_IN_SET(?, p.plan_content)>0 "
                + "AND r.resource_name=CONCAT(?,p.object_id,'-',r.vm_id)",
                resourceId, vm.getId(), Jdk21TestDeployment.RESOURCE_TYPE, executionId, Jdk21TestDeployment.PLAN_TYPE,
                resourceId + "|" + Jdk21TestDeployment.ACTION, Jdk21TestDeployment.RESOURCE_NAME);
        require(records.size() == 1, "此动作必须由当前测试实例的 JDK 21 部署计划执行");
        Map<String, Object> record = records.get(0);
        Long configId = ((Number) record.get("config_id")).longValue();
        OpsAppInstanceConfig config = GeneralJdk21.findConfig(configId);
        require(matchesTarget(config, vm), "发布目标已变化，请按新配置重新部署");
        Long appId = config.getAppId();
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        String appName = app == null ? "" : app.getAppName();
        require(appName != null && appName.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}"), "应用名不能映射到目标机的发布目录");
        String repository = config.getVersionControlUrl();
        String ref = config.getVersionControlName();
        String pom = config.getRootPom();

        String script = DatatypeConverter.printBase64Binary(Files.readAllBytes(RUNNER));
        SaltExecScriptExecutor salt = SpringUtil.getBean(SaltExecScriptExecutor.class);
        String runner = "printf '%s' " + quote(script) + " | base64 -d | /bin/bash -s -- ";
        ScriptResult ready = salt.doExecute("set -o pipefail; " + runner + "preflight " + quote(appName), props, vm, log);
        require(ready.getExitStatus() == 0 && ready.getResultMsg() != null
                && ready.getResultMsg().contains("JDK21_TARGET_READY"), "目标机缺少健康的 JDK 21 TEST 运行环境");

        JSONObject source = GeneralJdk21.deploymentCheck(repository, ref, pom, appId);
        String error = GeneralJdk21.validationError(source);
        require(error == null, error);
        String archive = source.getString("artifact"), directory = source.getString("artifactDirectory");
        require(safePath(archive) && archive.endsWith(".jar") && safePath(directory),
                "该应用、仓库和分支尚未登记 JDK 21 Jenkins 制品");
        String commit = source.getString("commit");
        String branch = source.getString("ref");
        require(commit != null && commit.matches("[0-9a-f]{40}") && branch != null
                && branch.matches("refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}"), "无法确认 Jenkins 构建所用的 Git 提交");
        JSONObject payload = new JSONObject();
        payload.put("operator", "theone-test-" + number(String.valueOf(record.get("user_id")), "无效的发布用户"));
        payload.put("appId", appId);
        payload.put("configId", configId);
        payload.put("artifact", archive);
        payload.put("repository", source.getString("repository"));
        payload.put("ref", branch);
        payload.put("validatedCommit", commit);
        String run = submitBuild(payload);
        log.appendStrongFont("Jenkins JDK_21_Jar 构建提交 " + run + "，目标 " + vm.getIp());
        JSONObject built = waitForBuild(run, appId, configId, archive, branch);
        long buildNumber = number(built.getString("buildNumber"), "无效的 Jenkins 构建编号");
        String buildResource = built.getString("resourceId");
        require(buildResource != null && buildResource.matches("[0-9]{0,18}"), "无效的 Jenkins 构建资源标识");

        OpsAppInstanceConfig current = GeneralJdk21.findConfig(configId);
        require(matchesTarget(current, vm) && appId.equals(current.getAppId())
                && same(repository, current.getVersionControlUrl()) && same(ref, current.getVersionControlName())
                && same(pom, current.getRootPom()), "构建期间测试实例配置已变更，请按新配置重新部署");
        Jdk21TestDeployment.requireTestHost(vm.getIp());
        String artifact = archive.substring(archive.lastIndexOf('/') + 1);
        String unit = "theone-jdk21-" + executionId + "-" + resourceId;
        String args = " deploy " + quote(appName) + " " + appId + " " + buildNumber + " " + quote(commit)
                + " " + quote(branch) + " " + quote(buildResource) + " " + quote(directory) + " " + quote(artifact);
        String command = "set -o pipefail; " + runner + args;
        ScriptResult launch = salt.doExecute("/usr/bin/systemd-run --unit=" + unit
                + " --property=RuntimeMaxSec=420 /bin/bash -c " + quote(command), props, vm, log);
        require(launch.getExitStatus() == 0, "Salt 未能启动测试机上的 JDK 21 发布任务");
        awaitTarget(salt, unit, props, vm, log);
        return "JDK 21 TEST 发布成功，目标 " + vm.getIp() + "，Jenkins #" + buildNumber + "，健康检查 UP";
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

    private static JSONObject waitForBuild(String run, Long appId, Long configId, String archive, String ref)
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
                            && "SUCCESS".equals(status.getString("buildResult")), "Jenkins 构建记录与当前测试实例不一致");
                    return status;
                }
                require(!"FAILED".equals(stage) && !"BUSY".equals(stage), "Jenkins 构建未完成：" + status.getString("error"));
            }
            Thread.sleep(4000);
        }
        throw new IllegalArgumentException("等待 JDK_21_Jar 构建超时");
    }

    private static void awaitTarget(SaltExecScriptExecutor salt, String unit, Map<String, String> props, ToVm vm,
                                    SceneResourceActionLogFileAppender log) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(8);
        while (System.nanoTime() < deadline) {
            Thread.sleep(5000);
            String check = "systemctl show " + unit + " -p ActiveState -p Result; journalctl -q -u " + unit
                    + " -o cat --no-pager | grep -E '^JDK21_TARGET_(SUCCESS|FAILED)' | tail -1";
            ScriptResult status = salt.doExecute(check, props, vm, log);
            String output = status.getResultMsg();
            if (output == null) continue;
            if (output.contains("JDK21_TARGET_SUCCESS")) return;
            require(!output.contains("JDK21_TARGET_FAILED") && !output.contains("ActiveState=failed"),
                    "目标机部署失败，请查看 TheOne 运行日志或目标机发布单元 " + unit);
        }
        throw new IllegalArgumentException("等待目标机部署结果超时：" + unit);
    }
}
