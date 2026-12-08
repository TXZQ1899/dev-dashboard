package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URLDecoder;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

public final class TestJdk21DeploymentLinks {
    public static void main(String[] args) throws Exception {
        System.setProperty("theone.jdk21.phase2.jenkins", "http://jenkins.example:8080");
        checkedInstance(19572L, 38598L, "10.179.5.155", 7001);
        checkedInstance(19573L, 38599L, "10.179.5.156", 7101);

        JSONObject legacy = new JSONObject();
        legacy.put("ip", "10.179.5.157");
        JSONArray original = new JSONArray();
        legacy.put("resourceLinks", original);
        JdbcTemplate unpublished = new JdbcTemplate() {
            public List<Map<String, Object>> queryForList(String sql, Object... arguments) {
                return Collections.emptyList();
            }
        };
        Jdk21DeploymentLinks.attachProduct(unpublished, app(), 19574L, legacy);
        if (legacy.getJSONArray("resourceLinks") != original) throw new AssertionError("Legacy links changed");
        System.out.println("Production deployment links: two managed instances and unpublished fallback passed");
    }

    private static OpsAppEntity app() {
        OpsAppEntity app = new OpsAppEntity();
        app.setId(1917L);
        app.setAppName("fosun-legacy-adapter");
        app.setWebName("/");
        app.setHttpPort("7777");
        return app;
    }

    private static void checkedInstance(final Long deploy, final Long resource, final String ip, final int port)
            throws Exception {
        JdbcTemplate db = new JdbcTemplate() {
            public List<Map<String, Object>> queryForList(String sql, Object... arguments) {
                Map<String, Object> row = new HashMap<String, Object>();
                if (sql.contains("FROM ops_app_deploy d")) {
                    if (!sql.contains("q.version_id=d.app_version_id") || !sql.contains("t.published_at IS NOT NULL")
                            || !deploy.equals(arguments[1]) || !Long.valueOf(1917L).equals(arguments[2])
                            || !ip.equals(arguments[3])) throw new AssertionError("Invalid instance binding");
                    row.put("resource_id", resource);
                    row.put("version_id", 80999L);
                    row.put("port", port);
                } else {
                    if (!sql.contains("s.app_version_id=?") || !Long.valueOf(80999L).equals(arguments[2])) {
                        throw new AssertionError("Jenkins link should use the deployed artifact version");
                    }
                    row.put("build_id", 9210019L);
                    row.put("resource_id", 39171L);
                    row.put("code_version", "release-under-test");
                }
                return Collections.singletonList(row);
            }
        };
        JSONObject row = new JSONObject();
        row.put("ip", ip);
        Jdk21DeploymentLinks.attachProduct(db, app(), deploy, row);
        Map<String, String> links = new HashMap<String, String>();
        for (Object item : row.getJSONArray("resourceLinks")) {
            JSONObject link = (JSONObject) item;
            links.put(link.getString("linkName"), URLDecoder.decode(link.getString("linkUrl"), "UTF-8"));
        }
        expect(links, "Jenkins", "/theone-web/build/9210019/39171/11/viewLog");
        expect(links, "JksJob", "http://jenkins.example:8080/job/JDK_21_Jar_SIMULATION/");
        expect(links, "Log", "/theone-web/app/catalina?ip=" + ip
                + "&logType=tail&file=/opt/theone-jdk21/product/" + deploy + "/fosun-legacy-adapter/logs/stdout.log");
        expect(links, "Port", "/theone-web/app/catalina?ip=" + ip + "&logType=javaProcess&grep=fosun-legacy-adapter");
        expect(links, "Status", "/theone-web/curl/get?URL=http://" + ip + ":" + port + "/actuator/health");
        expect(links, "r", "/theone-web/sceneResource?search.id_eq=" + resource);
        expect(links, "p", "/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=" + resource);
    }

    private static void expect(Map<String, String> links, String label, String expected) {
        if (!expected.equals(links.get(label))) throw new AssertionError(label + ": " + links.get(label));
    }
}
