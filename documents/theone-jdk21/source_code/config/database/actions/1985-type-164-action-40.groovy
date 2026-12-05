import com.lvmama.theone.build.vo.ScriptResult
import com.lvmama.ops.app.service.OpsAppService
import com.lvmama.ops.utils.SpringUtil
import java.net.URLEncoder
import javax.xml.bind.DatatypeConverter

def execute(props, vm, logAppender) {
    def result = new ScriptResult()
    result.setExitStatus(1)
    def connection = null
    try {
        def resourceId = String.valueOf(props.get('_sceneResourceId'))
        def runId = String.valueOf(props.get('_buildId'))
        if (!(resourceId ==~ /[0-9]+/) || !(runId ==~ /[0-9]+/)) {
            result.setErrorMsg('Invalid TheOne resource or build ID')
            return result
        }
        def applications = ['38516': [id: 1532L, name: 'phoenix-order', ref: 'refs/heads/release-test-jdk21']]
        def target = applications[resourceId]
        if (target == null) {
            result.setErrorMsg('This resource is not mapped to a JDK 21 trial application')
            return result
        }
        def app = SpringUtil.getBean(OpsAppService.class).findOne(target.id)
        if (app == null || app.getAppName() != target.name) {
            result.setErrorMsg('TheOne application does not match the configured resource')
            return result
        }
        def repository = (app.getDefaultContrVersionUrlMaster() ?: app.getDefaultContrVersionUrl() ?: '').trim()
        if (!(repository ==~ /https:\/\/codeup\.aliyun\.com\/[A-Za-z0-9._\/-]+\.git/)) {
            result.setErrorMsg('TheOne application Git URL is not a supported Codeup repository')
            return result
        }
        def tokenFile = new File('/etc/theone-ci/phoenix-jenkins.token')
        if (!tokenFile.isFile() || !tokenFile.canRead()) {
            result.setErrorMsg('Jenkins API token file is not configured')
            return result
        }
        def token = tokenFile.getText('UTF-8').trim()
        if (!(token ==~ /[A-Za-z0-9._-]{20,128}/)) {
            result.setErrorMsg('Jenkins API token file format is invalid')
            return result
        }
        def form = [res_id: resourceId, APP_ID: target.id.toString(), GIT_URL: repository, GIT_REF: target.ref]
        def body = form.collect { key, value -> key + '=' + URLEncoder.encode(value, 'UTF-8') }.join('&').getBytes('UTF-8')
        def auth = DatatypeConverter.printBase64Binary(('theone-phoenix-trigger:' + token).getBytes('UTF-8'))
        connection = new URL('http://10.58.9.227:8080/job/JDK_21_Jar/buildWithParameters').openConnection()
        connection.setRequestMethod('POST')
        connection.setInstanceFollowRedirects(false)
        connection.setConnectTimeout(5000)
        connection.setReadTimeout(10000)
        connection.setDoOutput(true)
        connection.setRequestProperty('Content-Type', 'application/x-www-form-urlencoded')
        connection.setRequestProperty('Authorization', 'Basic ' + auth)
        connection.setFixedLengthStreamingMode(body.length)
        def stream = connection.getOutputStream()
        try {
            stream.write(body)
        } finally {
            stream.close()
        }

        int status = connection.getResponseCode()
        if (status != 201) {
            result.setErrorMsg('Jenkins returned HTTP ' + status + ' for TheOne build ' + runId)
            return result
        }
        def queue = (connection.getHeaderField('Location') ?: '') =~ /^(?:http:\/\/10\.58\.9\.227:8080)?\/queue\/item\/([0-9]+)\/?$/
        if (!queue.matches()) {
            result.setErrorMsg('Jenkins accepted the request but did not return an expected queue URL. Check Jenkins before retrying.')
            return result
        }
        result.setExitStatus(0)
        result.setResultMsg('TheOne build ' + runId + ', res_id=' + resourceId + ', APP_ID=' + target.id + ', Jenkins queue ID=' + queue.group(1))
    } catch (Exception e) {
        result.setErrorMsg('Jenkins request outcome is unknown: ' + e.getClass().getSimpleName() + '. Check Jenkins before retrying.')
    } finally {
        if (connection != null) {
            connection.disconnect()
        }
    }
    return result
}