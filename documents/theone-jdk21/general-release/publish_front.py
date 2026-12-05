"""Publish the app-type JDK selector and build link in the cloned Vue assets."""
import hashlib
import re

SAVE_SUBMIT_END = ('this.isSubmiting=!1,[3,5];case 5:return[2]}})})},t.prototype.',
                   '[3,5];case 5:return this.isSubmiting=!1,[2]}})})},t.prototype.')


def replace_once(body, old, new):
    if body.count(old) != 1:
        raise ValueError('Unexpected Vue render anchor: '+old)
    return body.replace(old,new,1)


def integrate(root):
    index=(root/'index.html').read_text()
    bootstrap,=set(re.findall(r'js/app\.[a-f0-9]+\.js',index))
    boot=(root/bootstrap).read_text()
    rules={
        '1d8f600a': ('String(e.form.appId||e.appId)==="1916"?', 'e.form.appType==="app"?'),
        '3124f288': ('e.form.appName==="app-api-jdk21-lab"&&e.form.appType==="app"?', 'e.form.appType==="app"?'),
        '6bf975c2': ('e.form.appName==="app-api-jdk21-lab"&&e.form.appType==="app"?', 'e.form.appType==="app"?'),
        '81bf0f0a': ('e.addForm.appName==="app-api-jdk21-lab"&&e.addForm.appType==="app"?', 'e.addForm.appType==="app"?'),
        'f5ed7106': ('(String(e.form.appId||e.appId)==="1916"||(String(e.form.appId||e.appId)==="1532"&&String(e.form.id||e.id)==="18557")||(String(e.form.appId||e.appId)==="1433"&&String(e.form.id||e.id)==="18556"))?',
                     '(e.form.appType==="app"||(String(e.form.appId||e.appId)==="1532"&&String(e.form.id||e.id)==="18557"))?'),
        '6c9f8f7a': ('String(e.id)==="1532"?a("a",{staticClass:"el-button el-button--default el-button--mini",attrs:{href:"/theone-web/ops/jdk21/phoenix-order"}},[e._v("JDK 21 TEST 构建")]):e._e(),',
                     '(e.detailInfo.appType==="app"||String(e.id)==="1532")?a("a",{staticClass:"el-button el-button--default el-button--mini",attrs:{href:"/theone-web/ops/jdk21/build?appId="+encodeURIComponent(e.id)+(String(e.id)==="1532"?"&configId=18557":"")}},[e._v("JDK 21 构建")]):e._e(),'),
    }
    assets={}
    for chunk,(before,after) in rules.items():
        save_handler=chunk in {'1d8f600a','3124f288','6bf975c2','f5ed7106'}
        instance_edit=chunk=='f5ed7106'
        chunk='chunk-'+chunk
        old,=set(re.findall(r'js/'+chunk+r'\.[a-f0-9]+\.js',index))
        body=(root/old).read_text()
        if after not in body:
            body=replace_once(body,before,after)
        if save_handler and 'jdkSaveResult' not in body:
            body=replace_once(body,'case 3:return e.sent(),this.$message({message:"保存成功！"',
                              'case 3:var jdkSaveResult=e.sent();if(this.form.jdkVersion==="JDK21"&&jdkSaveResult.data&&jdkSaveResult.data.code===511)'
                              'return this.$message({message:jdkSaveResult.data.massage,type:"error"}),[3,5];return this.$message({message:"保存成功！"')
        if instance_edit:
            old_condition='if(this.form.jdkVersion==="JDK21"&&jdkSaveResult.data&&jdkSaveResult.data.code===511)'
            new_condition='if(jdkSaveResult.data&&jdkSaveResult.data.code===511)'
            if new_condition not in body:
                body=replace_once(body,old_condition,new_condition)
        if save_handler:
            start=body.index('prototype.handleSubmit=')
            end=body.index('},t.prototype.',start)+len('},t.prototype.')
            submit=body[start:end]
            before_end,after_end=SAVE_SUBMIT_END
            if after_end not in submit:
                body=body[:start]+replace_once(submit,before_end,after_end)+body[end:]
        digest=hashlib.sha256(body.encode()).hexdigest()[:8]
        new='js/'+chunk+'.'+digest+'.js'
        index=index.replace(old,new)
        old_digest=old.split('.')[-2]
        pattern=r'("?'+re.escape(chunk)+r'"?\s*:\s*")'+old_digest+r'(")'
        boot,count=re.subn(pattern,lambda match:match[1]+digest+match[2],boot)
        if count!=1:
            raise ValueError('Unexpected Vue chunk manifest for '+chunk)
        assets[new]=body
    boot_name='js/app.'+hashlib.sha256(boot.encode()).hexdigest()[:8]+'.js'
    assets[boot_name]=boot
    return index.replace(bootstrap,boot_name),assets
