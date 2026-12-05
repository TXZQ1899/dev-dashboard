import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchJdk21TestDeployment {
    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass facade = pool.get("com.lvmama.ops.deploy.extra.OpsAppDeployFacade");
        CtMethod deployTest = facade.getDeclaredMethod("deployTest", new CtClass[] {
                pool.get("java.lang.String"), pool.get("java.lang.Long")
        });
        if (!calls(deployTest, "submit")) {
            deployTest.insertBefore("{ com.lvmama.prism.common.entity.http.ResponseObject jdk21Response = "
                    + "com.lvmama.ops.deploy.extra.Jdk21TestDeployment.submit($1,$2);"
                    + " if (jdk21Response != null) return jdk21Response; }");
        }
        facade.writeFile(args[0]);

        CtClass appender = pool.get("com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender");
        CtClass id = pool.get("java.lang.Long");
        CtMethod path = appender.getDeclaredMethod("getLogFilePath", new CtClass[] {id, id, id});
        if (!calls(path, "actionLogPath")) {
            path.insertBefore("{ String jdk21Log = com.lvmama.ops.deploy.extra.Jdk21TestDeployment.actionLogPath($1,$2,$3);"
                    + " if (jdk21Log != null) return jdk21Log; }");
        }
        appender.writeFile(args[0]);

        CtClass controller = pool.get("com.lvmama.ops.app.controller.OpsApplicationController");
        CtMethod list = controller.getDeclaredMethod("listApp", new CtClass[] {id, pool.get("java.lang.String"),
                pool.get("org.springframework.ui.Model")});
        if (!calls(list, "enrich", "com.lvmama.ops.deploy.extra.Jdk21EnvironmentStatus")) {
            list.insertAfter("{ $_ = com.lvmama.ops.deploy.extra.Jdk21EnvironmentStatus.enrich($_,$1,$2); }");
        }
        controller.writeFile(args[0]);

        CtClass deployController = pool.get("com.lvmama.ops.deploy.controller.OpsAppDeployController");
        patchLifecycle(deployController, "startBySimple", true);
        patchLifecycle(deployController, "stopAppBySimple", false);
        patchRetry(deployController, new CtClass[] {id, id, id, id}, false);
        patchRetry(deployController, new CtClass[] {id, id, id}, true);
        deployController.writeFile(args[0]);

        CtClass shrinkage = pool.get("com.lvmama.ops.app.service.OpsApplicationShrinkageService");
        CtClass text = pool.get("java.lang.String");
        patchShrinkage(shrinkage.getDeclaredMethod("delInstanceConfig", new CtClass[] {text}), "deleteConfig");
        patchShrinkage(shrinkage.getDeclaredMethod("shrinkage", new CtClass[] {text, CtClass.booleanType}), "guardShrinkage");
        shrinkage.writeFile(args[0]);
    }

    private static void patchShrinkage(CtMethod method, String handler) throws Exception {
        if (!calls(method, handler)) {
            method.insertBefore("{ com.lvmama.prism.common.entity.http.ResponseObject jdk21 = "
                    + "com.lvmama.ops.deploy.extra.Jdk21TestDeployment." + handler + "($1);"
                    + " if (jdk21 != null) return jdk21; }");
        }
    }

    private static void patchRetry(CtClass controller, CtClass[] parameters, boolean single) throws Exception {
        CtMethod method = controller.getDeclaredMethod("trigger", parameters);
        if (!calls(method, "retry")) {
            String arguments = single ? "null,$3,$1,$2,true" : "$1,$2,$3,$4,false";
            method.insertBefore("{ String jdk21 = com.lvmama.ops.deploy.extra.Jdk21TestDeployment.retry("
                    + arguments + "); if (jdk21 != null) return jdk21; }");
        }
    }

    private static void patchLifecycle(CtClass controller, String name, boolean restart) throws Exception {
        ClassPool pool = controller.getClassPool();
        CtMethod method = controller.getDeclaredMethod(name, new CtClass[] {pool.get("java.lang.Long"),
                pool.get("org.springframework.ui.Model")});
        if (!calls(method, "submitLifecycle")) {
            method.insertBefore("{ String jdk21 = com.lvmama.ops.deploy.extra.Jdk21TestDeployment.submitLifecycle($1,"
                    + restart + "); if (jdk21 != null) return jdk21; }");
        }
    }

    private static boolean calls(CtMethod method, final String name) throws Exception {
        return calls(method, name, "com.lvmama.ops.deploy.extra.Jdk21TestDeployment");
    }

    private static boolean calls(CtMethod method, final String name, final String owner) throws Exception {
        final boolean[] found = {false};
        method.instrument(new ExprEditor() {
            public void edit(MethodCall call) {
                if (name.equals(call.getMethodName()) && owner.equals(call.getClassName())) found[0] = true;
            }
        });
        return found[0];
    }
}
