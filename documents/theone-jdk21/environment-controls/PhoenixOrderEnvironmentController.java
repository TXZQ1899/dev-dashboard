package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.deploy.extra.Jdk21LegacyTestBinding;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.service.log.BuildLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

    @RequestMapping(value=ENVIRONMENT,method=RequestMethod.GET)
    public synchronized void card(@CurrentUser User user, HttpServletRequest request, HttpServletResponse response) throws IOException {
        JSONObject config = approved(user,response);
        if (config == null) return;
        JdbcTemplate db = new JdbcTemplate(dataSource);
        List<Map<String,Object>> history = Jdk21LegacyTestBinding.history(db,config);
        Map<String,Object> latest = history.isEmpty() ? null : history.get(0);
        boolean busy = Jdk21LegacyTestBinding.pending(db,config);
        page(response,"phoenix-order JDK 21 TEST",busy);
        PrintWriter out = response.getWriter();
        out.print("<main class='instance'><h2>phoenix-order <small>JDK 21</small></h2>");
        out.print("<p>10.58.9.227 · Corretto 21 · 回环端口 6003</p>");
        if (latest == null) {
            out.print("<p>从运行详情可查阅本实例的 TEST 操作。</p>");
        } else {
            JSONObject data = Jdk21LegacyTestBinding.runtime(config,latest);
            out.print("<p>最近操作 "+escape(label(Jdk21LegacyTestBinding.operation(config,latest)))+" · "+escape(state(latest.get("status")))+" · #"+escape(latest.get("id")));
            if (data != null && "SUCCESS".equals(latest.get("status"))) {
                out.print(" · "+(data.getString("service").equals("UP") ? "健康 UP" : "已停止")+
                        " · "+escape(data.getString("version")));
            }
            out.print("</p>");
        }
        out.print("<nav><form method='post' action='"+escape(request.getContextPath()+ENVIRONMENT)+"'>");
        out.print("<input type='hidden' name='csrf' value='"+sessionToken(request)+"'>");
        for (String op : new String[]{"restart","stop","deploy"}) {
            out.print("<button name='op' value='"+op+"'"+(busy?" disabled":"")+">"+label(op)+"</button>");
        }
        out.print("</form><a target='_blank' rel='noopener' href='"+escape(request.getContextPath()+detailPath(null))+"'>运行详情</a></nav>");
        out.print("<p class='hint'>部署版本为已验包的 Jenkins #14。</p></main></html>");
    }

    @RequestMapping(value=ENVIRONMENT,method=RequestMethod.POST)
    public synchronized void launch(@CurrentUser User user, @RequestParam("op") String operation,
            @RequestParam("csrf") String token, HttpServletRequest request,HttpServletResponse response) throws IOException {
        JSONObject config=approved(user,response);
        if (config==null) return;
        Object expected=request.getSession().getAttribute(CSRF);
        request.getSession().removeAttribute(CSRF);
        if (!token.equals(expected)) { response.sendError(403); return; }
        JSONObject plan=config.getJSONObject("plans").getJSONObject(operation);
        if (plan==null) { response.sendError(400); return; }
        if (Jdk21LegacyTestBinding.pending(new JdbcTemplate(dataSource),config)) {
            response.sendRedirect(request.getContextPath()+ENVIRONMENT);
            return;
        }
        Long id=planExecutor.buildPlan(plan.getLong("planId"),user.getId());
        if (id==null || id.longValue()<=0) { response.sendError(503); return; }
        response.sendRedirect(request.getContextPath()+ENVIRONMENT);
    }

    private static String sessionToken(HttpServletRequest request) {
        String token=(String)request.getSession().getAttribute(CSRF);
        if (token==null) {
            token=UUID.randomUUID().toString();
            request.getSession().setAttribute(CSRF,token);
        }
        return token;
    }

    @RequestMapping(value=ENVIRONMENT+"/runs",method=RequestMethod.GET)
    public void formerDetails(@CurrentUser User user, @RequestParam(value="build",required=false) Long build,
            HttpServletRequest request,HttpServletResponse response) throws IOException {
        if (approved(user,response)!=null) {
            response.sendRedirect(request.getContextPath()+detailPath(build));
        }
    }

    @RequestMapping(value=NATIVE_DETAIL,method=RequestMethod.GET,
            params={"sceneId=283","objectId=38519","objectType=deploy_type","pilotConfigId=18557"})
    public String nativeDetails(@CurrentUser User user, @RequestParam(value="build",required=false) Long build,
            Model model,HttpServletResponse response) throws IOException {
        JSONObject config=approved(user,response);
        if (config==null) return null;
        JdbcTemplate db=new JdbcTemplate(dataSource);
        String search="SELECT b.ID id,b.PLAN_ID planId,p.PLAN_NAME planName FROM to_build b "
                +"JOIN to_plan p ON p.ID=b.PLAN_ID WHERE b.SCENE_ID=283 AND b.PLAN_ID IN (?,?,?,?)";
        Object[] plans=Jdk21LegacyTestBinding.planIds(config);
        List<Map<String,Object>> records;
        if (build==null) {
            records=db.queryForList(search+" ORDER BY b.ID DESC LIMIT 1",plans);
        } else {
            Object[] selection=Arrays.copyOf(plans,plans.length+1);
            selection[plans.length]=build;
            records=db.queryForList(search+" AND b.ID=?",selection);
        }
        if (records.isEmpty()) {
            if (build!=null) {
                response.sendError(404);
                return null;
            }
            return "/build/null";
        }
        Map<String,Object> record=records.get(0);
        long planId=((Number)record.get("planId")).longValue();
        long buildId=((Number)record.get("id")).longValue();
        model.addAttribute("planId",planId);
        model.addAttribute("planName",record.get("planName"));
        model.addAttribute("buildList",buildLogService.findBuildListByPlanIdOrderByIdDesc(planId));
        return "forward:/build/"+planId+"/"+buildId+"/planRunDetail";
    }

    private static String detailPath(Long build) {
        return NATIVE_DETAIL+DETAIL_QUERY+(build==null?"":"&build="+build);
    }

    private JSONObject approved(User user,HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control","no-store");
        response.setHeader("X-Frame-Options","SAMEORIGIN");
        try {
            JSONObject scope=Jdk21LegacyTestBinding.checkedScope(user,new JdbcTemplate(dataSource));
            if (scope==null) response.sendError(403);
            return scope;
        } catch (IllegalArgumentException invalidBinding) {
            response.sendError(409);
            return null;
        }
    }

    private static void page(HttpServletResponse response,String heading,boolean refresh) throws IOException {
        response.setContentType("text/html;charset=UTF-8");
        PrintWriter out=response.getWriter();
        out.print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><meta name='viewport' content='width=device-width,initial-scale=1'>");
        out.print("<title>"+escape(heading)+"</title>");
        if (refresh) out.print("<meta http-equiv='refresh' content='3'>");
        out.print("<style>body{margin:0;color:#303133;font:14px/1.5 -apple-system,BlinkMacSystemFont,Arial,sans-serif}"
                  +".instance{border:1px solid #dcdfe6;border-radius:4px;padding:12px 16px;background:#fff}"
                  +"h2{font-size:17px;margin:0 0 6px}small,.hint{color:#606266}"
                  +"p{margin:4px 0 7px}nav,form{display:flex;gap:8px;flex-wrap:wrap}button,nav a{padding:5px 12px;background:white;color:#2466a3;"
                  +"border:1px solid #b2ccea;border-radius:4px;font:inherit;text-decoration:none}button{cursor:pointer}button:disabled{color:#909399}"
                  +"a{color:#2466a3}</style>");
    }

    private static String label(String op) {
        if ("deploy".equals(op)) return "部署";
        if ("restart".equals(op)) return "重启";
        if ("stop".equals(op)) return "停止";
        return "操作";
    }

    private static String state(Object status) {
        if ("SUCCESS".equals(status)) return "成功";
        if ("FAILED".equals(status)) return "失败";
        if ("RUNNING".equals(status)) return "运行中";
        if ("SKIPPED".equals(status)) return "已跳过";
        return status==null ? "等待" : status.toString();
    }

    private static String escape(Object value) {
        if (value==null) return "—";
        return value.toString().replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
                .replace("\"","&quot;").replace("'","&#39;");
    }
}
