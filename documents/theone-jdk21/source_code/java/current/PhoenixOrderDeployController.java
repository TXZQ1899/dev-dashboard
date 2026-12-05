package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import com.lvmama.theone.build.extra.PlanExecutor;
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
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.UUID;

@Controller
@RequestMapping("/ops/jdk21/phoenix-order/deploy")
public final class PhoenixOrderDeployController {
    private static final String LAB = "/opt/devops-jdk21-lab";
    private static final Path NATIVE = Paths.get(LAB, "phase-four", "native.json");
    private static final Path PHASE3 = Paths.get(LAB, "phase-three-state");
    private static final String CSRF = "phoenixOrderDeploymentCsrf";
    private static final int[] ACTIONS = {1, 8, 19, 5, 20, 11, 18, 25, 4, 3, 24};

    @Resource(name="dataSource")
    private DataSource dataSource;

    @Resource
    private PlanExecutor planExecutor;

    @RequestMapping(method=RequestMethod.GET)
    public void page(@CurrentUser User user,
                     HttpServletRequest request, HttpServletResponse response) throws IOException {
        JSONObject nativePlan = approved(user, response);
        if (nativePlan == null) return;
        String token = UUID.randomUUID().toString();
        request.getSession().setAttribute(CSRF, token);
        response.setContentType("text/html;charset=UTF-8");
        PrintWriter out = response.getWriter();
        out.print("<!doctype html><html lang='zh-CN'><meta charset='utf-8'><title>phoenix-order JDK 21 TEST 部署</title>");
        out.print("<style>body{margin:48px auto;padding:0 20px;max-width:760px;font:16px/1.6 sans-serif;color:#24304a}button{padding:8px 14px}</style>");
        out.print("<h1>phoenix-order JDK 21 TEST 部署</h1><p>目标 10.58.9.227，VM 2969，监听 127.0.0.1:6003。");
        out.print("使用已在制品库验包的 Jenkins JDK_21_Jar #14。</p><p>日志写入 journald。Flume、Anchor 和 Kong 挂载暂不执行。</p>");
        out.print("<p>资源 "+nativePlan.getLongValue("resourceId")+"，计划 "+nativePlan.getLongValue("planId")+"。</p>");
        JdbcTemplate db = new JdbcTemplate(dataSource);
        List<Long> records = db.queryForList("SELECT ID FROM to_build WHERE PLAN_ID=? AND SCENE_ID=283 ORDER BY ID DESC LIMIT 1",
                Long.class, nativePlan.getLong("planId"));
        if (!records.isEmpty()) {
            Long id = records.get(0);
            String state = db.queryForObject("SELECT STATUS FROM to_build WHERE ID=?",
                    String.class, id);
            if (state == null || !state.matches("[a-zA-Z_0-9-]{1,30}")) state = "PENDING";
            out.print("<p>TheOne 执行记录 "+id+"，状态 "+state+"。</p>");
        }
        out.print("<form method='post'><input name='csrf' type='hidden' value='"+token+"'><button type='submit'>执行 TEST 部署计划</button></form>");
        out.print("<p><a href='../phoenix-order'>查看构建与验包</a></p></html>");
    }

    @RequestMapping(method=RequestMethod.POST)
    public synchronized void launch(@CurrentUser User user, @RequestParam("csrf") String token,
                      HttpServletRequest request, HttpServletResponse response) throws IOException {
        JSONObject nativePlan = approved(user, response);
        if (nativePlan == null) return;
        Object expected = request.getSession().getAttribute(CSRF);
        request.getSession().removeAttribute(CSRF);
        if (!token.equals(expected)) { response.sendError(403); return; }
        JdbcTemplate db = new JdbcTemplate(dataSource);
        Integer inProgress = db.queryForObject("SELECT COUNT(*) FROM to_build WHERE PLAN_ID=? AND END_TIME IS NULL",
                Integer.class, nativePlan.getLong("planId"));
        if (inProgress != null && inProgress > 0) { response.sendError(409, "The scoped plan is still running"); return; }
        Long buildId = planExecutor.buildPlan(nativePlan.getLong("planId"), user.getId());
        if (buildId == null || buildId <= 0) { response.sendError(503, "TheOne did not create a deployment record"); return; }
        response.sendRedirect(request.getContextPath()+"/ops/jdk21/phoenix-order/deploy?build="+buildId);
    }

    private JSONObject approved(User user, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        if (!((LAB+"/theone").equals(System.getProperty("catalina.base"))
                 && user != null && SecurityUtils.getSubject().isAuthenticated()
                 && "tangwei1".equals(user.getUsername()))) {
            response.sendError(403);
            return null;
        }
        JSONObject scope = read(NATIVE);
        if (scope == null || !valid(scope)) {
            response.sendError(409, "The phoenix-order TEST plan and verified build do not match the approved scope");
            return null;
        }
        return scope;
    }

    private boolean valid(JSONObject scope) throws IOException {
        String run = scope.getString("runId");
        if (!"635b54e7-bee7-4cce-964a-e83a5c5c1b1a".equals(run)) return false;
        JSONObject status = read(PHASE3.resolve(run).resolve("status.json"));
        if (status == null || !"READY".equals(status.getString("status"))
            || !"VERIFIED_LOCAL".equals(status.getString("repositoryVerification"))
            || !"SUCCESS".equals(status.getString("buildResult")) || status.getIntValue("buildNumber") != 14
            || !"ab7b5290b68ffcd44e2ba27ab7d06397b3df213f49cca89b1b1b78f979e99456".equals(status.getString("sha256"))) return false;
        long resource = scope.getLongValue("resourceId");
        StringBuilder expectedPlan = new StringBuilder();
        for (int action : ACTIONS) {
            if (expectedPlan.length() > 0) expectedPlan.append(",JOIN,");
            expectedPlan.append(resource).append('|').append(action);
        }
        JdbcTemplate db = new JdbcTemplate(dataSource);
        Integer matches = db.queryForObject(
            "SELECT COUNT(*) FROM to_plan p JOIN to_scene_resource r ON r.ID=p.object_id " +
            "JOIN to_scene s ON s.ID=r.SCENE_ID JOIN to_vm v ON v.ID=r.VM_ID " +
            "JOIN ops_app_instance_config c ON c.ID=18557 JOIN ops_app a ON a.ID=c.app_id " +
            "WHERE p.ID=? AND p.SCENE_ID=283 AND p.object_type='jdk21_order_test' AND p.PLAN_CONTENT=? " +
            "AND r.ID=? AND r.SCENE_ID=283 AND r.IS_VALID='Y' AND r.RESOURCE_TYPE_ID=167 " +
            "AND s.SCENE_TYPE='TEST' AND s.IS_VALID='Y' AND v.ID=2969 AND v.IP='10.58.9.227' " +
            "AND v.vm_group='TEST' AND v.IS_VALID='Y' AND c.app_id=1532 AND c.jdk_version='JDK21' " +
            "AND c.app_type='app' AND c.version_control_name='release-test-jdk21' " +
            "AND a.app_type='war8' AND a.jdk_version='JDK18' " +
            "AND (SELECT COUNT(*) FROM to_resource_action x WHERE x.RESOURCE_TYPE_ID=167 AND x.IS_VALID='Y' " +
            "AND x.DESCRIPTION='phoenix-order JDK21 phase four')=11",
            Integer.class, scope.getLong("planId"), expectedPlan.toString(), resource);
        return Integer.valueOf(1).equals(matches);
    }

    private static JSONObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return null;
        if (Files.size(file)>32768) throw new IOException("Unexpected pilot metadata size");
        return JSON.parseObject(new String(Files.readAllBytes(file), Charset.forName("UTF-8")));
    }
}
