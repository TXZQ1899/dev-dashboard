/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import com.lvmama.theone.build.extra.PlanExecutor;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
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
@RequestMapping(value={"/ops/jdk21/phoenix-order/deploy"})
public final class PhoenixOrderDeployController {
    private static final String LAB = "/opt/devops-jdk21-lab";
    private static final Path NATIVE = Paths.get("/opt/devops-jdk21-lab", "phase-four", "native.json");
    private static final Path PHASE3 = Paths.get("/opt/devops-jdk21-lab", "phase-three-state");
    private static final String CSRF = "phoenixOrderDeploymentCsrf";
    private static final int[] ACTIONS = new int[]{1, 8, 19, 5, 20, 11, 18, 25, 4, 3, 24};
    @Resource(name="dataSource")
    private DataSource dataSource;
    @Resource
    private PlanExecutor planExecutor;

    @RequestMapping(method={RequestMethod.GET})
    public void page(@CurrentUser User user, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        JSONObject jSONObject = this.approved(user, httpServletResponse);
        if (jSONObject == null) {
            return;
        }
        String string = UUID.randomUUID().toString();
        httpServletRequest.getSession().setAttribute(CSRF, (Object)string);
        httpServletResponse.setContentType("text/html;charset=UTF-8");
        PrintWriter printWriter = httpServletResponse.getWriter();
        printWriter.print("<!doctype html><html lang='zh-CN'><meta charset='utf-8'><title>phoenix-order JDK 21 TEST \u90e8\u7f72</title>");
        printWriter.print("<style>body{margin:48px auto;padding:0 20px;max-width:760px;font:16px/1.6 sans-serif;color:#24304a}button{padding:8px 14px}</style>");
        printWriter.print("<h1>phoenix-order JDK 21 TEST \u90e8\u7f72</h1><p>\u76ee\u6807 10.58.9.227\uff0cVM 2969\uff0c\u76d1\u542c 127.0.0.1:6003\u3002");
        printWriter.print("\u4f7f\u7528\u5df2\u5728\u5236\u54c1\u5e93\u9a8c\u5305\u7684 Jenkins JDK_21_Jar #14\u3002</p><p>\u65e5\u5fd7\u5199\u5165 journald\u3002Flume\u3001Anchor \u548c Kong \u6302\u8f7d\u6682\u4e0d\u6267\u884c\u3002</p>");
        printWriter.print("<p>\u8d44\u6e90 " + jSONObject.getLongValue("resourceId") + "\uff0c\u8ba1\u5212 " + jSONObject.getLongValue("planId") + "\u3002</p>");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        List list = jdbcTemplate.queryForList("SELECT ID FROM to_build WHERE PLAN_ID=? AND SCENE_ID=283 ORDER BY ID DESC LIMIT 1", Long.class, new Object[]{jSONObject.getLong("planId")});
        if (!list.isEmpty()) {
            Long l = (Long)list.get(0);
            String string2 = (String)jdbcTemplate.queryForObject("SELECT STATUS FROM to_build WHERE ID=?", String.class, new Object[]{l});
            if (string2 == null || !string2.matches("[a-zA-Z_0-9-]{1,30}")) {
                string2 = "PENDING";
            }
            printWriter.print("<p>TheOne \u6267\u884c\u8bb0\u5f55 " + l + "\uff0c\u72b6\u6001 " + string2 + "\u3002</p>");
        }
        printWriter.print("<form method='post'><input name='csrf' type='hidden' value='" + string + "'><button type='submit'>\u6267\u884c TEST \u90e8\u7f72\u8ba1\u5212</button></form>");
        printWriter.print("<p><a href='../phoenix-order'>\u67e5\u770b\u6784\u5efa\u4e0e\u9a8c\u5305</a></p></html>");
    }

    @RequestMapping(method={RequestMethod.POST})
    public synchronized void launch(@CurrentUser User user, @RequestParam(value="csrf") String string, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        JSONObject jSONObject = this.approved(user, httpServletResponse);
        if (jSONObject == null) {
            return;
        }
        Object object = httpServletRequest.getSession().getAttribute(CSRF);
        httpServletRequest.getSession().removeAttribute(CSRF);
        if (!string.equals(object)) {
            httpServletResponse.sendError(403);
            return;
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_build WHERE PLAN_ID=? AND END_TIME IS NULL", Integer.class, new Object[]{jSONObject.getLong("planId")});
        if (n != null && n > 0) {
            httpServletResponse.sendError(409, "The scoped plan is still running");
            return;
        }
        Long l = this.planExecutor.buildPlan(jSONObject.getLong("planId"), (Long)user.getId());
        if (l == null || l <= 0L) {
            httpServletResponse.sendError(503, "TheOne did not create a deployment record");
            return;
        }
        httpServletResponse.sendRedirect(httpServletRequest.getContextPath() + "/ops/jdk21/phoenix-order/deploy?build=" + l);
    }

    private JSONObject approved(User user, HttpServletResponse httpServletResponse) throws IOException {
        httpServletResponse.setHeader("Cache-Control", "no-store");
        if (!("/opt/devops-jdk21-lab/theone".equals(System.getProperty("catalina.base")) && user != null && SecurityUtils.getSubject().isAuthenticated() && "tangwei1".equals(user.getUsername()))) {
            httpServletResponse.sendError(403);
            return null;
        }
        JSONObject jSONObject = PhoenixOrderDeployController.read(NATIVE);
        if (jSONObject == null || !this.valid(jSONObject)) {
            httpServletResponse.sendError(409, "The phoenix-order TEST plan and verified build do not match the approved scope");
            return null;
        }
        return jSONObject;
    }

    private boolean valid(JSONObject jSONObject) throws IOException {
        String string = jSONObject.getString("runId");
        if (!"635b54e7-bee7-4cce-964a-e83a5c5c1b1a".equals(string)) {
            return false;
        }
        JSONObject jSONObject2 = PhoenixOrderDeployController.read(PHASE3.resolve(string).resolve("status.json"));
        if (!(jSONObject2 != null && "READY".equals(jSONObject2.getString("status")) && "VERIFIED_LOCAL".equals(jSONObject2.getString("repositoryVerification")) && "SUCCESS".equals(jSONObject2.getString("buildResult")) && jSONObject2.getIntValue("buildNumber") == 14 && "ab7b5290b68ffcd44e2ba27ab7d06397b3df213f49cca89b1b1b78f979e99456".equals(jSONObject2.getString("sha256")))) {
            return false;
        }
        long l = jSONObject.getLongValue("resourceId");
        StringBuilder stringBuilder = new StringBuilder();
        for (int n : ACTIONS) {
            if (stringBuilder.length() > 0) {
                stringBuilder.append(",JOIN,");
            }
            stringBuilder.append(l).append('|').append(n);
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        Integer n = (Integer)jdbcTemplate.queryForObject("SELECT COUNT(*) FROM to_plan p JOIN to_scene_resource r ON r.ID=p.object_id JOIN to_scene s ON s.ID=r.SCENE_ID JOIN to_vm v ON v.ID=r.VM_ID JOIN ops_app_instance_config c ON c.ID=18557 JOIN ops_app a ON a.ID=c.app_id WHERE p.ID=? AND p.SCENE_ID=283 AND p.object_type='jdk21_order_test' AND p.PLAN_CONTENT=? AND r.ID=? AND r.SCENE_ID=283 AND r.IS_VALID='Y' AND r.RESOURCE_TYPE_ID=167 AND s.SCENE_TYPE='TEST' AND s.IS_VALID='Y' AND v.ID=2969 AND v.IP='10.58.9.227' AND v.vm_group='TEST' AND v.IS_VALID='Y' AND c.app_id=1532 AND c.jdk_version='JDK21' AND c.app_type='app' AND c.version_control_name='release-test-jdk21' AND a.app_type='war8' AND a.jdk_version='JDK18' AND (SELECT COUNT(*) FROM to_resource_action x WHERE x.RESOURCE_TYPE_ID=167 AND x.IS_VALID='Y' AND x.DESCRIPTION='phoenix-order JDK21 phase four')=11", Integer.class, new Object[]{jSONObject.getLong("planId"), stringBuilder.toString(), l});
        return Integer.valueOf(1).equals(n);
    }

    private static JSONObject read(Path path) throws IOException {
        if (!Files.isRegularFile(path, new LinkOption[0])) {
            return null;
        }
        if (Files.size(path) > 32768L) {
            throw new IOException("Unexpected pilot metadata size");
        }
        return JSON.parseObject((String)new String(Files.readAllBytes(path), Charset.forName("UTF-8")));
    }
}
