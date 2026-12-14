package com.lvmama.ops.jdk21;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import java.util.Map;

/**
 * 部署前置版本一致性守卫：
 * 1) 实例必须是 JDK21 参数模板；
 * 2) 测试必须已完成参数初始化并有可构建的 Git 来源；
 * 3) 生产不构建，必须已有仿真成功构建；老实例版本不匹配时拒绝部署。
 */
public class Jdk21VersionGuard {

    public void check(Long appId, Long configId, String appEnv) {
        String env = Jdk21Support.envTypeOf(appEnv);
        OpsAppEntity app = Jdk21Support.app(appId);
        OpsAppInstanceConfig config = Jdk21Support.config(configId);

        if (Jdk21Const.ENV_TEST.equals(env)) {
            if (config == null || !Jdk21Support.isJdk21(config.getJdkVersion())) {
                throw new IllegalStateException("当前实例不是 JDK21 版本，请先在实例配置中切换 JDK21 并保存参数模板");
            }
            if (!new Jdk21ParamTemplateService().isInitialized(configId, env)) {
                throw new IllegalStateException("当前实例尚未完成 JDK21 参数初始化，请先保存实例生成参数后再部署");
            }
            requireBuildSource(config);
        }
        if (Jdk21Const.ENV_SIMULATION.equals(env)) {
            if (app == null || !Jdk21Support.isJdk21(app.getJdkVersion())) {
                throw new IllegalStateException("仿真应用未切换为 JDK21，不能走 JDK21 构建部署");
            }
        }
        if (Jdk21Const.ENV_PRODUCT.equals(env)) {
            if (app == null || !Jdk21Support.isJdk21(app.getJdkVersion())) {
                throw new IllegalStateException("生产应用未切换为 JDK21，不能走 JDK21 生产部署");
            }
            Map<String, Object> built = new Jdk21BuildRecordService()
                    .latestSuccess(app.getId(), Jdk21Const.ENV_SIMULATION);
            if (built == null) {
                throw new IllegalStateException("仿真环境尚未完成 JDK21 构建；生产不构建，请先在仿真环境扩容并完成 JDK21 部署");
            }
        }
    }

    private void requireBuildSource(OpsAppInstanceConfig config) {
        if (Jdk21Support.isEmpty(config.getVersionControlUrl())) {
            throw new IllegalStateException("测试实例缺少 Git 仓库地址，无法提交 JDK21 构建");
        }
        if (Jdk21Support.isEmpty(config.getVersionControlName())) {
            throw new IllegalStateException("测试实例缺少 Git 分支，无法提交 JDK21 构建");
        }
        if (Jdk21Support.isEmpty(config.getRootPom())) {
            throw new IllegalStateException("测试实例缺少 rootPom，无法提交 JDK21 构建");
        }
    }
}
