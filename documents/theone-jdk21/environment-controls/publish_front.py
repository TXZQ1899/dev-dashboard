"""Add an app-scoped control card to the compiled TEST pane in the Vue copy."""
import hashlib
import re


def integrate(index, detail, bootstrap, body, boot):
    anchor='a("el-tab-pane",{attrs:{label:"测试环境"}},[a("div",{staticClass:"project-wrap-2"}'
    embed=('String(e.$route.query.id)==="1532"?a("iframe",{'
           'attrs:{src:"/theone-web/ops/jdk21/phoenix-order/environment",title:"phoenix-order JDK 21 测试环境",'
           'height:"179",width:"100%",frameborder:"0"},staticStyle:{display:"block",border:"0"}'
           '}):e._e(),')
    if body.count(anchor)!=1:
        raise ValueError('Vue TEST panel anchor changed')
    boundary=len('a("el-tab-pane",{attrs:{label:"测试环境"}},[')
    body=body.replace(anchor,anchor[:boundary]+embed+anchor[boundary:])
    detail_chunk, old_digest, _=detail.split('/')[-1].split('.')
    name='js/'+detail_chunk+'.'+hashlib.sha256(body.encode()).hexdigest()[:8]+'.js'
    updated_digest=name.split('.')[-2]
    mapping=r'("?' + re.escape(detail_chunk) + r'"?\s*:\s*")'+re.escape(old_digest)+r'(")'
    new_boot,count=re.subn(mapping,lambda m:m.group(1)+updated_digest+m.group(2),boot)
    if count!=1:
        raise ValueError('Unexpected Vue chunk manifest')
    boot_name='js/app.'+hashlib.sha256(new_boot.encode()).hexdigest()[:8]+'.js'
    return index.replace(detail,name).replace(bootstrap,boot_name), {name:body,boot_name:new_boot}
