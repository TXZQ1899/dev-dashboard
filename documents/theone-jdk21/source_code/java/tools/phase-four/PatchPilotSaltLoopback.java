import javassist.ClassPool;
import javassist.CtClass;

public final class PatchPilotSaltLoopback {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected an output directory");
        CtClass type = ClassPool.getDefault().get("com.alibaba.dubbo.remoting.transport.AbstractClient");
        type.getDeclaredMethod("getConnectAddress").insertBefore(
                "{ com.alibaba.dubbo.common.URL url = this.getUrl();"
                + " if (\"/opt/devops-jdk21-lab/theone\".equals(System.getProperty(\"catalina.base\"))"
                + " && url.getPort() == 28082 && \"127.0.0.1\".equals(url.getHost())"
                + " && \"com.lvmama.prism.common.devops.service.IApiSaltService\".equals(url.getPath())) {"
                + " return new java.net.InetSocketAddress(\"127.0.0.1\", 28082); } }");
        type.writeFile(args[0]);
        type.detach();
    }
}
