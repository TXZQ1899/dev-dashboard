package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.service.SceneResourceService;

public final class Jdk21Routing {
    public static final String RESOURCE_CODE = "spring-boot-jdk21-test";
    private static final String INSTANCE_ID = System.getProperty("theone.jdk21.phase2.configId", "");
    private static final String RESOURCE_ID = System.getProperty("theone.jdk21.phase2.resourceTypeId", "");
    private static final String PHOENIX_CONFIG = System.getProperty("theone.jdk21.phase3.configId", "");
    private static final String PHOENIX_TYPE = System.getProperty("theone.jdk21.phase3.resourceTypeId", "");
    private static final String JENKINS = System.getProperty("theone.jdk21.phase2.jenkins", "");
    public static final String JOB = "JDK_21_Jar";
    public static final String ARTIFACT = "app-api-exec.jar";

    private Jdk21Routing() {}

    public static boolean existingAppPreview(Object configId, Object appId) {
        return configId != null && appId != null && !INSTANCE_ID.isEmpty()
            && INSTANCE_ID.equals(configId.toString()) && "1433".equals(appId.toString());
    }

    public static boolean phoenix(Object configId,Object appId) {
        return configId != null && appId != null && !PHOENIX_CONFIG.isEmpty()
            && PHOENIX_CONFIG.equals(configId.toString()) && "1532".equals(appId.toString());
    }

    public static String artifact(Object configId,Object appId) {
        return phoenix(configId,appId) ? "phoenix-order-web-exec.jar" : ARTIFACT;
    }

    public static boolean scoped(Object configId, Object appId) {
        return phoenix(configId,appId) || existingAppPreview(configId, appId)
            || (configId != null && "18555".equals(configId.toString()) && Jdk21PhaseOne.pilot(appId));
    }

    public static Long existingWarTestResource(OpsAppDeployEntity deploy, OpsAppInstanceConfig config,
                                               SceneResourceService resources) {
        if (!GeneralJdk21.enabled() || deploy == null || config == null
                || !"TEST".equalsIgnoreCase(deploy.getAppEnv()) || !"war8".equalsIgnoreCase(deploy.getDeployType())
                || !"app".equalsIgnoreCase(config.getAppType()) || !GeneralJdk21.selected(config.getJdkVersion())
                || deploy.getSeceneResourceId() == null) return null;

        // A saved migration changes the next deployment, not the resource used by the running WAR.
        Long warType = OpsEnums.WAR8_ACTION_ID.getActionIdByEnv("TEST");
        ToSceneResource resource = resources.findOne(deploy.getSeceneResourceId());
        if (deploy.getAppId() == null || !deploy.getAppId().equals(config.getAppId())
                || deploy.getConfigId() == null || !deploy.getConfigId().equals(config.getId())
                || resource == null || !"Y".equals(resource.getIsValid())
                || deploy.getSceneId() == null || !deploy.getSceneId().equals(resource.getSceneId())
                || deploy.getVmId() == null || !deploy.getVmId().equals(resource.getVmId())
                || warType == null || !warType.equals(resource.getResourceTypeId())) {
            throw new IllegalStateException("无法确认旧 WAR 测试部署的资源绑定");
        }
        return resource.getResourceTypeId();
    }

    public static Long resourceType(String env, String appType, Object appId, Object configId, String instanceJdk) {
        if (phoenix(configId,appId)) {
            if (!"TEST".equalsIgnoreCase(env) || !"JDK21".equals(instanceJdk)
                    || !("war8".equalsIgnoreCase(appType) || "app".equalsIgnoreCase(appType))
                    || PHOENIX_TYPE.isEmpty()) throw new IllegalStateException("Invalid phoenix-order TEST JDK21 build profile");
            return Long.valueOf(PHOENIX_TYPE);
        }
        if (!"TEST".equalsIgnoreCase(env) || !"JDK21".equals(instanceJdk)) {
            if ("TEST".equalsIgnoreCase(env) && scoped(configId, appId) && !"app".equalsIgnoreCase(appType)) {
                throw new IllegalStateException("JDK21 preview requires a JAR application");
            }
            return null;
        }
        if (!"app".equalsIgnoreCase(appType)) {
            throw new IllegalStateException("JDK21 preview requires a JAR application");
        }
        if (scoped(configId, appId)) {
            if (JENKINS.isEmpty() || RESOURCE_ID.isEmpty())
                throw new IllegalStateException("JDK21 TEST has no scoped Jenkins or resource mapping");
            return Long.valueOf(RESOURCE_ID);
        }
        // A JDK 21 TEST configuration tied to a known pilot config id but with the wrong
        // owner is a data inconsistency, not a new deployment — fail fast (StageTwoProbe).
        if (isPilotConfigId(configId)) {
            throw new IllegalStateException("JDK21 TEST has no scoped Jenkins or resource mapping");
        }
        // Other JDK 21 TEST configurations keep their original resource type (e.g. springboot).
        // Returning null lets the native flow resolve the action from the deployment's own
        // scene resource, so legacy JDK 21 deployments can be shrunk or redeployed.
        return null;
    }

    private static boolean isPilotConfigId(Object configId) {
        if (configId == null) return false;
        String id = configId.toString();
        return !INSTANCE_ID.isEmpty() && INSTANCE_ID.equals(id)
            || !PHOENIX_CONFIG.isEmpty() && PHOENIX_CONFIG.equals(id)
            || "18555".equals(id);
    }

    public static String jenkins() {
        return JENKINS;
    }

    public static void forbidExecution(Object configId, Object appId) {
        if (scoped(configId, appId) || GeneralJdk21.buildOnly(configId,appId)) throw new Jdk21PhaseOne.DeploymentClosed();
        Jdk21PhaseOne.closeDeployment(appId);
    }

    public static String ref(String ref) {
        if (ref == null || ref.trim().isEmpty()) return null;
        ref = ref.trim();
        return ref.startsWith("refs/") ? ref : "refs/heads/" + ref;
    }
}
