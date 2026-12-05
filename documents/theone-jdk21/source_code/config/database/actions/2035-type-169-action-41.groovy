import com.lvmama.ops.deploy.extra.Jdk21TestAction
import com.lvmama.theone.build.entity.ToVm
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender
import com.lvmama.theone.build.vo.ScriptResult

ScriptResult execute(Map<String, String> properties, ToVm vm, SceneResourceActionLogFileAppender log) {
    return Jdk21TestAction.execute(properties, vm, log)
}
