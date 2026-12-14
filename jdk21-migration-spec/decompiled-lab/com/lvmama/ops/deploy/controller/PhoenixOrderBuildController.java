/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@RequestMapping(value={"/ops/jdk21/phoenix-order"})
public final class PhoenixOrderBuildController {
    private static final String ROOT = "/opt/devops-jdk21-lab";
    private static final Path STATE = Paths.get("/opt/devops-jdk21-lab", "phase-three-state");
    private static final Path SCOPE = Paths.get("/opt/devops-jdk21-lab", "phase-three", "scope.json");
    private static final String URI = "/ops/jdk21/phoenix-order";
    private static final String TOKEN = "phoenixOrderBuildCsrf";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    @Resource(name="dataSource")
    private DataSource dataSource;

    @RequestMapping(method={RequestMethod.GET})
    public void page(@CurrentUser User user, @RequestParam(value="run", required=false) String string, @RequestParam(value="format", required=false) String string2, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        JSONObject jSONObject;
        httpServletResponse.setHeader("Cache-Control", "no-store");
        if (!this.authorized(user)) {
            httpServletResponse.sendError(403);
            return;
        }
        JSONObject jSONObject2 = PhoenixOrderBuildController.read(SCOPE);
        if (!this.valid(jSONObject2)) {
            httpServletResponse.sendError(409, "Phoenix TEST build configuration does not match the approved scope");
            return;
        }
        if (string == null) {
            jSONObject = PhoenixOrderBuildController.read(STATE.resolve("latest.json"));
            String string3 = string = jSONObject == null ? null : jSONObject.getString("runId");
        }
        if (string != null && !string.matches("[0-9a-f-]{36}")) {
            httpServletResponse.sendError(404);
            return;
        }
        JSONObject jSONObject3 = jSONObject = string == null ? null : PhoenixOrderBuildController.read(STATE.resolve(string).resolve("status.json"));
        if ("json".equals(string2)) {
            if (jSONObject == null) {
                httpServletResponse.sendError(404);
                return;
            }
            httpServletResponse.setContentType("application/json;charset=UTF-8");
            httpServletResponse.getWriter().print(jSONObject.toJSONString());
            return;
        }
        String string4 = UUID.randomUUID().toString();
        httpServletRequest.getSession().setAttribute(TOKEN, (Object)string4);
        httpServletResponse.setContentType("text/html;charset=UTF-8");
        PrintWriter printWriter = httpServletResponse.getWriter();
        String string5 = jSONObject == null ? "\u672a\u53d1\u8d77" : jSONObject.getString("status");
        boolean bl = "REQUESTED".equals(string5) || "SUBMITTING".equals(string5) || "QUEUED".equals(string5) || "BUILDING".equals(string5);
        printWriter.print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><meta name=viewport content='width=device-width,initial-scale=1'>");
        printWriter.print("<title>phoenix-order JDK 21 TEST \u6784\u5efa</title>");
        if (bl) {
            printWriter.print("<meta http-equiv=refresh content=8>");
        }
        printWriter.print("<style>body{font:15px/1.55 sans-serif;color:#24304a;margin:40px auto;padding:0 22px;max-width:860px;background:#f6f8fc}h1{font-size:26px}table{background:white;border:1px solid #dce2ec;border-radius:6px;margin:16px 0;width:100%;border-spacing:0}th,td{padding:7px 12px;border-bottom:1px solid #e7ebf1;text-align:left}th{width:24%}code{word-break:break-word}button{background:#2167c9;color:white;border:0;border-radius:4px;padding:9px 16px;cursor:pointer}a{color:#1b54a7}</style>");
        printWriter.print("<h1>phoenix-order JDK 21 TEST \u6784\u5efa</h1><p>\u6784\u5efa\u53ca\u9a8c\u5305\u5165\u53e3\u3002<a href='/theone-web/ops/jdk21/phoenix-order/deploy'>\u6253\u5f00 TEST \u90e8\u7f72</a>\u3002</p><table>");
        PhoenixOrderBuildController.row(printWriter, "\u5e94\u7528 ID", 1532);
        PhoenixOrderBuildController.row(printWriter, "TEST \u914d\u7f6e ID", jSONObject2.get((Object)"config"));
        PhoenixOrderBuildController.row(printWriter, "\u8d44\u6e90\u7c7b\u578b", jSONObject2.get((Object)"resourceType"));
        PhoenixOrderBuildController.row(printWriter, "\u6784\u5efa\u5173\u8054\u8d44\u6e90 ID", jSONObject2.get((Object)"resourceId"));
        PhoenixOrderBuildController.row(printWriter, "Git Ref", jSONObject2.get((Object)"gitRef"));
        PhoenixOrderBuildController.row(printWriter, "Jenkins Job", "JDK_21_Jar");
        PhoenixOrderBuildController.row(printWriter, "\u5236\u54c1", "phoenix-order-web-exec.jar");
        PhoenixOrderBuildController.row(printWriter, "\u72b6\u6001", string5);
        if (jSONObject != null) {
            PhoenixOrderBuildController.row(printWriter, "\u672c\u6b21\u8fd0\u884c", jSONObject.get((Object)"runId"));
            PhoenixOrderBuildController.row(printWriter, "Jenkins \u961f\u5217", jSONObject.get((Object)"queueId"));
            PhoenixOrderBuildController.row(printWriter, "Jenkins \u6784\u5efa\u53f7", jSONObject.get((Object)"buildNumber"));
            PhoenixOrderBuildController.row(printWriter, "\u6784\u5efa\u7ed3\u679c", jSONObject.get((Object)"buildResult"));
            PhoenixOrderBuildController.row(printWriter, "\u5236\u54c1\u5e93\u6821\u9a8c", jSONObject.get((Object)"repositoryVerification"));
            PhoenixOrderBuildController.row(printWriter, "Git \u63d0\u4ea4", jSONObject.get((Object)"commit"));
            PhoenixOrderBuildController.row(printWriter, "\u5236\u54c1\u7248\u672c", jSONObject.get((Object)"version"));
            PhoenixOrderBuildController.row(printWriter, "SHA-256", jSONObject.get((Object)"sha256"));
            if (jSONObject.containsKey((Object)"error")) {
                PhoenixOrderBuildController.row(printWriter, "\u5931\u8d25\u539f\u56e0", jSONObject.get((Object)"error"));
            }
        }
        printWriter.print("</table>");
        if ("BUILT".equals(string5)) {
            printWriter.print("<p>Jenkins \u6784\u5efa\u5b8c\u6210\uff0c\u7b49\u5f85\u5728\u5236\u54c1\u5e93\u672c\u5730\u6838\u5bf9\u548c\u767b\u8bb0\u6821\u9a8c\u7ed3\u679c\u3002</p>");
        }
        if (!bl) {
            printWriter.print("<form method='post' action='" + PhoenixOrderBuildController.escape(httpServletRequest.getContextPath() + URI) + "'><input type='hidden' name='csrf' value='" + PhoenixOrderBuildController.escape(string4) + "'><button>\u5f00\u59cb JDK 21 \u6784\u5efa</button></form>");
        }
        printWriter.print("<p><a href='" + PhoenixOrderBuildController.escape(jSONObject2.getString("runtimeBase") + "spring-boot-jdk21-runtime-1.0.0.tar.gz") + "'>\u8fd0\u884c\u6a21\u677f 1.0.0</a></p></html>");
    }

    @RequestMapping(method={RequestMethod.POST})
    public void launch(@CurrentUser User user, @RequestParam(value="csrf") String string, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        if (!this.authorized(user)) {
            httpServletResponse.sendError(403);
            return;
        }
        Object object = httpServletRequest.getSession().getAttribute(TOKEN);
        httpServletRequest.getSession().removeAttribute(TOKEN);
        if (!string.equals(object)) {
            httpServletResponse.sendError(403, "Invalid or expired build form");
            return;
        }
        JSONObject jSONObject = PhoenixOrderBuildController.read(SCOPE);
        if (!this.valid(jSONObject)) {
            httpServletResponse.sendError(409, "Phoenix TEST build configuration does not match the approved scope");
            return;
        }
        Process process = new ProcessBuilder("/bin/python3", "/opt/devops-jdk21-lab/phase-three/submit.py", user.getUsername()).redirectErrorStream(true).start();
        try {
            String string2;
            try (BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(process.getInputStream(), UTF8));){
                string2 = bufferedReader.readLine();
            }
            if (process.waitFor() != 0 || string2 == null || !string2.matches("[0-9a-f-]{36}")) {
                httpServletResponse.sendError(503, "Phoenix build broker is unavailable");
                return;
            }
            httpServletResponse.sendRedirect(httpServletRequest.getContextPath() + URI + "?run=" + string2);
        }
        catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            httpServletResponse.sendError(503, "Build submission interrupted");
        }
    }

    private boolean authorized(User user) throws IOException {
        JSONObject jSONObject = PhoenixOrderBuildController.read(SCOPE);
        return user != null && SecurityUtils.getSubject().isAuthenticated() && jSONObject != null && jSONObject.getJSONArray("operators").contains((Object)user.getUsername());
    }

    private boolean valid(JSONObject jSONObject) {
        if (jSONObject == null || jSONObject.getIntValue("appId") != 1532 || jSONObject.getIntValue("resourceId") != 38516) {
            return false;
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ops_app_instance_config c JOIN ops_app a ON a.id=c.app_id WHERE c.ID=? AND a.id=1532 AND a.app_name='phoenix-order' AND a.app_type='war8' AND a.jdk_version='JDK18' AND c.app_type='app' AND c.jdk_version='JDK21' AND c.version_control_url=? AND c.version_control_name='release-test-jdk21' AND COALESCE(c.vm_id,'')='' AND NOT EXISTS(SELECT 1 FROM ops_app_deploy d WHERE d.config_id=c.ID)", Integer.class, new Object[]{jSONObject.getLong("config"), jSONObject.getString("gitUrl")});
        return Integer.valueOf(1).equals(n);
    }

    private static JSONObject read(Path path) throws IOException {
        if (!Files.isRegularFile(path, new LinkOption[0])) {
            return null;
        }
        if (Files.size(path) > 32768L) {
            throw new IOException("Unexpected build metadata size");
        }
        return JSON.parseObject((String)new String(Files.readAllBytes(path), UTF8));
    }

    private static void row(PrintWriter printWriter, String string, Object object) {
        printWriter.print("<tr><th>" + PhoenixOrderBuildController.escape(string) + "</th><td><code>" + PhoenixOrderBuildController.escape(object) + "</code></td></tr>");
    }

    private static String escape(Object object) {
        if (object == null || "".equals(object)) {
            return "\u2014";
        }
        return object.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
