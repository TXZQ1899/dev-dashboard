import com.lvmama.ops.utils.SpringUtil
import com.lvmama.theone.build.entity.ToVm
import com.lvmama.theone.build.extra.SaltExecScriptExecutor
import com.lvmama.theone.build.service.log.BuildLogService
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender
import com.lvmama.theone.build.vo.ScriptResult

ScriptResult execute(Map<String,String> properties, ToVm vm, SceneResourceActionLogFileAppender log) {
    def contextMatches = System.getProperty("catalina.base")=="/opt/devops-jdk21-lab/theone" &&
        properties?.get("_sceneResourceId")=="38519" && vm?.getId()?.toString()=="2969" &&
        vm.getIp()=="10.58.9.227" && log?.getBuildId()!=null
    if (contextMatches) {
        def build = SpringUtil.getBean(BuildLogService.class).findBuildLog(log.getBuildId())
        if (build?.getPlanId()?.toString()=="@PLAN@" && build?.getCreatorId()?.toString()=="@OPERATOR@") {
            String command = "/usr/bin/python3 /opt/theone-jdk21/phoenix-order/environment.py @OP@ " + log.getBuildId()
            return new SaltExecScriptExecutor().doExecute(command,properties,vm,log)
        }
    }
    ScriptResult denied = new ScriptResult()
    denied.setExitStatus(-1)
    denied.setErrorMsg("Only the scoped phoenix-order TEST environment plan can run this action")
    return denied
}
