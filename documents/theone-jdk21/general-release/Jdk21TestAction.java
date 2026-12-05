package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSONObject;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.vo.ScriptResult;

import java.util.Map;

/** Compatibility entry point for existing resource scripts and retries. */
public final class Jdk21TestAction {
    private Jdk21TestAction() {}

    public static ScriptResult execute(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        return DeployJarAppWithJDK21.executeTest(props, vm, log);
    }

    public static ScriptResult executeSimulation(Map<String, String> props, ToVm vm, SceneResourceActionLogFileAppender log) {
        return DeployJarAppWithJDK21.executeSimulation(props, vm, log);
    }

    static void requireArtifactMapping(JSONObject source) {
        DeployJarAppWithJDK21.requireArtifactMapping(source);
    }
}
