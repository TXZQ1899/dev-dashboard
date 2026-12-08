import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchJdk21Product {
    private static final String PRODUCT = "com.lvmama.ops.deploy.extra.Jdk21Product";
    private static final String ID = "java.lang.Long";
    private static final String ENV = "com.lvmama.ops.instance.properties.EnvTypes";
    private static final String STRING = "java.lang.String";
    private static final String RESPONSE = "com.lvmama.prism.common.entity.http.ResponseObject";

    public static void main(String[] args) throws Exception {
        ClassPool cp = ClassPool.getDefault();
        CtClass facade = cp.get("com.lvmama.ops.deploy.extra.OpsAppDeployFacade");
        route(facade, "deployProduct", ".route(this,$1,$2,$3,null)", ID, ENV, STRING);
        route(facade, "deployProductByDeployId", ".route(this,$1,$2,$3,$4)",
                ID, ENV, STRING, ID, STRING, ID, STRING);
        route(facade, "deployAllProduct", ".batchGuard($1,$2,$3,$4)", "java.util.List", ENV, STRING, STRING);
        lifecycle(facade, "startBySimple", true);
        lifecycle(facade, "stopBySimple", false);
        initializeScaledNodes(facade);
        facade.writeFile(args[0]);

        CtClass deploy = cp.get("com.lvmama.ops.deploy.controller.OpsAppDeployController");
        insert(deploy, "trigger", "{ String msg=" + PRODUCT
                + ".retry($1,$2,$3,$4,false,this.opsAppDeployFacade); if(msg!=null) return msg; }", ID, ID, ID, ID);
        insert(deploy, "trigger", "{ String msg=" + PRODUCT
                + ".retry(null,$3,$1,$2,true,this.opsAppDeployFacade); if(msg!=null) return msg; }", ID, ID, ID);
        deploy.writeFile(args[0]);

        CtClass app = cp.get("com.lvmama.ops.app.controller.OpsApplicationController");
        CtMethod list = method(app, "listApp", ID, STRING, "org.springframework.ui.Model");
        if (!patched(list)) list.insertAfter("{ $_=" + PRODUCT + ".enrich($_,$1,$2); }");
        app.writeFile(args[0]);

        CtClass properties = cp.get("com.lvmama.theone.build.web.controller.SceneResourcePropController");
        CtMethod listValues = method(properties, "listConfigValue", "org.springframework.ui.Model", ID);
        final String renderer = "com.lvmama.ops.deploy.extra.Jdk21ResourceProperties";
        final boolean[] descriptionsPatched = {false};
        listValues.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws javassist.CannotCompileException {
                if (!renderer.equals(call.getClassName())) return;
                if ("applyManagedParameterView".equals(call.getMethodName())) {
                    descriptionsPatched[0] = true;
                } else if ("applyProductDescriptions".equals(call.getMethodName())) {
                    call.replace("{ " + renderer + ".applyManagedParameterView($$); }");
                    descriptionsPatched[0] = true;
                }
            }
        });
        if (!descriptionsPatched[0]) listValues.insertAfter("{ " + renderer + ".applyManagedParameterView($1,$2); }");
        properties.writeFile(args[0]);

        CtClass logs = cp.get("com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender");
        insert(logs, "getLogFilePath", "{ String path=" + PRODUCT
                + ".actionLogPath($1,$2,$3); if(path!=null) return path; }", ID, ID, ID);
        logs.writeFile(args[0]);
    }

    private static void route(CtClass owner, String name, String call, String... types) throws Exception {
        insert(owner, name, "{ " + RESPONSE + " reply=" + PRODUCT + call + "; if(reply!=null) return reply; }", types);
    }

    static void initializeScaledNodes(CtClass facade) throws Exception {
        String app = "com.lvmama.ops.app.entity.OpsAppEntity";
        for (CtMethod entry : new CtMethod[] {
                method(facade, "deployCreateByVmList", "java.util.List", ID, app, ENV, STRING),
                method(facade, "deployCreateByVmListByImport", "java.util.List", ID, app, ENV)}) {
            if (!patched(entry, "initializeScaledNodes")) {
                entry.insertAfter("{ " + PRODUCT + ".initializeScaledNodes($_,$3,$4); }");
            }
        }
    }

    private static void lifecycle(CtClass facade, String name, boolean restart) throws Exception {
        CtMethod entry = method(facade, name, ID);
        if (patched(entry, "lifecycle")) return;
        entry.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws javassist.CannotCompileException {
                if (PRODUCT.equals(call.getClassName()) && "legacyLifecycle".equals(call.getMethodName())) {
                    call.replace("{ $_ = null; }");
                }
            }
        });
        entry.insertBefore("{ " + RESPONSE + " reply=" + PRODUCT + ".lifecycle(this,$1," + restart
                + "); if(reply!=null) return reply; }");
    }

    private static void insert(CtClass owner, String name, String code, String... types) throws Exception {
        CtMethod entry = method(owner, name, types);
        if (!patched(entry)) entry.insertBefore(code);
    }

    private static CtMethod method(CtClass owner, String name, String... types) throws Exception {
        CtClass[] parameters = new CtClass[types.length];
        for (int i = 0; i < types.length; i++) parameters[i] = owner.getClassPool().get(types[i]);
        return owner.getDeclaredMethod(name, parameters);
    }

    private static boolean patched(CtMethod entry) throws Exception {
        return patched(entry, null);
    }

    private static boolean patched(CtMethod entry, final String method) throws Exception {
        final boolean[] found = {false};
        entry.instrument(new ExprEditor() {
            public void edit(MethodCall call) {
                if (PRODUCT.equals(call.getClassName()) && (method == null || method.equals(call.getMethodName()))) found[0] = true;
            }
        });
        return found[0];
    }
}
