/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.controller;

import com.alibaba.fastjson.JSON;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.Jdk21Routing;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletResponse;
import javax.sql.DataSource;
import org.apache.shiro.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@RequestMapping(value={"/ops/jdk21"})
public final class Jdk21RoutePreviewController {
    private static final int[] ACTIONS = new int[]{1, 8, 19, 5, 20, 11, 18, 25, 4, 3, 24};
    private static final String[] LABELS = new String[]{"Install", "InstallFlume", "Configure Anchor", "Update Configuration", "rsync center", "Deploy", "Sync Status", "PullOut", "Stop", "Start", "PushIn"};
    @Resource(name="dataSource")
    private DataSource dataSource;

    @RequestMapping(value={"/preview"}, method={RequestMethod.GET})
    public void preview(@RequestParam(value="configId") Long l, @RequestParam(value="format", required=false) String string, HttpServletResponse httpServletResponse) throws IOException {
        Long l2;
        httpServletResponse.setHeader("Cache-Control", "no-store");
        if (!SecurityUtils.getSubject().isAuthenticated()) {
            httpServletResponse.sendError(401);
            return;
        }
        JdbcTemplate jdbcTemplate = new JdbcTemplate(this.dataSource);
        List list = jdbcTemplate.queryForList("SELECT a.id appId,a.app_name appName,a.app_type appType,a.jdk_version appJdk,a.default_contr_version_type vcsType,c.ID configId,c.jdk_version instanceJdk,c.version_control_url repository,c.version_control_name branch,c.ips configuredIp,c.vm_id vmBinding FROM ops_app_instance_config c JOIN ops_app a ON a.id=c.app_id WHERE c.ID=?", new Object[]{l});
        if (list.isEmpty()) {
            httpServletResponse.sendError(404);
            return;
        }
        Map map = (Map)list.get(0);
        Object v = map.get("appId");
        boolean bl = Jdk21Routing.scoped(l, v);
        if (!(bl || Long.valueOf(18421L).equals(l) && "1433".equals(String.valueOf(v)))) {
            httpServletResponse.sendError(404);
            return;
        }
        try {
            l2 = Jdk21Routing.resourceType("TEST", Jdk21RoutePreviewController.string(map, "appType"), v, l, Jdk21RoutePreviewController.string(map, "instanceJdk"));
        }
        catch (RuntimeException runtimeException) {
            httpServletResponse.sendError(409, "JDK21 route is incomplete");
            return;
        }
        boolean bl2 = l2 != null;
        Long l3 = bl2 ? l2 : OpsEnums.APP_ACTION_ID.getActionIdByEnv((String)"TEST");
        List list2 = jdbcTemplate.queryForList("SELECT id,resource_type_code code FROM to_resource_type WHERE id=? AND IS_VALID='Y'", new Object[]{l3});
        if (list2.isEmpty()) {
            httpServletResponse.sendError(409, "Mapped resource type is unavailable");
            return;
        }
        List list3 = jdbcTemplate.queryForList("SELECT d.id deployId,d.vm_id vmId,d.ip ip,d.scene_resource_id resourceId,r.resource_type_id existingResourceType FROM ops_app_deploy d LEFT JOIN to_scene_resource r ON r.id=d.scene_resource_id WHERE d.app_id=? AND d.config_id=? AND d.app_env='TEST' ORDER BY d.id", new Object[]{v, l});
        ArrayList arrayList = new ArrayList();
        for (Object object : list3) {
            if (bl2 && object.get("resourceId") != null && !String.valueOf(l3).equals(Jdk21RoutePreviewController.string((Map<String, Object>)object, "existingResourceType"))) {
                httpServletResponse.sendError(409, "Existing resource uses another template");
                return;
            }
            LinkedHashMap<String, String> linkedHashMap = new LinkedHashMap<String, String>((Map<String, String>)object);
            if (!bl2) {
                Long l4 = ((Number)object.get("deployId")).longValue();
                linkedHashMap.put("job", AbstractOpsManageAppExecutor.getDpJobName(Jdk21RoutePreviewController.string(map, "appName"), Jdk21RoutePreviewController.string(map, "appType"), "TEST", Jdk21RoutePreviewController.string(map, "vcsType"), Jdk21RoutePreviewController.string(map, "appJdk"), l4));
                linkedHashMap.put("jenkinsUrl", this.legacyJenkins(jdbcTemplate, l3, object.get("resourceId")));
            }
            arrayList.add(linkedHashMap);
        }
        LinkedHashMap linkedHashMap = new LinkedHashMap();
        linkedHashMap.put("appId", v);
        linkedHashMap.put("appName", map.get("appName"));
        linkedHashMap.put("configId", l);
        linkedHashMap.put("environment", "TEST");
        linkedHashMap.put("appJdk", map.get("appJdk"));
        linkedHashMap.put("instanceJdk", map.get("instanceJdk"));
        linkedHashMap.put("effectiveJdk", bl2 ? "JDK21" : map.get("appJdk"));
        linkedHashMap.put("resourceTypeId", l3);
        linkedHashMap.put("resourceTypeCode", ((Map)list2.get(0)).get("code"));
        linkedHashMap.put("configuredIp", map.get("configuredIp"));
        linkedHashMap.put("vmBinding", map.get("vmBinding"));
        linkedHashMap.put("targets", arrayList);
        linkedHashMap.put("executionEnabled", Boolean.FALSE);
        if (bl2) {
            Object object;
            linkedHashMap.put("jenkinsUrl", Jdk21Routing.jenkins());
            linkedHashMap.put("job", "JDK_21_Jar");
            linkedHashMap.put("artifact", Jdk21Routing.artifact(l, v));
            linkedHashMap.put("gitRef", Jdk21Routing.ref(Jdk21RoutePreviewController.string(map, "branch")));
            linkedHashMap.put("gitUrl", Jdk21RoutePreviewController.plainUrl(Jdk21RoutePreviewController.string(map, "repository")));
            linkedHashMap.put("buildMappingVerified", Boolean.FALSE);
            linkedHashMap.put("actions", this.actions(jdbcTemplate, l3));
            if (Jdk21Routing.phoenix(l, v) && (object = jdbcTemplate.queryForList("SELECT r.id resourceId,v.id vmId,v.ip ip,p.id planId,p.status status FROM to_scene_resource r JOIN to_vm v ON v.id=r.vm_id JOIN to_plan p ON p.object_id=r.id WHERE r.scene_id=283 AND r.resource_type_id=? AND r.IS_VALID='Y' AND r.resource_name='TEST-phoenix-order-JDK21-DEPLOY-1532' AND v.id=2969 AND v.ip='10.58.9.227' AND p.scene_id=283 AND p.object_type='jdk21_order_test'", new Object[]{l3})).size() == 1) {
                linkedHashMap.put("nativePlan", object.get(0));
            }
        }
        httpServletResponse.setCharacterEncoding("UTF-8");
        if ("json".equals(string)) {
            httpServletResponse.setContentType("application/json;charset=UTF-8");
            httpServletResponse.getWriter().print(JSON.toJSONString((Object)linkedHashMap));
        } else {
            httpServletResponse.setContentType("text/html;charset=UTF-8");
            Jdk21RoutePreviewController.render(httpServletResponse.getWriter(), linkedHashMap, bl2);
        }
    }

    private String legacyJenkins(JdbcTemplate jdbcTemplate, Long l, Object object) {
        List list = jdbcTemplate.queryForList("SELECT COALESCE(NULLIF(v.config_value,''),p.default_value) endpoint FROM to_resource_prop p LEFT JOIN to_scene_resource_prop v ON v.prop_id=p.id AND v.resource_id=? AND v.is_valid='Y' WHERE p.resource_type_id=? AND p.prop_name='dp_jenkins_url' AND p.is_valid='Y' ORDER BY p.id LIMIT 1", new Object[]{object, l});
        return list.isEmpty() ? "" : Jdk21RoutePreviewController.plainUrl(Jdk21RoutePreviewController.string((Map)list.get(0), "endpoint"));
    }

    private List<Map<String, Object>> actions(JdbcTemplate jdbcTemplate, Long l) {
        List list = jdbcTemplate.queryForList("SELECT id,action_type_id actionId,is_valid active FROM to_resource_action WHERE resource_type_id=? ORDER BY CASE WHEN is_valid='Y' THEN 0 ELSE 1 END,id", new Object[]{l});
        ArrayList<Map<String, Object>> arrayList = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < ACTIONS.length; ++i) {
            LinkedHashMap<String, Object> linkedHashMap = new LinkedHashMap<String, Object>();
            linkedHashMap.put("actionTypeId", ACTIONS[i]);
            linkedHashMap.put("name", LABELS[i]);
            linkedHashMap.put("status", "MISSING");
            for (Map map : list) {
                if (!Integer.toString(ACTIONS[i]).equals(Jdk21RoutePreviewController.string(map, "actionId"))) continue;
                linkedHashMap.put("scriptId", map.get("id"));
                linkedHashMap.put("status", "Y".equals(map.get("active")) ? "ENABLED" : "DISABLED");
                break;
            }
            arrayList.add(linkedHashMap);
        }
        return arrayList;
    }

    private static String plainUrl(String string) {
        try {
            URI uRI = new URI(string);
            if (uRI.getHost() == null || !"http".equalsIgnoreCase(uRI.getScheme()) && !"https".equalsIgnoreCase(uRI.getScheme())) {
                return "";
            }
            return new URI(uRI.getScheme(), null, uRI.getHost(), uRI.getPort(), uRI.getPath(), null, null).toString();
        }
        catch (Exception exception) {
            return "";
        }
    }

    private static String string(Map<String, Object> map, String string) {
        Object object = map.get(string);
        return object == null ? "" : object.toString();
    }

    private static String escape(Object object) {
        if (object == null || "".equals(object)) {
            return "\u672a\u914d\u7f6e";
        }
        return object.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static void render(PrintWriter printWriter, Map<String, Object> map, boolean bl) {
        printWriter.print("<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>");
        printWriter.print("<title>TEST \u90e8\u7f72\u8def\u7531\u9884\u89c8</title><style>body{font:15px/1.55 sans-serif;color:#253046;margin:40px auto;padding:0 22px;max-width:920px;background:#f6f8fc}h1{font-size:26px}section,table{background:white;border:1px solid #dce2ec;border-radius:6px;margin:16px 0;width:100%;border-spacing:0}th,td{padding:8px 12px;border-bottom:1px solid #e7ebf1;text-align:left}th{width:24%;font-weight:600}p{margin:10px 0}code{word-break:break-word}.notice{color:#6a4600;background:#fff3d3;padding:12px;border-radius:6px}</style>");
        printWriter.print("<h1>TEST \u90e8\u7f72\u8def\u7531\u9884\u89c8</h1><p class='notice'>\u53ea\u8bfb\u3002\u6b64\u9875\u4e0d\u4f1a\u63d0\u4ea4\u53d1\u5e03\u8ba1\u5212\u6216\u6267\u884c\u52a8\u4f5c\u3002</p><table>");
        Jdk21RoutePreviewController.row(printWriter, "\u5e94\u7528", map.get("appName") + " \u00b7 " + map.get("appId"));
        Jdk21RoutePreviewController.row(printWriter, "\u5b9e\u4f8b\u914d\u7f6e ID", map.get("configId"));
        Jdk21RoutePreviewController.row(printWriter, "\u5e94\u7528\u9ed8\u8ba4 JDK", map.get("appJdk"));
        Jdk21RoutePreviewController.row(printWriter, "\u5b9e\u4f8b JDK", map.get("instanceJdk"));
        Jdk21RoutePreviewController.row(printWriter, "\u5b9e\u9645\u8def\u7531 JDK", map.get("effectiveJdk"));
        Jdk21RoutePreviewController.row(printWriter, "\u8d44\u6e90\u7c7b\u578b", map.get("resourceTypeCode") + " \u00b7 " + map.get("resourceTypeId"));
        Jdk21RoutePreviewController.row(printWriter, "\u8868\u5355 IP", map.get("configuredIp"));
        Jdk21RoutePreviewController.row(printWriter, "\u5df2\u7ed1\u5b9a VM", map.get("vmBinding"));
        if (bl) {
            Jdk21RoutePreviewController.row(printWriter, "Jenkins", map.get("jenkinsUrl"));
            Jdk21RoutePreviewController.row(printWriter, "Job", map.get("job"));
            Jdk21RoutePreviewController.row(printWriter, "\u4e1a\u52a1\u5236\u54c1", map.get("artifact"));
            Jdk21RoutePreviewController.row(printWriter, "\u5019\u9009 Git Ref", map.get("gitRef"));
            Jdk21RoutePreviewController.row(printWriter, "\u6784\u5efa\u6620\u5c04", "1532".equals(String.valueOf(map.get("appId"))) ? "\u7531 phoenix-order \u6784\u5efa\u5165\u53e3\u8ddf\u8e2a" : "\u5f85\u4e0b\u4e00\u6279\u63a5\u5165\u548c\u9a8c\u8bc1");
        }
        printWriter.print("</table>");
        List list = (List)map.get("targets");
        Map map2 = (Map)map.get("nativePlan");
        if (map2 != null) {
            printWriter.print("<h2>\u72ec\u7acb TEST \u90e8\u7f72</h2><table>");
            Jdk21RoutePreviewController.row(printWriter, "VM / IP", map2.get("vmId") + " \u00b7 " + map2.get("ip"));
            Jdk21RoutePreviewController.row(printWriter, "\u573a\u666f\u8d44\u6e90 / \u8ba1\u5212", map2.get("resourceId") + " \u00b7 " + map2.get("planId"));
            Jdk21RoutePreviewController.row(printWriter, "\u6700\u8fd1\u8ba1\u5212\u72b6\u6001", map2.get("status"));
            printWriter.print("</table><p><a href='phoenix-order/deploy'>\u67e5\u770b TEST \u90e8\u7f72\u53ca\u6267\u884c\u8bb0\u5f55</a></p>");
        } else if (list.isEmpty()) {
            printWriter.print("<p>\u5f53\u524d\u65e0\u90e8\u7f72\u8bb0\u5f55\u548c\u573a\u666f\u8d44\u6e90\u3002</p>");
        }
        for (Object object : list) {
            printWriter.print("<table>");
            Jdk21RoutePreviewController.row(printWriter, "\u90e8\u7f72 ID", object.get("deployId"));
            Jdk21RoutePreviewController.row(printWriter, "VM / IP", object.get("vmId") + " \u00b7 " + object.get("ip"));
            Jdk21RoutePreviewController.row(printWriter, "\u573a\u666f\u8d44\u6e90 / \u7c7b\u578b", object.get("resourceId") + " \u00b7 " + object.get("existingResourceType"));
            if (!bl) {
                Jdk21RoutePreviewController.row(printWriter, "Jenkins", object.get("jenkinsUrl"));
                Jdk21RoutePreviewController.row(printWriter, "Job", object.get("job"));
            }
            printWriter.print("</table>");
        }
        if (bl) {
            printWriter.print("<h2>\u52a8\u4f5c\u987a\u5e8f</h2><table>");
            int n = 0;
            for (Map map3 : (List)map.get("actions")) {
                String string;
                String string2 = string = "DISABLED".equals(map3.get("status")) ? "\u5f85\u5b9e\u73b0 \u00b7 \u7981\u7528" : Jdk21RoutePreviewController.string(map3, "status");
                if (map2 != null && "ENABLED".equals(string)) {
                    int n2 = ((Number)map3.get("actionTypeId")).intValue();
                    string = n2 == 8 ? "\u8bd5\u70b9\u4f7f\u7528 journald" : (n2 == 19 ? "\u672c\u8f6e\u8df3\u8fc7 Anchor" : (n2 == 25 || n2 == 24 ? "\u672c\u8f6e\u4fdd\u7559\u56de\u73af\u76d1\u542c" : "\u5df2\u63a5\u5165\u72ec\u7acb\u8ba1\u5212"));
                }
                Jdk21RoutePreviewController.row(printWriter, ++n + ". " + map3.get("name"), string);
            }
            printWriter.print("</table>");
        }
        printWriter.print("</html>");
    }

    private static void row(PrintWriter printWriter, String string, Object object) {
        printWriter.print("<tr><th>" + Jdk21RoutePreviewController.escape(string) + "</th><td><code>" + Jdk21RoutePreviewController.escape(object) + "</code></td></tr>");
    }
}
