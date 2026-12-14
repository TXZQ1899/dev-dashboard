package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

public final class TestJdk21NonProductionKong implements HttpHandler {
    private static final String APP = "example";
    private static final String IP = "192.0.2.10";
    private static final int PORT = 8080;
    private final String prefix;
    private final String context;
    private final String name;
    private final String upstreamPath;
    private volatile JSONObject route;
    private volatile JSONObject target;
    private volatile int writes;

    private TestJdk21NonProductionKong(String prefix, String context) {
        this.prefix = prefix;
        this.context = context;
        name = prefix + APP;
        upstreamPath = "/upstreams/" + name + "-upstream";
    }

    public static void main(String[] args) throws IOException {
        new TestJdk21NonProductionKong("test-", "/").verifyPushIn();
        new TestJdk21NonProductionKong("uat-", "/context").verifyPushIn();
        new TestJdk21NonProductionKong("prod-", "/").verifyProductionRoute();
        System.out.println("Non-production PushIn and production route validation passed");
    }

    private void verifyPushIn() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this);
        server.start();
        Jdk21TestKong kong = new Jdk21TestKong("http://127.0.0.1:" + server.getAddress().getPort(), prefix);
        String path = "/" + name + ("/".equals(context) ? "" : context);
        try {
            route = route(path + "/", "other-service-id", true);
            expectRejected(kong);
            route = route(path + "/", "example-service-id", false);
            expectRejected(kong);
            route = route(path + "-other/", "example-service-id", true);
            expectRejected(kong);
            route = route(path + "/", "example-service-id", true);
            kong.update(APP, IP, PORT, context, true);
            check(writes == 1 && (IP + ":" + PORT).equals(target.getString("target"))
                    && Integer.valueOf(100).equals(target.getInteger("weight")), "Only the target should be added");
            check(route.getJSONArray("paths").contains(path + "/"), "The existing route path should be preserved");
            route = route(path, "example-service-id", true);
            kong.update(APP, IP, PORT, context, true);
            check(writes == 1, "PushIn on an exact path should still be idempotent");
        } finally {
            server.stop(0);
        }
    }

    private void expectRejected(Jdk21TestKong kong) {
        try {
            kong.update(APP, IP, PORT, context, true);
            throw new AssertionError("Unexpected acceptance of an incompatible route");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("现有 Kong Route"), expected.getMessage());
            check(writes == 0, "Rejected routes should leave the target untouched");
        }
    }

    private void verifyProductionRoute() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this);
        server.start();
        Jdk21TestKong kong = new Jdk21TestKong("http://127.0.0.1:" + server.getAddress().getPort(), "");
        String path = "/" + APP;
        try {
            route = route(path + "/", "example-service-id", true);
            try {
                kong.updateManagedProduction(APP, context, path, IP, PORT, "check", false);
                throw new AssertionError("Managed production should still require the exact path");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("现有 Kong Route"), expected.getMessage());
            }
            route = route(path, "example-service-id", true);
            kong.updateManagedProduction(APP, context, path, IP, PORT, "check", false);
            check(writes == 0, "Production check should leave the target untouched");
        } finally {
            server.stop(0);
        }
    }

    private static JSONObject route(String path, String serviceId, boolean stripPath) {
        JSONObject owner = new JSONObject();
        owner.put("id", serviceId);
        JSONArray paths = new JSONArray();
        paths.add(path);
        JSONObject route = new JSONObject();
        route.put("service", owner);
        route.put("paths", paths);
        route.put("strip_path", stripPath);
        return route;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        JSONObject response = new JSONObject();
        int status = 200;
        if ("POST".equals(method) && path.equals(upstreamPath + "/targets")) {
            try (Scanner body = new Scanner(exchange.getRequestBody(), "UTF-8")) {
                target = JSON.parseObject(body.useDelimiter("\\A").next());
            }
            writes++;
            status = 201;
        } else if (!"GET".equals(method)) {
            writes++;
            status = 404;
        } else if (path.equals(upstreamPath)) {
            response.put("name", name + "-upstream");
        } else if (path.equals("/services/" + name)) {
            response.put("id", "example-service-id");
            response.put("host", name + "-upstream");
            response.put("protocol", "http");
            response.put("port", 80);
            response.put("path", context);
        } else if (path.equals("/routes/" + name + "-route")) {
            response = route;
        } else if (path.equals(upstreamPath + "/targets") || path.equals(upstreamPath + "/targets/all")) {
            JSONArray targets = new JSONArray();
            if (target != null) targets.add(target);
            response.put("data", targets);
        } else {
            status = 404;
        }
        byte[] body = response.toJSONString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try {
            exchange.getResponseBody().write(body);
        } finally {
            exchange.close();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
