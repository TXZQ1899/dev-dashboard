/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

final class Jdk21TestKong {
    private static final int DEFAULT_WEIGHT = 100;
    private final RestTemplate http;
    private final String admin;
    private final String prefix;

    Jdk21TestKong(String string, String string2) {
        SimpleClientHttpRequestFactory simpleClientHttpRequestFactory = new SimpleClientHttpRequestFactory();
        simpleClientHttpRequestFactory.setConnectTimeout(3000);
        simpleClientHttpRequestFactory.setReadTimeout(5000);
        this.http = new RestTemplate((ClientHttpRequestFactory)simpleClientHttpRequestFactory);
        this.admin = string;
        this.prefix = string2;
    }

    static Jdk21TestKong production() {
        String string = System.getProperty("theone.jdk21.product.kong", "http://devops.folidaymall.com/kong_api_prod");
        return new Jdk21TestKong(string, "");
    }

    String productionUpstream(String string) {
        String string2 = "prod-" + string;
        String string3 = string2 + "-upstream";
        try {
            JSONObject jSONObject = this.get("/services/" + string2, new Object[0]);
            Jdk21TestDeployment.require(jSONObject != null, "\u751f\u4ea7 Kong Service \u4e0d\u5b58\u5728\uff1a" + string2 + "\u3002\u65e0\u9700\u63a5\u5165 Kong \u65f6\u914d\u7f6e NONE\uff0c\u9700\u8981\u9996\u6b21\u63a5\u5165\u65f6\u914d\u7f6e CREATE:/\u8bbf\u95ee\u8def\u5f84");
            Jdk21TestDeployment.require(string3.equals(jSONObject.getString("host")), "\u751f\u4ea7 Kong Service \u672a\u7ed1\u5b9a\u5e94\u7528 upstream\uff1a" + string2);
            JSONObject jSONObject2 = this.get("/upstreams/" + string3, new Object[0]);
            Jdk21TestDeployment.require(jSONObject2 != null && string3.equals(jSONObject2.getString("name")), "\u751f\u4ea7 Kong upstream \u4e0d\u5b58\u5728\uff1a" + string3);
            return string3;
        }
        catch (RestClientException restClientException) {
            throw new IllegalArgumentException("\u65e0\u6cd5\u6838\u5bf9\u751f\u4ea7 Kong upstream\uff1a" + string3, restClientException);
        }
    }

    String update(String string, String string2, int n, String string3, boolean bl) {
        Jdk21TestDeployment.require(string.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}") && string2.matches("[0-9]+(\\.[0-9]+){3}") && n > 0 && n <= 65535 && string3.matches("/(?:[a-zA-Z0-9_-]+(?:/[a-zA-Z0-9_-]+)*)?"), "Kong \u7684\u5e94\u7528\u540d\u3001\u76ee\u6807\u7aef\u53e3\u6216 context \u65e0\u6548");
        String string4 = this.prefix + string;
        String string5 = string4 + "-upstream";
        String string6 = "/upstreams/" + string5;
        String string7 = string6 + "/targets";
        String string8 = string2 + ":" + n;
        JSONObject jSONObject = this.get(string6, new Object[0]);
        if (jSONObject == null && !bl) {
            return "PullOut \u5df2\u786e\u8ba4 " + string5 + " \u5c1a\u672a\u521b\u5efa\uff0c" + string8 + " \u5f53\u524d\u65e0\u8be5 upstream \u7684\u6d41\u91cf";
        }
        if (bl) {
            this.ensureRoute(string4, string5, string3, jSONObject);
        }
        Integer n2 = this.activeWeight(string7, string8);
        if (!bl) {
            if (n2 == null) {
                return "PullOut \u5df2\u68c0\u67e5 " + string5 + "\uff0c" + string8 + " \u5f53\u524d\u65e0\u6b63\u6743\u91cd target";
            }
            this.setWeight(string7, string8, 0);
            Jdk21TestDeployment.require(this.activeWeight(string7, string8) == null, "Kong \u672a\u786e\u8ba4\u6458\u6d41 " + string8);
            return "PullOut \u5df2\u4ece " + string5 + " \u6458\u6d41 " + string8 + "\uff0c\u539f\u6743\u91cd " + n2;
        }
        if (n2 == null) {
            int n3 = this.previousWeight(string7, string8);
            this.setWeight(string7, string8, n3);
            n2 = this.activeWeight(string7, string8);
            Jdk21TestDeployment.require(n2 != null && n2 == n3, "Kong \u672a\u786e\u8ba4\u6302\u6d41 " + string8);
        }
        return "PushIn \u5df2\u786e\u8ba4 " + string5 + " \u7684 target " + string8 + " \u5df2\u6302\u6d41\uff0c\u6743\u91cd " + n2;
    }

    String updateManagedProduction(String string, String string2, String string3, String string4, int n, String string5, boolean bl) {
        String string6 = "prod-" + string;
        String string7 = string6 + "-upstream";
        String string8 = "/upstreams/" + string7;
        String string9 = "/services/" + string6;
        JSONObject jSONObject = this.get(string8, new Object[0]);
        JSONObject jSONObject2 = this.get(string9, new Object[0]);
        JSONObject jSONObject3 = this.get("/routes/" + string6 + "-route", new Object[0]);
        Jdk21TestKong.validateService(jSONObject2, string7, string2);
        Jdk21TestDeployment.require(jSONObject2 == null || Integer.valueOf(80).equals(jSONObject2.getInteger("port")), "\u73b0\u6709\u751f\u4ea7 Kong Service \u7684\u7aef\u53e3\u4e0d\u5339\u914d\uff1a" + string6);
        if (jSONObject3 != null) {
            Jdk21TestKong.validateManagedRoute(jSONObject3, jSONObject2, string3);
        }
        if (!bl) {
            Jdk21TestDeployment.require(jSONObject != null && jSONObject2 != null && jSONObject3 != null, "\u751f\u4ea7 Kong \u63a5\u5165\u914d\u7f6e\u4e0d\u5b8c\u6574\uff1a" + string6);
        }
        if (jSONObject3 == null && !"pull-out".equals(string5)) {
            this.requireAvailablePath(string6 + "-route", string3);
        }
        List<String> list = Collections.singletonList(string7);
        if (!"push-in".equals(string5)) {
            if (jSONObject == null) {
                return "\u751f\u4ea7 Kong upstream \u5c1a\u672a\u521b\u5efa\uff0c\u5f85\u5065\u5eb7\u68c0\u67e5\u901a\u8fc7\u540e\u63a5\u5165 " + string6;
            }
            return this.updateProduction(list, string4, n, string5);
        }
        if (jSONObject == null) {
            this.createUpstream(string7);
        }
        if (jSONObject2 == null) {
            jSONObject2 = this.createService(string6, string7, string2);
            Jdk21TestKong.validateService(jSONObject2, string7, string2);
            Jdk21TestDeployment.require(Integer.valueOf(80).equals(jSONObject2.getInteger("port")), "\u751f\u4ea7 Kong Service \u7684\u7aef\u53e3\u4e0d\u5339\u914d\uff1a" + string6);
        }
        String string10 = this.updateProduction(list, string4, n, string5);
        if (jSONObject3 == null) {
            Jdk21TestKong.validateManagedRoute(this.createRoute(string6, string3), jSONObject2, string3);
        }
        return string10 + "\uff0c\u5df2\u786e\u8ba4\u751f\u4ea7 Kong Route " + string3;
    }

    String updateProduction(List<String> list, String string, int n, String string2) {
        Object object;
        Object object2;
        Jdk21TestDeployment.require(string.matches("[0-9]+(\\.[0-9]+){3}") && n > 0 && n <= 65535, "\u751f\u4ea7 Kong \u7684\u76ee\u6807\u5730\u5740\u65e0\u6548");
        String string3 = string + ":" + n;
        LinkedHashMap<String, Integer> linkedHashMap = new LinkedHashMap<String, Integer>();
        for (String object32 : list) {
            String runtimeException = "/upstreams/" + object32;
            Jdk21TestDeployment.require(this.get(runtimeException, new Object[0]) != null, "\u751f\u4ea7 Kong upstream \u4e0d\u5b58\u5728\uff1a" + object32);
            String bl2 = (String)runtimeException + "/targets";
            object2 = this.targets(bl2);
            for (int i = 0; i < object2.size(); ++i) {
                JSONObject jSONObject = object2.getJSONObject(i);
                object = jSONObject.getString("target");
                Integer n2 = jSONObject.getInteger("weight");
                Jdk21TestDeployment.require(object == null || !((String)object).startsWith(string + ":") || ((String)object).equals(string3) || n2 == null || n2 <= 0, "\u751f\u4ea7 Kong \u4ecd\u6709\u540c\u4e00\u4e3b\u673a\u7684\u5176\u4ed6\u7aef\u53e3\u6302\u6d41\uff1a" + object32);
            }
            linkedHashMap.put(bl2, this.activeWeight(bl2, string3));
        }
        if ("check".equals(string2)) {
            return "\u5df2\u6838\u5bf9\u751f\u4ea7 Kong upstream \u548c\u76ee\u6807\u7aef\u53e3";
        }
        boolean bl = "push-in".equals(string2);
        Jdk21TestDeployment.require(bl || "pull-out".equals(string2), "\u65e0\u6548\u7684\u751f\u4ea7\u7f51\u5173\u52a8\u4f5c");
        LinkedHashMap<String, Object> linkedHashMap2 = new LinkedHashMap<String, Object>();
        try {
            for (Map.Entry entry : linkedHashMap.entrySet()) {
                object2 = (Integer)entry.getValue();
                if (bl == (object2 != null)) continue;
                String string4 = (String)entry.getKey();
                int n3 = bl ? this.previousWeight(string4, string3) : 0;
                linkedHashMap2.put(string4, object2);
                this.setWeight(string4, string3, n3);
                object = this.activeWeight(string4, string3);
                Jdk21TestDeployment.require(n3 == 0 ? object == null : Integer.valueOf(n3).equals(object), "Kong \u672a\u786e\u8ba4\u751f\u4ea7 target \u6743\u91cd");
            }
        }
        catch (RuntimeException runtimeException) {
            boolean bl2;
            boolean bl3 = true;
            for (Map.Entry entry : linkedHashMap2.entrySet()) {
                try {
                    this.setWeight((String)entry.getKey(), string3, entry.getValue() == null ? 0 : (Integer)entry.getValue());
                    bl2 &= Objects.equals(entry.getValue(), this.activeWeight((String)entry.getKey(), string3));
                }
                catch (RuntimeException runtimeException2) {
                    bl2 = false;
                }
            }
            if (!bl2) {
                throw new IllegalArgumentException("\u751f\u4ea7 Kong \u6743\u91cd\u53d8\u66f4\u5931\u8d25\uff0c\u90e8\u5206 upstream \u7684\u539f\u6743\u91cd\u5f85\u6838\u5bf9", runtimeException);
            }
            throw runtimeException;
        }
        return (bl ? "PushIn" : "PullOut") + " \u5df2\u6838\u5bf9\u751f\u4ea7 target " + string3 + " \u5728 " + list.size() + " \u4e2a upstream \u7684\u6743\u91cd";
    }

    private void ensureRoute(String string, String string2, String string3, JSONObject jSONObject) {
        String string4 = "/services/" + string;
        String string5 = string + "-route";
        String string6 = "/routes/" + string5;
        String string7 = "/" + string + ("/".equals(string3) ? "" : string3);
        JSONObject jSONObject2 = this.get(string4, new Object[0]);
        JSONObject jSONObject3 = this.get(string6, new Object[0]);
        Jdk21TestKong.validateService(jSONObject2, string2, string3);
        if (jSONObject3 != null) {
            Jdk21TestKong.validateRoute(jSONObject3, jSONObject2, string7, true);
        }
        if (jSONObject == null) {
            this.createUpstream(string2);
        }
        if (jSONObject2 == null) {
            jSONObject2 = this.createService(string, string2, string3);
            Jdk21TestKong.validateService(jSONObject2, string2, string3);
        }
        if (jSONObject3 == null) {
            Jdk21TestKong.validateRoute(this.createRoute(string, string7), jSONObject2, string7, false);
        }
    }

    private void createUpstream(String string) {
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("name", (Object)string);
        this.create("/upstreams", "/upstreams/" + string, jSONObject);
    }

    private JSONObject createService(String string, String string2, String string3) {
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("name", (Object)string);
        jSONObject.put("protocol", (Object)"http");
        jSONObject.put("host", (Object)string2);
        jSONObject.put("port", (Object)80);
        jSONObject.put("path", (Object)string3);
        return this.create("/services", "/services/" + string, jSONObject);
    }

    private JSONObject createRoute(String string, String string2) {
        String string3 = string + "-route";
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("name", (Object)string3);
        jSONObject.put("strip_path", (Object)true);
        JSONArray jSONArray = new JSONArray();
        jSONArray.add((Object)string2);
        jSONObject.put("paths", (Object)jSONArray);
        return this.create("/services/" + string + "/routes", "/routes/" + string3, jSONObject);
    }

    private static void validateService(JSONObject jSONObject, String string, String string2) {
        if (jSONObject != null) {
            Jdk21TestDeployment.require(string.equals(jSONObject.getString("host")) && "http".equals(jSONObject.getString("protocol")) && string2.equals(jSONObject.getString("path")), "\u73b0\u6709 Kong Service \u7684 upstream \u6216 context \u4e0d\u5339\u914d");
        }
    }

    private static void validateRoute(JSONObject jSONObject, JSONObject jSONObject2, String string, boolean bl) {
        JSONObject jSONObject3 = jSONObject.getJSONObject("service");
        JSONArray jSONArray = jSONObject.getJSONArray("paths");
        boolean bl2 = jSONArray != null && (jSONArray.contains((Object)string) || bl && jSONArray.contains((Object)(string + "/")));
        Jdk21TestDeployment.require(jSONObject2 != null && jSONObject2.getString("id") != null && jSONObject3 != null && jSONObject2.getString("id").equals(jSONObject3.getString("id")) && bl2 && Boolean.TRUE.equals(jSONObject.getBoolean("strip_path")), "\u73b0\u6709 Kong Route \u4e0e\u5e94\u7528 Service \u6216\u8def\u5f84\u4e0d\u5339\u914d");
    }

    private static void validateManagedRoute(JSONObject jSONObject, JSONObject jSONObject2, String string) {
        Jdk21TestKong.validateRoute(jSONObject, jSONObject2, string, false);
        Jdk21TestDeployment.require(jSONObject.getJSONArray("paths").size() == 1, "\u73b0\u6709\u751f\u4ea7 Kong Route \u7684\u8def\u5f84\u914d\u7f6e\u4e0d\u5339\u914d\uff1a" + string);
    }

    private void requireAvailablePath(String string, String string2) {
        String string3 = null;
        HashSet<String> hashSet = new HashSet<String>();
        do {
            JSONObject jSONObject = string3 == null ? this.get("/routes?size=1000", new Object[0]) : this.get("/routes?size=1000&offset={offset}", string3);
            JSONArray jSONArray = jSONObject == null ? null : jSONObject.getJSONArray("data");
            Jdk21TestDeployment.require(jSONArray != null, "\u65e0\u6cd5\u6838\u5bf9\u751f\u4ea7 Kong Route \u6e05\u5355");
            for (int i = 0; i < jSONArray.size(); ++i) {
                JSONObject jSONObject2 = jSONArray.getJSONObject(i);
                JSONArray jSONArray2 = jSONObject2.getJSONArray("paths");
                Jdk21TestDeployment.require(string.equals(jSONObject2.getString("name")) || jSONArray2 == null || !jSONArray2.contains((Object)string2), "\u751f\u4ea7 Kong \u8def\u5f84\u5df2\u7528\u4e8e\u5176\u4ed6 Route\uff1a" + string2);
            }
            string3 = jSONObject.getString("offset");
            Jdk21TestDeployment.require(string3 == null ? jSONObject.getString("next") == null : hashSet.add(string3), "\u65e0\u6cd5\u5b8c\u6574\u6838\u5bf9\u751f\u4ea7 Kong Route \u6e05\u5355");
        } while (string3 != null);
    }

    private Integer activeWeight(String string, String string2) {
        Integer n = null;
        JSONArray jSONArray = this.targets(string);
        for (int i = 0; i < jSONArray.size(); ++i) {
            JSONObject jSONObject = jSONArray.getJSONObject(i);
            Integer n2 = jSONObject.getInteger("weight");
            if (!string2.equals(jSONObject.getString("target")) || n2 == null || n2 <= 0) continue;
            Jdk21TestDeployment.require(n == null, "Kong \u5b58\u5728\u91cd\u590d\u7684\u751f\u6548 target " + string2);
            n = n2;
        }
        return n;
    }

    private int previousWeight(String string, String string2) {
        BigDecimal bigDecimal = null;
        int n = 100;
        JSONArray jSONArray = this.targets(string + "/all");
        for (int i = 0; i < jSONArray.size(); ++i) {
            JSONObject jSONObject = jSONArray.getJSONObject(i);
            if (!string2.equals(jSONObject.getString("target"))) continue;
            BigDecimal bigDecimal2 = jSONObject.getBigDecimal("created_at");
            Integer n2 = jSONObject.getInteger("weight");
            if (bigDecimal2 == null || n2 == null || n2 <= 0 || bigDecimal != null && bigDecimal2.compareTo(bigDecimal) <= 0) continue;
            bigDecimal = bigDecimal2;
            n = n2;
        }
        return n;
    }

    private JSONArray targets(String string) {
        JSONObject jSONObject = this.get(string + "?size=1000", new Object[0]);
        JSONArray jSONArray = jSONObject == null ? null : jSONObject.getJSONArray("data");
        Jdk21TestDeployment.require(jSONArray != null && jSONObject.getString("next") == null && jSONObject.getString("offset") == null, "\u65e0\u6cd5\u5b8c\u6574\u6838\u5bf9 Kong \u7684 target \u6e05\u5355");
        return jSONArray;
    }

    private void setWeight(String string, String string2, int n) {
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("target", (Object)string2);
        jSONObject.put("weight", (Object)n);
        this.post(string, jSONObject);
    }

    private JSONObject create(String string, String string2, JSONObject jSONObject) {
        block2: {
            try {
                this.post(string, jSONObject);
            }
            catch (HttpClientErrorException httpClientErrorException) {
                if (httpClientErrorException.getStatusCode().value() == 409) break block2;
                throw httpClientErrorException;
            }
        }
        JSONObject jSONObject2 = this.get(string2, new Object[0]);
        Jdk21TestDeployment.require(jSONObject2 != null, "Kong \u672a\u786e\u8ba4\u521b\u5efa " + string2);
        return jSONObject2;
    }

    private JSONObject get(String string, Object ... objectArray) {
        try {
            return JSON.parseObject((String)((String)this.http.getForObject(this.admin + string, String.class, objectArray)));
        }
        catch (HttpClientErrorException httpClientErrorException) {
            if (httpClientErrorException.getStatusCode().value() == 404) {
                return null;
            }
            throw httpClientErrorException;
        }
    }

    private void post(String string, JSONObject jSONObject) {
        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.setContentType(MediaType.APPLICATION_JSON);
        this.http.postForObject(this.admin + string, (Object)new HttpEntity((Object)jSONObject.toJSONString(), (MultiValueMap)httpHeaders), String.class, new Object[0]);
    }
}
