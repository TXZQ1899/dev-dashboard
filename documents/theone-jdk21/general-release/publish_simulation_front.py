"""Patch the active TheOne SIMULATION edit form and application card."""
import hashlib
import re

from publish_environment_front import replace_once

EDIT = 'chunk-3124f288'
CARD = 'chunk-9bdd7c52'
DETAIL = 'chunk-6c9f8f7a'


def method(body, name, next_name, replacement):
    marker = 't.prototype.' + name + '=function()'
    start = body.index(marker)
    end = body.index('t.prototype.' + next_name + '=function', start)
    return body[:start] + marker + replacement + ',' + body[end:]


def edit_form(body):
    if 'simulationDeployId:vm.simulationDeployId' in body:
        return body
    body = method(body, 'created', 'handleBackClick', '''{
        var vm=this, query=vm.$route.query;
        vm.id=query.id;
        return p["a"].get("/theone-web/ops/app/list",{
            params:{"search.id_eq":vm.id,"page.size":1,"page.pn":1}
        }).then(function(reply){
            var app=reply.data.obj.content[0];
            if(!app)throw new Error("找不到应用");
            return p["a"].get("/theone-web/ops/app/list/app",{
                params:{appId:vm.id,envtype:"SIMULATION"}
            }).then(function(reply){
                var obj=reply.data.obj, rows=obj&&obj.deployList||[];
                if(query.deployId)rows=rows.filter(function(row){return String(row.deployId)===String(query.deployId)});
                if(rows.length!==1||!rows[0].simulationConfig)throw new Error("请从对应的仿真卡片打开实例编辑");
                var row=rows[0];
                vm.simulationDeployId=row.deployId;
                vm.form=i["a"]({},app,row.simulationConfig,{ips:row.ip});
                vm.ips=[row.ip];
            });
        }).catch(function(error){
            vm.$message({message:error.message||"读取仿真实例失败",type:"error"});
        });
    }''')
    body = method(body, 'handleSubmit', 'handleAppChange', '''{
        var vm=this;
        if(vm.isSubmiting||!vm.simulationDeployId)return;
        vm.isSubmiting=true;
        return vm.$refs.form.validate().then(function(){
            var form=vm.form;
            return p["a"].post("/theone-web/ops/app/"+vm.id+"/update",{
                simulationDeployId:vm.simulationDeployId,
                appType:form.appType,jdkVersion:form.jdkVersion,rootPom:form.rootPom,
                defaultContrVersionType:form.defaultContrVersionType,
                defaultContrVersionUrlMaster:form.defaultContrVersionUrlMaster,
                goalOptions:form.goalOptions
            }).then(function(reply){
                var data=reply.data||{};
                if(Number(data.code)!==200){
                    vm.$message({message:data.massage||"保存仿真实例失败",type:"error"});
                    return;
                }
                vm.$message({message:data.massage||"仿真实例已保存",type:"success"});
                vm.handleBackClick();
            },function(){vm.$message({message:"保存仿真实例失败",type:"error"})});
        }).then(function(){vm.isSubmiting=false},function(){vm.isSubmiting=false});
    }''')
    return replace_once(body, 'e.form.appType==="app"?a("el-option",{attrs:{label:"JDK 21",value:"JDK21"}}):e._e()',
                        'a("el-option",{attrs:{label:"JDK 21",value:"JDK21"}})')


def card(body):
    if 'simulationDeployPending' in body:
        return body
    body = replace_once(body,
        '"SIMULATION"===this.item.appEnv?this.$router.push({path:"/project/application/"+e+"/editnotest",query:{id:this.item.appId}})',
        '"SIMULATION"===this.item.appEnv?this.$router.push({path:"/project/application/"+e+"/editnotest",query:{id:this.item.appId,deployId:this.item.deployId}})')
    body = replace_once(body, 't.prototype.handleDeployApp=function(){',
        '''t.prototype.handleSimulationDeploy=function(){
            var vm=this,item=vm.item,row=item.deployList[0],release=row.simulationRelease;
            if(item.simulationDeployPending||(release&&release.running))return;
            vm.$set(item,"simulationDeployPending",true);
            function submit(ref){
                return r["a"].post("/theone-web/ops/app/deploy/deploySimulationByDeployId",{
                    appId:item.appId,deployId:row.deployId,gitVersion:ref
                }).then(function(reply){
                    var data=reply.data||{}, ok=Number(data.code)===200;
                    vm.$message({message:data.massage||(ok?"已提交部署":"部署失败"),type:ok?"success":"error"});
                    if(ok)vm.$emit("updateStatus");
                },function(){vm.$message({message:"提交部署失败",type:"error"})});
            }
            var operation=item.versionType==="git"
                ? r["a"].get("/theone-web/ops/app/appVersion",{params:{appId:item.appId}}).then(function(reply){
                    return vm.$prompt("请输入分支/版本名称","填写分支/版本",{
                        confirmButtonText:"确定",cancelButtonText:"取消",inputValue:reply.data.obj,
                        inputPattern:/\\S/,inputErrorMessage:"分支/版本名不能为空"
                    }).then(function(selected){return submit(selected.value)},function(){});
                },function(){vm.$message({message:"读取默认分支失败",type:"error"})})
                : submit("");
            return operation.then(function(){vm.$set(item,"simulationDeployPending",false)},
                                  function(){vm.$set(item,"simulationDeployPending",false)});
        },t.prototype.handleDeployApp=function(){if(this.item.appEnv==="SIMULATION")return this.handleSimulationDeploy();''')
    body = replace_once(body,
        'attrs:{type:"primary",size:"mini"},on:{click:e.handleDeployApp}',
        'attrs:{type:"primary",size:"mini",disabled:e.item.simulationDeployPending||!!(e.item.deployList[0].simulationRelease&&e.item.deployList[0].simulationRelease.running)},on:{click:e.handleDeployApp}')
    body = replace_once(body, 't.prototype.detailJumpMethod=function(){',
        't.prototype.detailJumpMethod=function(){var release=this.item.deployList[0].simulationRelease;if(release)return window.open(release.detailUrl,"_blank","noopener");')
    body = replace_once(body, 'disabled:!e.item.deployList[0].sceneId},on:{click:e.detailJumpMethod}',
        'disabled:!e.item.deployList[0].sceneId&&!e.item.deployList[0].simulationRelease},on:{click:e.detailJumpMethod}')
    body = replace_once(body,
        'attrs:{type:"success",size:"mini"},on:{click:e.handleStartApp}',
        'attrs:{type:"success",size:"mini",disabled:!!e.item.deployList[0].simulationRelease},on:{click:e.handleStartApp}')
    body = replace_once(body,
        'attrs:{type:"danger",size:"mini"},on:{click:e.handleStopApp}',
        'attrs:{type:"danger",size:"mini",disabled:!!e.item.deployList[0].simulationRelease},on:{click:e.handleStopApp}')
    return body


def details(body):
    marker = 'appType:e.simulationConfig?e.simulationConfig.appType:s.data.obj.appType'
    if marker in body:
        return body
    body = replace_once(body, 'appType:s.data.obj.appType,deployList:[e]', marker + ',deployList:[e]')
    return replace_once(body, 'versionType:s.data.obj.versionType', 'versionType:e.simulationConfig?e.simulationConfig.defaultContrVersionType:s.data.obj.versionType')


def product_card(body):
    if 't.prototype.productReleaseBusy=' in body:
        return body
    row = 'e.item.deployList[0]'
    busy = 'e.productReleaseBusy()'
    locked = 'e.productReleaseBusy(true)'
    edits = (
        ('t.prototype.handleDeployApp=function(){',
         't.prototype.productReleaseBusy=function(managed){var value=this.item.deployList[0].productionRelease;'
         'return !!(value&&(value.running||(managed&&value.managed)))},'
         't.prototype.handleDeployApp=function(){if(this.productReleaseBusy())return;'),
        ('var release=this.item.deployList[0].simulationRelease;if(release)return window.open',
         'var row=this.item.deployList[0],release=row.simulationRelease||row.productionRelease;if(release)return window.open'),
        ('disabled:!' + row + '.sceneId&&!' + row + '.simulationRelease},on:{click:e.detailJumpMethod}',
         'disabled:!' + row + '.sceneId&&!' + row + '.simulationRelease&&!' + row + '.productionRelease},on:{click:e.detailJumpMethod}'),
        ('disabled:e.item.simulationDeployPending||!!(',
         'disabled:' + busy + '||e.item.simulationDeployPending||!!('),
        ('attrs:{type:"primary",size:"mini"},on:{click:function(t){return e.handleFzRollBack(e.item)}}',
         'attrs:{type:"primary",size:"mini",disabled:' + busy + '},on:{click:function(t){return e.handleFzRollBack(e.item)}}'),
        ('disabled:!!' + row + '.simulationRelease},on:{click:e.handleStartApp}',
         'disabled:' + locked + '||!!' + row + '.simulationRelease},on:{click:e.handleStartApp}'),
        ('disabled:!!' + row + '.simulationRelease},on:{click:e.handleStopApp}',
         'disabled:' + locked + '||!!' + row + '.simulationRelease},on:{click:e.handleStopApp}'),
    )
    for before, after in edits:
        body = replace_once(body, before, after)
    return body


def simulation_lifecycle_card(body):
    if 't.prototype.simulationLifecycleBusy=' in body:
        return body
    for handler, action in (('handleStartApp', 'startBySimple'), ('handleStopApp', 'stopBySimple')):
        anchor = 't.prototype.' + handler + '=function(){'
        body = replace_once(body, anchor, anchor + 'if(this.item.appEnv==="SIMULATION")return this.submitSimulationLifecycle("' + action + '");')
    anchor = 't.prototype.handleStartApp=function(){'
    body = replace_once(body, anchor, 't.prototype.simulationLifecycleBusy=function(){'
                        'var release=this.item.deployList[0].simulationRelease;'
                        'return !!(this.item.simulationDeployPending||(release&&release.running))},'
                        't.prototype.submitSimulationLifecycle=function(action){'
                        'var vm=this,item=this.item;if(vm.simulationLifecycleBusy())return;'
                        'vm.$set(item,"simulationDeployPending",true);'
                        'return r["a"].post("/theone-web/ops/app/deploy/"+action,{deployId:item.deployList[0].deployId})'
                        '.then(function(reply){var data=reply.data||{},ok=Number(data.code)===200;'
                        'vm.$message({message:data.massage||(ok?"已提交操作":"提交失败"),type:ok?"success":"error"});'
                        'if(ok)vm.$emit("updateStatus")},function(){vm.$message({message:"提交仿真启停失败",type:"error"})})'
                        '.then(function(){vm.$set(item,"simulationDeployPending",false)},'
                        'function(){vm.$set(item,"simulationDeployPending",false)})},' + anchor)
    for handler in ('handleStartApp', 'handleStopApp'):
        body = replace_once(body, 'e.productReleaseBusy(true)||!!e.item.deployList[0].simulationRelease},on:{click:e.' + handler + '}',
                            'e.productReleaseBusy(true)||e.simulationLifecycleBusy()},on:{click:e.' + handler + '}')
    return body


def production_lifecycle_card(body):
    for handler in ('handleStartApp', 'handleStopApp'):
        suffix = '||e.simulationLifecycleBusy()},on:{click:e.' + handler + '}'
        enabled = 'e.productReleaseBusy()' + suffix
        if enabled not in body:
            body = replace_once(body, 'e.productReleaseBusy(true)' + suffix, enabled)
    return body


def production_version_login(body):
    marker = 't.prototype.handleProductVersionResponse=function(data)'
    if marker in body:
        return body
    anchor = 't.prototype.handleClickBack=function(){'
    helper = marker + '''{
        var loginRequired=data&&data.obj&&data.obj.reauthenticationRequired===true;
        if(loginRequired||(typeof data==="string"&&data.indexOf('id="loginForm"')>=0)){
            return this.$confirm("请重新登录 TheOne，登录后再选择版本并提交。","生产发布需要登录",{
                confirmButtonText:"去登录",cancelButtonText:"取消",type:"warning"
            }).then(function(){window.location.assign("/theone-web/login")},function(){});
        }
        if(data&&Number(data.code)===200){
            this.$message({message:"部署成功",type:"success"});
            this.rollVersionDialogVisible=false;
        }else{
            this.$message({message:data&&data.massage||"生产部署提交失败",type:"error"});
        }
    },'''
    response = ('case 1:return t=s.sent(),200===t.data.code?(this.$message({message:"部署成功",type:"success"}),'
                'this.rollVersionDialogVisible=!1):this.$message({message:t.data.massage,type:"error"}),[2]')
    body = replace_once(body, anchor, helper + anchor)
    return replace_once(body, response, 'case 1:return t=s.sent(),this.handleProductVersionResponse(t.data),[2]')


def integrate(root):
    index = (root / 'index.html').read_text()
    bootstrap, = set(re.findall(r'js/app\.[a-f0-9]+\.js', index))
    boot = (root / bootstrap).read_text()
    assets = {}
    for chunk, edit in ((EDIT, edit_form),
                        (CARD, lambda body: production_version_login(
                            production_lifecycle_card(simulation_lifecycle_card(product_card(card(body)))))),
                        (DETAIL, details)):
        active, = set(re.findall(r'js/' + chunk + r'\.[a-f0-9]+\.js', index))
        old = (root / active).read_text()
        body = edit(old)
        if body == old:
            continue
        name = 'js/' + chunk + '.' + hashlib.sha256(body.encode()).hexdigest()[:8] + '.js'
        pattern = r'("?' + chunk + r'"?\s*:\s*")' + re.escape(active.split('.')[-2]) + r'(")'
        boot, count = re.subn(pattern, lambda match: match[1] + name.split('.')[-2] + match[2], boot)
        if count != 1:
            raise ValueError('Unexpected chunk manifest: ' + chunk)
        index = index.replace(active, name)
        assets[name] = body
    if assets:
        name = 'js/app.' + hashlib.sha256(boot.encode()).hexdigest()[:8] + '.js'
        index = index.replace(bootstrap, name)
        assets[name] = boot
    return index, assets
