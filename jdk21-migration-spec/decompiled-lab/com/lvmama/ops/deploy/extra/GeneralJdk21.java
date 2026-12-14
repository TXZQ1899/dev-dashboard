/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.prism.common.devops.entity.RequestBody;
import com.lvmama.prism.common.devops.entity.ResponseBody;
import com.lvmama.prism.common.devops.entity.ScriptRequest;
import com.lvmama.prism.common.devops.entity.ScriptResult;
import com.lvmama.prism.common.devops.service.IApiSaltService;
import com.lvmama.prism.common.entity.http.ResponseModel;
import com.lvmama.theone.build.service.SceneMemberService;
import java.io.Serializable;
import java.nio.charset.Charset;
import java.util.Map;
import javax.xml.bind.DatatypeConverter;
import org.apache.shiro.SecurityUtils;

public final class GeneralJdk21 {
    private static final String HOST = "10.58.9.227";
    private static final String PREFIX = "THEONE_POM_RESULT ";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    public static final String MISMATCH = "JDK\u7248\u672c\u9009\u62e9\u9519\u8bef";
    public static final String UNKNOWN = "\u65e0\u6cd5\u786e\u8ba4\u6240\u9009\u5206\u652f\u7684 POM \u662f\u5426\u4f7f\u7528 JDK 21\uff0c\u8bf7\u6838\u5bf9\u4ed3\u5e93\u3001\u5206\u652f\u548c POM \u8def\u5f84";
    private static final String TYPE_MISMATCH = "\u5e94\u7528\u7c7b\u578b\u9519\u8bef";
    private static final String TYPE_UNKNOWN = "\u65e0\u6cd5\u786e\u8ba4\u6240\u9009\u5206\u652f\u7684 POM \u662f\u5426\u6253\u5305\u4e3a JAR\uff0c\u8bf7\u6838\u5bf9\u4ed3\u5e93\u3001\u5206\u652f\u548c POM \u8def\u5f84";
    private static final String JAR_REQUIRED = "JDK 21 \u9700\u8981\u9009\u62e9 app\uff08JAR\uff09\u7c7b\u578b";

    private GeneralJdk21() {
    }

    public static boolean enabled() {
        return "/opt/devops-jdk21-lab/theone".equals(System.getProperty("catalina.base"));
    }

    public static boolean selected(String string) {
        return string != null && ("JDK21".equalsIgnoreCase(string.trim()) || "21".equals(string.trim()));
    }

    public static OpsAppEntity findApp(Object object) {
        return object == null ? null : (OpsAppEntity)((OpsAppService)SpringUtil.getBean(OpsAppService.class)).findOne((Serializable)Long.valueOf(object.toString()));
    }

    public static OpsAppInstanceConfig findConfig(Object object) {
        return object == null ? null : (OpsAppInstanceConfig)((OpsAppInstanceConfigService)SpringUtil.getBean(OpsAppInstanceConfigService.class)).findOne((Serializable)Long.valueOf(object.toString()));
    }

    public static boolean allowed(Object object, boolean bl) {
        if (object == null || !SecurityUtils.getSubject().isAuthenticated()) {
            return false;
        }
        Long l = Long.valueOf(object.toString());
        return SceneMemberService.isPermitted((Long)l, (String)"apps", (String)"app", (String)(bl ? "create" : "update")) || SceneMemberService.isPermitted(null, (String)"ark", (String)"app", (String)(bl ? "create" : "update"));
    }

    public static boolean buildOnly(Object object, Object object2) {
        if (!GeneralJdk21.enabled()) {
            return false;
        }
        OpsAppInstanceConfig opsAppInstanceConfig = GeneralJdk21.findConfig(object);
        if (opsAppInstanceConfig != null && GeneralJdk21.selected(opsAppInstanceConfig.getJdkVersion())) {
            return true;
        }
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(object2);
        return opsAppEntity != null && (GeneralJdk21.selected(opsAppEntity.getJdkVersion()) || opsAppInstanceConfig != null && "war8".equalsIgnoreCase(opsAppEntity.getAppType()) && "app".equalsIgnoreCase(opsAppInstanceConfig.getAppType()));
    }

    public static boolean requiresInstanceValidation(OpsAppInstanceConfig opsAppInstanceConfig, OpsAppInstanceConfig opsAppInstanceConfig2) {
        return GeneralJdk21.selected(opsAppInstanceConfig.getJdkVersion()) || opsAppInstanceConfig2 != null && "war8".equalsIgnoreCase(opsAppInstanceConfig2.getAppType()) && "app".equalsIgnoreCase(opsAppInstanceConfig.getAppType());
    }

    public static boolean retainWarDeployment(OpsAppDeployEntity opsAppDeployEntity) {
        if (!GeneralJdk21.enabled() || !"war8".equalsIgnoreCase(opsAppDeployEntity.getDeployType())) {
            return false;
        }
        OpsAppInstanceConfig opsAppInstanceConfig = GeneralJdk21.findConfig(opsAppDeployEntity.getConfigId());
        return opsAppInstanceConfig != null && "app".equalsIgnoreCase(opsAppInstanceConfig.getAppType());
    }

    public static String applicationError(OpsAppEntity opsAppEntity, OpsAppEntity opsAppEntity2) {
        String string;
        String string2;
        if (!"app".equalsIgnoreCase(opsAppEntity.getAppType()) || opsAppEntity2 != null && !"app".equalsIgnoreCase(opsAppEntity2.getAppType())) {
            return MISMATCH;
        }
        if (!SecurityUtils.getSubject().isAuthenticated()) {
            return "\u65e0\u5e94\u7528\u4fdd\u5b58\u6743\u9650";
        }
        String string3 = opsAppEntity.getDefaultContrVersionUrlMaster();
        String string4 = GeneralJdk21.validationError(GeneralJdk21.check(string3, string2 = opsAppEntity.getDefaultContrVersionMasterName(), string = opsAppEntity.getRootPom()));
        if (string4 == null) {
            opsAppEntity.setDefaultContrVersionMasterName(GeneralJdk21.value(string2, "HEAD"));
            opsAppEntity.setRootPom(GeneralJdk21.value(string, "pom.xml"));
            opsAppEntity.setJdkVersion("JDK21");
        }
        return string4;
    }

    public static String instanceError(OpsAppInstanceConfig opsAppInstanceConfig, OpsAppInstanceConfig opsAppInstanceConfig2) {
        String string;
        String string2;
        boolean bl;
        String string3;
        String string4;
        if (SecurityUtils.getSubject().getPrincipal() == null) {
            return "\u8bf7\u767b\u5f55\u540e\u518d\u4fdd\u5b58\u6d4b\u8bd5\u5b9e\u4f8b";
        }
        Long l = opsAppInstanceConfig2 == null ? opsAppInstanceConfig.getAppId() : opsAppInstanceConfig2.getAppId();
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l);
        if (opsAppEntity == null || opsAppInstanceConfig2 != null && opsAppInstanceConfig.getAppId() != null && !((Object)l).toString().equals(opsAppInstanceConfig.getAppId().toString())) {
            return "\u6d4b\u8bd5\u5b9e\u4f8b\u4e0e\u6240\u5c5e\u5e94\u7528\u4e0d\u5339\u914d";
        }
        String string5 = GeneralJdk21.value(opsAppInstanceConfig.getAppType(), opsAppInstanceConfig2 == null ? opsAppEntity.getAppType() : opsAppInstanceConfig2.getAppType());
        if (!"app".equalsIgnoreCase(string5) || opsAppInstanceConfig2 == null && !"app".equalsIgnoreCase(opsAppEntity.getAppType())) {
            return JAR_REQUIRED;
        }
        String string6 = GeneralJdk21.value(opsAppInstanceConfig.getVersionControlUrl(), opsAppEntity.getDefaultContrVersionUrlMaster());
        JSONObject jSONObject = GeneralJdk21.check(string6, string4 = GeneralJdk21.value(opsAppInstanceConfig.getVersionControlName(), opsAppEntity.getDefaultContrVersionMasterName()), string3 = GeneralJdk21.value(opsAppInstanceConfig.getRootPom(), opsAppEntity.getRootPom()), null, true, bl = GeneralJdk21.selected(opsAppInstanceConfig.getJdkVersion()), false);
        String string7 = string2 = jSONObject == null ? null : jSONObject.getString("result");
        String string8 = "PACKAGING_MISMATCH".equals(string2) ? TYPE_MISMATCH : (string = "PACKAGING_UNCONFIRMED".equals(string2) || string2 == null || !bl && "UNCONFIRMED".equals(string2) ? TYPE_UNKNOWN : GeneralJdk21.validationError(jSONObject));
        if (string == null) {
            opsAppInstanceConfig.setVersionControlUrl(string6);
            opsAppInstanceConfig.setVersionControlName(GeneralJdk21.value(string4, "HEAD"));
            opsAppInstanceConfig.setRootPom(GeneralJdk21.value(string3, "pom.xml"));
            opsAppInstanceConfig.setAppType("app");
            if (bl) {
                opsAppInstanceConfig.setJdkVersion("JDK21");
            }
        }
        return string;
    }

    public static String value(String string, String string2) {
        return string == null || string.trim().isEmpty() ? string2 : string.trim();
    }

    public static String failure(String string) {
        ResponseModel responseModel = new ResponseModel();
        responseModel.setCode(ResponseModel.RESPONSE_CODE.FAIL511.getValue());
        responseModel.setIsSucess(Boolean.FALSE);
        responseModel.setMassage(string);
        return ResponseModel.tojson((ResponseModel)responseModel);
    }

    public static String validationError(JSONObject jSONObject) {
        if (jSONObject == null) {
            return UNKNOWN;
        }
        return "OK".equals(jSONObject.getString("result")) ? null : ("MISMATCH".equals(jSONObject.getString("result")) ? MISMATCH : UNKNOWN);
    }

    public static JSONObject check(String string, String string2, String string3) {
        return GeneralJdk21.check(string, string2, string3, null, false, true, false);
    }

    public static JSONObject check(String string, String string2, String string3, Long l) {
        return GeneralJdk21.check(string, string2, string3, l, false, true, true);
    }

    static JSONObject deploymentCheck(String string, String string2, String string3, Long l) {
        return GeneralJdk21.registeredDeployment(string, string2, string3, l, "--register-simulation");
    }

    static JSONObject testDeploymentCheck(String string, String string2, String string3, Long l) {
        return GeneralJdk21.registeredDeployment(string, string2, string3, l, "--register-test-deployment");
    }

    private static JSONObject registeredDeployment(String string, String string2, String string3, Long l, String string4) {
        JSONObject jSONObject = GeneralJdk21.registrationSpec(string, string2, string3, l);
        if (jSONObject == null) {
            return null;
        }
        JSONObject jSONObject2 = GeneralJdk21.runValidator(jSONObject, string4);
        String string5 = jSONObject2 == null ? "" : jSONObject2.getString("result");
        String string6 = GeneralJdk21.registrationProblem(string5);
        if (string6 != null) {
            throw new IllegalArgumentException(string6);
        }
        return jSONObject2;
    }

    static String registerTestArtifact(OpsAppInstanceConfig opsAppInstanceConfig, Long l) {
        String string;
        JSONObject jSONObject = GeneralJdk21.registrationSpec(opsAppInstanceConfig.getVersionControlUrl(), opsAppInstanceConfig.getVersionControlName(), opsAppInstanceConfig.getRootPom(), l);
        if (jSONObject == null) {
            return "\u65e0\u6cd5\u786e\u8ba4 JDK 21 \u6d4b\u8bd5\u5b9e\u4f8b\u7684\u4ed3\u5e93\u6216\u5206\u652f";
        }
        JSONObject jSONObject2 = GeneralJdk21.runValidator(jSONObject, "--register-test");
        String string2 = string = jSONObject2 == null ? "UNCONFIRMED" : jSONObject2.getString("result");
        if ("REGISTERED".equals(string) || "ALREADY_REGISTERED".equals(string)) {
            return null;
        }
        String string3 = GeneralJdk21.registrationProblem(string);
        if (string3 != null) {
            return string3;
        }
        if ("PACKAGING_MISMATCH".equals(string) || "MISMATCH".equals(string)) {
            return "\u6240\u9009\u5206\u652f\u5df2\u53d8\u66f4\uff0c\u8bf7\u91cd\u65b0\u6821\u9a8c JDK 21 \u548c JAR \u5305\u578b";
        }
        return "Jenkins \u5236\u54c1\u767b\u8bb0\u672a\u5b8c\u6210\uff0c\u8bf7\u91cd\u8bd5\u4fdd\u5b58";
    }

    private static String registrationProblem(String string) {
        if ("REGISTRATION_CONFLICT".equals(string)) {
            return "\u8be5\u4ed3\u5e93\u7684 Jenkins \u5236\u54c1\u767b\u8bb0\u5b58\u5728\u51b2\u7a81\uff0c\u8bf7\u6838\u5bf9\u5206\u652f\u548c\u5236\u54c1\u8def\u5f84";
        }
        if ("ARTIFACT_UNCONFIRMED".equals(string)) {
            return "\u65e0\u6cd5\u4ece\u6240\u9009\u5206\u652f\u7684 POM \u786e\u8ba4\u552f\u4e00\u7684 Jenkins \u53ef\u6267\u884c JAR";
        }
        return null;
    }

    private static JSONObject registrationSpec(String string, String string2, String string3, Long l) {
        JSONObject jSONObject = GeneralJdk21.sourceSpec(string, string2, string3, l);
        if (jSONObject == null) {
            return null;
        }
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l);
        if (opsAppEntity == null) {
            return null;
        }
        jSONObject.put("appName", (Object)opsAppEntity.getAppName());
        return jSONObject;
    }

    private static JSONObject check(String string, String string2, String string3, Long l, boolean bl, boolean bl2, boolean bl3) {
        JSONObject jSONObject = GeneralJdk21.sourceSpec(string, string2, string3, l);
        if (jSONObject == null) {
            return null;
        }
        if (bl) {
            jSONObject.put("requireJar", (Object)true);
        }
        if (!bl2) {
            jSONObject.put("checkJdk21", (Object)false);
        }
        if (bl3) {
            jSONObject.put("testCatalog", (Object)true);
        }
        return GeneralJdk21.runValidator(jSONObject, null);
    }

    private static JSONObject sourceSpec(String string, String string2, String string3, Long l) {
        if (!GeneralJdk21.enabled() || string == null || !string.matches("(https://codeup\\.aliyun\\.com/|ssh://git@codeup\\.aliyun\\.com(:22)?/|git@codeup\\.aliyun\\.com:)[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+){1,16}\\.git") || string.length() > 512 || string2 != null && string2.length() > 220 || string3 != null && string3.length() > 340) {
            return null;
        }
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("url", (Object)string);
        jSONObject.put("ref", (Object)GeneralJdk21.value(string2, "HEAD"));
        jSONObject.put("pom", (Object)GeneralJdk21.value(string3, "pom.xml"));
        if (l != null) {
            jSONObject.put("appId", (Object)l);
        }
        return jSONObject;
    }

    private static JSONObject runValidator(JSONObject jSONObject, String string) {
        String string2 = DatatypeConverter.printBase64Binary(jSONObject.toJSONString().getBytes(UTF8)).replace('+', '-').replace('/', '_');
        try {
            ScriptRequest scriptRequest = new ScriptRequest();
            scriptRequest.setTgt(HOST);
            String string3 = "/usr/bin/python3 -I /etc/jenkins/theone-validate-pom.py ";
            scriptRequest.setCmd(string == null ? "/sbin/runuser -u jenkins -- " + string3 + string2 : string3 + string + " " + string2);
            RequestBody requestBody = new RequestBody();
            requestBody.setData((Object)scriptRequest);
            ResponseBody responseBody = ((IApiSaltService)SpringUtil.getBean(IApiSaltService.class)).executeCommand(requestBody);
            if (responseBody == null || responseBody.getData() == null) {
                return null;
            }
            ScriptResult scriptResult = (ScriptResult)((Map)responseBody.getData()).get(HOST);
            if (scriptResult == null || scriptResult.getExitStatus() != 0 || scriptResult.getResultMsg() == null) {
                return null;
            }
            for (String string4 : scriptResult.getResultMsg().split("\\r?\\n")) {
                if (!string4.startsWith(PREFIX)) continue;
                return JSON.parseObject((String)string4.substring(PREFIX.length()));
            }
        }
        catch (RuntimeException runtimeException) {
            // empty catch block
        }
        return null;
    }
}
