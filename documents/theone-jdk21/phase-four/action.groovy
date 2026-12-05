import com.lvmama.theone.build.entity.ToVm
import com.lvmama.theone.build.extra.SaltExecScriptExecutor
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender
import com.lvmama.theone.build.vo.ScriptResult

ScriptResult execute(Map<String, String> properties, ToVm vm,
                     SceneResourceActionLogFileAppender log) {
    if (System.getProperty("catalina.base") != "/opt/devops-jdk21-lab/theone"
            || properties?.get("_sceneResourceId") != "@RESOURCE_ID@"
            || vm == null || vm.getId()?.toString() != "2969" || vm.getIp() != "10.58.9.227") {
        ScriptResult denied = new ScriptResult()
        denied.setExitStatus(-1)
        denied.setErrorMsg("This action requires the isolated TheOne copy and the scoped phoenix-order TEST resource")
        return denied
    }
    String command = "/usr/bin/python3 /opt/theone-jdk21/phoenix-order/target.py @RUN_ID@ @ACTION@"
    return new SaltExecScriptExecutor().doExecute(command, properties, vm, log)
}
