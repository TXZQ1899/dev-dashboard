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
import org.apache.shiro.SecurityUtils;

import javax.xml.bind.DatatypeConverter;
import java.nio.charset.Charset;
import java.util.Map;

public final class GeneralJdk21 {
    private static final String HOST="10.58.9.227";
    private static final String PREFIX="THEONE_POM_RESULT ";
    private static final Charset UTF8=Charset.forName("UTF-8");
    public static final String MISMATCH="JDK版本选择错误";
    public static final String UNKNOWN="无法确认所选分支的 POM 是否使用 JDK 21，请核对仓库、分支和 POM 路径";
    private static final String TYPE_MISMATCH="应用类型错误";
    private static final String TYPE_UNKNOWN="无法确认所选分支的 POM 是否打包为 JAR，请核对仓库、分支和 POM 路径";
    private static final String JAR_REQUIRED="JDK 21 需要选择 app（JAR）类型";
    private GeneralJdk21() {}

    public static boolean enabled() {
        return "/opt/devops-jdk21-lab/theone".equals(System.getProperty("catalina.base"));
    }

    public static boolean selected(String value) {
        return value!=null && ("JDK21".equalsIgnoreCase(value.trim()) || "21".equals(value.trim()));
    }

    public static OpsAppEntity findApp(Object id) {
        return id==null ? null : (OpsAppEntity)SpringUtil.getBean(OpsAppService.class).findOne(Long.valueOf(id.toString()));
    }

    public static OpsAppInstanceConfig findConfig(Object id) {
        return id==null ? null : (OpsAppInstanceConfig)SpringUtil.getBean(OpsAppInstanceConfigService.class).findOne(Long.valueOf(id.toString()));
    }

    public static boolean allowed(Object appId,boolean create) {
        if (appId==null || !SecurityUtils.getSubject().isAuthenticated()) return false;
        Long id=Long.valueOf(appId.toString());
        return SceneMemberService.isPermitted(id,"apps","app",create ? "create" : "update")
                || SceneMemberService.isPermitted(null,"ark","app",create ? "create" : "update");
    }

    public static boolean buildOnly(Object configId,Object appId) {
        if (!enabled()) return false;
        OpsAppInstanceConfig config=findConfig(configId);
        if (config!=null && selected(config.getJdkVersion())) return true;
        OpsAppEntity app=findApp(appId);
        return app!=null && (selected(app.getJdkVersion()) || (config!=null
                && "war8".equalsIgnoreCase(app.getAppType()) && "app".equalsIgnoreCase(config.getAppType())));
    }

    public static boolean requiresInstanceValidation(OpsAppInstanceConfig candidate,OpsAppInstanceConfig previous) {
        return selected(candidate.getJdkVersion()) || (previous!=null && "war8".equalsIgnoreCase(previous.getAppType())
                && "app".equalsIgnoreCase(candidate.getAppType()));
    }

    public static boolean retainWarDeployment(OpsAppDeployEntity deploy) {
        if (!enabled() || !"war8".equalsIgnoreCase(deploy.getDeployType())) return false;
        OpsAppInstanceConfig config=findConfig(deploy.getConfigId());
        return config!=null && "app".equalsIgnoreCase(config.getAppType());
    }

    public static String applicationError(OpsAppEntity candidate,OpsAppEntity previous) {
        if (!"app".equalsIgnoreCase(candidate.getAppType()) ||
                (previous!=null && !"app".equalsIgnoreCase(previous.getAppType()))) return MISMATCH;
        if (!SecurityUtils.getSubject().isAuthenticated()) return "无应用保存权限";
        String url=candidate.getDefaultContrVersionUrlMaster();
        String ref=candidate.getDefaultContrVersionMasterName();
        String pom=candidate.getRootPom();
        String error=validationError(check(url,ref,pom));
        if (error==null) {
            candidate.setDefaultContrVersionMasterName(value(ref,"HEAD"));
            candidate.setRootPom(value(pom,"pom.xml"));
            candidate.setJdkVersion("JDK21");
        }
        return error;
    }

    public static String instanceError(OpsAppInstanceConfig candidate, OpsAppInstanceConfig previous) {
        if (SecurityUtils.getSubject().getPrincipal()==null) return "请登录后再保存测试实例";
        Object ownerId=previous==null ? candidate.getAppId() : previous.getAppId();
        OpsAppEntity owner=findApp(ownerId);
        if (owner==null || (previous!=null && candidate.getAppId()!=null &&
                !ownerId.toString().equals(candidate.getAppId().toString()))) return "测试实例与所属应用不匹配";
        String type=value(candidate.getAppType(),previous==null ? owner.getAppType() : previous.getAppType());
        if (!"app".equalsIgnoreCase(type) || (previous==null && !"app".equalsIgnoreCase(owner.getAppType()))) return JAR_REQUIRED;
        String url=value(candidate.getVersionControlUrl(),owner.getDefaultContrVersionUrlMaster());
        String ref=value(candidate.getVersionControlName(),owner.getDefaultContrVersionMasterName());
        String pom=value(candidate.getRootPom(),owner.getRootPom());
        boolean jdk21=selected(candidate.getJdkVersion());
        JSONObject result=check(url,ref,pom,null,true,jdk21,false);
        String outcome=result==null ? null : result.getString("result");
        String error="PACKAGING_MISMATCH".equals(outcome) ? TYPE_MISMATCH :
                ("PACKAGING_UNCONFIRMED".equals(outcome) || outcome==null || (!jdk21 && "UNCONFIRMED".equals(outcome))
                        ? TYPE_UNKNOWN : validationError(result));
        if (error==null) {
            candidate.setVersionControlUrl(url);
            candidate.setVersionControlName(value(ref,"HEAD"));
            candidate.setRootPom(value(pom,"pom.xml"));
            candidate.setAppType("app");
            if (jdk21) candidate.setJdkVersion("JDK21");
        }
        return error;
    }

    public static String value(String primary,String fallback) {
        return primary==null||primary.trim().isEmpty() ? fallback : primary.trim();
    }

    public static String failure(String message) {
        ResponseModel response=new ResponseModel();
        response.setCode(ResponseModel.RESPONSE_CODE.FAIL511.getValue());
        response.setIsSucess(Boolean.FALSE);
        response.setMassage(message);
        return ResponseModel.tojson(response);
    }

    public static String validationError(JSONObject result) {
        if (result==null) return UNKNOWN;
        return "OK".equals(result.getString("result")) ? null :
                ("MISMATCH".equals(result.getString("result")) ? MISMATCH : UNKNOWN);
    }

    public static JSONObject check(String url,String ref,String pom) {
        return check(url,ref,pom,null,false,true,false);
    }

    public static JSONObject check(String url,String ref,String pom,Long appId) {
        return check(url,ref,pom,appId,false,true,true);
    }

    static JSONObject deploymentCheck(String url, String ref, String pom, Long appId) {
        return registeredDeployment(url,ref,pom,appId,"--register-simulation");
    }

    static JSONObject testDeploymentCheck(String url, String ref, String pom, Long appId) {
        return registeredDeployment(url,ref,pom,appId,"--register-test-deployment");
    }

    private static JSONObject registeredDeployment(String url,String ref,String pom,Long appId,String mode) {
        JSONObject spec=registrationSpec(url,ref,pom,appId);
        if (spec==null) return null;
        JSONObject result=runValidator(spec,mode);
        String status=result==null ? "" : result.getString("result");
        String error=registrationProblem(status);
        if (error!=null) throw new IllegalArgumentException(error);
        return result;
    }

    static String registerTestArtifact(OpsAppInstanceConfig instance,Long appId) {
        JSONObject spec=registrationSpec(instance.getVersionControlUrl(),instance.getVersionControlName(),instance.getRootPom(),appId);
        if (spec==null) return "无法确认 JDK 21 测试实例的仓库或分支";
        JSONObject result=runValidator(spec,"--register-test");
        String status=result==null ? "UNCONFIRMED" : result.getString("result");
        if ("REGISTERED".equals(status) || "ALREADY_REGISTERED".equals(status)) return null;
        String error=registrationProblem(status);
        if (error!=null) return error;
        if ("PACKAGING_MISMATCH".equals(status) || "MISMATCH".equals(status)) return "所选分支已变更，请重新校验 JDK 21 和 JAR 包型";
        return "Jenkins 制品登记未完成，请重试保存";
    }

    private static String registrationProblem(String status) {
        if ("REGISTRATION_CONFLICT".equals(status)) return "该仓库的 Jenkins 制品登记存在冲突，请核对分支和制品路径";
        if ("ARTIFACT_UNCONFIRMED".equals(status)) return "无法从所选分支的 POM 确认唯一的 Jenkins 可执行 JAR";
        return null;
    }

    private static JSONObject registrationSpec(String url,String ref,String pom,Long appId) {
        JSONObject spec=sourceSpec(url,ref,pom,appId);
        if (spec==null) return null;
        OpsAppEntity app=findApp(appId);
        if (app==null) return null;
        spec.put("appName",app.getAppName());
        return spec;
    }

    private static JSONObject check(String url,String ref,String pom,Long appId,boolean requireJar,boolean jdk21,boolean test) {
        JSONObject spec=sourceSpec(url,ref,pom,appId);
        if (spec==null) return null;
        if (requireJar) spec.put("requireJar",true);
        if (!jdk21) spec.put("checkJdk21",false);
        if (test) spec.put("testCatalog",true);
        return runValidator(spec,null);
    }

    private static JSONObject sourceSpec(String url,String ref,String pom,Long appId) {
        if (!enabled() || url==null || !url.matches("(https://codeup\\.aliyun\\.com/|ssh://git@codeup\\.aliyun\\.com(:22)?/|git@codeup\\.aliyun\\.com:)[A-Za-z0-9_.-]+(/[A-Za-z0-9_.-]+){1,16}\\.git")
                || url.length()>512 || (ref!=null && ref.length()>220) || (pom!=null && pom.length()>340)) return null;
        JSONObject spec=new JSONObject();
        spec.put("url",url);
        spec.put("ref",value(ref,"HEAD"));
        spec.put("pom",value(pom,"pom.xml"));
        if (appId!=null) spec.put("appId",appId);
        return spec;
    }

    private static JSONObject runValidator(JSONObject spec,String registration) {
        String argument=DatatypeConverter.printBase64Binary(spec.toJSONString().getBytes(UTF8))
                .replace('+','-').replace('/','_');
        try {
            ScriptRequest data=new ScriptRequest();
            data.setTgt(HOST);
            String validator="/usr/bin/python3 -I /etc/jenkins/theone-validate-pom.py ";
            data.setCmd(registration==null ? "/sbin/runuser -u jenkins -- "+validator+argument : validator+registration+" "+argument);
            RequestBody<ScriptRequest> request=new RequestBody<ScriptRequest>();
            request.setData(data);
            ResponseBody<Map<String,ScriptResult>> response=SpringUtil.getBean(IApiSaltService.class).executeCommand(request);
            if (response==null || response.getData()==null) return null;
            ScriptResult result=response.getData().get(HOST);
            if (result==null || result.getExitStatus()!=0 || result.getResultMsg()==null) return null;
            for (String line:result.getResultMsg().split("\\r?\\n")) {
                if (line.startsWith(PREFIX)) return JSON.parseObject(line.substring(PREFIX.length()));
            }
        } catch (RuntimeException ignored) { }
        return null;
    }
}
