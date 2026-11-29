const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const React = require('react');
const { renderToStaticMarkup } = require('react-dom/server');

function render(state, remote={}, configSchedule=null) {
  let index=0;
  const sandbox={exports:{},require(id) {
    if(id==='react') return {...React,useState:value=>{const n=index++;return [n===0 ? state : n===1 ? state?.config || null : n===6 ? remote : n===7 ? configSchedule : value,()=>{}]},useEffect:()=>{},useRef:value=>({current:value})};
    if(id==='react/jsx-runtime') return require(id);
    if(id==='next/link') return {__esModule:true,default:({children,...props})=>React.createElement('a',props,children)};
    if(id==='@/components/shell') return {Shell:({children})=>children};
    if(id==='@/components/ui/button') return {Button:({children,variant,...props})=>React.createElement('button',props,children)};
    if(id==='@/lib/datetime') return {formatBeijingTime:value=>value || '—'};
    return {};
  }};
  vm.runInNewContext(ts.transpileModule(fs.readFileSync('app/settings/tasks/page.tsx','utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX,esModuleInterop:true}}).outputText,sandbox);
  return renderToStaticMarkup(React.createElement(sandbox.exports.default));
}

test('Kong configuration schedule shows gateway observation and failure',()=>{
  const config={enabled:false,retentionMonths:2,rateBytesPerSecond:262144,intervalMinutes:30,minuteOffset:20};
  const html=render({config,history:[],gateways:[]},{},{nextRunAt:'2026-11-29T15:30:00+08:00',gateways:[{environment:'TEST',ip:'10.179.2.144',status:'failed',message:'读取失败，保留旧缓存',observedAt:'2026-11-29T14:00:00+08:00'}]});
  for(const value of ['Kong 配置缓存同步','每 30 分钟','10.179.2.144','读取失败，保留旧缓存','14:00','15:30']) assert.ok(html.includes(value),value);
});

test('scheduled Kong tasks show status, retention and cached file metadata',()=>{
  const config={enabled:true,retentionMonths:2,rateBytesPerSecond:262144,intervalMinutes:30,minuteOffset:20};
  const html=render({config,nextRunAt:'2026-11-27T00:20:00+08:00',history:[],gateways:[{ip:'10.58.16.5',status:'partial',message:'等待续传',files:[{name:'2026-11-26.gz',kind:'daily',day:'2026-11-26',source:'access.log-20261127.gz',retentionUntil:'2027-01-27',size:1024,status:'available'}]}]});
  for(const value of ['10.58.16.5','等待续传','2026-11-26.gz','2027-01-27','access.log-20261127.gz','按日归档','2 个月','00:20']) assert.ok(html.includes(value),value);
  assert.match(html,/<a href="\/settings">返回 Settings<\/a>/);
  for(const value of ['容器内文件','删除选中文件','查看服务器日志目录','只读查看']) assert.ok(html.includes(value),value);
  assert.match(html,/<table class="kong-files-table">/);
  assert.match(html,/<th scope="col">文件<\/th>/);
  assert.match(html,/<button[^>]*>保存设置<\/button>/);
  assert.ok(html.includes('已保存状态'));assert.ok(html.includes('已开启'));
});


test('active log is first and daily filenames descend',()=>{
  const config={enabled:true,retentionMonths:2,rateBytesPerSecond:262144,intervalMinutes:30,minuteOffset:20};
  const files=[{name:'2026-11-26.gz',kind:'daily'},{name:'access.log',kind:'active'},{name:'2026-11-27.gz',kind:'daily'}].map(file=>({...file,status:'available'}));
  const html=render({config,history:[],gateways:[{ip:'10.58.16.5',files}]});
  const active=html.indexOf('kong-file-name">access.log');
  const newer=html.indexOf('kong-file-name">2026-11-27.gz');
  const older=html.indexOf('kong-file-name">2026-11-26.gz');
  assert.ok(active >= 0 && active < newer && newer < older);
});


test('remote directory puts access.log before newer and older archives',()=>{
  const config={enabled:true,retentionMonths:2,rateBytesPerSecond:262144,intervalMinutes:30,minuteOffset:20};
  const files=['access.log-20261126.gz','access.log-20261127.gz','access.log'].map(name=>({name,kind:'file',size:10,mtimeNs:1}));
  const html=render({config,history:[],gateways:[{ip:'10.58.16.5',files:[]}]},{'10.58.16.5':{path:'/logs',observedAt:'2026-11-27',total:3,errors:0,truncated:false,files}});
  const active=html.indexOf('kong-file-name">access.log</td>');
  const newer=html.indexOf('kong-file-name">access.log-20261127.gz</td>');
  const older=html.indexOf('kong-file-name">access.log-20261126.gz</td>');
  assert.ok(active >= 0 && active < newer && newer < older);
});
