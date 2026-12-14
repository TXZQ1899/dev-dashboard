package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.lvmama.ops.deploy.extra.Jdk21TestDeployment.require;

final class Jdk21TestKong {
    private static final int DEFAULT_WEIGHT = 100;
    private final RestTemplate http;
    private final String admin;
    private final String prefix;

    Jdk21TestKong(String admin, String prefix) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        this.http = new RestTemplate(factory);
        this.admin = admin;
        this.prefix = prefix;
    }

    static Jdk21TestKong production() {
        String admin = System.getProperty("theone.jdk21.product.kong", "http://devops.folidaymall.com/kong_api_prod");
        return new Jdk21TestKong(admin, "");
    }

    String productionUpstream(String appName) {
        String serviceName = "prod-" + appName;
        String upstreamName = serviceName + "-upstream";
        try {
            JSONObject service = get("/services/" + serviceName);
            require(service != null, "生产 Kong Service 不存在：" + serviceName
                    + "。无需接入 Kong 时配置 NONE，需要首次接入时配置 CREATE:/访问路径");
            require(upstreamName.equals(service.getString("host")),
                    "生产 Kong Service 未绑定应用 upstream：" + serviceName);
            JSONObject upstream = get("/upstreams/" + upstreamName);
            require(upstream != null && upstreamName.equals(upstream.getString("name")),
                    "生产 Kong upstream 不存在：" + upstreamName);
            return upstreamName;
        } catch (RestClientException error) {
            throw new IllegalArgumentException("无法核对生产 Kong upstream：" + upstreamName, error);
        }
    }

    String update(String app, String ip, int port, String context, boolean pushIn) {
        require(app.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}") && ip.matches("[0-9]+(\\.[0-9]+){3}")
                && port > 0 && port <= 65535 && context.matches("/(?:[a-zA-Z0-9_-]+(?:/[a-zA-Z0-9_-]+)*)?"),
                "Kong 的应用名、目标端口或 context 无效");
        String name = prefix + app;
        String upstream = name + "-upstream";
        String upstreamPath = "/upstreams/" + upstream;
        String targetPath = upstreamPath + "/targets";
        String endpoint = ip + ":" + port;
        JSONObject state = get(upstreamPath);
        if (state == null && !pushIn) {
            return "PullOut 已确认 " + upstream + " 尚未创建，" + endpoint + " 当前无该 upstream 的流量";
        }
        if (pushIn) ensureRoute(name, upstream, context, state);
        Integer current = activeWeight(targetPath, endpoint);
        if (!pushIn) {
            if (current == null) {
                return "PullOut 已检查 " + upstream + "，" + endpoint + " 当前无正权重 target";
            }
            setWeight(targetPath, endpoint, 0);
            require(activeWeight(targetPath, endpoint) == null, "Kong 未确认摘流 " + endpoint);
            return "PullOut 已从 " + upstream + " 摘流 " + endpoint + "，原权重 " + current;
        }
        if (current == null) {
            int restore = previousWeight(targetPath, endpoint);
            setWeight(targetPath, endpoint, restore);
            current = activeWeight(targetPath, endpoint);
            require(current != null && current.intValue() == restore, "Kong 未确认挂流 " + endpoint);
        }
        return "PushIn 已确认 " + upstream + " 的 target " + endpoint + " 已挂流，权重 " + current;
    }

    String updateManagedProduction(String app, String context, String publicPath, String ip, int port,
                                   String action, boolean provision) {
        String name = "prod-" + app;
        String upstream = name + "-upstream";
        String upstreamPath = "/upstreams/" + upstream;
        String servicePath = "/services/" + name;
        JSONObject state = get(upstreamPath);
        JSONObject service = get(servicePath);
        JSONObject route = get("/routes/" + name + "-route");
        validateService(service, upstream, context);
        require(service == null || Integer.valueOf(80).equals(service.getInteger("port")),
                "现有生产 Kong Service 的端口不匹配：" + name);
        if (route != null) validateManagedRoute(route, service, publicPath);

        if (!provision) {
            require(state != null && service != null && route != null, "生产 Kong 接入配置不完整：" + name);
        }
        if (route == null && !"pull-out".equals(action)) requireAvailablePath(name + "-route", publicPath);
        List<String> upstreams = Collections.singletonList(upstream);
        if (!"push-in".equals(action)) {
            if (state == null) return "生产 Kong upstream 尚未创建，待健康检查通过后接入 " + name;
            return updateProduction(upstreams, ip, port, action);
        }
        if (state == null) createUpstream(upstream);
        if (service == null) {
            service = createService(name, upstream, context);
            validateService(service, upstream, context);
            require(Integer.valueOf(80).equals(service.getInteger("port")), "生产 Kong Service 的端口不匹配：" + name);
        }
        String result = updateProduction(upstreams, ip, port, action);
        if (route == null) validateManagedRoute(createRoute(name, publicPath), service, publicPath);
        return result + "，已确认生产 Kong Route " + publicPath;
    }

    String updateProduction(List<String> upstreams, String ip, int port, String action) {
        require(ip.matches("[0-9]+(\\.[0-9]+){3}") && port > 0 && port <= 65535,
                "生产 Kong 的目标地址无效");
        String endpoint = ip + ":" + port;
        Map<String, Integer> current = new LinkedHashMap<String, Integer>();
        for (String name : upstreams) {
            String upstream = "/upstreams/" + name;
            require(get(upstream) != null, "生产 Kong upstream 不存在：" + name);
            String targetsPath = upstream + "/targets";
            JSONArray targets = targets(targetsPath);
            for (int index = 0; index < targets.size(); index++) {
                JSONObject entry = targets.getJSONObject(index);
                String address = entry.getString("target");
                Integer weight = entry.getInteger("weight");
                require(address == null || !address.startsWith(ip + ":") || address.equals(endpoint)
                        || weight == null || weight <= 0, "生产 Kong 仍有同一主机的其他端口挂流：" + name);
            }
            current.put(targetsPath, activeWeight(targetsPath, endpoint));
        }
        if ("check".equals(action)) return "已核对生产 Kong upstream 和目标端口";
        boolean pushIn = "push-in".equals(action);
        require(pushIn || "pull-out".equals(action), "无效的生产网关动作");
        Map<String, Integer> changed = new LinkedHashMap<String, Integer>();
        try {
            for (Map.Entry<String, Integer> target : current.entrySet()) {
                Integer original = target.getValue();
                if (pushIn == (original != null)) continue;
                String path = target.getKey();
                int desired = pushIn ? previousWeight(path, endpoint) : 0;
                changed.put(path, original);
                setWeight(path, endpoint, desired);
                Integer confirmed = activeWeight(path, endpoint);
                require(desired == 0 ? confirmed == null : Integer.valueOf(desired).equals(confirmed),
                        "Kong 未确认生产 target 权重");
            }
        } catch (RuntimeException error) {
            boolean restored = true;
            for (Map.Entry<String, Integer> original : changed.entrySet()) {
                try {
                    setWeight(original.getKey(), endpoint, original.getValue() == null ? 0 : original.getValue());
                    restored &= java.util.Objects.equals(original.getValue(), activeWeight(original.getKey(), endpoint));
                } catch (RuntimeException restoreError) {
                    restored = false;
                }
            }
            if (!restored) throw new IllegalArgumentException("生产 Kong 权重变更失败，部分 upstream 的原权重待核对", error);
            throw error;
        }
        return (pushIn ? "PushIn" : "PullOut") + " 已核对生产 target " + endpoint + " 在 " + upstreams.size() + " 个 upstream 的权重";
    }

    private void ensureRoute(String name, String upstream, String context, JSONObject upstreamState) {
        String servicePath = "/services/" + name;
        String routeName = name + "-route";
        String routePath = "/routes/" + routeName;
        String publicPath = "/" + name + ("/".equals(context) ? "" : context);
        JSONObject service = get(servicePath);
        JSONObject route = get(routePath);
        validateService(service, upstream, context);
        if (route != null) validateRoute(route, service, publicPath, true);

        if (upstreamState == null) {
            createUpstream(upstream);
        }
        if (service == null) {
            service = createService(name, upstream, context);
            validateService(service, upstream, context);
        }
        if (route == null) {
            validateRoute(createRoute(name, publicPath), service, publicPath, false);
        }
    }

    private void createUpstream(String upstream) {
        JSONObject item = new JSONObject();
        item.put("name", upstream);
        create("/upstreams", "/upstreams/" + upstream, item);
    }

    private JSONObject createService(String name, String upstream, String context) {
        JSONObject item = new JSONObject();
        item.put("name", name);
        item.put("protocol", "http");
        item.put("host", upstream);
        item.put("port", 80);
        item.put("path", context);
        return create("/services", "/services/" + name, item);
    }

    private JSONObject createRoute(String name, String publicPath) {
        String routeName = name + "-route";
        JSONObject item = new JSONObject();
        item.put("name", routeName);
        item.put("strip_path", true);
        JSONArray paths = new JSONArray();
        paths.add(publicPath);
        item.put("paths", paths);
        return create("/services/" + name + "/routes", "/routes/" + routeName, item);
    }

    private static void validateService(JSONObject service, String upstream, String context) {
        if (service != null) {
            require(upstream.equals(service.getString("host")) && "http".equals(service.getString("protocol"))
                    && context.equals(service.getString("path")), "现有 Kong Service 的 upstream 或 context 不匹配");
        }
    }

    private static void validateRoute(JSONObject route, JSONObject service, String path, boolean allowTrailingSlash) {
        JSONObject owner = route.getJSONObject("service");
        JSONArray paths = route.getJSONArray("paths");
        boolean matchesPath = paths != null && (paths.contains(path) || (allowTrailingSlash && paths.contains(path + "/")));
        require(service != null && service.getString("id") != null && owner != null
                && service.getString("id").equals(owner.getString("id")) && matchesPath
                && Boolean.TRUE.equals(route.getBoolean("strip_path")), "现有 Kong Route 与应用 Service 或路径不匹配");
    }

    private static void validateManagedRoute(JSONObject route, JSONObject service, String path) {
        validateRoute(route, service, path, false);
        require(route.getJSONArray("paths").size() == 1, "现有生产 Kong Route 的路径配置不匹配：" + path);
    }

    private void requireAvailablePath(String routeName, String path) {
        String offset = null;
        Set<String> offsets = new HashSet<String>();
        do {
            JSONObject page = offset == null ? get("/routes?size=1000") : get("/routes?size=1000&offset={offset}", offset);
            JSONArray routes = page == null ? null : page.getJSONArray("data");
            require(routes != null, "无法核对生产 Kong Route 清单");
            for (int i = 0; i < routes.size(); i++) {
                JSONObject route = routes.getJSONObject(i);
                JSONArray paths = route.getJSONArray("paths");
                require(routeName.equals(route.getString("name")) || paths == null || !paths.contains(path),
                        "生产 Kong 路径已用于其他 Route：" + path);
            }
            offset = page.getString("offset");
            require(offset == null ? page.getString("next") == null : offsets.add(offset), "无法完整核对生产 Kong Route 清单");
        } while (offset != null);
    }

    private Integer activeWeight(String path, String endpoint) {
        Integer weight = null;
        JSONArray targets = targets(path);
        for (int i = 0; i < targets.size(); i++) {
            JSONObject target = targets.getJSONObject(i);
            Integer value = target.getInteger("weight");
            if (endpoint.equals(target.getString("target")) && value != null && value > 0) {
                require(weight == null, "Kong 存在重复的生效 target " + endpoint);
                weight = value;
            }
        }
        return weight;
    }

    private int previousWeight(String path, String endpoint) {
        BigDecimal latest = null;
        int weight = DEFAULT_WEIGHT;
        JSONArray targets = targets(path + "/all");
        for (int i = 0; i < targets.size(); i++) {
            JSONObject target = targets.getJSONObject(i);
            if (!endpoint.equals(target.getString("target"))) continue;
            BigDecimal timestamp = target.getBigDecimal("created_at");
            Integer value = target.getInteger("weight");
            if (timestamp != null && value != null && value > 0 && (latest == null || timestamp.compareTo(latest) > 0)) {
                latest = timestamp;
                weight = value;
            }
        }
        return weight;
    }

    private JSONArray targets(String path) {
        JSONObject response = get(path + "?size=1000");
        JSONArray page = response == null ? null : response.getJSONArray("data");
        require(page != null && response.getString("next") == null && response.getString("offset") == null,
                "无法完整核对 Kong 的 target 清单");
        return page;
    }

    private void setWeight(String path, String endpoint, int weight) {
        JSONObject item = new JSONObject();
        item.put("target", endpoint);
        item.put("weight", weight);
        post(path, item);
    }

    private JSONObject create(String collection, String item, JSONObject body) {
        try {
            post(collection, body);
        } catch (HttpClientErrorException error) {
            if (error.getStatusCode().value() != 409) throw error;
        }
        JSONObject existing = get(item);
        require(existing != null, "Kong 未确认创建 " + item);
        return existing;
    }

    private JSONObject get(String path, Object... variables) {
        try {
            return JSON.parseObject(http.getForObject(admin + path, String.class, variables));
        } catch (HttpClientErrorException error) {
            if (error.getStatusCode().value() == 404) return null;
            throw error;
        }
    }

    private void post(String path, JSONObject item) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        http.postForObject(admin + path, new HttpEntity<String>(item.toJSONString(), headers), String.class);
    }
}
