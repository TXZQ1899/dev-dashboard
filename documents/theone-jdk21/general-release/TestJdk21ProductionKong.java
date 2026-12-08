package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.springframework.web.client.RestClientException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TestJdk21ProductionKong implements HttpHandler {
    private static final String APP = "example";
    private static final String NAME = "prod-" + APP;
    private static final String PUBLIC_PATH = "/example-api";
    private static final String SERVICE = "/services/" + NAME;
    private static final String UPSTREAM = "/upstreams/" + NAME + "-upstream";
    private static final String ROUTE = "/routes/" + NAME + "-route";
    private static final String TARGETS = UPSTREAM + "/targets";

    private final Map<String, JSONObject> entities = Collections.synchronizedMap(new HashMap<String, JSONObject>());
    private final List<String> writes = Collections.synchronizedList(new ArrayList<String>());
    private volatile Integer weight;
    private volatile boolean failRoute;
    private volatile boolean conflictingPath;

    public static void main(String[] args) throws IOException {
        TestJdk21ProductionKong fixture = new TestJdk21ProductionKong();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", fixture);
        server.start();
        String admin = "http://127.0.0.1:" + server.getAddress().getPort();
        String setting = "theone.jdk21.product.kong";
        String previous = System.getProperty(setting);
        System.setProperty(setting, admin);
        try {
            verifyTargetDefaults();
            fixture.run(new Jdk21TestKong(admin, ""));
        } finally {
            if (previous == null) System.clearProperty(setting);
            else System.setProperty(setting, previous);
            server.stop(0);
        }
    }

    private static void verifyTargetDefaults() {
        Map<String, Object> target = new HashMap<String, Object>();
        target.put("kong_upstreams", "NONE");
        check(Jdk21Product.resolveTargetConfig(target, APP, "7001", null) == null,
                "NONE without a port override must skip the default upstream lookup");
        check(Integer.valueOf(7001).equals(target.get("port")) && "NONE".equals(target.get("kong_upstreams")),
                "The application port should be resolved independently of Kong mode");
        target.put("port", 7002);
        Jdk21Product.resolveTargetConfig(target, APP, "7001", null);
        check(Integer.valueOf(7002).equals(target.get("port")), "An explicit instance port should take precedence");
        target.remove("port");
        target.put("kong_upstreams", "existing-upstream");
        check(Jdk21Product.resolveTargetConfig(target, APP, "7001", null) == null
                && "existing-upstream".equals(target.get("kong_upstreams")),
                "An explicit upstream should work without a port override");
    }

    private void run(Jdk21TestKong kong) {
        action(kong, "check", true);
        action(kong, "pull-out", true);
        try {
            action(kong, "push-in", false);
            throw new AssertionError("Lifecycle must not provision missing resources");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("接入配置不完整"), expected.getMessage());
        }
        check(writes.isEmpty(), "Preflight, pull-out, and failed lifecycle must be read-only for first deployment");

        conflictingPath = true;
        try {
            action(kong, "check", true);
            throw new AssertionError("A path belonging to a different route must fail preflight");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("路径已用于其他 Route"), expected.getMessage());
        }
        conflictingPath = false;

        failRoute = true;
        try {
            action(kong, "push-in", true);
            throw new AssertionError("Route failure must fail PushIn");
        } catch (RestClientException expected) {
            check(!entities.containsKey(ROUTE), "Failed route creation must not be recorded as complete");
        }
        check(writes.equals(Arrays.asList("/upstreams", "/services", TARGETS, SERVICE + "/routes")),
                "The target must be confirmed before publishing a new route: " + writes);
        failRoute = false;
        action(kong, "push-in", true);
        check(writes.size() == 5 && writes.get(4).equals(SERVICE + "/routes"),
                "A retry should create only the remaining route: " + writes);
        action(kong, "push-in", true);
        check(writes.size() == 5, "Repeated PushIn should not duplicate resources or targets");
        check((NAME + "-upstream").equals(kong.productionUpstream(APP)), "Existing default lookup must still resolve");

        action(kong, "pull-out", false);
        check(Integer.valueOf(0).equals(weight), "Lifecycle PullOut should remove the target's positive weight");
        action(kong, "push-in", false);
        check(Integer.valueOf(100).equals(weight), "Lifecycle PushIn should restore the target");

        try {
            kong.updateManagedProduction(APP, "/", "/other", "192.0.2.10", 7001, "check", true);
            throw new AssertionError("Existing route with a different path must be rejected");
        } catch (IllegalArgumentException expected) {
            check(writes.size() == 7, "Path mismatch must not write to Kong");
        }
        System.out.println("Production Kong first deployment, partial retry, idempotency, lifecycle and route conflict passed");
    }

    private static void action(Jdk21TestKong kong, String action, boolean provision) {
        kong.updateManagedProduction(APP, "/", PUBLIC_PATH, "192.0.2.10", 7001, action, provision);
    }

    @Override
    public synchronized void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        int status = 200;
        JSONObject response = null;
        if ("POST".equals(method)) {
            writes.add(path);
            JSONObject item = load(exchange.getRequestBody());
            if ("/upstreams".equals(path)) {
                entities.put(UPSTREAM, item);
            } else if ("/services".equals(path)) {
                item.put("id", "example-service-id");
                entities.put(SERVICE, item);
            } else if (TARGETS.equals(path)) {
                weight = item.getInteger("weight");
            } else if ((SERVICE + "/routes").equals(path)) {
                if (failRoute) {
                    status = 500;
                } else {
                    JSONObject owner = new JSONObject();
                    owner.put("id", entities.get(SERVICE).getString("id"));
                    item.put("service", owner);
                    entities.put(ROUTE, item);
                }
            } else {
                status = 404;
            }
        } else if ("GET".equals(method)) {
            if ("/routes".equals(path)) {
                response = new JSONObject();
                JSONArray routes = new JSONArray();
                if (!exchange.getRequestURI().getQuery().contains("offset=")) {
                    response.put("offset", "next-page");
                } else if (conflictingPath) {
                    JSONObject other = new JSONObject();
                    JSONArray paths = new JSONArray();
                    paths.add(PUBLIC_PATH);
                    other.put("name", "other-route");
                    other.put("paths", paths);
                    routes.add(other);
                }
                response.put("data", routes);
            } else if (TARGETS.equals(path) || (TARGETS + "/all").equals(path)) {
                JSONArray rows = new JSONArray();
                if (weight != null) {
                    JSONObject target = new JSONObject();
                    target.put("target", "192.0.2.10:7001");
                    target.put("weight", path.endsWith("/all") ? 100 : weight);
                    target.put("created_at", 1);
                    rows.add(target);
                }
                response = new JSONObject();
                response.put("data", rows);
            } else {
                response = entities.get(path);
                if (response == null) status = 404;
            }
        }
        byte[] body = (response == null ? "{}" : response.toJSONString()).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try {
            exchange.getResponseBody().write(body);
        } finally {
            exchange.close();
        }
    }

    private static JSONObject load(InputStream source) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int length;
        while ((length = source.read(buffer)) != -1) body.write(buffer, 0, length);
        return JSON.parseObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
