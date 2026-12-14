package com.lvmama.ops.jdk21;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import java.util.Date;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 应用/实例保存钩子：
 * - 应用 JDK 切换为 JDK21：既有实例原地迁移参数；
 * - 实例保存/扩容：按 JDK21 模板初始化参数，新增 IP 自动补参数行（不触发部署）。
 * 钩子只做委托，失败不阻断原生保存。
 */
public final class Jdk21Lifecycle {

    private static final Logger log = LoggerFactory.getLogger(Jdk21Lifecycle.class);

    private Jdk21Lifecycle() {
    }

    public static void onApplicationSaved(Long appId, String jdkVersion) {
        if (appId == null || !Jdk21Support.isJdk21(jdkVersion)) {
            return;
        }
        try {
            OpsAppEntity app = Jdk21Support.app(appId);
            if (app == null || !isJarApplication(app)) {
                return;
            }
            List<OpsAppInstanceConfig> configs = Jdk21Support.configsOfApp(appId);
            Jdk21ParamTemplateService template = new Jdk21ParamTemplateService();
            for (OpsAppInstanceConfig config : configs) {
                if (!Jdk21Support.isJdk21(config.getJdkVersion())) {
                    config.setJdkVersion(Jdk21Const.JDK21);
                    com.lvmama.ops.utils.SpringUtil.getBean(
                            com.lvmama.ops.instance.service.OpsAppInstanceConfigService.class).update(config);
                    log.info("JDK21 实例参数原地迁移 configId=" + config.getId() + " appId=" + appId);
                }
                template.ensureForConfig(config.getId());
            }
        } catch (Exception e) {
            log.error("JDK21 应用保存钩子执行失败 appId=" + appId, e);
        }
    }

    public static void onInstanceConfigSaved(Long configId) {
        if (configId == null) {
            return;
        }
        try {
            OpsAppInstanceConfig config = Jdk21Support.config(configId);
            if (config == null || !Jdk21Support.isJdk21(config.getJdkVersion())) {
                return;
            }
            OpsAppEntity app = Jdk21Support.app(config.getAppId());
            if (app == null || !isJarApplication(app)) {
                return;
            }
            new Jdk21ParamTemplateService().ensureForConfig(configId);
            log.info("JDK21 实例参数已初始化 configId=" + configId);
        } catch (Exception e) {
            log.error("JDK21 实例保存钩子执行失败 configId=" + configId, e);
        }
    }

    private static boolean isJarApplication(OpsAppEntity app) {
        String type = app.getAppType();
        return type == null || "App".equalsIgnoreCase(type)
                || "app".equalsIgnoreCase(type);
    }
}
