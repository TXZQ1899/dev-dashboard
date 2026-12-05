package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

@Controller
@RequestMapping("/ops/jdk21/phoenix-order")
public final class PhoenixOrderBuildController {
    private static final String ROOT = "/opt/devops-jdk21-lab";
    private static final Path STATE = Paths.get(ROOT,"phase-three-state");
    private static final Path SCOPE = Paths.get(ROOT,"phase-three","scope.json");
    private static final String URI = "/ops/jdk21/phoenix-order";
    private static final String TOKEN = "phoenixOrderBuildCsrf";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    @Resource(name="dataSource")
    private DataSource dataSource;

    @RequestMapping(method=RequestMethod.GET)
    public void page(@CurrentUser User user,@RequestParam(value="run",required=false) String run,
            @RequestParam(value="format",required=false) String format,
            HttpServletRequest request,HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control","no-store");
        if (!authorized(user)) { response.sendError(403); return; }
        JSONObject scope = read(SCOPE);
        if (!valid(scope)) { response.sendError(409,"Phoenix TEST build configuration does not match the approved scope"); return; }
        if (run == null) {
            JSONObject latest = read(STATE.resolve("latest.json"));
            run = latest == null ? null : latest.getString("runId");
        }
        if (run != null && !run.matches("[0-9a-f-]{36}")) { response.sendError(404); return; }
        JSONObject state = run == null ? null : read(STATE.resolve(run).resolve("status.json"));
        if ("json".equals(format)) {
            if (state == null) { response.sendError(404); return; }
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().print(state.toJSONString());
            return;
        }
        String csrf = UUID.randomUUID().toString();
        request.getSession().setAttribute(TOKEN,csrf);
        response.setContentType("text/html;charset=UTF-8");
        PrintWriter out = response.getWriter();
        String status = state == null ? "未发起" : state.getString("status");
        boolean running = "REQUESTED".equals(status) || "SUBMITTING".equals(status)
                || "QUEUED".equals(status) || "BUILDING".equals(status);
        out.print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><meta name=viewport content='width=device-width,initial-scale=1'>");
        out.print("<title>phoenix-order JDK 21 TEST 构建</title>");
        if (running) out.print("<meta http-equiv=refresh content=8>");
        out.print("<style>body{font:15px/1.55 sans-serif;color:#24304a;margin:40px auto;padding:0 22px;max-width:860px;background:#f6f8fc}h1{font-size:26px}table{background:white;border:1px solid #dce2ec;border-radius:6px;margin:16px 0;width:100%;border-spacing:0}th,td{padding:7px 12px;border-bottom:1px solid #e7ebf1;text-align:left}th{width:24%}code{word-break:break-word}button{background:#2167c9;color:white;border:0;border-radius:4px;padding:9px 16px;cursor:pointer}a{color:#1b54a7}</style>");
        out.print("<h1>phoenix-order JDK 21 TEST 构建</h1><p>构建及验包入口。<a href='/theone-web/ops/jdk21/phoenix-order/deploy'>打开 TEST 部署</a>。</p><table>");
        row(out,"应用 ID",1532);
        row(out,"TEST 配置 ID",scope.get("config"));
        row(out,"资源类型",scope.get("resourceType"));
        row(out,"构建关联资源 ID",scope.get("resourceId"));
        row(out,"Git Ref",scope.get("gitRef"));
        row(out,"Jenkins Job","JDK_21_Jar");
        row(out,"制品","phoenix-order-web-exec.jar");
        row(out,"状态",status);
        if (state!=null) {
            row(out,"本次运行",state.get("runId"));
            row(out,"Jenkins 队列",state.get("queueId"));
            row(out,"Jenkins 构建号",state.get("buildNumber"));
            row(out,"构建结果",state.get("buildResult"));
            row(out,"制品库校验",state.get("repositoryVerification"));
            row(out,"Git 提交",state.get("commit"));
            row(out,"制品版本",state.get("version"));
            row(out,"SHA-256",state.get("sha256"));
            if (state.containsKey("error")) row(out,"失败原因",state.get("error"));
        }
        out.print("</table>");
        if ("BUILT".equals(status)) out.print("<p>Jenkins 构建完成，等待在制品库本地核对和登记校验结果。</p>");
        if (!running) out.print("<form method='post' action='"+escape(request.getContextPath()+URI)+"'><input type='hidden' name='csrf' value='"+escape(csrf)+"'><button>开始 JDK 21 构建</button></form>");
        out.print("<p><a href='"+escape(scope.getString("runtimeBase")+"spring-boot-jdk21-runtime-1.0.0.tar.gz")+"'>运行模板 1.0.0</a></p></html>");
    }

    @RequestMapping(method=RequestMethod.POST)
    public void launch(@CurrentUser User user,@RequestParam("csrf") String csrf,
            HttpServletRequest request,HttpServletResponse response) throws IOException {
        if (!authorized(user)) { response.sendError(403); return; }
        Object expected = request.getSession().getAttribute(TOKEN);
        request.getSession().removeAttribute(TOKEN);
        if (!csrf.equals(expected)) { response.sendError(403,"Invalid or expired build form"); return; }
        JSONObject scope = read(SCOPE);
        if (!valid(scope)) { response.sendError(409,"Phoenix TEST build configuration does not match the approved scope"); return; }
        Process process = new ProcessBuilder("/bin/python3",ROOT+"/phase-three/submit.py",user.getUsername())
                .redirectErrorStream(true).start();
        try {
            String run;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(),UTF8))) {
                run=reader.readLine();
            }
            if (process.waitFor()!=0 || run==null || !run.matches("[0-9a-f-]{36}")) {
                response.sendError(503,"Phoenix build broker is unavailable");
                return;
            }
            response.sendRedirect(request.getContextPath()+URI+"?run="+run);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            response.sendError(503,"Build submission interrupted");
        }
    }

    private boolean authorized(User user) throws IOException {
        JSONObject scope = read(SCOPE);
        return user != null && SecurityUtils.getSubject().isAuthenticated() && scope != null
                && scope.getJSONArray("operators").contains(user.getUsername());
    }

    private boolean valid(JSONObject scope) {
        if (scope==null || scope.getIntValue("appId")!=1532 || scope.getIntValue("resourceId")!=38516) return false;
        JdbcTemplate db = new JdbcTemplate(dataSource);
        Integer found = db.queryForObject(
            "SELECT COUNT(*) FROM ops_app_instance_config c JOIN ops_app a ON a.id=c.app_id "
            + "WHERE c.ID=? AND a.id=1532 AND a.app_name='phoenix-order' AND a.app_type='war8' "
            + "AND a.jdk_version='JDK18' AND c.app_type='app' AND c.jdk_version='JDK21' "
            + "AND c.version_control_url=? AND c.version_control_name='release-test-jdk21' "
            + "AND COALESCE(c.vm_id,'')='' "
            + "AND NOT EXISTS(SELECT 1 FROM ops_app_deploy d WHERE d.config_id=c.ID)",
            Integer.class,scope.getLong("config"),scope.getString("gitUrl"));
        return Integer.valueOf(1).equals(found);
    }

    private static JSONObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return null;
        if (Files.size(file)>32768) throw new IOException("Unexpected build metadata size");
        return JSON.parseObject(new String(Files.readAllBytes(file),UTF8));
    }

    private static void row(PrintWriter out,String label,Object value) {
        out.print("<tr><th>"+escape(label)+"</th><td><code>"+escape(value)+"</code></td></tr>");
    }

    private static String escape(Object value) {
        if (value==null || "".equals(value)) return "—";
        return value.toString().replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
}
