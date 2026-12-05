import com.lvmama.ops.app.service.OpsAppService
import com.lvmama.ops.utils.SpringUtil
import com.lvmama.theone.build.extra.SaltExecScriptExecutor
import com.lvmama.theone.build.vo.ScriptResult
import groovy.json.JsonSlurper
import java.net.URLEncoder
import javax.xml.bind.DatatypeConverter

def getJenkinsJson(base, path, auth) {
    def request = new URL(base + path).openConnection()
    try {
        request.setInstanceFollowRedirects(false)
        request.setConnectTimeout(5000)
        request.setReadTimeout(8000)
        request.setRequestProperty('Authorization', 'Basic ' + auth)
        request.setRequestProperty('Accept', 'application/json')
        int status = request.getResponseCode()
        if (status == 404) return null
        if (status != 200) throw new IOException('Jenkins read HTTP ' + status)
        def input = request.getInputStream()
        try {
            return new JsonSlurper().parseText(input.getText('UTF-8'))
        } finally {
            input.close()
        }
    } finally {
        request.disconnect()
    }
}

def queueBuild(base, job, auth, fields) {
    def request = new URL(base + job + '/buildWithParameters').openConnection()
    try {
        request.setRequestMethod('POST')
        request.setInstanceFollowRedirects(false)
        request.setConnectTimeout(5000)
        request.setReadTimeout(10000)
        request.setRequestProperty('Authorization', 'Basic ' + auth)
        request.setRequestProperty('Content-Type', 'application/x-www-form-urlencoded')
        request.setDoOutput(true)
        def bytes = fields.collect { key, value -> key + '=' + URLEncoder.encode(value, 'UTF-8') }.join('&').getBytes('UTF-8')
        request.setFixedLengthStreamingMode(bytes.length)
        def output = request.getOutputStream()
        try { output.write(bytes) } finally { output.close() }
        int status = request.getResponseCode()
        if (status != 201) throw new IOException('Jenkins queue HTTP ' + status)
        def location = (request.getHeaderField('Location') ?: '') =~ /^(?:http:\/\/10\.58\.9\.227:8080)?\/queue\/item\/([0-9]+)\/?$/
        if (!location.matches()) throw new IOException('Unrecognized Jenkins queue location')
        return location.group(1)
    } finally {
        request.disconnect()
    }
}

def execute(props, vm, logAppender) {
    def result = new ScriptResult()
    result.setExitStatus(1)
    def runId = String.valueOf(props.get('_buildId'))
    def resource = String.valueOf(props.get('_sceneResourceId'))
    if (!(runId ==~ /[1-9][0-9]{0,11}/) || resource != '38517' ||
        vm == null || vm.getIp() != '10.58.9.227' || vm.getId().toString() != '2969') {
        result.setErrorMsg('Unexpected Phoenix product TEST deployment resource or destination')
        return result
    }
    def phase = 'configuration'
    try {
        def app = SpringUtil.getBean(OpsAppService.class).findOne(1508L)
        def repository = (app?.getDefaultContrVersionUrlMaster() ?: app?.getDefaultContrVersionUrl() ?: '').trim()
        if (app?.getAppName() != 'phoenix-product' || !(repository ==~ /https:\/\/codeup\.aliyun\.com\/[A-Za-z0-9._\/-]+\.git/)) {
            result.setErrorMsg('Phoenix product Git metadata does not match TEST deployment')
            return result
        }
        def token = new File('/etc/theone-ci/phoenix-jenkins.token').getText('UTF-8').trim()
        if (!(token ==~ /[A-Za-z0-9._-]{20,128}/)) {
            result.setErrorMsg('Jenkins trigger credential is unavailable')
            return result
        }
        def auth = DatatypeConverter.printBase64Binary(('theone-phoenix-trigger:' + token).getBytes('UTF-8'))
        def base = 'http://10.58.9.227:8080'
        def job = '/job/JDK_21_Jar'
        def ref = 'refs/heads/release-test-jdk21'
        phase = 'Jenkins submission'
        def queueId = queueBuild(base, job, auth, [res_id: resource, APP_ID: '1508', GIT_URL: repository, GIT_REF: ref])
        logAppender.appendStrongFont('PRODUCT_TEST_QUEUE=' + queueId)
        phase = 'Jenkins completion'
        def number = null
        def built = null
        long until = System.currentTimeMillis() + 360000L
        while (System.currentTimeMillis() < until) {
            if (number == null) {
                def queued = getJenkinsJson(base, '/queue/item/' + queueId + '/api/json?tree=cancelled,executable%5Bnumber%5D', auth)
                if (queued?.cancelled == true) throw new IOException('Jenkins queue canceled')
                number = queued?.executable?.number
                if (number == null && queued == null) {
                    def retained = getJenkinsJson(base, job + '/api/json?tree=builds%5Bnumber,queueId%5D%7B0,12%7D', auth)
                    number = retained?.builds?.find { it.queueId?.toString() == queueId }?.number
                }
                if (number != null) logAppender.appendStrongFont('PRODUCT_TEST_BUILD=' + number)
            }
            if (number != null) {
                built = getJenkinsJson(base, job + '/' + number + '/api/json?tree=building,result,queueId,actions%5Bparameters%5Bname,value%5D%5D', auth)
                if (built?.building == false && built?.result != null) break
            }
            Thread.sleep(3000L)
        }
        def build = number?.toString()
        if (!(build ==~ /[1-9][0-9]{0,8}/) || built?.building != false ||
            built?.queueId?.toString() != queueId || built?.result != 'SUCCESS') {
            result.setErrorMsg('Jenkins did not complete successfully for queue ' + queueId + ', build ' + build + ', result ' + built?.result)
            return result
        }
        def inputs = built.actions.find { it.parameters != null }?.parameters
        def values = inputs?.collectEntries { [(it.name): it.value?.toString()] }
        if (values?.get('APP_ID') != '1508' || values?.get('res_id') != resource ||
            values?.get('GIT_URL') != repository || values?.get('GIT_REF') != ref) {
            result.setErrorMsg('Jenkins build parameters did not match this TEST release')
            return result
        }

        def salt = SpringUtil.getBean(SaltExecScriptExecutor.class)
        def helper = '/usr/local/sbin/theone-phoenix-product-jdk21-deploy'
        phase = 'launch on 10.58.9.227'
        def launch = salt.doExecute('/usr/bin/systemd-run --unit=theone-phx-product-' + runId + '-' + build + ' ' +
                                    helper + ' deploy ' + build + ' ' + runId, props, vm, logAppender)
        if (launch?.getExitStatus() != 0) {
            result.setErrorMsg('Failed to launch TEST release on 10.58.9.227')
            return result
        }
        logAppender.appendStrongFont('PRODUCT_TEST_DEPLOY_STARTED=' + build)
        phase = 'artifact and health verification'
        until = System.currentTimeMillis() + 320000L
        while (System.currentTimeMillis() < until) {
            def checked = salt.doExecute(helper + ' status ' + build + ' ' + runId, props, vm, logAppender)
            if (checked?.getExitStatus() == 0) {
                def state = (checked.getResultMsg() ?: '').trim().tokenize()
                if (state.size() == 4 && state[1] == build && state[2] == runId) {
                    if (state[0] == 'FAILED') {
                        result.setErrorMsg('Phoenix product TEST deployment failed at ' + state[3] + ', Jenkins build ' + build)
                        return result
                    }
                    if (state[0] == 'SUCCESS' && (state[3] ==~ /jenkins-[0-9]+-[0-9a-f]{12}/)) {
                        result.setExitStatus(0)
                        result.setResultMsg('PRODUCT_TEST_DEPLOY_SUCCESS build=' + build + ' version=' + state[3] + ' health=UP target=10.58.9.227')
                        return result
                    }
                }
            }
            Thread.sleep(5000L)
        }
        result.setErrorMsg('Deployment verification timed out for Jenkins build ' + build)
    } catch (Exception e) {
        result.setErrorMsg('Phoenix product TEST action stopped at ' + phase + ' (' + e.getClass().getSimpleName() + ')')
    }
    return result
}