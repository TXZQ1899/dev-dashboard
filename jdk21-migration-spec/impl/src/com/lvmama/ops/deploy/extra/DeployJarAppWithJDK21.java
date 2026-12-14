package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.jdk21.Jdk21Const;
import com.lvmama.ops.jdk21.Jdk21DeployExecutor;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.vo.ScriptResult;
import java.util.Map;

/**
 * 平台 GROOVY 动作入口（to_resource_action 已登记该类的 executeTest/executeSimulation/executeProduct）。
 * 仅做环境分派，具体编排在 Jdk21DeployExecutor。
 */
public final class DeployJarAppWithJDK21 {

    private DeployJarAppWithJDK21() {
    }

    public static ScriptResult executeTest(Map<String, String> properties, ToVm vm,
                                           SceneResourceActionLogFileAppender log) {
        return new Jdk21DeployExecutor().execute(Jdk21Const.ENV_TEST, properties, vm, log);
    }

    public static ScriptResult executeSimulation(Map<String, String> properties, ToVm vm,
                                                 SceneResourceActionLogFileAppender log) {
        return new Jdk21DeployExecutor().execute(Jdk21Const.ENV_SIMULATION, properties, vm, log);
    }

    public static ScriptResult executeProduct(Map<String, String> properties, ToVm vm,
                                              SceneResourceActionLogFileAppender log) {
        return new Jdk21DeployExecutor().execute(Jdk21Const.ENV_PRODUCT, properties, vm, log);
    }
}
