import javassist.CannotCompileException;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtConstructor;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchJdk21LegacyWarRouting {
    private static final String EXECUTOR = "com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor";
    private static final String ROUTING = "com.lvmama.ops.deploy.extra.Jdk21Routing";
    private static final String DEPLOY = "com.lvmama.ops.deploy.entity.OpsAppDeployEntity";
    private static final String BOUND_RESOURCE = "existingWarTestResource";

    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass executor = pool.get(EXECUTOR);
        CtConstructor constructor = executor.getDeclaredConstructor(new CtClass[] {pool.get(DEPLOY)});
        final int[] calls = {0, 0};
        constructor.instrument(new ExprEditor() {
            public void edit(MethodCall call) {
                if (EXECUTOR.equals(call.getClassName())
                        && "getResourceActionIdByEnvAndAppType".equals(call.getMethodName())) calls[0]++;
                if (ROUTING.equals(call.getClassName()) && BOUND_RESOURCE.equals(call.getMethodName())) calls[1]++;
            }
        });
        if (calls[0] != 1 || calls[1] > 1) throw new IllegalStateException("Unexpected executor routing calls");
        if (calls[1] == 0) {
            constructor.instrument(new ExprEditor() {
                public void edit(MethodCall call) throws CannotCompileException {
                    if (EXECUTOR.equals(call.getClassName())
                            && "getResourceActionIdByEnvAndAppType".equals(call.getMethodName())) {
                        call.replace("{ java.lang.Long boundType = " + ROUTING + "." + BOUND_RESOURCE
                                + "(this.deploy, this.config, this.sceneResourceService);"
                                + " if (boundType != null) $_ = boundType; else $_ = $proceed($$); }");
                    }
                }
            });
        }
        executor.writeFile(args[0]);
    }
}
