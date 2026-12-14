package com.lvmama.ops.deploy.factory;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.DeployCommBuild;
import com.lvmama.ops.deploy.extra.DeployH5;
import com.lvmama.ops.deploy.extra.DeployJarApp;
import com.lvmama.ops.deploy.extra.DeployLibApp;
import com.lvmama.ops.deploy.extra.DeployMiddle;
import com.lvmama.ops.deploy.extra.DeployNoteJs;
import com.lvmama.ops.deploy.extra.DeployWarApp;
import com.lvmama.ops.deploy.extra.Jdk21DeployJarApp;
import com.lvmama.ops.jdk21.Jdk21Support;
import com.lvmama.plugin.dubboflow.entity.AppType;

/**
 * 原生部署执行器工厂：仅把 JDK21 的 App 类型路由到 Jdk21DeployJarApp，其余保持原逻辑。
 */
public class AbstractOpsManageAppServiceFactory {

    public static AbstractOpsManageAppExecutor getAbstractManageAppService(OpsAppDeployEntity deploy) {
        String deployType = deploy.getDeployType();
        if (AppType.App.name().equalsIgnoreCase(deployType)) {
            return Jdk21Support.isJdk21Deploy(deploy) ? new Jdk21DeployJarApp(deploy) : new DeployJarApp(deploy);
        }
        if (AppType.Lib.name().equalsIgnoreCase(deployType)) {
            return new DeployLibApp(deploy);
        }
        if (AppType.War.name().equalsIgnoreCase(deployType) || AppType.War8.name().equalsIgnoreCase(deployType)) {
            return new DeployWarApp(deploy);
        }
        if (AppType.node.name().equalsIgnoreCase(deployType)
                || AppType.node_backend.name().equalsIgnoreCase(deployType)) {
            return new DeployNoteJs(deploy);
        }
        if (AppType.H5.name().equalsIgnoreCase(deployType)) {
            return new DeployH5(deploy);
        }
        if (AppType.go.name().equalsIgnoreCase(deployType)) {
            return new DeployCommBuild(deploy);
        }
        return new DeployMiddle(deploy);
    }
}
