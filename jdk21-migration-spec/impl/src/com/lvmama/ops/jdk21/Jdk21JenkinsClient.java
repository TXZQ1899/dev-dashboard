package com.lvmama.ops.jdk21;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.http.HttpEntity;
import org.apache.http.HttpResponse;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.HttpClient;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.DefaultHttpClient;
import org.apache.http.params.CoreConnectionPNames;
import org.apache.http.util.EntityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Jenkins REST 客户端：提交固定作业构建、等待队列/构建结束、解析制品版本。
 */
public class Jdk21JenkinsClient {

    private static final Logger log = LoggerFactory.getLogger(Jdk21JenkinsClient.class);
    private static final Pattern PACKAGE_VERSION = Pattern.compile(
            "(?m)^THEONE_JDK21_PACKAGE_VERSION\\s+([0-9]{1,18})\\s+([0-9]{14})\\s*$");

    private final String baseUrl;
    private final String user;
    private final String token;

    public Jdk21JenkinsClient() {
        String url = Jdk21Support.property(Jdk21Const.PROP_JENKINS_URL, Jdk21Const.DEFAULT_JENKINS_URL);
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        this.baseUrl = url;
        this.user = Jdk21Support.property(Jdk21Const.PROP_JENKINS_USER, "");
        this.token = Jdk21Support.property(Jdk21Const.PROP_JENKINS_TOKEN, "");
    }

    private HttpClient client() {
        DefaultHttpClient http = new DefaultHttpClient();
        http.getParams().setIntParameter(CoreConnectionPNames.CONNECTION_TIMEOUT, 15000);
        http.getParams().setIntParameter(CoreConnectionPNames.SO_TIMEOUT, 60000);
        // 开启 cookie 持久化，crumb 与 POST 需共享同一 session
        http.setCookieStore(new org.apache.http.impl.client.BasicCookieStore());
        // httpclient 4.2.2 只对 401 challenge 发 credentials，但 Jenkins 直接返回 403，
        // 因此必须手动带 Authorization header
        if (!Jdk21Support.isEmpty(user)) {
            String tokenCopy = this.token;
            http.getCredentialsProvider().setCredentials(
                    new AuthScope(AuthScope.ANY_HOST, AuthScope.ANY_PORT),
                    new UsernamePasswordCredentials(user, tokenCopy));
        }
        return http;
    }

    private String authHeader() {
        if (Jdk21Support.isEmpty(user)) {
            return null;
        }
        return "Basic " + new org.apache.commons.codec.binary.Base64()
                .encodeToString((user + ":" + token).getBytes());
    }

    private void applyAuth(org.apache.http.HttpRequest req) {
        String a = authHeader();
        if (a != null) {
            req.setHeader("Authorization", a);
        }
    }

    /** 提交构建，返回队列 ID。 */
    public String submit(String job, Map<String, String> params) throws Exception {
        HttpClient http = client();
        try {
            StringBuilder url = new StringBuilder(baseUrl).append("/job/").append(job)
                    .append("/buildWithParameters?");
            boolean first = true;
            for (Map.Entry<String, String> e : params.entrySet()) {
                if (!first) {
                    url.append('&');
                }
                first = false;
                url.append(encode(e.getKey())).append('=').append(encode(e.getValue()));
            }
            HttpPost post = new HttpPost(url.toString());
            applyAuth(post);
            applyCrumb(http, post);
            HttpResponse response = http.execute(post);
            int status = response.getStatusLine().getStatusCode();
            EntityUtils.consume(response.getEntity());
            if (status != 200 && status != 201 && status != 302) {
                throw new IllegalStateException("Jenkins 构建提交失败，HTTP " + status);
            }
            String location = null;
            if (response.getFirstHeader("Location") != null) {
                location = response.getFirstHeader("Location").getValue();
            }
            Matcher m = Pattern.compile("/queue/item/([0-9]+)").matcher(location == null ? "" : location);
            if (!m.find()) {
                throw new IllegalStateException("Jenkins 未返回队列号，无法跟踪构建");
            }
            log.info("JDK21 Jenkins[" + job + "] 已提交，队列 " + m.group(1));
            return m.group(1);
        } finally {
            http.getConnectionManager().shutdown();
        }
    }

    /** 等待队列调度，返回构建号。 */
    public long waitQueue(String queueId, long timeoutSeconds) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        HttpClient http = client();
        try {
            while (System.currentTimeMillis() < deadline) {
                JSONObject json = getJson(http, baseUrl + "/queue/item/" + queueId + "/api/json");
                JSONObject executable = json.getJSONObject("executable");
                if (executable != null && executable.get("number") != null) {
                    return executable.getLongValue("number");
                }
                if (json.getBooleanValue("cancelled")) {
                    throw new IllegalStateException("Jenkins 队列任务已被取消");
                }
                Thread.sleep(3000L);
            }
            throw new IllegalStateException("等待 Jenkins 队列调度超时");
        } finally {
            http.getConnectionManager().shutdown();
        }
    }

    /** 等待构建结束，返回 SUCCESS / FAILURE。 */
    public String waitBuild(String job, long buildNumber, long timeoutSeconds) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        HttpClient http = client();
        try {
            while (System.currentTimeMillis() < deadline) {
                JSONObject json = getJson(http, baseUrl + "/job/" + job + "/" + buildNumber + "/api/json");
                String result = json.getString("result");
                if (result != null && !"null".equals(result)) {
                    return result;
                }
                Thread.sleep(5000L);
            }
            throw new IllegalStateException("等待 Jenkins 构建结束超时");
        } finally {
            http.getConnectionManager().shutdown();
        }
    }

    /** 从控制台日志解析 PACKAGE_VERSION。 */
    public String packageVersion(String job, long buildNumber) throws Exception {
        HttpClient http = client();
        try {
            HttpGet get = new HttpGet(baseUrl + "/job/" + job + "/" + buildNumber + "/consoleText");
            applyAuth(get);
            HttpResponse response = http.execute(get);
            int status = response.getStatusLine().getStatusCode();
            HttpEntity entity = response.getEntity();
            String body = entity == null ? "" : EntityUtils.toString(entity, "UTF-8");
            if (status != 200) {
                throw new IllegalStateException("读取 Jenkins 构建日志失败，HTTP " + status);
            }
            Matcher m = PACKAGE_VERSION.matcher(body);
            if (!m.find()) {
                throw new IllegalStateException("Jenkins 构建日志未输出 THEONE_JDK21_PACKAGE_VERSION");
            }
            String expectedBuild = m.group(1);
            if (!expectedBuild.equals(String.valueOf(buildNumber))) {
                throw new IllegalStateException("Jenkins 构建日志中的构建号与当前构建不一致");
            }
            return m.group(2);
        } finally {
            http.getConnectionManager().shutdown();
        }
    }

    /** 统一构建入口：提交并等待，返回构建结果。 */
    public BuildResult build(String job, Map<String, String> params) throws Exception {
        String queueId = submit(job, params);
        long buildNumber = waitQueue(queueId, 180L);
        String result = waitBuild(job, buildNumber, 1200L);
        BuildResult br = new BuildResult(queueId, buildNumber, result);
        if (!"SUCCESS".equals(result)) {
            throw new IllegalStateException("Jenkins 构建 #" + buildNumber + " 结果 " + result);
        }
        br.packageVersion = packageVersion(job, buildNumber);
        return br;
    }

    private void applyCrumb(HttpClient http, HttpPost post) {
        try {
            HttpGet crumb = new HttpGet(baseUrl + "/crumbIssuer/api/json");
            applyAuth(crumb);
            HttpResponse response = http.execute(crumb);
            if (response.getStatusLine().getStatusCode() != 200) {
                EntityUtils.consume(response.getEntity());
                return;
            }
            String body = EntityUtils.toString(response.getEntity(), "UTF-8");
            JSONObject json = JSON.parseObject(body);
            if (json != null && json.getString("crumb") != null) {
                post.setHeader(json.getString("crumbRequestField"), json.getString("crumb"));
            }
        } catch (Exception e) {
            log.debug("获取 Jenkins Crumb 失败，按无 Crumb 提交", e);
        }
    }

    private JSONObject getJson(HttpClient http, String url) throws Exception {
        HttpGet get = new HttpGet(url);
        applyAuth(get);
        HttpResponse response = http.execute(get);
        HttpEntity entity = response.getEntity();
        String body = entity == null ? "" : EntityUtils.toString(entity, "UTF-8");
        int status = response.getStatusLine().getStatusCode();
        if (status != 200) {
            throw new IllegalStateException("Jenkins 接口调用失败 " + url + " HTTP " + status);
        }
        return JSON.parseObject(body);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Map<String, String> params(String appId, String gitUrl, String gitRef,
                                             String resId, String validatedCommit) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        map.put("APP_ID", appId);
        map.put("GIT_URL", gitUrl);
        map.put("GIT_REF", gitRef);
        map.put("res_id", resId == null ? "" : resId);
        map.put("VALIDATED_COMMIT", validatedCommit);
        return map;
    }

    public static class BuildResult {
        public final String queueId;
        public final long buildNumber;
        public final String result;
        public String packageVersion;

        BuildResult(String queueId, long buildNumber, String result) {
            this.queueId = queueId;
            this.buildNumber = buildNumber;
            this.result = result;
        }
    }
}
