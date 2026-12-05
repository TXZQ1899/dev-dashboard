import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;
import javassist.CannotCompileException;

public final class PatchPhaseTwo {
    private static final String APP = "com.lvmama.ops.app.entity.OpsAppEntity";
    private static final String CONFIG = "com.lvmama.ops.instance.entity.OpsAppInstanceConfig";
    private static final String GATE = "com.lvmama.ops.deploy.extra.Jdk21PhaseOne";
    private static final String ROUTE = "com.lvmama.ops.deploy.extra.Jdk21Routing";
    private static final String DEPLOY = "com.lvmama.ops.deploy.entity.OpsAppDeployEntity";
    private static final String MODEL = "org.springframework.ui.Model";

    private static CtMethod method(CtClass owner, String name, String... types) throws Exception {
        ClassPool pool = owner.getClassPool();
        CtClass[] arguments = new CtClass[types.length];
        for (int i = 0; i < types.length; i++) arguments[i] = pool.get(types[i]);
        return owner.getDeclaredMethod(name, arguments);
    }

    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass app = pool.get("com.lvmama.ops.app.controller.OpsApplicationController");
        CtClass instance = pool.get("com.lvmama.ops.instance.controller.OpsAppInstanceConfigController");
        CtClass deploy = pool.get("com.lvmama.ops.deploy.extra.OpsAppDeployFacade");
        String binding = "org.springframework.validation.BindingResult";
        String redirect = "org.springframework.web.servlet.mvc.support.RedirectAttributes";
        String request = "javax.servlet.http.HttpServletRequest";

        method(app, "create", MODEL, APP, binding, redirect, request).insertBefore(
            "{ $2.setJdkVersion(" + GATE + ".checkApplication(null,$2.getAppName(),$2.getAppType(),$2.getJdkVersion(),true)); }");
        CtMethod appUpdate = method(app, "update", MODEL, APP);
        appUpdate.insertBefore(
            "{ $2.setJdkVersion(" + GATE + ".checkApplication($2.getId(),$2.getAppName(),$2.getAppType(),$2.getJdkVersion(),false)); }");
        final int[] updateCalls = {0};
        appUpdate.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws CannotCompileException {
                if ("updateApplication".equals(call.getMethodName())) {
                    updateCalls[0]++;
                    call.replace("{ if (" + GATE + ".APP_NAME.equals($1)) { $_ = null; } else { $_ = $proceed($$); } }");
                }
            }
        });
        if (updateCalls[0] != 1) throw new IllegalStateException("Unexpected CMDB application update calls");

        method(instance, "create", MODEL, CONFIG, binding, redirect, request).insertBefore(
            "{ $2.setJdkVersion(" + GATE + ".checkInstance($2.getAppId(),$2.getAppId(),$2.getAppType(),$2.getJdkVersion())); }");
        method(instance, "saveVminfo", CONFIG).insertBefore(
            "{ if (" + GATE + ".pilot($1.getAppId())) { $1.setVmIds(\"\"); return; } }");
        CtMethod edit = method(instance, "update", MODEL, CONFIG);
        edit.insertBefore(
            "{ " + CONFIG + " current = (" + CONFIG + ") this.opsAppInstanceConfigService.findOne($2.getId());"
            + " if (current != null) {"
            + " $2.setJdkVersion(" + GATE + ".checkInstanceRoute(current.getId(),current.getAppId(),$2.getAppId(),$2.getAppType(),$2.getJdkVersion()));"
            + " if (" + GATE + ".unbound(current.getId(),current.getAppId())) { $2.setAppId(current.getAppId()); $2.setAppType(current.getAppType()); }"
            + " } else { " + GATE + ".checkInstance(null,$2.getAppId(),$2.getAppType(),$2.getJdkVersion()); } }");
        final int[] writes = {0};
        edit.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws CannotCompileException {
                if ("update".equals(call.getMethodName())
                    && call.getClassName().endsWith(".BaseRestResCRUDController")) {
                    writes[0]++;
                    call.replace("{ " + CONFIG + " candidate = (" + CONFIG + ") $2; if ("
                        + GATE + ".unbound(candidate.getId(),candidate.getAppId())) candidate.setVmIds(\"\"); $_ = $proceed($$); }");
                }
            }
        });
        if (writes[0] != 1) throw new IllegalStateException("Unexpected TEST configuration update calls");

        method(deploy, "deployTest", "java.lang.String", "java.lang.Long").insertBefore(
            "{ if ($2 != null) { " + CONFIG + " selected = (" + CONFIG + ") this.opsAppInstanceConfigService.findOne($2);"
            + " if (selected != null) " + ROUTE + ".forbidExecution(selected.getId(),selected.getAppId()); }"
            + " if ($1 != null && $1.length() > 0) { String[] ids = $1.split(\",\");"
            + " for(int i=0;i<ids.length;i++){ "+DEPLOY+" item = ("+DEPLOY+") this.opsAppDeployService.findOne(Long.valueOf(ids[i]));"
            + " if(item != null) "+ROUTE+".forbidExecution(item.getConfigId(),item.getAppId()); } } }");
        method(deploy,"deploy",DEPLOY,"java.lang.String","boolean","boolean","java.lang.String")
            .insertBefore("{ if($1!=null) "+ROUTE+".forbidExecution($1.getConfigId(),$1.getAppId()); }");
        CtClass executor = pool.get("com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor");
        CtClass jar = pool.get("com.lvmama.ops.deploy.extra.DeployJarApp");
        String route = ROUTE + ".resourceType(this.deploy.getAppEnv(),this.app.getAppType(),this.app.getId(),this.config.getId(),this.config.getJdkVersion())";
        String resolved = ROUTE + ".resourceType($1.name(),this.app.getAppType(),this.app.getId(),this.config.getId(),this.config.getJdkVersion())";
        method(executor,"getResourceActionIdByEnvAndAppType","com.lvmama.ops.instance.properties.EnvTypes","com.lvmama.plugin.dubboflow.entity.AppType")
            .insertBefore("{ if($1!=null && this.app!=null && this.config!=null) { java.lang.Long type="+resolved+"; if(type!=null) return type; } }");
        method(executor,"createSceneResource","java.lang.String").insertBefore(
            "{ if(this.deploy!=null) "+ROUTE+".forbidExecution(this.deploy.getConfigId(),this.deploy.getAppId()); }");
        final String routePresent = "this.app!=null && this.config!=null && "+route+"!=null";
        for (String name : new String[] {"setProp","updateConfig"}) {
            final int[] count = {0,0};
            CtMethod setup = method(jar,name);
            setup.instrument(new ExprEditor() {
                public void edit(MethodCall call) throws CannotCompileException {
                    if ("getDpJobName".equals(call.getMethodName()) && call.getSignature().startsWith("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;")) {
                        count[0]++;
                        call.replace("{ if("+routePresent+") $_="+ROUTE+".JOB; else $_=$proceed($$); }");
                    } else if ("getJdkVersion".equals(call.getMethodName()) && APP.equals(call.getClassName())) {
                        count[1]++;
                        call.replace("{ if("+routePresent+") $_=\"JDK21\"; else $_=$proceed($$); }");
                    }
                }
            });
            if (count[0]!=1 || count[1]!=2) throw new IllegalStateException("Unexpected JAR routing call count: "+name);
            setup.insertBefore("{ if(this.deploy!=null) "+ROUTE+".forbidExecution(this.deploy.getConfigId(),this.deploy.getAppId()); }");
        }
        for (CtMethod entry : deploy.getDeclaredMethods()) {
            if (entry.getName().equals("deploySimulationByDeployId")) {
                entry.insertBefore("{ " + GATE + ".closeDeployment($2); }");
            } else if (entry.getName().equals("deployProduct")) {
                entry.insertBefore("{ " + GATE + ".closeDeployment($1); }");
            }
        }

        for (CtClass owner : new CtClass[] { app, instance, deploy, executor, jar }) {
            owner.writeFile(args[0]);
            System.out.println(owner.getName() + " patched");
        }
    }
}
