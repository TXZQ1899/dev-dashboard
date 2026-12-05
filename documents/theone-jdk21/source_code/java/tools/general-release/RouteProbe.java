package com.lvmama.ops.deploy.extra;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import java.util.Arrays;
import java.util.LinkedHashSet;
public final class RouteProbe {
    public static void main(String[] args) {
        OpsAppInstanceConfig config = new OpsAppInstanceConfig();
        config.setAppType("app");
        config.setJdkVersion("JDK21");
        config.setVmIds("2969,");
        config.setIps("10.58.140.55,");
        assert Jdk21TestDeployment.isJar21(config);
        assert Jdk21TestDeployment.savedTargets(config.getIps()).equals(new LinkedHashSet<String>(Arrays.asList("10.58.140.55")));
        config.setIps("10.58.140.56, 10.58.140.57,10.58.140.56,");
        assert Jdk21TestDeployment.savedTargets(config.getIps()).equals(new LinkedHashSet<String>(Arrays.asList("10.58.140.56","10.58.140.57")));
        for (String bad : new String[] {null,"","10.58.140.256","10.58.140.55;id","10.058.140.55","10.58.140.55,,10.58.140.56"}) {
            try {
                Jdk21TestDeployment.savedTargets(bad);
                throw new AssertionError("accepted invalid target");
            } catch (IllegalArgumentException expected) {}
        }
        config.setAppType("war8");
        assert !Jdk21TestDeployment.isJar21(config);
        config.setAppType("app");
        config.setJdkVersion("JDK18");
        assert !Jdk21TestDeployment.isJar21(config);
        assert Jdk21TestDeployment.submit("", 18473L) == null;
        System.out.println("RouteProbe passed");
    }
}
