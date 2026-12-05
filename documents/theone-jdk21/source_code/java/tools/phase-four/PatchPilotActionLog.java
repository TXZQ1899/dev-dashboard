import javassist.ClassPool;
import javassist.CtClass;
import javassist.CtMethod;
import javassist.ByteArrayClassPath;

import java.nio.file.Files;
import java.nio.file.Paths;

public final class PatchPilotActionLog {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            throw new IllegalArgumentException("Expected output, baseline class, and exact pilot resource IDs");
        }
        StringBuilder resources = new StringBuilder();
        for (int i = 2; i < args.length; i++) {
            if (!args[i].matches("[1-9][0-9]*")) throw new IllegalArgumentException("Invalid pilot resource ID");
            if (resources.length() > 0) resources.append(" || ");
            resources.append("$2.longValue() == ").append(args[i]).append("L");
        }
        String name = "com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender";
        ClassPool pool = ClassPool.getDefault();
        pool.insertClassPath(new ByteArrayClassPath(name, Files.readAllBytes(Paths.get(args[1]))));
        CtClass type = pool.get(name);
        CtClass number = pool.get("java.lang.Long");
        CtMethod method = type.getDeclaredMethod("getLogFilePath", new CtClass[]{number, number, number});
        method.insertBefore("{ if ($2 != null && (" + resources + ")) {"
                + "return \"/opt/devops-jdk21-lab/phase-four/build-logs/\""
                + " + $1.toString() + \"/\" + $2.toString() + \"/\" + $3.toString(); } }");
        type.writeFile(args[0]);
        type.detach();
    }
}
