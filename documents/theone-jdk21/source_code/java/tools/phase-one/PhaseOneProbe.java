import com.lvmama.ops.deploy.extra.Jdk21PhaseOne;
import com.lvmama.plugin.dubboflow.property.JdkVersionType;

public final class PhaseOneProbe {
    public static void main(String[] args) {
        if (!"JDK21".equals(Jdk21PhaseOne.checkApplication(1916L, "app-api-jdk21-lab", "app", "JDK21", false)))
            throw new AssertionError("pilot app update");
        if (!"JDK21".equals(Jdk21PhaseOne.checkInstance(1916L, 1916L, "app", "JDK21")))
            throw new AssertionError("pilot TEST instance update");
        if (!"JDK18".equals(Jdk21PhaseOne.checkInstance(1433L, 1433L, "app", "JDK18")))
            throw new AssertionError("legacy TEST instance");
        if (JdkVersionType.getJdkVersionTypeByName("JDK21") != JdkVersionType.JDK21
                || JdkVersionType.JDK18.getCode() != 2) throw new AssertionError("enum compatibility");
        try {
            Jdk21PhaseOne.checkApplication(1433L, "app-api", "app", "JDK21", false);
            throw new AssertionError("legacy app accepted JDK21");
        } catch (Jdk21PhaseOne.InvalidScope expected) {}
        try {
            Jdk21PhaseOne.checkInstance(1433L, 1916L, "app", "JDK21");
            throw new AssertionError("nonpilot instance accepted pilot appId");
        } catch (Jdk21PhaseOne.InvalidScope expected) {}
        try {
            Jdk21PhaseOne.closeDeployment(1916L);
            throw new AssertionError("pilot deploy was not rejected");
        } catch (Jdk21PhaseOne.DeploymentClosed expected) {}
        Jdk21PhaseOne.closeDeployment(1433L);
        System.out.println("Phase-one guard checks passed");
    }
}
