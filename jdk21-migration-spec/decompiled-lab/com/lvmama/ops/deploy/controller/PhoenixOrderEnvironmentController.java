/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.deploy.extra.Jdk21LegacyTestBinding;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.service.log.BuildLogService;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public final class PhoenixOrderEnvironmentController {
    private static final String ENVIRONMENT = "/ops/jdk21/phoenix-order/environment";
    private static final String NATIVE_DETAIL = "/ops/app/deploy/searchPlandetail";
    private static final String DETAIL_QUERY = "?sceneId=283&objectId=38519&objectType=deploy_type&pilotConfigId=18557";
    private static final String CSRF = "phoenixOrderEnvironmentCsrf";
    @Resource(name="dataSource")
    private DataSource dataSource;
    @Resource
    private PlanExecutor planExecutor;
    @Resource
    private BuildLogService buildLogService;

    @RequestMapping(value={"/ops/jdk21/phoenix-order/environment"}, method={RequestMethod.GET})
    public synchronized void card(@CurrentUser User user, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        JSONObject jSONObject = this.approved(user, httpServletResponse);
        if (jSONObject == null) {
            return;
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        List<Map<String, Object>> list = Jdk21LegacyTestBinding.history(jdbcTemplate, jSONObject);
        Map<String, Object> map = list.isEmpty() ? null : list.get(0);
        boolean bl = Jdk21LegacyTestBinding.pending(jdbcTemplate, jSONObject);
        PhoenixOrderEnvironmentController.page(httpServletResponse, "phoenix-order JDK 21 TEST", bl);
        PrintWriter printWriter = httpServletResponse.getWriter();
        printWriter.print("<main class='instance'><h2>phoenix-order <small>JDK 21</small></h2>");
        printWriter.print("<p>10.58.9.227 \u00b7 Corretto 21 \u00b7 \u56de\u73af\u7aef\u53e3 6003</p>");
        if (map == null) {
            printWriter.print("<p>\u4ece\u8fd0\u884c\u8be6\u60c5\u53ef\u67e5\u9605\u672c\u5b9e\u4f8b\u7684 TEST \u64cd\u4f5c\u3002</p>");
        } else {
            String[] stringArray = Jdk21LegacyTestBinding.runtime(jSONObject, map);
            printWriter.print("<p>\u6700\u8fd1\u64cd\u4f5c " + PhoenixOrderEnvironmentController.escape(PhoenixOrderEnvironmentController.label(Jdk21LegacyTestBinding.operation(jSONObject, map))) + " \u00b7 " + PhoenixOrderEnvironmentController.escape(PhoenixOrderEnvironmentController.state(map.get("status"))) + " \u00b7 #" + PhoenixOrderEnvironmentController.escape(map.get("id")));
            if (stringArray != null && "SUCCESS".equals(map.get("status"))) {
                printWriter.print(" \u00b7 " + (stringArray.getString("service").equals("UP") ? "\u5065\u5eb7 UP" : "\u5df2\u505c\u6b62") + " \u00b7 " + PhoenixOrderEnvironmentController.escape(stringArray.getString("version")));
            }
            printWriter.print("</p>");
        }
        printWriter.print("<nav><form method='post' action='" + PhoenixOrderEnvironmentController.escape(httpServletRequest.getContextPath() + ENVIRONMENT) + "'>");
        printWriter.print("<input type='hidden' name='csrf' value='" + PhoenixOrderEnvironmentController.sessionToken(httpServletRequest) + "'>");
        for (String string : new String[]{"restart", "stop", "deploy"}) {
            printWriter.print("<button name='op' value='" + string + "'" + (bl ? " disabled" : "") + ">" + PhoenixOrderEnvironmentController.label(string) + "</button>");
        }
        printWriter.print("</form><a target='_blank' rel='noopener' href='" + PhoenixOrderEnvironmentController.escape(httpServletRequest.getContextPath() + PhoenixOrderEnvironmentController.detailPath(null)) + "'>\u8fd0\u884c\u8be6\u60c5</a></nav>");
        printWriter.print("<p class='hint'>\u90e8\u7f72\u7248\u672c\u4e3a\u5df2\u9a8c\u5305\u7684 Jenkins #14\u3002</p></main></html>");
    }

    @RequestMapping(value={"/ops/jdk21/phoenix-order/environment"}, method={RequestMethod.POST})
    public synchronized void launch(@CurrentUser User user, @RequestParam(value="op") String string, @RequestParam(value="csrf") String string2, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        JSONObject jSONObject = this.approved(user, httpServletResponse);
        if (jSONObject == null) {
            return;
        }
        Object object = httpServletRequest.getSession().getAttribute(CSRF);
        httpServletRequest.getSession().removeAttribute(CSRF);
        if (!string2.equals(object)) {
            httpServletResponse.sendError(403);
            return;
        }
        JSONObject jSONObject2 = jSONObject.getJSONObject("plans").getJSONObject(string);
        if (jSONObject2 == null) {
            httpServletResponse.sendError(400);
            return;
        }
        if (Jdk21LegacyTestBinding.pending(new JdbcTemplate(this.dataSource), jSONObject)) {
            httpServletResponse.sendRedirect(httpServletRequest.getContextPath() + ENVIRONMENT);
            return;
        }
        Long l = this.planExecutor.buildPlan(jSONObject2.getLong("planId"), (Long)user.getId());
        if (l == null || l <= 0L) {
            httpServletResponse.sendError(503);
            return;
        }
        httpServletResponse.sendRedirect(httpServletRequest.getContextPath() + ENVIRONMENT);
    }

    private static String sessionToken(HttpServletRequest httpServletRequest) {
        String string = (String)httpServletRequest.getSession().getAttribute(CSRF);
        if (string == null) {
            string = UUID.randomUUID().toString();
            httpServletRequest.getSession().setAttribute(CSRF, (Object)string);
        }
        return string;
    }

    @RequestMapping(value={"/ops/jdk21/phoenix-order/environment/runs"}, method={RequestMethod.GET})
    public void formerDetails(@CurrentUser User user, @RequestParam(value="build", required=false) Long l, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        if (this.approved(user, httpServletResponse) != null) {
            httpServletResponse.sendRedirect(httpServletRequest.getContextPath() + PhoenixOrderEnvironmentController.detailPath(l));
        }
    }

    @RequestMapping(value={"/ops/app/deploy/searchPlandetail"}, method={RequestMethod.GET}, params={"sceneId=283", "objectId=38519", "objectType=deploy_type", "pilotConfigId=18557"})
    public String nativeDetails(@CurrentUser User user, @RequestParam(value="build", required=false) Long l, Model model, HttpServletResponse httpServletResponse) throws IOException {
        Object[] objectArray;
        List list;
        JSONObject jSONObject = this.approved(user, httpServletResponse);
        if (jSONObject == null) {
            return null;
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        String string = "SELECT b.ID id,b.PLAN_ID planId,p.PLAN_NAME planName FROM to_build b JOIN to_plan p ON p.ID=b.PLAN_ID WHERE b.SCENE_ID=283 AND b.PLAN_ID IN (?,?,?,?)";
        Object[] objectArray2 = Jdk21LegacyTestBinding.planIds(jSONObject);
        if (l == null) {
            list = jdbcTemplate.queryForList(string + " ORDER BY b.ID DESC LIMIT 1", objectArray2);
        } else {
            objectArray = Arrays.copyOf(objectArray2, objectArray2.length + 1);
            objectArray[objectArray2.length] = l;
            list = jdbcTemplate.queryForList(string + " AND b.ID=?", objectArray);
        }
        if (list.isEmpty()) {
            if (l != null) {
                httpServletResponse.sendError(404);
                return null;
            }
            return "/build/null";
        }
        objectArray = (Map)list.get(0);
        long l2 = ((Number)objectArray.get("planId")).longValue();
        long l3 = ((Number)objectArray.get("id")).longValue();
        model.addAttribute("planId", (Object)l2);
        model.addAttribute("planName", objectArray.get("planName"));
        model.addAttribute("buildList", (Object)this.buildLogService.findBuildListByPlanIdOrderByIdDesc(Long.valueOf(l2)));
        return "forward:/build/" + l2 + "/" + l3 + "/planRunDetail";
    }

    private static String detailPath(Long l) {
        return "/ops/app/deploy/searchPlandetail?sceneId=283&objectId=38519&objectType=deploy_type&pilotConfigId=18557" + (l == null ? "" : "&build=" + l);
    }

    private JSONObject approved(User user, HttpServletResponse httpServletResponse) throws IOException {
        httpServletResponse.setHeader("Cache-Control", "no-store");
        httpServletResponse.setHeader("X-Frame-Options", "SAMEORIGIN");
        try {
            JSONObject jSONObject = Jdk21LegacyTestBinding.checkedScope(user, new JdbcTemplate(this.dataSource));
            if (jSONObject == null) {
                httpServletResponse.sendError(403);
            }
            return jSONObject;
        }
        catch (IllegalArgumentException illegalArgumentException) {
            httpServletResponse.sendError(409);
            return null;
        }
    }

    private static void page(HttpServletResponse httpServletResponse, String string, boolean bl) throws IOException {
        httpServletResponse.setContentType("text/html;charset=UTF-8");
        PrintWriter printWriter = httpServletResponse.getWriter();
        printWriter.print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><meta name='viewport' content='width=device-width,initial-scale=1'>");
        printWriter.print("<title>" + PhoenixOrderEnvironmentController.escape(string) + "</title>");
        if (bl) {
            printWriter.print("<meta http-equiv='refresh' content='3'>");
        }
        printWriter.print("<style>body{margin:0;color:#303133;font:14px/1.5 -apple-system,BlinkMacSystemFont,Arial,sans-serif}.instance{border:1px solid #dcdfe6;border-radius:4px;padding:12px 16px;background:#fff}h2{font-size:17px;margin:0 0 6px}small,.hint{color:#606266}p{margin:4px 0 7px}nav,form{display:flex;gap:8px;flex-wrap:wrap}button,nav a{padding:5px 12px;background:white;color:#2466a3;border:1px solid #b2ccea;border-radius:4px;font:inherit;text-decoration:none}button{cursor:pointer}button:disabled{color:#909399}a{color:#2466a3}</style>");
    }

    private static String label(String string) {
        if ("deploy".equals(string)) {
            return "\u90e8\u7f72";
        }
        if ("restart".equals(string)) {
            return "\u91cd\u542f";
        }
        if ("stop".equals(string)) {
            return "\u505c\u6b62";
        }
        return "\u64cd\u4f5c";
    }

    private static String state(Object object) {
        if ("SUCCESS".equals(object)) {
            return "\u6210\u529f";
        }
        if ("FAILED".equals(object)) {
            return "\u5931\u8d25";
        }
        if ("RUNNING".equals(object)) {
            return "\u8fd0\u884c\u4e2d";
        }
        if ("SKIPPED".equals(object)) {
            return "\u5df2\u8df3\u8fc7";
        }
        return object == null ? "\u7b49\u5f85" : object.toString();
    }

    private static String escape(Object object) {
        if (object == null) {
            return "\u2014";
        }
        return object.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
