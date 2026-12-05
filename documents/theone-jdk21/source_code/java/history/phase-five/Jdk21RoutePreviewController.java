package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.Jdk21Routing;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/ops/jdk21")
public final class Jdk21RoutePreviewController {
    private static final int[] ACTIONS = {1,8,19,5,20,11,18,25,4,3,24};
    private static final String[] LABELS = {"Install","InstallFlume","Configure Anchor","Update Configuration",
        "rsync center","Deploy","Sync Status","PullOut","Stop","Start","PushIn"};

    @Resource(name="dataSource")
    private DataSource dataSource;

    @RequestMapping(value="/preview",method=RequestMethod.GET)
    public void preview(@RequestParam("configId") Long configId,
            @RequestParam(value="format", required=false) String format, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        if (!SecurityUtils.getSubject().isAuthenticated()) {
            response.sendError(401);
            return;
        }
        JdbcTemplate db = new JdbcTemplate(dataSource);
        List<Map<String,Object>> records = db.queryForList(
            "SELECT a.id appId,a.app_name appName,a.app_type appType,a.jdk_version appJdk,"
            + "a.default_contr_version_type vcsType,c.ID configId,c.jdk_version instanceJdk,"
            + "c.version_control_url repository,c.version_control_name branch,c.ips configuredIp,c.vm_id vmBinding "
            + "FROM ops_app_instance_config c JOIN ops_app a ON a.id=c.app_id WHERE c.ID=?", configId);
        if (records.isEmpty()) {
            response.sendError(404);
            return;
        }
        Map<String,Object> record = records.get(0);
        Object appId = record.get("appId");
        boolean scoped = Jdk21Routing.scoped(configId, appId);
        if (!scoped && !(Long.valueOf(18421).equals(configId) && "1433".equals(String.valueOf(appId)))) {
            response.sendError(404);
            return;
        }
        Long jdk21Type;
        try {
            jdk21Type = Jdk21Routing.resourceType("TEST", string(record,"appType"),
                appId, configId, string(record,"instanceJdk"));
        } catch (RuntimeException error) {
            response.sendError(409, "JDK21 route is incomplete");
            return;
        }
        boolean jdk21 = jdk21Type != null;
        Long type = jdk21 ? jdk21Type : OpsEnums.APP_ACTION_ID.getActionIdByEnv("TEST");
        List<Map<String,Object>> templates = db.queryForList(
            "SELECT id,resource_type_code code FROM to_resource_type WHERE id=? AND IS_VALID='Y'", type);
        if (templates.isEmpty()) {
            response.sendError(409, "Mapped resource type is unavailable");
            return;
        }
        List<Map<String,Object>> deployments = db.queryForList(
            "SELECT d.id deployId,d.vm_id vmId,d.ip ip,d.scene_resource_id resourceId,r.resource_type_id existingResourceType "
            + "FROM ops_app_deploy d LEFT JOIN to_scene_resource r ON r.id=d.scene_resource_id "
            + "WHERE d.app_id=? AND d.config_id=? AND d.app_env='TEST' ORDER BY d.id", appId, configId);
        List<Map<String,Object>> targets = new ArrayList<Map<String,Object>>();
        for (Map<String,Object> deployment : deployments) {
            if (jdk21 && deployment.get("resourceId") != null
                    && !String.valueOf(type).equals(string(deployment,"existingResourceType"))) {
                response.sendError(409, "Existing resource uses another template");
                return;
            }
            Map<String,Object> target = new LinkedHashMap<String,Object>(deployment);
            if (!jdk21) {
                Long id = ((Number) deployment.get("deployId")).longValue();
                target.put("job", AbstractOpsManageAppExecutor.getDpJobName(
                    string(record,"appName"),string(record,"appType"),"TEST",string(record,"vcsType"),
                    string(record,"appJdk"),id));
                target.put("jenkinsUrl", legacyJenkins(db,type,deployment.get("resourceId")));
            }
            targets.add(target);
        }
        Map<String,Object> result = new LinkedHashMap<String,Object>();
        result.put("appId",appId);
        result.put("appName",record.get("appName"));
        result.put("configId",configId);
        result.put("environment","TEST");
        result.put("appJdk",record.get("appJdk"));
        result.put("instanceJdk",record.get("instanceJdk"));
        result.put("effectiveJdk",jdk21 ? "JDK21" : record.get("appJdk"));
        result.put("resourceTypeId",type);
        result.put("resourceTypeCode",templates.get(0).get("code"));
        result.put("configuredIp",record.get("configuredIp"));
        result.put("vmBinding",record.get("vmBinding"));
        result.put("targets",targets);
        result.put("executionEnabled",Boolean.FALSE);
        if (jdk21) {
            result.put("jenkinsUrl",Jdk21Routing.jenkins());
            result.put("job",Jdk21Routing.JOB);
            result.put("artifact",Jdk21Routing.artifact(configId,appId));
            result.put("gitRef",Jdk21Routing.ref(string(record,"branch")));
            result.put("gitUrl",plainUrl(string(record,"repository")));
            result.put("buildMappingVerified",Boolean.FALSE);
            result.put("actions",actions(db,type));
            if (Jdk21Routing.phoenix(configId,appId)) {
                List<Map<String,Object>> plans = db.queryForList(
                    "SELECT r.id resourceId,v.id vmId,v.ip ip,p.id planId,p.status status " +
                    "FROM to_scene_resource r JOIN to_vm v ON v.id=r.vm_id JOIN to_plan p ON p.object_id=r.id " +
                    "WHERE r.scene_id=283 AND r.resource_type_id=? AND r.IS_VALID='Y' " +
                    "AND r.resource_name='TEST-phoenix-order-JDK21-DEPLOY-1532' AND v.id=2969 " +
                    "AND v.ip='10.58.9.227' AND p.scene_id=283 AND p.object_type='jdk21_order_test'",type);
                if (plans.size()==1) result.put("nativePlan",plans.get(0));
            }
        }
        response.setCharacterEncoding("UTF-8");
        if ("json".equals(format)) {
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().print(JSON.toJSONString(result));
        } else {
            response.setContentType("text/html;charset=UTF-8");
            render(response.getWriter(), result, jdk21);
        }
    }

    private String legacyJenkins(JdbcTemplate db, Long type, Object resource) {
        List<Map<String,Object>> values = db.queryForList(
            "SELECT COALESCE(NULLIF(v.config_value,''),p.default_value) endpoint FROM to_resource_prop p "
            + "LEFT JOIN to_scene_resource_prop v ON v.prop_id=p.id AND v.resource_id=? AND v.is_valid='Y' "
            + "WHERE p.resource_type_id=? AND p.prop_name='dp_jenkins_url' AND p.is_valid='Y' ORDER BY p.id LIMIT 1",
            resource,type);
        return values.isEmpty() ? "" : plainUrl(string(values.get(0),"endpoint"));
    }

    private List<Map<String,Object>> actions(JdbcTemplate db, Long type) {
        List<Map<String,Object>> found = db.queryForList(
            "SELECT id,action_type_id actionId,is_valid active FROM to_resource_action "
            + "WHERE resource_type_id=? ORDER BY CASE WHEN is_valid='Y' THEN 0 ELSE 1 END,id",type);
        List<Map<String,Object>> result = new ArrayList<Map<String,Object>>();
        for (int i=0; i<ACTIONS.length; i++) {
            Map<String,Object> task = new LinkedHashMap<String,Object>();
            task.put("actionTypeId",ACTIONS[i]);
            task.put("name",LABELS[i]);
            task.put("status","MISSING");
            for (Map<String,Object> row : found) {
                if (Integer.toString(ACTIONS[i]).equals(string(row,"actionId"))) {
                    task.put("scriptId",row.get("id"));
                    task.put("status","Y".equals(row.get("active")) ? "ENABLED" : "DISABLED");
                    break;
                }
            }
            result.add(task);
        }
        return result;
    }

    private static String plainUrl(String value) {
        try {
            URI u = new URI(value);
            if (u.getHost() == null || !("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme())))
                return "";
            return new URI(u.getScheme(),null,u.getHost(),u.getPort(),u.getPath(),null,null).toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String string(Map<String,Object> map,String key) {
        Object value = map.get(key);
        return value == null ? "" : value.toString();
    }

    private static String escape(Object item) {
        if (item == null || "".equals(item)) return "未配置";
        return item.toString().replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
            .replace("\"","&quot;").replace("'","&#39;");
    }

    @SuppressWarnings("unchecked")
    private static void render(PrintWriter out, Map<String,Object> data, boolean jdk21) {
        out.print("<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>");
        out.print("<title>TEST 部署路由预览</title><style>body{font:15px/1.55 sans-serif;color:#253046;margin:40px auto;padding:0 22px;max-width:920px;background:#f6f8fc}h1{font-size:26px}section,table{background:white;border:1px solid #dce2ec;border-radius:6px;margin:16px 0;width:100%;border-spacing:0}th,td{padding:8px 12px;border-bottom:1px solid #e7ebf1;text-align:left}th{width:24%;font-weight:600}p{margin:10px 0}code{word-break:break-word}.notice{color:#6a4600;background:#fff3d3;padding:12px;border-radius:6px}</style>");
        out.print("<h1>TEST 部署路由预览</h1><p class='notice'>只读。此页不会提交发布计划或执行动作。</p><table>");
        row(out,"应用",data.get("appName")+" · "+data.get("appId"));
        row(out,"实例配置 ID",data.get("configId"));
        row(out,"应用默认 JDK",data.get("appJdk"));
        row(out,"实例 JDK",data.get("instanceJdk"));
        row(out,"实际路由 JDK",data.get("effectiveJdk"));
        row(out,"资源类型",data.get("resourceTypeCode")+" · "+data.get("resourceTypeId"));
        row(out,"表单 IP",data.get("configuredIp"));
        row(out,"已绑定 VM",data.get("vmBinding"));
        if (jdk21) {
            row(out,"Jenkins",data.get("jenkinsUrl"));
            row(out,"Job",data.get("job"));
            row(out,"业务制品",data.get("artifact"));
            row(out,"候选 Git Ref",data.get("gitRef"));
            row(out,"构建映射", "1532".equals(String.valueOf(data.get("appId")))
                    ? "由 phoenix-order 构建入口跟踪" : "待下一批接入和验证");
        }
        out.print("</table>");
        List<Map<String,Object>> targets = (List<Map<String,Object>>) data.get("targets");
        Map<String,Object> nativePlan = (Map<String,Object>) data.get("nativePlan");
        if (nativePlan != null) {
            out.print("<h2>独立 TEST 部署</h2><table>");
            row(out,"VM / IP",nativePlan.get("vmId")+" · "+nativePlan.get("ip"));
            row(out,"场景资源 / 计划",nativePlan.get("resourceId")+" · "+nativePlan.get("planId"));
            row(out,"最近计划状态",nativePlan.get("status"));
            out.print("</table><p><a href='phoenix-order/deploy'>查看 TEST 部署及执行记录</a></p>");
        } else if (targets.isEmpty()) {
            out.print("<p>当前无部署记录和场景资源。</p>");
        }
        for (Map<String,Object> target : targets) {
            out.print("<table>");
            row(out,"部署 ID",target.get("deployId"));
            row(out,"VM / IP",target.get("vmId")+" · "+target.get("ip"));
            row(out,"场景资源 / 类型",target.get("resourceId")+" · "+target.get("existingResourceType"));
            if (!jdk21) { row(out,"Jenkins",target.get("jenkinsUrl")); row(out,"Job",target.get("job")); }
            out.print("</table>");
        }
        if (jdk21) {
            out.print("<h2>动作顺序</h2><table>");
            int i = 0;
            for (Map<String,Object> task : (List<Map<String,Object>>) data.get("actions")) {
                String state = "DISABLED".equals(task.get("status")) ? "待实现 · 禁用" : string(task,"status");
                if (nativePlan != null && "ENABLED".equals(state)) {
                    int id = ((Number)task.get("actionTypeId")).intValue();
                    if (id==8) state = "试点使用 journald";
                    else if (id==19) state = "本轮跳过 Anchor";
                    else if (id==25 || id==24) state = "本轮保留回环监听";
                    else state = "已接入独立计划";
                }
                row(out,(++i)+". "+task.get("name"),state);
            }
            out.print("</table>");
        }
        out.print("</html>");
    }

    private static void row(PrintWriter out,String label,Object value) {
        out.print("<tr><th>"+escape(label)+"</th><td><code>"+escape(value)+"</code></td></tr>");
    }
}
