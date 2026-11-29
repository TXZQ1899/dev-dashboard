const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const React = require('react');
const {renderToStaticMarkup} = require('react-dom/server');

function render({job = null, history = null, preview = null, activeId = null}) {
  const values = [job, history, '', false, activeId, preview, [], [], 300, 1, false, '', true];
  let index = 0;
  const sandbox = {exports: {}, URLSearchParams, require(id) {
    if (id === 'react') return {...React, useState: initial => [index < values.length ? values[index++] : initial, () => {}], useEffect: () => {}, useRef: value => ({current:value})};
    if (id === 'react/jsx-runtime') return require(id);
    if (id === '@/lib/datetime') return {formatBeijingTime: value => value || '—'};
    throw Error(id);
  }};
  vm.runInNewContext(ts.transpileModule(fs.readFileSync('components/environment-inspection.tsx','utf8'), {compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX}}).outputText,sandbox);
  return renderToStaticMarkup(React.createElement(sandbox.exports.EnvironmentInspection,{unitId:'unit',environment:'PRODUCT'}));
}

test('history lists scoped results and report links alongside new inspection selection', () => {
  const html=render({preview:{nodes:[]},history:{jobs:[{id:'old-1',startedAt:'2026-11-27',status:'partial',sourceVersion:'v1',selectedItems:['DNS'],reportReady:true},{id:'old-2',status:'failed',reportReady:false}],nextCursor:'old-2'}});
  for (const text of ['历史巡检记录','2026-11-27','部分完成','DNS','查看结果','下载报告','查看更多','开始巡检']) assert.ok(html.includes(text),text);
  assert.match(html,/environment-check\/download\?id=old-1/);
  assert.doesNotMatch(html,/environment-check\/download\?id=old-2/);
});

test('a historical result offers a new inspection and can return to an active job', () => {
  const old={job:{id:'old',status:'complete',environment:'PRODUCT',sourceVersion:'v1',items:[],nodes:[],events:[]}};
  assert.ok(render({job:old,history:{jobs:[],nextCursor:null}}).includes('开始新的巡检'));
  const active=render({job:old,activeId:'running',history:{jobs:[],nextCursor:null}});
  assert.ok(active.includes('查看正在进行的巡检'));
  assert.ok(!active.includes('开始新的巡检'));
});
