import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchJdk21Simulation {
    private static final String SIM = "com.lvmama.ops.deploy.extra.Jdk21Simulation";
    private static final String ID = "java.lang.Long";
    private static final String MODEL = "org.springframework.ui.Model";

    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass app = pool.get("com.lvmama.ops.app.controller.OpsApplicationController");
        insert(app, "update", "{ String reply=" + SIM
                + ".save($2,this.opsAppDeployFacade); if(reply!=null) return reply; }",
                MODEL, "com.lvmama.ops.app.entity.OpsAppEntity");
        CtMethod list = method(app, "listApp", ID, "java.lang.String", MODEL);
        if (!patched(list)) list.insertAfter("{ $_=" + SIM + ".enrich($_,$1,$2); }");
        app.writeFile(args[0]);

        CtClass deploy = pool.get("com.lvmama.ops.deploy.controller.OpsAppDeployController");
        // This controller method declares deployId before appId.
        insert(deploy, "deploySimulationByDeployId", "{ String reply=" + SIM
                + ".submit($2,$3,$4,this.opsAppDeployFacade); if(reply!=null) return reply; }",
                "com.lvmama.prism.sys.user.entity.User", ID, ID, "java.lang.String");
        insert(deploy, "trigger", "{ String reply=" + SIM + ".retry($1,$2,$3,$4,false,this.opsAppDeployFacade);"
                + " if(reply!=null) return reply; }", ID, ID, ID, ID);
        insert(deploy, "trigger", "{ String reply=" + SIM + ".retry(null,$3,$1,$2,true,this.opsAppDeployFacade);"
                + " if(reply!=null) return reply; }", ID, ID, ID);
        deploy.writeFile(args[0]);

        CtClass facade = pool.get("com.lvmama.ops.deploy.extra.OpsAppDeployFacade");
        insert(facade, "startBySimple", "{ com.lvmama.prism.common.entity.http.ResponseObject result=" + SIM
                + ".lifecycle(this,$1,true); if(result!=null) return result; }", ID);
        insert(facade, "stopBySimple", "{ com.lvmama.prism.common.entity.http.ResponseObject result=" + SIM
                + ".lifecycle(this,$1,false); if(result!=null) return result; }", ID);
        facade.writeFile(args[0]);

        CtClass logs = pool.get("com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender");
        insert(logs, "getLogFilePath", "{ String path=" + SIM + ".actionLogPath($1,$2,$3); if(path!=null) return path; }",
                ID, ID, ID);
        logs.writeFile(args[0]);
    }

    private static CtMethod method(CtClass owner, String name, String... types) throws Exception {
        CtClass[] parameters = new CtClass[types.length];
        for (int i = 0; i < types.length; i++) parameters[i] = owner.getClassPool().get(types[i]);
        return owner.getDeclaredMethod(name, parameters);
    }

    private static void insert(CtClass owner, String name, String source, String... types) throws Exception {
        CtMethod entry = method(owner, name, types);
        if (!patched(entry)) entry.insertBefore(source);
    }

    private static boolean patched(CtMethod method) throws Exception {
        final boolean[] found = {false};
        method.instrument(new ExprEditor() {
            public void edit(MethodCall call) {
                if (SIM.equals(call.getClassName())) found[0] = true;
            }
        });
        return found[0];
    }
}
