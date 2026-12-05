"""Use the native application card for TEST deployment status."""
import hashlib
import re


DETAIL = 'chunk-6c9f8f7a'
CARD = 'chunk-7d963d90'
PILOT_IFRAME = (
    'String(e.$route.query.id)==="1532"?a("iframe",{attrs:{'
    'src:"/theone-web/ops/jdk21/phoenix-order/environment",title:"phoenix-order JDK 21 测试环境",'
    'height:"179",width:"100%",frameborder:"0"},staticStyle:{display:"block",border:"0"}}):e._e(),'
)
TEST_CARDS = (
    'e._l(e.testApps,function(t,i){return a("app-item"'
    ',{key:i,attrs:{item:t},on:{"update:item":function(e){t=e},updateStatus:e.handleAppInsDeleteSuccess}})})'
)
TEST_CARDS_BY_IP = TEST_CARDS.replace(
    'key:i',
    'key:t.deployList[0].jdk21&&t.deployList[0].jdk21.ip?"jdk21-"+t.configId+"-"+t.deployList[0].jdk21.ip:i',
)


def replace_once(body, old, new):
    if body.count(old) != 1:
        raise ValueError('Unexpected Vue bundle anchor: ' + old[:110])
    return body.replace(old, new, 1)


def restore_test_cards(body):
    if 'deployJdk21Test=function' not in body:
        if body.count(TEST_CARDS_BY_IP) == 1:
            return body
        if body.count(TEST_CARDS) != 1:
            raise ValueError('Missing native TEST card renderer')
        return replace_once(body, TEST_CARDS, TEST_CARDS_BY_IP)

    start = body.index('e._l(e.testApps,function(t,i){var n=t.deployList[0],r=n.jdk21;')
    end = body.index(',1)]),a("el-tab-pane",{attrs:{label:"仿真环境"}}', start)
    body = body[:start] + TEST_CARDS_BY_IP + body[end:]
    start = body.index('t.prototype.deployJdk21Test=function')
    end = body.index('t.prototype.handleAppInsDeleteSuccess=function', start)
    return body[:start] + body[end:]


def restore_deploy_detail(body):
    redirect = ('t.prototype.handleShowDeployDetailClick=function(){'
                'if(this.nativeJdk21)return this.detailJumpMethod();this.deployDetaildialogVisible=!0}')
    modal = 't.prototype.handleShowDeployDetailClick=function(){this.deployDetaildialogVisible=!0}'
    if redirect in body:
        body = replace_once(body, redirect, modal)
    status = 'e._v(" 应用状态：")]),i("el-col",{attrs:{span:20}},[e._v("\\n              "+e._s(e.appStatusTxt)'
    native_status = status.replace('e._s(e.appStatusTxt)', 'e._s(t.jdk21?t.jdk21.health:e.appStatusTxt)')
    return body if native_status in body else replace_once(body, status, native_status)


def extend_card(body):
    marker = 'Object.defineProperty(t.prototype,"nativeJdk21"'
    for style, handler in (('success', 'handleStartApp'), ('danger', 'handleStopApp')):
        original = 'attrs:{type:"%s",size:"mini"},on:{click:e.%s}' % (style, handler)
        disabled = original.replace('size:"mini"', 'size:"mini",disabled:!!e.nativeJdk21')
        if disabled in body:
            body = replace_once(body, disabled, original)
    if marker in body:
        return restore_deploy_detail(body)
    edits = (
        ('t.prototype.detailJumpMethod=function(){',
         't.prototype.detailJumpMethod=function(){if(this.nativeJdk21){'
         'if(this.nativeJdk21.detailUrl)window.open(this.nativeJdk21.detailUrl,"_blank","noopener");return}'),
        ('t.prototype.handleLogClick=function(){this.logDetaildialogVisible=!0}',
         't.prototype.handleLogClick=function(){if(this.nativeJdk21)return this.detailJumpMethod();this.logDetaildialogVisible=!0}'),
        ('t.prototype.handleDeleteClick=function(){return',
         't.prototype.handleDeleteClick=function(){if(this.nativeJdk21)return;return'),
        ('Object.defineProperty(t.prototype,"ips",{get:function(){',
         marker + ',{get:function(){var rows=this.item.deployList;'
         'return "TEST"===this.item.appEnv&&rows&&rows[0]&&rows[0].jdk21||null},enumerable:!0,configurable:!0}),'
         'Object.defineProperty(t.prototype,"ips",{get:function(){'
         'if(this.nativeJdk21)return (this.nativeJdk21.ips||[]).join(",")||"暂无";'),
        ('class:e.appStatusClass},[i("i"),e._v("\\n        "+e._s(e.appStatusTxt)',
         'class:e.nativeJdk21?"bs-waiting":e.appStatusClass},[i("i"),e._v("\\n        "+'
         'e._s(e.nativeJdk21?"未检测":e.appStatusTxt)'),
        ('class:e.appHttpStatusClass},[i("i"),e._v("\\n          "+e._s(e.appHttpStatusTxt)',
         'class:e.nativeJdk21?(e.nativeJdk21.status==="执行成功"?"bs-success":"bs-waiting"):e.appHttpStatusClass},'
         '[i("i"),e._v("\\n          "+e._s(e.nativeJdk21?e.nativeJdk21.health:e.appHttpStatusTxt)'),
        ('e._s(e.item.deployList[0].actionType||"初始")+"状态："',
         'e._s(e.nativeJdk21?"停止":e.item.deployList[0].actionType||"初始")+"状态："'),
        ('e._s(e.item.deployList[0].status||"待部署")',
         'e._s(e.nativeJdk21?e.nativeJdk21.status:e.item.deployList[0].status||"待部署")'),
        ('e._s(e.item.deployList[0].deployStep)+', 'e._s(e.nativeJdk21?e.nativeJdk21.step:e.item.deployList[0].deployStep)+'),
        ('t.prototype.appStatusClass2=function(e){switch(e.deployList[0].status)',
         't.prototype.appStatusClass2=function(e){switch(this.nativeJdk21?this.nativeJdk21.status:e.deployList[0].status)'),
        ('case"运行中":return"bs-deploying"', 'case"执行中":case"运行中":return"bs-deploying"'),
        ('attrs:{type:"primary",size:"mini"},on:{click:e.handleDeployApp}',
         'attrs:{type:"primary",size:"mini",disabled:!!(e.nativeJdk21&&e.nativeJdk21.running)},on:{click:e.handleDeployApp}'),
        ('attrs:{size:"mini",disabled:!e.item.deployList[0].sceneId},on:{click:e.detailJumpMethod}',
         'attrs:{size:"mini",disabled:e.nativeJdk21?!e.nativeJdk21.detailUrl:!e.item.deployList[0].sceneId},on:{click:e.detailJumpMethod}'),
        ('attrs:{title:"删除"},on:{click:e.handleDeleteClick}',
         'attrs:{title:"删除","aria-disabled":!!e.nativeJdk21},on:{click:e.handleDeleteClick}'),
        ('search="+this.item.deployList[0].ip)', 'search="+(this.nativeJdk21?this.nativeJdk21.ips[0]:this.item.deployList[0].ip))'),
    )
    for old, new in edits:
        body = replace_once(body, old, new)
    return restore_deploy_detail(body)


def scope_card_actions(body):
    helper = 't.prototype.submitJdk21CardAction=function(action){'
    if helper in body:
        return body
    for handler, action in (('handleStartApp', 'startBySimple'), ('handleStopApp', 'stopBySimple'),
                            ('handleDeployApp', 'deploy')):
        anchor = 't.prototype.' + handler + '=function(){'
        body = replace_once(body, anchor, anchor +
                            'if(this.nativeJdk21&&this.nativeJdk21.ip)return this.submitJdk21CardAction("' +
                            action + '");')
    anchor = 't.prototype.handleStartApp=function(){'
    return replace_once(body, anchor, helper +
        'var card=this,info=this.nativeJdk21;if(info.running||info.pending)return;'
        'this.$set(info,"pending",true);'
        'return p["a"].post("/theone-web/ops/app/deploy/"+action,{configId:this.item.configId,'
        'targetIp:info.ip,deployId:""}).then(function(reply){card.$set(info,"pending",false);'
        'var ok=reply.data.code===200;card.$message({message:reply.data.massage||(ok?"操作成功":"操作失败"),'
        'type:ok?"success":"error"});if(ok)card.$emit("updateStatus")},function(){'
        'card.$set(info,"pending",false);card.$message({message:"操作失败",type:"error"})})},' + anchor)


def use_test_list(body):
    loader = 't.prototype.loadPhoenixOrderTestCard='
    if loader in body:
        start = body.index(loader)
        end = body.index('t.prototype.queryApps=function', start)
        body = body[:start] + body[end:]
        body = replace_once(body,
                            'this.simulationApps=t,this.onlineApps=a,[4,this.loadPhoenixOrderTestCard(e)];'
                            'case 4:return this.testApps=o.sent(),[2]',
                            'this.testApps=e,this.simulationApps=t,this.onlineApps=a,[2]')
    if PILOT_IFRAME in body:
        body = replace_once(body, PILOT_IFRAME, '')
    old = 'appName:i.data.obj.appName,appType:i.data.obj.appType,deployList:[t]'
    new = 'appName:i.data.obj.appName+(t.jdk21?" JDK 21":""),appType:t.jdk21?"app":i.data.obj.appType,deployList:[t]'
    return body if new in body else replace_once(body, old, new)


def use_native_test_actions(body):
    if 'targetIp:this.nativeJdk21?this.nativeJdk21.ip:void 0' in body:
        return body
    obsolete_action = 't.prototype.submitPhoenixOrderTestAction='
    if obsolete_action in body:
        start = body.index(obsolete_action)
        end = body.index('t.prototype.submitJdk21CardAction=', start)
        body = body[:start] + body[end:]
        body = replace_once(body, 'if(this.nativeJdk21.pilot)return this.submitPhoenixOrderTestAction(action);', '')
        body = replace_once(body, ',t.pilotActionPending=!1', '')
        body = replace_once(body, 'e.nativeJdk21?(e.nativeJdk21.pilot?"部署":"停止"):e.item.deployList[0].actionType||"初始"',
                            'e.nativeJdk21?"停止":e.item.deployList[0].actionType||"初始"')
        body = replace_once(body, 'e.nativeJdk21.pilot?(e.nativeJdk21.healthy?"bs-success":e.nativeJdk21.stopped?"bs-fail":"bs-waiting"):'
                            'e.nativeJdk21.status==="执行成功"?"bs-success":"bs-waiting"',
                            'e.nativeJdk21.status==="执行成功"?"bs-success":"bs-waiting"')
        body = body.replace('e.nativeJdk21.pilot&&(e.nativeJdk21.running||e.pilotActionPending)',
                            '(e.nativeJdk21.running||e.nativeJdk21.pending)')
        body = replace_once(body, '||e.pilotActionPending', '||e.nativeJdk21.pending')
        body = replace_once(body, 't.jdk21&&t.jdk21.pilot&&t.jdk21.version', 't.jdk21&&t.jdk21.version')
    else:
        for style, handler in (('success', 'handleStartApp'), ('danger', 'handleStopApp')):
            old = 'attrs:{type:"%s",size:"mini"},on:{click:e.%s}' % (style, handler)
            body = replace_once(body, old, old.replace('size:"mini"',
                                'size:"mini",disabled:!!(e.nativeJdk21&&(e.nativeJdk21.running||e.nativeJdk21.pending))'))
        body = replace_once(body, 'disabled:!!(e.nativeJdk21&&e.nativeJdk21.running)},on:{click:e.handleDeployApp}',
                            'disabled:!!(e.nativeJdk21&&(e.nativeJdk21.running||e.nativeJdk21.pending))},on:{click:e.handleDeployApp}')
        detail_links = 'i("el-row",{staticStyle:{"padding-bottom":"10px"},attrs:{gutter:20}}'
        version_row = ('t.jdk21&&t.jdk21.version?i("el-row",{attrs:{gutter:20}},'
                       '[i("el-col",{staticStyle:{"text-align":"right"},attrs:{span:4}},[e._v("版本：")]),'
                       'i("el-col",{attrs:{span:20}},[e._v(e._s(t.jdk21.version))])],1):e._e(),')
        body = replace_once(body, detail_links, version_row + detail_links)
    edits = (
        ('e.nativeJdk21?"停止":e.item.deployList[0].actionType||"初始"', 'e.nativeJdk21?"部署":e.item.deployList[0].actionType||"初始"'),
        ('e.nativeJdk21.status==="执行成功"?"bs-success":"bs-waiting"',
         'e.nativeJdk21.healthy?"bs-success":e.nativeJdk21.stopped?"bs-fail":"bs-waiting"'),
        ('t.prototype.handleDeleteClick=function(){if(this.nativeJdk21)return;return',
         't.prototype.handleDeleteClick=function(){return'),
        ('attrs:{title:"删除","aria-disabled":!!e.nativeJdk21}', 'attrs:{title:"删除"}'),
        ('"/theone-web/ops/app/shrinkage/delInstanceConfig",{configId:this.item.configId}',
         '"/theone-web/ops/app/shrinkage/delInstanceConfig",{configId:this.item.configId,targetIp:this.nativeJdk21?this.nativeJdk21.ip:void 0}'),
        ('case 1:return e=a.sent(),200===e.data.code?this.$message({message:"缩容成功",type:"success"})',
         'case 1:return e=a.sent(),200===e.data.code?(this.$message({message:"缩容成功",type:"success"}),this.$emit("updateStatus"))'),
        ('case 4:return i=a.sent(),200===i.data.code?this.$message({message:"缩容成功",type:"success"}):this.$message({message:t.data.massage,type:"error"})',
         'case 4:return i=a.sent(),200===i.data.code?this.$message({message:"缩容成功",type:"success"}):this.$message({message:i.data.massage,type:"error"})'),
        ('case 1:return e=i.sent(),200===e.data.code?this.$message({message:"缩容成功",type:"success"}):this.$message({message:t.data.massage,type:"error"})',
         'case 1:return e=i.sent(),200===e.data.code?this.$message({message:"缩容成功",type:"success"}):this.$message({message:e.data.massage,type:"error"})'),
    )
    for old, new in edits:
        body = replace_once(body, old, new)
    return body


def show_removed_test_targets(body):
    if 'e.nativeJdk21.removedFromConfig' in body:
        return body
    ip = 'i("label",[e._v("IP：")]),i("div",[e._v(e._s(e.ips))])'
    body = replace_once(body, ip, ip + ',e.nativeJdk21&&e.nativeJdk21.removedFromConfig?'
                        'i("small",[e._v("已移出 IP 列表")]):e._e()')
    for handler in ('handleStartApp', 'handleDeployApp'):
        anchor = 'e.nativeJdk21.running||e.nativeJdk21.pending))},on:{click:e.' + handler
        body = replace_once(body, anchor, anchor.replace('e.nativeJdk21.pending',
                            'e.nativeJdk21.pending||e.nativeJdk21.removedFromConfig'))
    return body


def integrate(root):
    index = (root / 'index.html').read_text()
    bootstrap, = set(re.findall(r'js/app\.[a-f0-9]+\.js', index))
    boot = (root / bootstrap).read_text()
    assets = {}
    changes = ((DETAIL, lambda body: use_test_list(restore_test_cards(body))),
               (CARD, lambda body: show_removed_test_targets(use_native_test_actions(scope_card_actions(extend_card(body))))))
    for chunk, update in changes:
        active, = set(re.findall(r'js/' + chunk + r'\.[a-f0-9]+\.js', index))
        old = (root / active).read_text()
        body = update(old)
        if body == old:
            continue
        digest = hashlib.sha256(body.encode()).hexdigest()[:8]
        name = 'js/' + chunk + '.' + digest + '.js'
        pattern = r'("?' + chunk + r'"?\s*:\s*")' + re.escape(active.split('.')[-2]) + r'(")'
        boot, count = re.subn(pattern, lambda match: match[1] + digest + match[2], boot)
        if count != 1:
            raise ValueError('Unexpected chunk manifest: ' + chunk)
        index = index.replace(active, name)
        assets[name] = body
    if not assets:
        return index, assets
    name = 'js/app.' + hashlib.sha256(boot.encode()).hexdigest()[:8] + '.js'
    assets[name] = boot
    return index.replace(bootstrap, name), assets
