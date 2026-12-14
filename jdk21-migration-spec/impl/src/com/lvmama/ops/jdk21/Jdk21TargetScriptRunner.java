package com.lvmama.ops.jdk21;

import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.SaltExecScriptExecutor;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.vo.ScriptResult;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 目标机脚本下发器：脚本随应用发布，后端只负责按 mode 下发并解析标记。
 * 所有动作经既有 SaltExecScriptExecutor，复用平台的 Salt 通道与动作日志。
 */
public class Jdk21TargetScriptRunner {

    private static final Logger log = LoggerFactory.getLogger(Jdk21TargetScriptRunner.class);

    private static volatile String scriptBase64;

    public static String base64Script() {
        String cached = scriptBase64;
        if (cached == null) {
            synchronized (Jdk21TargetScriptRunner.class) {
                cached = scriptBase64;
                if (cached == null) {
                    cached = javax.xml.bind.DatatypeConverter.printBase64Binary(Jdk21Support.targetScript());
                    scriptBase64 = cached;
                }
            }
        }
        return cached;
    }

    public String run(String mode, String app, String env, String runId, String extraEnv, String args,
                      Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender actionLog) {
        String command = command(mode, app, env, runId, extraEnv, args);
        log.info("JDK21 下发目标机动作 mode=" + mode + " app=" + app + " env=" + env + " ip="
                + (vm == null ? "unknown" : vm.getIp()));
        ScriptResult result = salt().doExecute("set -o pipefail; " + command + " 2>&1", props, vm, actionLog);
        if (!Integer.valueOf(0).equals(result.getExitStatus())) {
            String detail = result.getResultMsg();
            if (detail == null || detail.trim().isEmpty()) {
                throw new IllegalStateException("目标机动作失败（" + mode + "）：目标机无输出，"
                        + "请查看 Salt 返回日志 /opt/apache-tomcat-theone-41/logs/catalina.out");
            }
            String text = detail.trim();
            throw new IllegalStateException("目标机动作失败（" + mode + "）："
                    + (text.length() > 600 ? text.substring(0, 600) : text));
        }
        String message = result.getResultMsg();
        return message == null ? "" : message.trim();
    }

    /** 长动作：systemd-run 后台执行并轮询结果，避免 Salt 会话阻塞。 */
    public String background(String mode, String app, String env, String runId, String extraEnv, String args,
                             Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender actionLog,
                             int timeoutSeconds) throws InterruptedException {
        String unit = "theone-jdk21-" + runId + "-" + mode + "-" + UUID.randomUUID().toString().substring(0, 8);
        String inner = "set -o pipefail; " + command(mode, app, env, runId, extraEnv, args) + " 2>&1";
        String launch = "/usr/bin/systemd-run --unit=" + unit + " --property=KillMode=process "
                + "/usr/bin/timeout --kill-after=10s " + timeoutSeconds + "s /bin/bash -c "
                + Jdk21Support.shellQuote(inner);
        ScriptResult started = salt().doExecute(launch, props, vm, actionLog);
        if (!Integer.valueOf(0).equals(started.getExitStatus())) {
            throw new IllegalStateException("Salt 未能启动目标机动作 " + mode);
        }
        return await(unit, timeoutSeconds + 90, props, vm, actionLog);
    }

    private String await(String unit, int timeoutSeconds, Map<String, String> props, ToVm vm,
                         SceneResourceActionLogFileAppender actionLog) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(5000L);
            String cmd = "systemctl show " + unit + " -p ActiveState -p Result; "
                    + "journalctl -q -u " + unit + " -o cat --no-pager | tail -20";
            ScriptResult result = salt().doExecute(cmd, props, vm, actionLog);
            String out = result.getResultMsg();
            if (out == null) {
                continue;
            }
            if (out.contains(Jdk21Const.MARK_FAILED) || out.contains("ActiveState=failed")) {
                String detail = scriptDetail(out);
                throw new IllegalStateException((detail == null ? "目标机部署失败" : detail) + "，发布单元 " + unit);
            }
            if (out.contains(Jdk21Const.MARK_SUCCESS) && out.contains("ActiveState=inactive")) {
                return out.trim();
            }
            if (out.contains(Jdk21Const.MARK_VERIFIED) && out.contains("ActiveState=inactive")) {
                return out.trim();
            }
        }
        throw new IllegalStateException("等待目标机部署结果超时：" + unit);
    }

    private static String firstLine(String text, String prefix) {
        for (String line : text.split("[\\r\\n]+")) {
            if (line.startsWith(prefix)) {
                return line.trim();
            }
        }
        return null;
    }

    /** 从 journal 尾部提取脚本真实错误行：跳过内嵌 base64、systemd 单元记录与空行。 */
    private static String scriptDetail(String text) {
        String curl = firstLine(text, "curl: (");
        if (curl != null) {
            return curl;
        }
        for (String line : text.split("[\\r\\n]+")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("ActiveState=") || t.contains(".service")
                    || t.startsWith("/bin/echo") || t.length() > 300) {
                continue;
            }
            if (t.startsWith("Result=") || t.startsWith("UNIT") || t.startsWith("Loaded")) {
                continue;
            }
            return t;
        }
        return null;
    }

    private String command(String mode, String app, String env, String runId, String extraEnv, String args) {
        StringBuilder sb = new StringBuilder();
        sb.append("/bin/echo ").append(Jdk21Support.shellQuote(base64Script()))
                .append(" | base64 -d | THEONE_DEPLOY_ENV=").append(env).append(' ');
        if (extraEnv != null && !extraEnv.trim().isEmpty()) {
            sb.append(extraEnv.trim()).append(' ');
        }
        sb.append("/bin/bash -s -- ").append(mode).append(' ')
                .append(Jdk21Support.shellQuote(app));
        if (runId != null && !runId.trim().isEmpty()) {
            sb.append(' ').append(runId);
        }
        if (args != null && !args.trim().isEmpty()) {
            sb.append(' ').append(args);
        }
        return sb.toString();
    }

    /** 只读 git 解析：经 IApiSaltService 直下发到指定主机，不落动作日志（绕过 appender 的 NPE）。 */
    public ScriptResult gitResolve(String command, Map<String, String> props, ToVm vm) {
        try {
            com.lvmama.prism.common.devops.service.IApiSaltService salt =
                    SpringUtil.getBean(com.lvmama.prism.common.devops.service.IApiSaltService.class);
            com.lvmama.prism.common.devops.entity.ScriptRequest script =
                    new com.lvmama.prism.common.devops.entity.ScriptRequest();
            script.setCmd(com.lvmama.theone.build.util.StringUtil.convertToLinuxLineSeparator(command));
            script.setTgt(vm.getIp());
            com.lvmama.prism.common.devops.entity.RequestBody<com.lvmama.prism.common.devops.entity.ScriptRequest> body =
                    new com.lvmama.prism.common.devops.entity.RequestBody<com.lvmama.prism.common.devops.entity.ScriptRequest>();
            body.setData(script);
            com.lvmama.prism.common.devops.entity.ResponseBody<java.util.Map<String, com.lvmama.prism.common.devops.entity.ScriptResult>> resp =
                    salt.executeCommand(body);
            ScriptResult out = new ScriptResult();
            if (resp == null || resp.getData() == null
                    || !com.lvmama.prism.common.devops.entity.Status.SUCCESS.name().equals(resp.getStatus().name())) {
                out.setExitStatus(1);
                return out;
            }
            com.lvmama.prism.common.devops.entity.ScriptResult r = resp.getData().get(vm.getIp());
            if (r == null) {
                out.setExitStatus(1);
                return out;
            }
            out.setExitStatus(r.getExitStatus());
            out.setResultMsg(r.getResultMsg());
            out.setErrorMsg(r.getErrorMsg());
            return out;
        } catch (RuntimeException e) {
            log.warn("git 解析 Salt 调用失败: " + e.getMessage(), e);
            ScriptResult out = new ScriptResult();
            out.setExitStatus(1);
            out.setErrorMsg(e.getClass().getSimpleName() + ": " + e.getMessage());
            return out;
        }
    }

    private SaltExecScriptExecutor salt() {
        return SpringUtil.getBean(SaltExecScriptExecutor.class);
    }
}
