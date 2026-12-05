import re
import sys
from pathlib import Path


def replace_once(pattern, replacement, text):
    text, replacements = re.subn(pattern, lambda _: replacement, text, flags=re.DOTALL)
    if replacements != 1:
        raise ValueError("Unexpected planRunDetail.jsp structure: " + pattern)
    return text


def patch(text):
    text = text.replace("\r\n", "\n")
    text = replace_once(r'<script src="\$\{ctx\}/static/comp/jquery-ui-bootstrap/js/[^"\n]+" type="text/javascript"></script>\n', '', text)
    text = replace_once(r'    function triggerAction\(.*?(?=    // function showActionRunStatus)', '''    var runTriggerPending = false;

    function showRunTriggerMessage(message) {
        $("#content").text(message);
        $("#msg").removeAttr("hidden");
    }

    function submitRunStep(url, buildId, sceneResourceId, actionTypeId, resume) {
        if (runTriggerPending) return;
        runTriggerPending = true;
        showRunTriggerMessage("正在提交任务…");

        $.ajax({
            type: "GET",
            url: url,
            dataType: "text",
            cache: false,
            success: function (data) {
                var result = $.trim(data);
                if (!/^[0-9]+$/.test(result)) {
                    var message = result && result.length <= 160 && !/[<>]/.test(result)
                        ? result : "服务端未返回运行编号，请检查登录状态后重试";
                    showRunTriggerMessage("提交失败：" + message);
                    return;
                }
                showRunTriggerMessage("任务已提交，运行编号 " + result);
                showActionRunStatus(buildId, sceneResourceId, actionTypeId);
                if (resume) {
                    $(".buildResourceClass").each(function () {
                        var step = this.id.split("_");
                        if (step[0] != buildId || step[1] != sceneResourceId || step[2] != actionTypeId) {
                            showActionRunStatus(step[0], step[1], step[2]);
                        }
                    });
                }
            },
            error: function (request) {
                showRunTriggerMessage("提交失败，请刷新页面后重试（HTTP " + request.status + "）");
            },
            complete: function () {
                runTriggerPending = false;
            }
        });
    }

    function triggerAction(sceneResourceId, actionTypeId, buildId) {
        submitRunStep("${ctx}/ops/app/deploy/resource/" + sceneResourceId + "/trigger/" + actionTypeId
            + "?buildId=" + buildId, buildId, sceneResourceId, actionTypeId, false);
    }

    function resumePlan(planId, sceneResourceId, actionTypeId, buildId) {
        submitRunStep("${ctx}/ops/app/deploy/plan/" + planId + "/trigger?buildId=" + buildId
            + "&resourceId=" + sceneResourceId + "&actionTypeId=" + actionTypeId,
            buildId, sceneResourceId, actionTypeId, true);
    }

''', text)
    text = replace_once(r'    function showActionRunStatus\(buildId,sceneResourceId,actionTypeId,msg\) \{.*?(?=        var loopIndex)',
                        '    function showActionRunStatus(buildId,sceneResourceId,actionTypeId) {\n', text)
    return replace_once(r'<div id="msg" class="ui-widget-content ui-corner-all">.*?</script>', '''<div id="msg" role="status" hidden>
    <p id="content"></p>
</div>''', text)


if __name__ == "__main__":
    source, target = map(Path, sys.argv[1:])
    target.write_text(patch(source.read_text(encoding="utf-8")), encoding="utf-8")
