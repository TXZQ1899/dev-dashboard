import com.lvmama.ops.deploy.extra.DeployJarAppWithJDK21
import com.lvmama.theone.build.entity.ToVm
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender
import com.lvmama.theone.build.vo.ScriptResult

ScriptResult execute(Map<String, String> properties, ToVm vm, SceneResourceActionLogFileAppender log) {
    return DeployJarAppWithJDK21.executeTest(properties, vm, log)
}
