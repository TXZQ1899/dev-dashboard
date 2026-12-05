package theone.phoenixorder.test;

import java.util.Arrays;

import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/** Keeps the verified executable JAR isolated from shared TEST service discovery. */
public final class DisableWarRegistration
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final String WAR_CONFIGURATION = "com.foliday.phoenix.order.config.NacosWarDeployConfig";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Environment env = context.getEnvironment();
        if (!Arrays.equals(new String[]{"test"}, env.getActiveProfiles())
                || !"phoenix-order".equals(env.getProperty("spring.application.name"))
                || !"127.0.0.1".equals(env.getProperty("server.address"))
                || !"false".equals(env.getProperty("spring.cloud.nacos.discovery.enabled"))
                || !"false".equals(env.getProperty("spring.cloud.service-registry.auto-registration.enabled"))) {
            throw new IllegalStateException("The WAR compatibility initializer is restricted to phoenix-order loopback TEST");
        }
        context.addBeanFactoryPostProcessor(factory -> {
            if (!(factory instanceof BeanDefinitionRegistry registry)) {
                throw new IllegalStateException("Cannot enforce test discovery isolation");
            }
            String config = null;
            for (String name : registry.getBeanDefinitionNames()) {
                if (WAR_CONFIGURATION.equals(registry.getBeanDefinition(name).getBeanClassName())) {
                    if (config != null) {
                        throw new IllegalStateException("Found more than one WAR registration configuration");
                    }
                    config = name;
                }
            }
            if (config == null) {
                throw new IllegalStateException("Expected phoenix-order WAR registration configuration was not found");
            }
            registry.removeBeanDefinition(config);
            System.out.println("TheOne phoenix-order TEST WAR discovery registration disabled");
        });
    }
}
