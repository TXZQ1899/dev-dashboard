import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.CannotCompileException;
import javassist.expr.ExprEditor;
import javassist.expr.MethodCall;

public final class PatchGeneralJdk21 {
    private static final String APP = "com.lvmama.ops.app.entity.OpsAppEntity";
    private static final String CONFIG = "com.lvmama.ops.instance.entity.OpsAppInstanceConfig";
    private static final String GATE = "com.lvmama.ops.deploy.extra.GeneralJdk21";
    private static final String MODEL = "org.springframework.ui.Model";
    private static final String TEST_SAVE_PERMISSION = "if(this.permissionList!=null) {"
            + " try { this.permissionList.assertHasUpdatePermission(); }"
            + " catch(org.apache.shiro.authz.AuthorizationException denied) { return "
            + GATE + ".failure(\"无测试实例编辑权限\"); } }";

    private static CtMethod method(CtClass owner, String name, String... types) throws Exception {
        ClassPool pool = owner.getClassPool();
        CtClass[] arguments = new CtClass[types.length];
        for (int i = 0; i < types.length; i++) arguments[i] = pool.get(types[i]);
        return owner.getDeclaredMethod(name, arguments);
    }

    private static void validate(CtMethod entry, String guard, String validation) throws Exception {
        entry.insertBefore("{ if (" + GATE + ".enabled() && " + GATE + ".selected($2.getJdkVersion())) {"
                + guard + " String error=" + validation + ";"
                + " if(error!=null) return " + GATE + ".failure(error); } }");
    }

    public static void main(String[] args) throws Exception {
        ClassPool pool = ClassPool.getDefault();
        CtClass app = pool.get("com.lvmama.ops.app.controller.OpsApplicationController");
        CtClass instance = pool.get("com.lvmama.ops.instance.controller.OpsAppInstanceConfigController");
        String binding = "org.springframework.validation.BindingResult";
        String redirect = "org.springframework.web.servlet.mvc.support.RedirectAttributes";
        String request = "javax.servlet.http.HttpServletRequest";

        validate(method(app,"create",MODEL,APP,binding,redirect,request),
                "if(this.permissionList!=null) this.permissionList.assertHasCreatePermission();",
                GATE + ".applicationError($2,null)");
        validate(method(app,"update",MODEL,APP),
                APP + " stored=" + GATE + ".findApp($2.getId());"
                + " if (stored==null || !" + GATE + ".allowed($2.getId(),true))"
                + " return " + GATE + ".failure(\"无应用保存权限\");",
                GATE + ".applicationError($2,stored)");

        validate(method(instance,"create",MODEL,CONFIG,binding,redirect,request),TEST_SAVE_PERMISSION,
                GATE + ".instanceError($2,null)");
        CtMethod instanceUpdate=method(instance,"update",MODEL,CONFIG);
        final int[] configurationUpdates={0};
        instanceUpdate.instrument(new ExprEditor() {
            public void edit(MethodCall call) throws CannotCompileException {
                if ("updateConfigurationProp".equals(call.getMethodName())) {
                    configurationUpdates[0]++;
                    call.replace("{ if (!"+GATE+".retainWarDeployment($1)) { $proceed($$); } }");
                }
            }
        });
        if (configurationUpdates[0]!=1) throw new IllegalStateException("Unexpected TEST deployment property update calls");
        instanceUpdate.insertBefore("{ if ("+GATE+".enabled() && ("+GATE+".selected($2.getJdkVersion())"
                + " || \"app\".equalsIgnoreCase($2.getAppType()))) {"
                + CONFIG + " stored=" + GATE + ".findConfig($2.getId());"
                + " if(stored==null) return " + GATE + ".failure(\"测试实例不存在\");"
                + " if ("+GATE+".requiresInstanceValidation($2,stored)) { "+TEST_SAVE_PERMISSION
                + " String error="+GATE+".instanceError($2,stored);"
                + " if(error!=null) return " + GATE + ".failure(error); } } }");

        app.writeFile(args[0]);
        instance.writeFile(args[0]);
    }
}
