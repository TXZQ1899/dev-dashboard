import com.lvmama.ops.deploy.extra.Jdk21PhaseOne;
import com.lvmama.ops.deploy.extra.Jdk21Routing;

public final class StageTwoProbe {
    public static void main(String[] args) {
        Long app = Long.valueOf(1433);
        Long old = Long.valueOf(18421);
        Long trial = Long.valueOf(18556);
        Long kind = Long.valueOf(166);
        if (!kind.equals(Jdk21Routing.resourceType("TEST","app",app,trial,"JDK21"))) throw new AssertionError("new type");
        if (!kind.equals(Jdk21Routing.resourceType("TEST","app",1916L,18555L,"JDK21"))) throw new AssertionError("phase one route");
        if (Jdk21Routing.resourceType("TEST","app",app,old,"JDK18")!=null) throw new AssertionError("legacy route");
        if (!"JDK21".equals(Jdk21PhaseOne.checkInstanceRoute(trial,app,app,"app","JDK21"))) throw new AssertionError("scoped edit");
        try {
            Jdk21PhaseOne.checkInstanceRoute(old,app,app,"app","JDK21");
            throw new AssertionError("legacy config accepted JDK21");
        } catch (Jdk21PhaseOne.InvalidScope expected) {}
        try {
            Jdk21Routing.resourceType("TEST","app",1916L,trial,"JDK21");
            throw new AssertionError("configuration ownership mismatch routed");
        } catch (IllegalStateException expected) {}
        try {
            Jdk21Routing.forbidExecution(trial,app);
            throw new AssertionError("preview execution permitted");
        } catch (Jdk21PhaseOne.DeploymentClosed expected) {}
        Jdk21Routing.forbidExecution(old,app);
        System.out.println("JDK21 routing, same-app legacy fallback, ownership and execution guards passed");
    }
}
