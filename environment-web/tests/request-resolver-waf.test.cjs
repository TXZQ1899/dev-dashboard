const { test } = require('node:test');
const assert = require('node:assert/strict');

const input = () => ({
  devops: { apps: [] }, repositories: { repos: [] }, ecs: { instances: [] }, jumpserver: { assets: [] },
  nat: { available: false }, clb: { available: false }, eip: { records: [] },
  dns: { records: [{ id: 'dns1', name: 'app.example.com', zone: 'example.com', type: 'CNAME', value: 'edge.example.net', status: '启用' }] },
  waf: { available: true, tenants: [{tenantId:'tenant-a', region:'', apiVersion:'2019-09-10', coverage:'waf2-mainland-default-resource-group'}], instances: [{ id: 'app.example.com', domain: 'app.example.com', resourceKey: 'tenant-a/waf/app',
    tenantId: 'tenant-a', accountId: '123', instanceId: 'waf-1', AccessType: 'waf-cloud-dns', Cname: 'edge.example.net',
    SourceIps: ['192.0.2.10'], HttpPort: [80], HttpsPort: [443], HttpsRedirect: 0, HttpToUserIp: 0, observedAt: '2026-11-30T00:00:00Z' }] },
});
async function trace(data, url = 'http://app.example.com/sys/uaa/') {
  const { buildValidatedTopology } = await import('../lib/topology/topology-builder.ts');
  const { resolveRequestPath, createDefaultResolverRegistry } = await import('../lib/topology/request/index.ts');
  const { topology, validation } = buildValidatedTopology(data);
  assert.equal(validation.valid, true);
  return { topology, result: resolveRequestPath(url, topology, { registry: createDefaultResolverRegistry() }) };
}
test('WAF origin is shown with source evidence and unknown port remains unresolved', async () => {
  const { topology, result } = await trace(input());
  const p = result.paths.find(p => p.nodes.some(n => n.type === 'WAF_ORIGIN'));
  assert.ok(p);
  assert.deepEqual(p.nodes.map(n => n.type), ['DOMAIN', 'DOMAIN', 'WAF', 'WAF_ORIGIN']);
  assert.equal(p.nodes.at(-1).label, '192.0.2.10');
  assert.notEqual(p.status, 'RESOLVED');
  assert.ok(p.warnings.some(w => w.includes('没有唯一可关联的 JumpServer 资产')));
  assert.ok(topology.edges.some(e => e.type === 'ROUTES_TO' && e.evidence.some(x => x.source === 'dns') && e.evidence.some(x => x.source === 'waf' && x.tenantId === 'tenant-a')));
});
test('disabled or different CNAME cannot produce a WAF hop', async () => {
  for (const mutate of [d => d.dns.records[0].status = '暂停', d => d.waf.instances[0].Cname = 'other.example.net']) {
    const data = input(); mutate(data);
    const { result } = await trace(data);
    assert.ok(result.paths.every(p => p.nodes.every(n => n.type !== 'WAF')));
  }
});
test('shared CNAME does not match another protected host', async () => {
  const data = input();
  data.dns.records.push({ id:'dns2', name:'other.example.com', zone:'example.com', type:'CNAME', value:'edge.example.net', status:'启用' });
  const { result } = await trace(data, 'http://other.example.com/path');
  assert.ok(result.paths.every(p => p.nodes.every(n => n.type !== 'WAF')));
});
test('unconfigured listening port does not reach origin', async () => {
  const { result } = await trace(input(), 'http://app.example.com:8080/path');
  assert.ok(result.paths.some(p => p.nodes.some(n => n.type === 'WAF')));
  assert.ok(result.paths.every(p => p.nodes.every(n => n.type !== 'WAF_ORIGIN')));
});
test('multiple WAF configurations remain ambiguous', async () => {
  const data = input(); data.waf.instances.push({ ...data.waf.instances[0], tenantId:'tenant-b', resourceKey:'tenant-b/waf/app', SourceIps:['192.0.2.11'] });
  const { result } = await trace(data);
  const paths = result.paths.filter(p => p.nodes.some(n => n.type === 'WAF_ORIGIN'));
  assert.equal(paths.length, 2);
  assert.ok(paths.every(p => p.confidence === 'AMBIGUOUS'));
});
test('Nginx proxy updates the request before matching WAF HTTP listener', async () => {
  const data = input();
  data.dns.records.push({ id:'entry', name:'front.example.com', zone:'example.com', type:'A', value:'10.0.0.1', status:'启用' });
  data.jumpserver.assets.push({ id:'asset-1', ip:'10.0.0.1', hostname:'proxy', inspection:{ nginxStatus:'complete', nginxRoutes:[{
    domains:['front.example.com'], listen:['443 ssl'], uri:'/sys/uaa/', directive:'proxy_pass',
    target:'http://app.example.com', upstream:'app.example.com', backends:[] }] } });
  const { result } = await trace(data, 'https://front.example.com/sys/uaa/example');
  const p = result.paths.find(p => p.nodes.some(n => n.type === 'WAF_ORIGIN'));
  assert.ok(p, JSON.stringify(result.warnings));
  assert.equal(p.effectiveRequest.scheme, 'http');
  assert.equal(p.effectiveRequest.port, 80);
  assert.equal(p.effectiveRequest.host, 'app.example.com');
  assert.ok(p.nodes.some(n => n.type === 'NGINX_ROUTE'));
  assert.equal(p.confidence, 'INFERRED');
});
test('topology generator loads WAF snapshot from the selected version', async () => {
  const fs = require('node:fs'); const os = require('node:os'); const path = require('node:path'); const cp = require('node:child_process');
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'waf-topology-'));
  try {
    const folder = path.join(root, 'lib'); fs.mkdirSync(folder);
    const data = input();
    const files = { devops:'snapshot.json', repositories:'repositories.json', dns:'dns-snapshot.json', waf:'waf-snapshot.json', eip:'eip-snapshot.json', nat:'nat-snapshot.json', ecs:'ecs-snapshot.json', clb:'clb-snapshot.json', jumpserver:'jumpserver-snapshot.json' };
    for (const [key, name] of Object.entries(files)) fs.writeFileSync(path.join(folder, name), JSON.stringify(data[key]));
    cp.execFileSync(process.execPath, [path.join(__dirname, '../scripts/generate-topology.mjs'), root], { stdio:'pipe' });
    const generated = JSON.parse(fs.readFileSync(path.join(root, 'outputs/topology/topology.json')));
    assert.ok(generated.nodes.some(n => n.type === 'WAF_ORIGIN' && n.label === '192.0.2.10'));
    const manifest = JSON.parse(fs.readFileSync(path.join(root, 'outputs/topology/inputs.json')));
    assert.equal(typeof manifest.sha256['waf-snapshot.json'], 'string');
  } finally { fs.rmSync(root, { recursive:true, force:true }); }
});

function addOrigin(data) {
  data.jumpserver.assets.push({ id:'origin-asset', ip:'192.0.2.10', hostname:'origin', inspection:{ nginxStatus:'complete', nginxRoutes:[
    { domains:['app.example.com'], listen:['80'], uri:'/sys/uaa', directive:'proxy_pass', target:'http://uaa-backend', upstream:'uaa-backend', backends:[{host:'uaa.example.com',port:'80',resolution:'hostname'}] },
    { domains:['app.example.com'], listen:['443 ssl'], uri:'/sys/uaa', directive:'proxy_pass', target:'http://wrong-backend', upstream:'wrong-backend', backends:[] }
  ] } });
  data.ecs.instances.push({ id:'i-origin', tenantId:'tenant-a', name:'origin', publicIps:['192.0.2.10'], privateIps:[] });
}
test('WAF origin reaches only the matching host and HTTP 80 Nginx route', async () => {
  const data = input(); addOrigin(data);
  const { result } = await trace(data);
  const p = result.paths.find(p => p.nodes.some(n => n.type === 'NGINX_ROUTE'));
  assert.ok(p, JSON.stringify(result.warnings));
  assert.ok(p.nodes.some(n => n.type === 'HOST' && n.identity.ip === '192.0.2.10'));
  assert.equal(p.nodes.find(n => n.type === 'NGINX_ROUTE').identity.target, 'http://uaa-backend');
  assert.equal(p.confidence, 'INFERRED');
  assert.ok(p.warnings.some(w => w.includes('默认规则')));
});
test('ambiguous asset and mismatched tenant never select an origin host', async () => {
  for (const change of [d => d.jumpserver.assets.push({ id:'other', ip:'192.0.2.10' }), d => d.ecs.instances[0].tenantId = 'different']) {
    const data = input(); addOrigin(data); change(data);
    const { result } = await trace(data);
    assert.ok(result.paths.some(p => p.nodes.some(n => n.type === 'WAF_ORIGIN')));
    assert.ok(result.paths.every(p => p.nodes.every(n => n.type !== 'HOST')));
  }
});
test('unsupported WAF origin protocol keeps host unresolved', async () => {
  const data = input(); addOrigin(data);
  const { result } = await trace(data, 'https://app.example.com/sys/uaa/');
  assert.ok(result.paths.every(p => p.nodes.every(n => n.type !== 'HOST')));
});

test('collected named upstream hostname continues through existing DNS with inferred host and port', async () => {
  const data = input(); addOrigin(data);
  data.dns.records.push({id:'uaa',name:'uaa.example.com',zone:'example.com',type:'A',value:'192.0.2.80',status:'启用'});
  const { result } = await trace(data);
  const p = result.paths.find(p => p.nodes.some(n => n.identity.name === 'uaa.example.com'));
  assert.ok(p, JSON.stringify(result.warnings));
  assert.equal(p.effectiveRequest.port, 80);
  assert.ok(p.warnings.some(w => w.includes('DNS view')));
});
test('hostname upstream with same name on multiple ports remains ambiguous', async () => {
  const data = input(); addOrigin(data);
  data.jumpserver.assets[0].inspection.nginxRoutes[0].backends.push({host:'uaa.example.com',port:'8080',resolution:'hostname'});
  data.dns.records.push({id:'uaa',name:'uaa.example.com',zone:'example.com',type:'A',value:'192.0.2.80',status:'启用'});
  const { result } = await trace(data);
  assert.ok(result.paths.every(p => p.nodes.every(n => n.identity.name !== 'uaa.example.com')));
  assert.ok(result.warnings.some(w => w.includes('multiple ports')));
});
test('unknown WAF API coverage does not infer the HTTP origin port', async () => {
  const data = input(); addOrigin(data); data.waf.tenants[0].apiVersion = '2021-10-01';
  const { result } = await trace(data);
  assert.ok(result.paths.every(p => p.nodes.every(n => n.type !== 'HOST')));
});

test('matching PID-backed process listener is used as evidence for the WAF origin port', async () => {
  const data = input(); addOrigin(data);
  data.jumpserver.assets[0].inspection.appPorts = [{app:'Nginx',kind:'Nginx',port:80,pids:[42],addresses:['*']}];
  const { result } = await trace(data);
  const path = result.paths.find(p => p.nodes.some(n => n.type === 'NGINX_ROUTE'));
  const step = path.steps.find(s => s.rule === 'waf:origin-host');
  assert.equal(step.confidence, 'INFERRED');
  assert.ok(step.evidence.some(e => e.source === 'jumpserver' && e.reference.includes('inspection.appPorts')));
  assert.ok(step.warnings.some(w => w.includes('进程观察显示 Nginx')));
  assert.ok(step.warnings.some(w => w.includes('仍未验证')));
});
test('inferred or differently bound process observations do not become listener proof', async () => {
  for (const listener of [{app:'Nginx',kind:'Nginx',port:80,pids:[],addresses:['*']}, {app:'Nginx',kind:'Nginx',port:80,pids:[42],addresses:['127.0.0.1']}]) {
    const data = input(); addOrigin(data); data.jumpserver.assets[0].inspection.appPorts = [listener];
    const { result } = await trace(data);
    const path = result.paths.find(p => p.nodes.some(n => n.type === 'NGINX_ROUTE'));
    const step = path.steps.find(s => s.rule === 'waf:origin-host');
    assert.ok(step.warnings.some(w => w.includes('未找到匹配的 Nginx 进程监听证据')));
    assert.ok(!step.evidence.some(e => e.reference.includes('inspection.appPorts')));
  }
});
