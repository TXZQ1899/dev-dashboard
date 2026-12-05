import javassist.CannotCompileException;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchJdk21ResourceProperties {
    private static final String PACKAGE = "com.lvmama.ops.deploy.extra.";
    private static final String PROPS = PACKAGE + "Jdk21ResourceProperties";
    private static final String BASE = "com.lvmama.prism.common.web.controller.BaseRestResCRUDController";

    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass controller = pool.get("com.lvmama.ops.instance.controller.OpsAppInstanceConfigController");
        CtMethod update = controller.getDeclaredMethod("update", new CtClass[] {
                pool.get("org.springframework.ui.Model"), pool.get("com.lvmama.ops.instance.entity.OpsAppInstanceConfig") });
        final int[] calls = {0, 0};
        update.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws CannotCompileException {
                if (PROPS.equals(call.getClassName()) && "prepareTest".equals(call.getMethodName())) calls[1]++;
            }
        });
        if (calls[1] == 1) return;
        if (calls[1] > 1) throw new IllegalStateException("Duplicate JDK 21 TEST property migration hooks");
        update.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws CannotCompileException {
                if (!BASE.equals(call.getClassName()) || !"update".equals(call.getMethodName())) return;
                calls[0]++;
                call.replace("{ if (!" + PROPS + ".testSave((com.lvmama.ops.instance.entity.OpsAppInstanceConfig)$2)) {"
                        + " $_=$proceed($$); } else {"
                        + " com.lvmama.ops.instance.entity.OpsAppInstanceConfig form=(com.lvmama.ops.instance.entity.OpsAppInstanceConfig)$2;"
                        + " synchronized(" + PACKAGE + "Jdk21TestDeployment.class) {"
                        + " org.springframework.transaction.PlatformTransactionManager manager=" + PROPS + ".transactions();"
                        + " org.springframework.transaction.TransactionStatus tx=manager.getTransaction(null);"
                        + " try { java.util.Map previous=" + PROPS + ".lockTestConfig(form);"
                        + " $_=$proceed($$); if (!" + PROPS + ".saved((java.lang.String)$_)) return $_;"
                        + " " + PROPS + ".prepareTest(form,previous);"
                        + " manager.commit(tx); return $_;"
                        + " } catch (java.lang.IllegalArgumentException failure) {"
                        + " return " + PACKAGE + "GeneralJdk21.failure(failure.getMessage());"
                        + " } finally { if (!tx.isCompleted()) manager.rollback(tx); } } } }");
            }
        });
        if (calls[0] != 1) throw new IllegalStateException("Unexpected TEST instance persistence calls");
        controller.writeFile(args[0]);
    }
}
