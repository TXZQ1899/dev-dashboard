/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.extra.Jdk21Routing;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

public final class Jdk21PhaseOne {
    public static final String APP_NAME = "app-api-jdk21-lab";
    private static final String APP_ID = System.getProperty("theone.jdk21.phase1.appId", "");

    private Jdk21PhaseOne() {
    }

    public static boolean pilot(Object object) {
        return object != null && !APP_ID.isEmpty() && APP_ID.equals(object.toString());
    }

    private static boolean jdk21(String string) {
        return string != null && ("JDK21".equalsIgnoreCase(string.trim()) || "21".equals(string.trim()));
    }

    public static String checkApplication(Object object, String string, String string2, String string3, boolean bl) {
        boolean bl2;
        boolean bl3 = bl ? !APP_ID.isEmpty() && APP_NAME.equals(string) : (bl2 = Jdk21PhaseOne.pilot(object));
        if (!bl2 && Jdk21PhaseOne.jdk21(string3) && !"app".equalsIgnoreCase(string2)) {
            throw new InvalidScope();
        }
        if (!(!bl2 || APP_NAME.equals(string) && "app".equalsIgnoreCase(string2))) {
            throw new InvalidScope();
        }
        return Jdk21PhaseOne.jdk21(string3) ? "JDK21" : string3;
    }

    public static String checkInstance(Object object, Object object2, String string, String string2) {
        if (!Jdk21PhaseOne.pilot(object) && !Jdk21PhaseOne.pilot(object2)) {
            if (!Jdk21PhaseOne.jdk21(string2)) {
                return string2;
            }
            if (object == null || object2 != null && !object.toString().equals(object2.toString()) || !"app".equalsIgnoreCase(string)) {
                throw new InvalidScope();
            }
            return "JDK21";
        }
        if (!Jdk21PhaseOne.pilot(object) || object2 != null && !Jdk21PhaseOne.pilot(object2) || string != null && !string.isEmpty() && !"app".equalsIgnoreCase(string)) {
            throw new InvalidScope();
        }
        return Jdk21PhaseOne.jdk21(string2) ? "JDK21" : string2;
    }

    public static void closeDeployment(Object object) {
        if (Jdk21PhaseOne.pilot(object)) {
            throw new DeploymentClosed();
        }
    }

    public static String checkInstanceRoute(Object object, Object object2, Object object3, String string, String string2) {
        if (Jdk21Routing.phoenix(object, object2) && !Jdk21PhaseOne.jdk21(string2)) {
            throw new InvalidScope();
        }
        if (!Jdk21Routing.existingAppPreview(object, object2) && !Jdk21Routing.phoenix(object, object2)) {
            return Jdk21PhaseOne.checkInstance(object2, object3, string, string2);
        }
        if (object3 != null && !object2.toString().equals(object3.toString()) || string != null && !string.isEmpty() && !"app".equalsIgnoreCase(string)) {
            throw new InvalidScope();
        }
        return Jdk21PhaseOne.jdk21(string2) ? "JDK21" : string2;
    }

    public static boolean unbound(Object object, Object object2) {
        return Jdk21PhaseOne.pilot(object2) || Jdk21Routing.existingAppPreview(object, object2) || Jdk21Routing.phoenix(object, object2);
    }

    @ResponseStatus(value=HttpStatus.CONFLICT, reason="JDK21 lab deployment is disabled while route is in preview")
    public static final class DeploymentClosed
    extends IllegalStateException {
    }

    @ResponseStatus(value=HttpStatus.BAD_REQUEST, reason="JDK21 is restricted to the lab JAR application and its TEST configuration")
    public static final class InvalidScope
    extends IllegalArgumentException {
    }
}
