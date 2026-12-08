package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

final class Jdk21DeploymentLinks {
    private static final String THEONE = "/theone-web";
    private static final Path LOGS = Paths.get("/opt/devops-jdk21-lab/phase-four/build-logs");

    private Jdk21DeploymentLinks() {}

    static void attach(JdbcTemplate db, OpsAppEntity app, Long bindingId, JSONObject row, boolean simulation) {
        String ip = row.getString("ip");
        String name = app.getAppName();
        if (!validTarget(ip, name)) return;
        Long resource = resource(db, app, bindingId, ip, simulation);
        JSONArray previous = row.getJSONArray("resourceLinks");
        if (resource == null && previous != null && !previous.isEmpty()) return;

        JSONArray links = new JSONArray();
        String jobs = jobs();
        String console = resource == null ? null : console(db, app, bindingId, resource, jobs, simulation);
        addJenkinsLinks(links, jobs, console, simulation);
        String home = (simulation ? "/opt/theone-jdk21/simulation/" : "/opt/apps/") + name;
        addRuntimeLinks(links, ip, name, home, app.getHttpPort(), app.getWebName());
        if (resource != null) addResourceLinks(links, resource);
        row.put("resourceLinks", links);
    }

    static void attachProduct(JdbcTemplate db, OpsAppEntity app, Long deploy, JSONObject row) {
        String ip = row.getString("ip"), name = app.getAppName();
        if (!validTarget(ip, name)) return;
        List<Map<String, Object>> rows = db.queryForList("SELECT t.resource_id,t.port,q.version_id FROM ops_app_deploy d "
                + "JOIN ops_jdk21_product_release q ON q.app_id=d.app_id AND q.version_id=d.app_version_id "
                + "JOIN ops_jdk21_product_release_target t ON t.release_id=q.id AND t.deploy_id=d.id AND t.published_at IS NOT NULL "
                + "JOIN to_scene_resource r ON r.id=t.resource_id AND r.vm_id=d.vm_id AND r.is_valid='Y' "
                + "JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y' "
                + "JOIN to_resource_type rt ON rt.id=r.resource_type_id AND rt.resource_type_code=? AND rt.is_valid='Y' "
                + "WHERE d.id=? AND d.app_id=? AND d.app_env='PRODUCT' AND d.ip=? "
                + "AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',d.vm_id) "
                + "ORDER BY t.published_at DESC,q.id DESC LIMIT 1", Jdk21Product.TYPE, deploy, app.getId(), ip);
        if (rows.isEmpty()) return;

        Map<String, Object> release = rows.get(0);
        Long resource = ((Number) release.get("resource_id")).longValue();
        Long version = ((Number) release.get("version_id")).longValue();
        JSONArray links = new JSONArray();
        String jobs = jobs();
        addJenkinsLinks(links, jobs, productConsole(db, app, version, jobs), true);
        addRuntimeLinks(links, ip, name, "/opt/theone-jdk21/product/" + deploy + "/" + name,
                String.valueOf(release.get("port")), app.getWebName() == null ? "" : app.getWebName());
        addResourceLinks(links, resource);
        row.put("resourceLinks", links);
    }

    private static boolean validTarget(String ip, String name) {
        return ip != null && ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")
                && name != null && name.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}");
    }

    private static String jobs() {
        String jenkins = Jdk21Routing.jenkins();
        return jenkins.matches("https?://[A-Za-z0-9.-]+(?::[0-9]{1,5})?/?")
                ? jenkins.replaceFirst("/$", "") + "/job/" : null;
    }

    private static void addJenkinsLinks(JSONArray links, String jobs, String console, boolean simulation) {
        if (console != null) add(links, "Jenkins", console);
        if (jobs != null) add(links, "JksJob", jobs + DeployJarAppWithJDK21.jobFor(simulation) + "/");
    }

    private static void addRuntimeLinks(JSONArray links, String ip, String name, String home, String port, String context) {
        String catalina = THEONE + "/app/catalina?ip=" + ip;
        add(links, "Log", catalina + "&logType=tail&file=" + encode(home + "/logs/stdout.log"));
        add(links, "Port", catalina + "&logType=javaProcess&grep=" + name);
        if (port != null && port.matches("[1-9][0-9]{0,4}") && Integer.parseInt(port) <= 65535
                && context != null && context.matches("(?:/[A-Za-z0-9_.-]+)*/?")) {
            add(links, "Status", THEONE + "/curl/get?URL="
                    + encode("http://" + ip + ":" + port + context.replaceFirst("/$", "") + "/actuator/health"));
        }
    }

    private static void addResourceLinks(JSONArray links, Long resource) {
        add(links, "r", THEONE + "/sceneResource?search.id_eq=" + resource);
        add(links, "p", THEONE + "/sceneResourceProp/listConfigValue?sceneResourceId=" + resource);
    }

    private static Long resource(JdbcTemplate db, OpsAppEntity app, Long bindingId, String ip, boolean simulation) {
        String query = "SELECT r.id FROM to_scene_resource r JOIN to_scene s ON s.id=r.scene_id AND s.is_valid='Y' "
                + "JOIN to_vm v ON v.id=r.vm_id AND v.is_valid='Y' "
                + "JOIN to_resource_type t ON t.id=r.resource_type_id AND t.is_valid='Y' "
                + "WHERE r.is_valid='Y' AND s.scene_type=? AND t.resource_type_code=? AND v.ip=? "
                + "AND r.resource_name=CONCAT(?,v.id)";
        List<Long> matches = simulation ? db.queryForList(query
                + " AND EXISTS (SELECT 1 FROM ops_app_deploy d WHERE d.id=? AND d.app_id=? "
                + "AND d.app_env='SIMULATION' AND d.vm_id=r.vm_id AND d.ip=v.ip)", Long.class,
                Jdk21Simulation.ENV, Jdk21Simulation.TYPE, ip, Jdk21Simulation.RESOURCE + bindingId + "-",
                bindingId, app.getId()) : db.queryForList(query + " AND v.vm_group='TEST'", Long.class,
                "TEST", Jdk21TestDeployment.RESOURCE_TYPE, ip, Jdk21TestDeployment.RESOURCE_NAME + bindingId + "-");
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static String console(JdbcTemplate db, OpsAppEntity app, Long bindingId, Long resource,
                                  String jobs, boolean simulation) {
        String builds = "SELECT b.id FROM to_build b "
                + "JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id ";
        String latest = " AND FIND_IN_SET(?,b.description)>0 ORDER BY b.id DESC LIMIT 1";
        String step = resource + "|11";
        List<Long> rows = simulation ? db.queryForList(builds
                + "JOIN ops_simulation_release_request q ON q.id=p.object_id "
                + "WHERE p.object_type=? AND q.deploy_id=? AND q.app_id=? AND q.resource_id=?" + latest,
                Long.class, Jdk21Simulation.PLAN, bindingId, app.getId(), resource, step) : db.queryForList(builds
                + "WHERE p.object_type=? AND p.object_id=?" + latest,
                Long.class, Jdk21TestDeployment.PLAN_TYPE, bindingId, step);
        if (rows.isEmpty()) return null;
        return consoleForBuild(app, jobs, rows.get(0), resource, simulation, null);
    }

    private static String productConsole(JdbcTemplate db, OpsAppEntity app, Long version, String jobs) {
        List<Map<String, Object>> rows = db.queryForList("SELECT b.id AS build_id,q.resource_id,s.code_version "
                + "FROM ops_simulation_release_version s JOIN ops_simulation_release_request q ON q.id=s.request_id AND q.app_id=? "
                + "JOIN to_plan p ON p.object_id=q.id AND p.object_type=? JOIN to_build b ON b.plan_id=p.id AND b.scene_id=p.scene_id "
                + "WHERE s.app_version_id=? AND FIND_IN_SET(CONCAT(q.resource_id,'|11'),b.description)>0 "
                + "ORDER BY b.id DESC LIMIT 1", app.getId(), Jdk21Simulation.PLAN, version);
        if (rows.isEmpty()) return null;
        Map<String, Object> build = rows.get(0);
        return consoleForBuild(app, jobs, ((Number) build.get("build_id")).longValue(),
                ((Number) build.get("resource_id")).longValue(), true, (String) build.get("code_version"));
    }

    private static String consoleForBuild(OpsAppEntity app, String jobs, long build, Long resource,
                                          boolean simulation, String expectedCode) {
        Path receipt = LOGS.resolve(Long.toString(build)).resolve(resource.toString()).resolve("jdk21-artifact.json");
        if (jobs != null) {
            try {
                if (Files.isRegularFile(receipt) && Files.size(receipt) <= 32768) {
                    JSONObject artifact = JSON.parseObject(new String(Files.readAllBytes(receipt), StandardCharsets.UTF_8));
                    Long number = artifact == null ? null : artifact.getLong("build");
                    if (number != null && number > 0 && app.getId().equals(artifact.getLong("appId"))
                            && (expectedCode == null || expectedCode.equals(artifact.getString("codeVersion")))) {
                        String job = DeployJarAppWithJDK21.receiptJob(artifact);
                        if (Jdk21Routing.JOB.equals(job) || DeployJarAppWithJDK21.jobFor(simulation).equals(job)) {
                            return jobs + job + "/" + number + "/console";
                        }
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // The recorded Deploy step remains available without a readable Jenkins receipt.
            }
        }
        return THEONE + "/build/" + build + "/" + resource + "/11/viewLog";
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void add(JSONArray links, String label, String url) {
        JSONObject link = new JSONObject();
        link.put("linkName", label);
        link.put("linkUrl", url);
        links.add(link);
    }
}
