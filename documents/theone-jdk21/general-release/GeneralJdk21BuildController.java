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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.UUID;

@Controller
@RequestMapping("/ops/jdk21/build")
public final class GeneralJdk21BuildController {
    private static final String ROOT="/opt/devops-jdk21-lab";
    private static final String ROUTE="/ops/jdk21/build";
    private static final Path STATE=Paths.get(ROOT,"phase-three-state");
    private static final String CSRF="generalJdk21BuildCsrf";
    private static final Charset UTF8=Charset.forName("UTF-8");

    @Autowired private OpsAppInstanceConfigService configs;

    @RequestMapping(method=RequestMethod.GET)
    public void page(@CurrentUser User user,@RequestParam("appId") Long appId,
            @RequestParam(value="configId",required=false) Long configId,
            @RequestParam(value="run",required=false) String run,
            HttpServletRequest request,HttpServletResponse response) throws IOException {
        OpsAppEntity app=authorized(user,appId);
        if (app==null) { response.sendError(403); return; }
        if (run==null) {
            JSONObject latest=read(STATE.resolve("latest.app-"+appId+".json"));
            run=latest==null ? null : latest.getString("runId");
        }
        JSONObject status=null;
        if (run!=null) {
            if (!run.matches("[a-f0-9-]{36}")) { response.sendError(404); return; }
            status=read(STATE.resolve(run).resolve("status.json"));
            if (status==null || !appId.equals(status.getLong("appId"))) { response.sendError(404); return; }
        }
        String csrf=token(request.getSession());
        response.setHeader("Cache-Control","no-store");
        response.setContentType("text/html;charset=UTF-8");
        PrintWriter out=response.getWriter();
        out.print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                +"<title>JDK 21 构建</title><style>body{font:15px/1.6 sans-serif;max-width:780px;margin:40px auto;padding:0 24px;color:#25334a}"
                +"button,select{font:inherit;padding:6px 10px}dt{font-weight:600}dd{margin:0 0 8px;overflow-wrap:anywhere}</style>");
        String stage=status==null ? "" : status.getString("status");
        boolean running="REQUESTED".equals(stage)||"SUBMITTING".equals(stage)||"QUEUED".equals(stage)||"BUILDING".equals(stage);
        if (running) out.print("<meta http-equiv='refresh' content='8'>");
        String job=status==null ? "JDK_21_Jar_TEST" : status.getString("job");
        out.print("<h1>"+escape(app.getAppName())+" · JDK 21 构建</h1><p>Jenkins 任务 <code>"
                +escape(job==null ? "JDK_21_Jar_TEST" : job)+"</code></p>");
        if (status!=null) {
            out.print("<dl>");
            row(out,"状态",stage);
            row(out,"Jenkins 构建号",status.get("buildNumber"));
            row(out,"Git 分支",status.get("gitRef"));
            row(out,"制品",status.get("artifact"));
            row(out,"制品库校验",status.get("repositoryVerification"));
            row(out,"失败原因",status.get("error"));
            out.print("</dl>");
        }
        if (!running) {
            Searchable query=Searchable.newSearchable();
            query.addSearchFilter("appId",SearchOperator.eq,appId);
            List<?> records=configs.findAllWithNoPageNoSort(query);
            StringBuilder options=new StringBuilder();
            if ("app".equals(app.getAppType()) && GeneralJdk21.selected(app.getJdkVersion())) {
                options.append("<option value='0'>应用默认配置</option>");
            }
            for (Object record:records) {
                OpsAppInstanceConfig config=(OpsAppInstanceConfig)record;
                if (!canBuild(app,config)) continue;
                options.append("<option value='").append(config.getId()).append("'")
                        .append(config.getId().equals(configId) ? " selected" : "").append(">测试实例 ")
                        .append(config.getId()).append(" · ").append(escape(config.getVersionControlName())).append("</option>");
            }
            if (options.length()==0) out.print("<p>请先在应用配置或测试实例中选择 JDK 21 并通过 POM 校验。</p>");
            else out.print("<form method='post' action='"+request.getContextPath()+ROUTE+"'>"
                    +"<input type='hidden' name='appId' value='"+appId+"'><input type='hidden' name='csrf' value='"+csrf+"'>"
                    +"<label>构建配置 <select name='configId'>"+options+"</select></label> <button>开始构建</button></form>");
        }
        out.print("<p><a href='/#/project/application/info?id="+appId+"'>返回应用详情</a></p></html>");
    }

    @RequestMapping(method=RequestMethod.POST)
    public void submit(@CurrentUser User user,@RequestParam("appId") Long appId,
            @RequestParam("configId") Long configId,@RequestParam("csrf") String csrf,
            HttpServletRequest request,HttpServletResponse response) throws IOException {
        OpsAppEntity app=authorized(user,appId);
        if (app==null || !csrf.equals(request.getSession().getAttribute(CSRF))) { response.sendError(403); return; }
        OpsAppInstanceConfig config=configId>0 ? GeneralJdk21.findConfig(configId) : null;
        if (configId<0 || (configId>0 && (config==null || !canBuild(app,config)))
                || (configId==0 && !("app".equals(app.getAppType()) && GeneralJdk21.selected(app.getJdkVersion())))) {
            message(response,409,"请选择当前应用已保存的 JDK 21 构建配置");
            return;
        }
        String url=app.getDefaultContrVersionUrlMaster(), ref=app.getDefaultContrVersionMasterName(), pom=app.getRootPom();
        if (config!=null) {
            url=GeneralJdk21.value(config.getVersionControlUrl(),url);
            ref=GeneralJdk21.value(config.getVersionControlName(),ref);
            pom=GeneralJdk21.value(config.getRootPom(),pom);
        }
        JSONObject result=GeneralJdk21.check(url,ref,pom,appId);
        String error=GeneralJdk21.validationError(result);
        if (error!=null) { message(response,409,error); return; }
        if (!result.containsKey("artifact")) { message(response,409,"该应用、仓库和分支组合尚未登记 Jenkins 制品映射"); return; }
        JSONObject payload=new JSONObject();
        payload.put("operator",user.getUsername());
        payload.put("appId",appId);
        payload.put("configId",configId);
        payload.put("environment","TEST");
        payload.put("artifact",result.getString("artifact"));
        payload.put("repository",result.getString("repository"));
        payload.put("ref",result.getString("ref"));
        payload.put("validatedCommit",result.getString("commit"));
        String run=broker(payload);
        if (run==null) { message(response,503,"Jenkins 构建提交服务暂不可用"); return; }
        response.sendRedirect(request.getContextPath()+ROUTE+"?appId="+appId+"&configId="+configId+"&run="+run);
    }

    private OpsAppEntity authorized(User user,Long appId) {
        if (!GeneralJdk21.enabled() || user==null ||
                (!GeneralJdk21.allowed(appId,false) && !GeneralJdk21.allowed(appId,true))) return null;
        OpsAppEntity app=GeneralJdk21.findApp(appId);
        return app!=null && ("app".equalsIgnoreCase(app.getAppType()) || Long.valueOf(1532).equals(appId)) ? app : null;
    }

    private static boolean canBuild(OpsAppEntity app,OpsAppInstanceConfig config) {
        return app.getId().equals(config.getAppId()) && "app".equalsIgnoreCase(config.getAppType())
                && GeneralJdk21.selected(config.getJdkVersion())
                && ("app".equalsIgnoreCase(app.getAppType()) || Jdk21Routing.phoenix(config.getId(),app.getId()));
    }

    private static String broker(JSONObject payload) throws IOException {
        Process process=new ProcessBuilder("/bin/python3",ROOT+"/phase-three/submit.py","--general",payload.toJSONString())
                .redirectErrorStream(true).start();
        try (BufferedReader input=new BufferedReader(new InputStreamReader(process.getInputStream(),UTF8))) {
            String run=input.readLine();
            return process.waitFor()==0 && run!=null && run.matches("[0-9a-f-]{36}") ? run : null;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static JSONObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file)>32768) return null;
        return JSON.parseObject(new String(Files.readAllBytes(file),UTF8));
    }

    private static String token(HttpSession session) {
        synchronized (session) {
            String token=(String)session.getAttribute(CSRF);
            if (token==null) {
                token=UUID.randomUUID().toString();
                session.setAttribute(CSRF,token);
            }
            return token;
        }
    }

    private static void row(PrintWriter out,String name,Object value) {
        if (value!=null && !"".equals(value)) out.print("<dt>"+name+"</dt><dd>"+escape(value)+"</dd>");
    }

    private static void message(HttpServletResponse response,int status,String text) throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control","no-store");
        response.setContentType("text/html;charset=UTF-8");
        response.getWriter().print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><title>JDK 21 构建</title><p>"+escape(text)+"</p></html>");
    }

    private static String escape(Object value) {
        return value==null ? "" : value.toString().replace("&","&amp;").replace("<","&lt;")
                .replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
}
