const {test} = require('node:test');
const assert = require('node:assert/strict');

function fixture() {
  const app = (id,name) => ({id,name,port:'7009',http:'/',envs:{PRODUCT:[{ip:'192.0.2.10',port:'7009',deploy:'d1',status:'成功'}]}});
  return {devops:{apps:[app('1','sys-uaa'),app('2','online-search')]},repositories:{repos:[]},dns:{records:[]},eip:{records:[]},nat:{available:false},clb:{available:false},ecs:{instances:[]},
    jumpserver:{assets:[{id:'asset-1',ip:'192.0.2.10',inspection:{checkedAt:'2026-11-30T00:00:00Z',processStatus:'complete',
      processes:[{pid:6995,kind:'Tomcat',ports:[7009],command:'java -Danchor.domainName=sys-uaa -Dcatalina.base=/opt/apache-tomcat_sys-uaa org.apache.catalina.startup.Bootstrap'}],
      appPorts:[{app:'Tomcat',kind:'Tomcat',port:7009,addresses:['*'],pids:[6995]}]}}]}};
}
async function run(data) {
  const {buildValidatedTopology}=await import('../lib/topology/topology-builder.ts');
  const {resolveRequestPath,ResolverRegistry,DeploymentResolver}=await import('../lib/topology/request/index.ts');
  const {topology,validation}=buildValidatedTopology(data);assert.equal(validation.valid,true);
  const endpoint=topology.nodes.find(n=>n.id==='endpoint:192.0.2.10:7009:unknown');
  const trace=resolveRequestPath({host:'test.example',port:7009,environment:'PRODUCT'},topology,{registry:new ResolverRegistry().register(new DeploymentResolver()),start:endpoint});
  return {endpoint,trace,apps:trace.paths.flatMap(p=>p.nodes.filter(n=>n.type==='APPLICATION').map(n=>n.label)).sort()};
}

function unrecordedPortFixture() {
  const data = fixture();
  const [app, neighbor] = data.devops.apps;
  app.port = app.envs.PRODUCT[0].port = '';
  app.repository = 'https://codeup.example.com/test/sys-uaa.git';
  data.repositories.repos.push({id: 'repo-1', url: app.repository, name: 'sys-uaa'});
  neighbor.port = neighbor.envs.PRODUCT[0].port = '7010';
  const inspection = data.jumpserver.assets[0].inspection;
  inspection.processes[0].command = inspection.processes[0].command.replace('apache-tomcat_sys-uaa ', 'apache-tomcat_sys-uaa_12345 ');
  data.jumpserver.assets.push({id: 'ingress', ip: '192.0.2.20', inspection: {
    nginxStatus: 'complete',
    nginxRoutes: [{domains: ['test.example'], listen: ['80'], uri: '/api/', context: 'http', directive: 'proxy_pass',
      target: 'http://192.0.2.10:7009/api/', upstream: '192.0.2.10:7009',
      backends: [{host: '192.0.2.10', port: '7009', resolution: 'ip'}]}],
  }});
  return data;
}

async function resolveProxyRequest(data, environment = 'PRODUCT') {
  const {buildValidatedTopology} = await import('../lib/topology/topology-builder.ts');
  const {createDefaultResolverRegistry, resolveRequestPath} = await import('../lib/topology/request/index.ts');
  const {topology, validation} = buildValidatedTopology(data);
  assert.equal(validation.valid, true);
  const start = topology.nodes.find(n => n.id === 'host:192.0.2.20');
  assert.ok(start);
  const trace = resolveRequestPath({raw: 'http://test.example/api/orders', environment}, topology,
    {start, registry: createDefaultResolverRegistry()});
  return trace.paths;
}

test('Nginx backend resolves a Tomcat deployment with a suffixed instance name and no DevOps port', async () => {
  const paths = await resolveProxyRequest(unrecordedPortFixture());
  const path = paths.find(p => p.nodes.some(n => n.type === 'APPLICATION' && n.label === 'sys-uaa'));
  assert.ok(path, 'the request reaches the application owning the Tomcat listener');
  const deployment = path.nodes.find(n => n.type === 'DEPLOYMENT');
  const step = path.steps.find(s => s.resolver === 'DeploymentResolver');
  assert.equal(deployment.identity.port, 'unknown');
  assert.equal(path.status, 'RESOLVED');
  assert.equal(step.confidence, 'INFERRED');
  assert.ok(step.evidence.some(e => e.detail.includes('PID 6995 directly listens')));
});

test('unrecorded-port fallback requires matching environment, an undeclared port and agreeing process markers', async () => {
  const differentPort = unrecordedPortFixture();
  differentPort.devops.apps[0].envs.PRODUCT[0].port = '7021';
  const conflictingName = unrecordedPortFixture();
  const process = conflictingName.jumpserver.assets[0].inspection.processes[0];
  process.command = process.command.replace('sys-uaa_12345', 'sys-uaa_other');
  const unknownPid = unrecordedPortFixture();
  unknownPid.jumpserver.assets[0].inspection.appPorts[0].pids = [];
  const variants = [[unrecordedPortFixture(), 'TEST'], [differentPort], [conflictingName], [unknownPid]];
  for (const [data, environment] of variants) {
    const paths = await resolveProxyRequest(data, environment);
    assert.ok(paths.some(p => p.nodes.some(n => n.id === 'endpoint:192.0.2.10:7009:http')));
    assert.ok(paths.every(p => p.nodes.every(n => n.type !== 'APPLICATION')));
  }
});

test('unrecorded-port fallback preserves multiple matching deployments as ambiguous', async () => {
  const data = unrecordedPortFixture();
  data.devops.apps[0].envs.PRODUCT.push({...data.devops.apps[0].envs.PRODUCT[0], deploy: 'd2'});
  const paths = await resolveProxyRequest(data);
  const candidates = paths.filter(p => p.nodes.some(n => n.type === 'APPLICATION'));
  assert.equal(candidates.length, 2);
  assert.ok(candidates.every(p => p.confidence === 'AMBIGUOUS'));
});

test('a declared endpoint match takes precedence over a Tomcat deployment with no port', async () => {
  const data = unrecordedPortFixture();
  data.devops.apps[1].envs.PRODUCT[0].port = '7009';
  const paths = await resolveProxyRequest(data);
  const apps = paths.flatMap(p => p.nodes.filter(n => n.type === 'APPLICATION').map(n => n.label));
  assert.deepEqual(apps, ['online-search']);
});

test('PID-owned Tomcat listener with agreeing process markers resolves the unique application',async()=>{
  const {endpoint,trace,apps}=await run(fixture());
  assert.deepEqual(apps,['sys-uaa']);
  assert.equal(endpoint.attributes.runtimeTomcatIdentity.pid,6995);
  assert.ok(endpoint.evidence.some(e=>e.detail.includes('Tomcat instance and anchor domain agree on sys-uaa')));
  assert.equal(trace.paths[0].confidence,'INFERRED');
});
test('conflicting or incomplete process and listener evidence retains both deployments',async()=>{
  const variations=[
    d=>d.jumpserver.assets[0].inspection.processes[0].command=d.jumpserver.assets[0].inspection.processes[0].command.replace('domainName=sys-uaa','domainName=online-search'),
    d=>d.jumpserver.assets[0].inspection.appPorts[0].pids=[],
    d=>d.jumpserver.assets[0].inspection.appPorts[0].addresses=['127.0.0.1'],
    d=>d.jumpserver.assets[0].inspection.processes[0].ports=[8080],
    d=>d.jumpserver.assets[0].inspection.processStatus='partial',
    d=>d.jumpserver.assets[0].inspection.appPorts.push({app:'unknown',kind:'未知',port:7009,addresses:['*'],pids:[]}),
    d=>d.jumpserver.assets.push({id:'asset-2',ip:'192.0.2.10',inspection:{}}),
  ];
  for (const change of variations) { const data=fixture();change(data);const r=await run(data);assert.deepEqual(r.apps,['online-search','sys-uaa']);assert.ok(r.trace.paths.every(p=>p.confidence==='AMBIGUOUS')); }
});
test('matching process name shared by multiple deployment records stays ambiguous',async()=>{
  const data=fixture();data.devops.apps.push({...data.devops.apps[0],id:'3'});
  const r=await run(data);assert.deepEqual(r.apps,['online-search','sys-uaa','sys-uaa']);assert.ok(r.trace.paths.every(p=>p.confidence==='AMBIGUOUS'));
});
