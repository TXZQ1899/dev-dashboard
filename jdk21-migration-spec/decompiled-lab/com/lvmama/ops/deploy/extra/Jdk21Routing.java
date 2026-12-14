/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21PhaseOne;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.service.SceneResourceService;
import java.io.Serializable;

public final class Jdk21Routing {
    public static final String RESOURCE_CODE = "spring-boot-jdk21-test";
    private static final String INSTANCE_ID = System.getProperty("theone.jdk21.phase2.configId", "");
    private static final String RESOURCE_ID = System.getProperty("theone.jdk21.phase2.resourceTypeId", "");
    private static final String PHOENIX_CONFIG = System.getProperty("theone.jdk21.phase3.configId", "");
    private static final String PHOENIX_TYPE = System.getProperty("theone.jdk21.phase3.resourceTypeId", "");
    private static final String JENKINS = System.getProperty("theone.jdk21.phase2.jenkins", "");
    public static final String JOB = "JDK_21_Jar";
    public static final String ARTIFACT = "app-api-exec.jar";

    private Jdk21Routing() {
    }

    public static boolean existingAppPreview(Object object, Object object2) {
        return object != null && object2 != null && !INSTANCE_ID.isEmpty() && INSTANCE_ID.equals(object.toString()) && "1433".equals(object2.toString());
    }

    public static boolean phoenix(Object object, Object object2) {
        return object != null && object2 != null && !PHOENIX_CONFIG.isEmpty() && PHOENIX_CONFIG.equals(object.toString()) && "1532".equals(object2.toString());
    }

    public static String artifact(Object object, Object object2) {
        return Jdk21Routing.phoenix(object, object2) ? "phoenix-order-web-exec.jar" : ARTIFACT;
    }

    public static boolean scoped(Object object, Object object2) {
        return Jdk21Routing.phoenix(object, object2) || Jdk21Routing.existingAppPreview(object, object2) || object != null && "18555".equals(object.toString()) && Jdk21PhaseOne.pilot(object2);
    }

    public static Long existingWarTestResource(OpsAppDeployEntity opsAppDeployEntity, OpsAppInstanceConfig opsAppInstanceConfig, SceneResourceService sceneResourceService) {
        if (!(GeneralJdk21.enabled() && opsAppDeployEntity != null && opsAppInstanceConfig != null && "TEST".equalsIgnoreCase(opsAppDeployEntity.getAppEnv()) && "war8".equalsIgnoreCase(opsAppDeployEntity.getDeployType()) && "app".equalsIgnoreCase(opsAppInstanceConfig.getAppType()) && GeneralJdk21.selected(opsAppInstanceConfig.getJdkVersion()) && opsAppDeployEntity.getSeceneResourceId() != null)) {
            return null;
        }
        Long l = OpsEnums.WAR8_ACTION_ID.getActionIdByEnv((String)"TEST");
        ToSceneResource toSceneResource = (ToSceneResource)sceneResourceService.findOne((Serializable)opsAppDeployEntity.getSeceneResourceId());
        if (!(opsAppDeployEntity.getAppId() != null && opsAppDeployEntity.getAppId().equals(opsAppInstanceConfig.getAppId()) && opsAppDeployEntity.getConfigId() != null && opsAppDeployEntity.getConfigId().equals(opsAppInstanceConfig.getId()) && toSceneResource != null && "Y".equals(toSceneResource.getIsValid()) && opsAppDeployEntity.getSceneId() != null && opsAppDeployEntity.getSceneId().equals(toSceneResource.getSceneId()) && opsAppDeployEntity.getVmId() != null && opsAppDeployEntity.getVmId().equals(toSceneResource.getVmId()) && l != null && l.equals(toSceneResource.getResourceTypeId()))) {
            throw new IllegalStateException("\u65e0\u6cd5\u786e\u8ba4\u65e7 WAR \u6d4b\u8bd5\u90e8\u7f72\u7684\u8d44\u6e90\u7ed1\u5b9a");
        }
        return toSceneResource.getResourceTypeId();
    }

    public static Long resourceType(String string, String string2, Object object, Object object2, String string3) {
        if (Jdk21Routing.phoenix(object2, object)) {
            if (!"TEST".equalsIgnoreCase(string) || !"JDK21".equals(string3) || !"war8".equalsIgnoreCase(string2) && !"app".equalsIgnoreCase(string2) || PHOENIX_TYPE.isEmpty()) {
                throw new IllegalStateException("Invalid phoenix-order TEST JDK21 build profile");
            }
            return Long.valueOf(PHOENIX_TYPE);
        }
        if (!"TEST".equalsIgnoreCase(string) || !"JDK21".equals(string3)) {
            if ("TEST".equalsIgnoreCase(string) && Jdk21Routing.scoped(object2, object) && !"app".equalsIgnoreCase(string2)) {
                throw new IllegalStateException("JDK21 preview requires a JAR application");
            }
            return null;
        }
        if (!"app".equalsIgnoreCase(string2)) {
            throw new IllegalStateException("JDK21 preview requires a JAR application");
        }
        if (Jdk21Routing.scoped(object2, object)) {
            if (JENKINS.isEmpty() || RESOURCE_ID.isEmpty()) {
                throw new IllegalStateException("JDK21 TEST has no scoped Jenkins or resource mapping");
            }
            return Long.valueOf(RESOURCE_ID);
        }
        if (Jdk21Routing.isPilotConfigId(object2)) {
            throw new IllegalStateException("JDK21 TEST has no scoped Jenkins or resource mapping");
        }
        return null;
    }

    private static boolean isPilotConfigId(Object object) {
        if (object == null) {
            return false;
        }
        String string = object.toString();
        return !INSTANCE_ID.isEmpty() && INSTANCE_ID.equals(string) || !PHOENIX_CONFIG.isEmpty() && PHOENIX_CONFIG.equals(string) || "18555".equals(string);
    }

    public static String jenkins() {
        return JENKINS;
    }

    public static void forbidExecution(Object object, Object object2) {
        if (Jdk21Routing.scoped(object, object2) || GeneralJdk21.buildOnly(object, object2)) {
            throw new Jdk21PhaseOne.DeploymentClosed();
        }
        Jdk21PhaseOne.closeDeployment(object2);
    }

    public static String ref(String string) {
        if (string == null || string.trim().isEmpty()) {
            return null;
        }
        return (string = string.trim()).startsWith("refs/") ? string : "refs/heads/" + string;
    }
}
