package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.jdk21.Jdk21Const;
import com.lvmama.ops.jdk21.Jdk21Support;
import com.lvmama.plugin.dubboflow.entity.AppType;

/**
 * JDK21 应用使用专属资源类型（参数模板），其余类型沿用原生规则。
 * 不覆盖任何业务逻辑，仅决定 to_resource_type。
 */
public class Jdk21DeployJarApp extends DeployJarApp {

    public Jdk21DeployJarApp(OpsAppDeployEntity deploy) {
        super(deploy);
    }

    @Override
    public Long getResourceActionIdByEnvAndAppType(EnvTypes env, AppType appType) {
        if (AppType.App.name().equalsIgnoreCase(appType == null ? "" : appType.name())
                && Jdk21Support.isJdk21Deploy(this.deploy)) {
            String code = Jdk21Const.TYPE_TEST;
            if (env != null && EnvTypes.SIMULATION.name().equalsIgnoreCase(env.name())) {
                code = Jdk21Const.TYPE_SIMULATION;
            } else if (env != null && EnvTypes.PRODUCT.name().equalsIgnoreCase(env.name())) {
                code = Jdk21Const.TYPE_PRODUCT;
            }
            Long typeId = Jdk21Support.resourceTypeId(code);
            if (typeId != null) {
                return typeId;
            }
        }
        return super.getResourceActionIdByEnvAndAppType(env, appType);
    }
}
