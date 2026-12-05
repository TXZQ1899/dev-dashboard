import javassist.ClassPool;
import javassist.CtClass;

/** Applies to the TheOne client class that already contains the Salt loopback fix. */
public final class PatchCmdbApplicationLoopback {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected an output directory");
        }

        CtClass client = ClassPool.getDefault().get("com.alibaba.dubbo.remoting.transport.AbstractClient");
        client.getDeclaredMethod("getConnectAddress").insertBefore(
                "{ com.alibaba.dubbo.common.URL url = this.getUrl();"
                + " if (\"/opt/devops-jdk21-lab/theone\".equals(System.getProperty(\"catalina.base\"))"
                + " && url.getPort() == 28082 && \"127.0.0.1\".equals(url.getHost())"
                + " && \"com.lvmama.prism.common.devops.service.ApplicationService\".equals(url.getPath())) {"
                + " return new java.net.InetSocketAddress(\"127.0.0.1\", 28082); } }");
        client.writeFile(args[0]);
        client.detach();
    }
}
