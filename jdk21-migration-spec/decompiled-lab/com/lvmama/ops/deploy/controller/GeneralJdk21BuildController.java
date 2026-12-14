/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21Routing;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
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
import java.util.List;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@RequestMapping(value={"/ops/jdk21/build"})
public final class GeneralJdk21BuildController {
    private static final String ROOT = "/opt/devops-jdk21-lab";
    private static final String ROUTE = "/ops/jdk21/build";
    private static final Path STATE = Paths.get("/opt/devops-jdk21-lab", "phase-three-state");
    private static final String CSRF = "generalJdk21BuildCsrf";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    @Autowired
    private OpsAppInstanceConfigService configs;

    @RequestMapping(method={RequestMethod.GET})
    public void page(@CurrentUser User user, @RequestParam(value="appId") Long appId, @RequestParam(value="configId", required=false) Long configId, @RequestParam(value="run", required=false) String run, HttpServletRequest request, HttpServletResponse response) throws IOException {
        boolean running;
        OpsAppEntity app = this.authorized(user, appId);
        if (app == null) {
            response.sendError(403);
            return;
        }
        if (run == null) {
            JSONObject latest = GeneralJdk21BuildController.read(STATE.resolve("latest.app-" + appId + ".json"));
            run = latest == null ? null : latest.getString("runId");
        }
        JSONObject status = null;
        if (run != null) {
            if (!run.matches("[a-f0-9-]{36}")) {
                response.sendError(404);
                return;
            }
            status = GeneralJdk21BuildController.read(STATE.resolve(run).resolve("status.json"));
            if (status == null || !appId.equals(status.getLong("appId"))) {
                response.sendError(404);
                return;
            }
        }
        String csrf = GeneralJdk21BuildController.token(request.getSession());
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("text/html;charset=UTF-8");
        PrintWriter out = response.getWriter();
        out.print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>JDK 21 \u6784\u5efa</title><style>body{font:15px/1.6 sans-serif;max-width:780px;margin:40px auto;padding:0 24px;color:#25334a}button,select{font:inherit;padding:6px 10px}dt{font-weight:600}dd{margin:0 0 8px;overflow-wrap:anywhere}</style>");
        String stage = status == null ? "" : status.getString("status");
        boolean bl = running = "REQUESTED".equals(stage) || "SUBMITTING".equals(stage) || "QUEUED".equals(stage) || "BUILDING".equals(stage);
        if (running) {
            out.print("<meta http-equiv='refresh' content='8'>");
        }
        String job = status == null ? "JDK_21_Jar_TEST" : status.getString("job");
        out.print("<h1>" + GeneralJdk21BuildController.escape(app.getAppName()) + " \u00b7 JDK 21 \u6784\u5efa</h1><p>Jenkins \u4efb\u52a1 <code>" + GeneralJdk21BuildController.escape(job == null ? "JDK_21_Jar_TEST" : job) + "</code></p>");
        if (status != null) {
            out.print("<dl>");
            GeneralJdk21BuildController.row(out, "\u72b6\u6001", stage);
            GeneralJdk21BuildController.row(out, "Jenkins \u6784\u5efa\u53f7", status.get((Object)"buildNumber"));
            GeneralJdk21BuildController.row(out, "Git \u5206\u652f", status.get((Object)"gitRef"));
            GeneralJdk21BuildController.row(out, "\u5236\u54c1", status.get((Object)"artifact"));
            GeneralJdk21BuildController.row(out, "\u5236\u54c1\u5e93\u6821\u9a8c", status.get((Object)"repositoryVerification"));
            GeneralJdk21BuildController.row(out, "\u5931\u8d25\u539f\u56e0", status.get((Object)"error"));
            out.print("</dl>");
        }
        if (!running) {
            Searchable query = Searchable.newSearchable();
            query.addSearchFilter("appId", SearchOperator.eq, (Object)appId);
            List records = this.configs.findAllWithNoPageNoSort(query);
            StringBuilder options = new StringBuilder();
            if ("app".equals(app.getAppType()) && GeneralJdk21.selected(app.getJdkVersion())) {
                options.append("<option value='0'>\u5e94\u7528\u9ed8\u8ba4\u914d\u7f6e</option>");
            }
            for (Object record : records) {
                OpsAppInstanceConfig config = (OpsAppInstanceConfig)record;
                if (!GeneralJdk21BuildController.canBuild(app, config)) continue;
                options.append("<option value='").append(config.getId()).append("'").append(((Long)config.getId()).equals(configId) ? " selected" : "").append(">\u6d4b\u8bd5\u5b9e\u4f8b ").append(config.getId()).append(" \u00b7 ").append(GeneralJdk21BuildController.escape(config.getVersionControlName())).append("</option>");
            }
            if (options.length() == 0) {
                out.print("<p>\u8bf7\u5148\u5728\u5e94\u7528\u914d\u7f6e\u6216\u6d4b\u8bd5\u5b9e\u4f8b\u4e2d\u9009\u62e9 JDK 21 \u5e76\u901a\u8fc7 POM \u6821\u9a8c\u3002</p>");
            } else {
                out.print("<form method='post' action='" + request.getContextPath() + ROUTE + "'>" + "<input type='hidden' name='appId' value='" + appId + "'><input type='hidden' name='csrf' value='" + csrf + "'>" + "<label>\u6784\u5efa\u914d\u7f6e <select name='configId'>" + options + "</select></label> <button>\u5f00\u59cb\u6784\u5efa</button></form>");
            }
        }
        out.print("<p><a href='/#/project/application/info?id=" + appId + "'>\u8fd4\u56de\u5e94\u7528\u8be6\u60c5</a></p></html>");
    }

    @RequestMapping(method={RequestMethod.POST})
    public void submit(@CurrentUser User user, @RequestParam(value="appId") Long appId, @RequestParam(value="configId") Long configId, @RequestParam(value="csrf") String csrf, HttpServletRequest request, HttpServletResponse response) throws IOException {
        JSONObject result;
        String error;
        OpsAppInstanceConfig config;
        OpsAppEntity app = this.authorized(user, appId);
        if (app == null || !csrf.equals(request.getSession().getAttribute(CSRF))) {
            response.sendError(403);
            return;
        }
        OpsAppInstanceConfig opsAppInstanceConfig = config = configId > 0L ? GeneralJdk21.findConfig(configId) : null;
        if (!(configId >= 0L && (configId <= 0L || config != null && GeneralJdk21BuildController.canBuild(app, config)) && (configId != 0L || "app".equals(app.getAppType()) && GeneralJdk21.selected(app.getJdkVersion())))) {
            GeneralJdk21BuildController.message(response, 409, "\u8bf7\u9009\u62e9\u5f53\u524d\u5e94\u7528\u5df2\u4fdd\u5b58\u7684 JDK 21 \u6784\u5efa\u914d\u7f6e");
            return;
        }
        String url = app.getDefaultContrVersionUrlMaster();
        String ref = app.getDefaultContrVersionMasterName();
        String pom = app.getRootPom();
        if (config != null) {
            url = GeneralJdk21.value(config.getVersionControlUrl(), url);
            ref = GeneralJdk21.value(config.getVersionControlName(), ref);
            pom = GeneralJdk21.value(config.getRootPom(), pom);
        }
        if ((error = GeneralJdk21.validationError(result = GeneralJdk21.check(url, ref, pom, appId))) != null) {
            GeneralJdk21BuildController.message(response, 409, error);
            return;
        }
        if (!result.containsKey((Object)"artifact")) {
            GeneralJdk21BuildController.message(response, 409, "\u8be5\u5e94\u7528\u3001\u4ed3\u5e93\u548c\u5206\u652f\u7ec4\u5408\u5c1a\u672a\u767b\u8bb0 Jenkins \u5236\u54c1\u6620\u5c04");
            return;
        }
        JSONObject payload = new JSONObject();
        payload.put("operator", (Object)user.getUsername());
        payload.put("appId", (Object)appId);
        payload.put("configId", (Object)configId);
        payload.put("environment", (Object)"TEST");
        payload.put("artifact", (Object)result.getString("artifact"));
        payload.put("repository", (Object)result.getString("repository"));
        payload.put("ref", (Object)result.getString("ref"));
        payload.put("validatedCommit", (Object)result.getString("commit"));
        String run = GeneralJdk21BuildController.broker(payload);
        if (run == null) {
            GeneralJdk21BuildController.message(response, 503, "Jenkins \u6784\u5efa\u63d0\u4ea4\u670d\u52a1\u6682\u4e0d\u53ef\u7528");
            return;
        }
        response.sendRedirect(request.getContextPath() + ROUTE + "?appId=" + appId + "&configId=" + configId + "&run=" + run);
    }

    private OpsAppEntity authorized(User user, Long appId) {
        if (!GeneralJdk21.enabled() || user == null || !GeneralJdk21.allowed(appId, false) && !GeneralJdk21.allowed(appId, true)) {
            return null;
        }
        OpsAppEntity app = GeneralJdk21.findApp(appId);
        return app != null && ("app".equalsIgnoreCase(app.getAppType()) || Long.valueOf(1532L).equals(appId)) ? app : null;
    }

    private static boolean canBuild(OpsAppEntity app, OpsAppInstanceConfig config) {
        return ((Long)app.getId()).equals(config.getAppId()) && "app".equalsIgnoreCase(config.getAppType()) && GeneralJdk21.selected(config.getJdkVersion()) && ("app".equalsIgnoreCase(app.getAppType()) || Jdk21Routing.phoenix(config.getId(), app.getId()));
    }

    /*
     * Enabled aggressive block sorting
     * Enabled unnecessary exception pruning
     * Enabled aggressive exception aggregation
     */
    private static String broker(JSONObject payload) throws IOException {
        Process process = new ProcessBuilder("/bin/python3", "/opt/devops-jdk21-lab/phase-three/submit.py", "--general", payload.toJSONString()).redirectErrorStream(true).start();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(process.getInputStream(), UTF8));){
            String run = input.readLine();
            String string = process.waitFor() == 0 && run != null && run.matches("[0-9a-f-]{36}") ? run : null;
            return string;
        }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static JSONObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file, new LinkOption[0]) || Files.size(file) > 32768L) {
            return null;
        }
        return JSON.parseObject((String)new String(Files.readAllBytes(file), UTF8));
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    private static String token(HttpSession session) {
        HttpSession httpSession = session;
        synchronized (httpSession) {
            String token = (String)session.getAttribute(CSRF);
            if (token == null) {
                token = UUID.randomUUID().toString();
                session.setAttribute(CSRF, (Object)token);
            }
            return token;
        }
    }

    private static void row(PrintWriter out, String name, Object value) {
        if (value != null && !"".equals(value)) {
            out.print("<dt>" + name + "</dt><dd>" + GeneralJdk21BuildController.escape(value) + "</dd>");
        }
    }

    private static void message(HttpServletResponse response, int status, String text) throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("text/html;charset=UTF-8");
        response.getWriter().print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><title>JDK 21 \u6784\u5efa</title><p>" + GeneralJdk21BuildController.escape(text) + "</p></html>");
    }

    private static String escape(Object value) {
        return value == null ? "" : value.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
