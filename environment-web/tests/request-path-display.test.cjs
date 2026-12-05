const {test} = require('node:test');
const assert = require('node:assert/strict');
const n=(id,type)=>({id,type});
const root=[n('domain','DOMAIN'),n('gateway','ENDPOINT')];
const backend=[...root,n('route','NGINX_ROUTE'),n('backend','ENDPOINT')];
const steps=nodes=>nodes.map(node=>({resolver:node.type,rule:node.id}));
const foundNodes=[...backend,n('deploy','DEPLOYMENT'),n('app','APPLICATION')];
const found={status:'RESOLVED',nodes:foundNodes,steps:steps(foundNodes)};
const firstNodes=[...root,n('host','HOST')];
const firstPartial={status:'PARTIAL',reason:'no-candidate',nodes:firstNodes,steps:steps(firstNodes)};
const backendNodes=[...backend,n('backend-host','HOST')];
const backendPartial={status:'PARTIAL',reason:'no-candidate',nodes:backendNodes,steps:steps(backendNodes)};
const otherNodes=[...root,n('route','NGINX_ROUTE'),n('other-backend','ENDPOINT'),n('other-host','HOST')];
const otherPartial={status:'PARTIAL',reason:'no-candidate',nodes:otherNodes,steps:steps(otherNodes)};
test('hides only duplicate dead ends covered by the same path to an application',async()=>{
 const {visibleRequestPaths}=await import('../lib/topology/request-path-display.ts');
 const paths=[found,firstPartial,backendPartial,otherPartial];
 assert.deepEqual(visibleRequestPaths(paths).map(x=>x.index),[0,3]);
 assert.equal(paths.length,4);
});
test('retains distinct prefixes, other stop reasons, and unrepresented downstream branches',async()=>{
 const {visibleRequestPaths}=await import('../lib/topology/request-path-display.ts');
 const paths=[found,
  {...backendPartial,reason:'max-depth'},
  {...backendPartial,nodes:[...backend,n('other-route','NGINX_ROUTE')]},
  {...backendPartial,nodes:[n('different','DOMAIN'),...backend.slice(1),n('backend-host','HOST')]},
  {status:'PARTIAL',reason:'no-candidate',nodes:[n('domain','DOMAIN')],steps:steps([n('domain','DOMAIN')])},
  {...backendPartial,steps:backendPartial.steps.map((step,i)=>i===1?{...step,rule:'different-rule'}:step)},
 ];
 assert.deepEqual(visibleRequestPaths(paths).map(x=>x.index),[0,1,2,3,4,5]);
});
test('does not hide partial paths when no application path exists',async()=>{
 const {visibleRequestPaths}=await import('../lib/topology/request-path-display.ts');
 assert.deepEqual(visibleRequestPaths([firstPartial,backendPartial]).map(x=>x.index),[0,1]);
});
