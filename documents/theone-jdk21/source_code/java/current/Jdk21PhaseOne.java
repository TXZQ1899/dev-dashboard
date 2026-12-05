package com.lvmama.ops.deploy.extra;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

public final class Jdk21PhaseOne {
    public static final String APP_NAME = "app-api-jdk21-lab";
    private static final String APP_ID = System.getProperty("theone.jdk21.phase1.appId", "");
    private Jdk21PhaseOne() {}

    public static boolean pilot(Object id) {
        return id != null && !APP_ID.isEmpty() && APP_ID.equals(id.toString());
    }

    private static boolean jdk21(String value) {
        return value != null
            && ("JDK21".equalsIgnoreCase(value.trim()) || "21".equals(value.trim()));
    }

    public static String checkApplication(Object id, String name, String type, String version, boolean create) {
        boolean eligible = create ? !APP_ID.isEmpty() && APP_NAME.equals(name) : pilot(id);
        if (!eligible && jdk21(version) && !"app".equalsIgnoreCase(type)) throw new InvalidScope();
        if (eligible && (!APP_NAME.equals(name) || !"app".equalsIgnoreCase(type))) throw new InvalidScope();
        return jdk21(version) ? "JDK21" : version;
    }

    public static String checkInstance(Object owner, Object submittedOwner, String type, String version) {
        if (!pilot(owner) && !pilot(submittedOwner)) {
            if (!jdk21(version)) return version;
            if (owner==null || (submittedOwner!=null && !owner.toString().equals(submittedOwner.toString()))
                    || !"app".equalsIgnoreCase(type)) throw new InvalidScope();
            return "JDK21";
        }
        if (!pilot(owner) || (submittedOwner != null && !pilot(submittedOwner))
                || (type != null && !type.isEmpty() && !"app".equalsIgnoreCase(type))) throw new InvalidScope();
        return jdk21(version) ? "JDK21" : version;
    }

    public static void closeDeployment(Object appId) {
        if (pilot(appId)) throw new DeploymentClosed();
    }

    public static String checkInstanceRoute(Object configId,Object owner,Object submittedOwner,String type,String version) {
        if (Jdk21Routing.phoenix(configId,owner) && !jdk21(version)) throw new InvalidScope();
        if (!Jdk21Routing.existingAppPreview(configId,owner) && !Jdk21Routing.phoenix(configId,owner)) return checkInstance(owner,submittedOwner,type,version);
        if ((submittedOwner != null && !owner.toString().equals(submittedOwner.toString()))
                || (type != null && !type.isEmpty() && !"app".equalsIgnoreCase(type))) throw new InvalidScope();
        return jdk21(version) ? "JDK21" : version;
    }

    public static boolean unbound(Object configId,Object owner) {
        return pilot(owner) || Jdk21Routing.existingAppPreview(configId,owner) || Jdk21Routing.phoenix(configId,owner);
    }

    @ResponseStatus(value=HttpStatus.BAD_REQUEST, reason="JDK21 is restricted to the lab JAR application and its TEST configuration")
    public static final class InvalidScope extends IllegalArgumentException {}

    @ResponseStatus(value=HttpStatus.CONFLICT, reason="JDK21 lab deployment is disabled while route is in preview")
    public static final class DeploymentClosed extends IllegalStateException {}
}
