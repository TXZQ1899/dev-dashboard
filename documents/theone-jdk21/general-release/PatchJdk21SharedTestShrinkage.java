import javassist.CannotCompileException;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchJdk21SharedTestShrinkage {
    private static final String HANDLER = "com.lvmama.ops.deploy.extra.Jdk21SharedTestShrinkage";
    private static final String EXECUTOR = "com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor";
    private static final String DEPLOYS = "com.lvmama.ops.deploy.service.OpsAppDeployService";
    private static final String CONFIGS = "com.lvmama.ops.instance.service.OpsAppInstanceConfigService";

    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass service = pool.get("com.lvmama.ops.app.service.OpsApplicationShrinkageService");
        CtMethod shrinkage = service.getDeclaredMethod("shrinkage", new CtClass[] {
                pool.get("java.lang.String"), CtClass.booleanType
        });
        edit(shrinkage, EXECUTOR, "execStr", "validate",
                "{ " + HANDLER + ".validate($0.getDeploy()); $_ = $proceed($$); }");
        edit(shrinkage, DEPLOYS, "update", "record", "{ if (" + HANDLER + ".record((com.lvmama.ops.deploy.entity.OpsAppDeployEntity)$1))"
                + " $_ = $1; else $_ = $proceed($$); }");
        service.writeFile(args[0]);

        CtClass facade = pool.get("com.lvmama.ops.deploy.extra.OpsAppDeployFacade");
        CtMethod list = facade.getDeclaredMethod("convertAppDeployToFrontInfo", new CtClass[] {
                pool.get("java.lang.String"), pool.get("com.lvmama.ops.app.entity.OpsAppEntity"),
                pool.get("java.util.List"), pool.get("java.lang.Boolean")
        });
        edit(list, CONFIGS, "findOne", "findConfigForCard", "{ $_ = " + HANDLER + ".findConfigForCard($0, $1); }");
        facade.writeFile(args[0]);
    }

    private static void edit(CtMethod method, final String owner, final String name,
                             final String hook, final String replacement) throws Exception {
        final int[] existing = {0};
        method.instrument(new ExprEditor() {
            public void edit(MethodCall call) {
                if (HANDLER.equals(call.getClassName()) && hook.equals(call.getMethodName())) existing[0]++;
            }
        });
        if (existing[0] == 1) return;
        if (existing[0] != 0) throw new IllegalStateException("Repeated " + hook + " hook");
        final int[] count = {0};
        method.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws CannotCompileException {
                if (owner.equals(call.getClassName()) && name.equals(call.getMethodName())) {
                    count[0]++;
                    call.replace(replacement);
                }
            }
        });
        if (count[0] != 1) throw new IllegalStateException("Unexpected " + method.getName() + " calls to " + name);
    }
}
