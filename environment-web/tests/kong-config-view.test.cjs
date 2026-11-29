const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const React = require('react');
const {renderToStaticMarkup} = require('react-dom/server');

const config = {gateway:'10.0.0.1',environment:'PRODUCT',observedAt:'2026-11-29T10:00:00Z',config:{
  services:[{id:'s1',name:'orders',host:'orders-up'}],
  routes:[{id:'r1',name:'orders-route',paths:['/api/orders'],service:{id:'s1'},hosts:true}],
  upstreams:[{id:'u1',name:'orders-up'}],targets:{u1:[{target:'192.0.2.1:8080',weight:100}]},
}};
function render(tab,search='',data=config) {
  let index = 0;
  const states = [data,'',tab,search,1];
  const sandbox={exports:{},require(id){
    if (id==='react') return {...React,useState:()=>[states[index++],()=>{}],useEffect:()=>{},useMemo:fn=>fn()};
    if (id==='react/jsx-runtime') return require(id);
    if (id==='@/lib/datetime') return {formatBeijingTime:value=>value};
    throw Error(id);
  }};
  vm.runInNewContext(ts.transpileModule(fs.readFileSync('app/deployment-units/kong-config/view.tsx','utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX}}).outputText,sandbox);
  return renderToStaticMarkup(React.createElement(sandbox.exports.KongConfigView,{unitId:'unit',gateway:'10.0.0.1'}));
}

test('displays and searches each cached configuration type',()=>{
  for (const [tab,search,expected] of [['services','orders','orders-up'],['routes','/api/orders','orders-route'],['upstreams','orders-up','u1'],['targets','192.0.2.1','192.0.2.1:8080']]) {
    const html=render(tab,search);
    assert.ok(html.includes(expected)); assert.ok(html.includes('匹配 1 条')); assert.ok(html.includes('缓存观察时间'));
  }
  assert.ok(render('targets','not-found').includes('没有匹配的配置'));
  assert.ok(render('services','',{...config,config:null,observedAt:null}).includes('尚无可用的完整配置缓存'));
});
