/* eslint-disable typescript/no-require-imports -- Node test harness uses CommonJS, matching the existing suite. */
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const React = require('react');
const { renderToStaticMarkup } = require('react-dom/server');

const SOURCE = 'app/topology/page.tsx';
const SHELL = 'components/shell.tsx';

function renderPage() {
  const sandbox = {
    exports: {},
    require: (id) => {
      if (id === 'react')
        return { ...React, useState: (v) => [v, () => {}] };
      if (id === 'react/jsx-runtime') return require(id);
      if (id === '@/components/shell') return { Shell: ({ children }) => children };
      if (id === 'lucide-react') return new Proxy({}, { get: () => () => null });
      if (id.includes('input'))
        return { Input: (props) => React.createElement('input', props) };
      if (id.includes('button'))
        return {
          Button: ({ children, ...rest }) =>
            React.createElement('button', rest, children),
        };
      return {};
    },
  };
  vm.runInNewContext(
    ts.transpileModule(fs.readFileSync(SOURCE, 'utf8'), {
      compilerOptions: {
        target: ts.ScriptTarget.ES2022,
        module: ts.ModuleKind.CommonJS,
        jsx: ts.JsxEmit.ReactJSX,
        esModuleInterop: true,
      },
    }).outputText,
    sandbox,
  );
  return renderToStaticMarkup(React.createElement(sandbox.exports.default));
}

test('path explorer page queries the runtime API with kind, query and filters', () => {
  const source = fs.readFileSync(SOURCE, 'utf8');
  assert.match(source, /fetch\('\/api\/topology\/path\?' \+ params\.toString\(\)/);
  assert.match(source, /new URLSearchParams\(\{ kind, q: query\.trim\(\), maxDepth \}\)/);
  assert.match(source, /if \(target\) params\.set\('to', target\)/);
  assert.match(source, /if \(environment\) params\.set\('env', environment\)/);
  assert.match(source, /<form className="resource-filters" onSubmit=\{search\}>/);
  for (const label of ['查询模式', '查询起点类型', '目标节点类型', '环境过滤', '最大深度']) {
    assert.match(source, new RegExp(`aria-label="${label}"`), `缺少 ${label} 控件`);
  }
  // The query input label switches with the mode (chain / request / nginx / paths).
  assert.match(source, /aria-label=\{mode === 'chain' \? '域名' : mode === 'request' \? 'URL 或域名' : mode === 'nginx' \? 'Nginx location URI' : '域名、应用名或 IP'\}/);
});

test('path explorer page defaults each kind to the documented target direction', () => {
  const source = fs.readFileSync(SOURCE, 'utf8');
  assert.match(
    source,
    /const DEFAULT_TARGETS: Record<Kind, string> = \{\s*domain: 'APPLICATION',\s*application: 'HOST',\s*host: 'APPLICATION',\s*\}/,
  );
  assert.match(source, /未指定目标类型时按默认方向查询：域名 → 应用、应用 → 主机、主机 → 应用。/);
  assert.match(source, /GLOBAL 连边在任何环境过滤下都会保留/);
});

test('path explorer page renders full paths, confidence, evidence and diagnostics', () => {
  const source = fs.readFileSync(SOURCE, 'utf8');
  assert.match(source, /path\.steps\.map\(\(step, position\)/);
  assert.match(source, /step\.edge\.evidence\.length/);
  assert.match(source, /链路置信度 \{confidenceLabel\(path\.confidence\)\}/);
  assert.match(source, /包含未解析节点/);
  assert.match(source, /result\.gaps\.map\(\(gap\)/);
  assert.match(source, /result\.reachableTypes\.length > 0/);
  assert.match(source, /查看逐段证据/);
});

test('path explorer is reachable from the sidebar navigation', () => {
  const shell = fs.readFileSync(SHELL, 'utf8');
  assert.match(shell, /<Route size=\{18\} \/>\s*拓扑路径查询/);
  assert.match(shell, /className=\{active === 'topology' \? 'active' : ''\} href="\/topology"/);
  assert.match(shell, /active === 'topology' \? '拓扑路径查询'/);
});

test('topology page only offers the request chain mode and defaults to it', () => {
  const source = fs.readFileSync(SOURCE, 'utf8');
  // The mode dropdown only contains the request chain mode.
  assert.doesNotMatch(source, /\['chain', '域名落点链路（推荐域名）'\]/);
  assert.doesNotMatch(source, /\['paths', '通用路径遍历'\]/);
  assert.match(source, /\['request', '请求链路（URL 端到端）'\]/);

  const html = renderPage();
  assert.match(html, /拓扑路径查询/);
  assert.match(html, /TOPOLOGY PATH EXPLORER/);
  assert.match(html, /aria-label="查询模式"/);
  assert.match(html, /请求链路（URL 端到端）/);
  assert.doesNotMatch(html, /域名落点链路（推荐域名）/);
  assert.doesNotMatch(html, /通用路径遍历/);
  // Default mode is request: URL input, PRODUCT environment, 解析请求 button.
  assert.match(html, /aria-label="URL 或域名"/);
  assert.match(html, /placeholder="https:\/\/api\.example\.com\/order\/123"/);
  assert.match(html, /<option value="PRODUCT" selected="">/);
  assert.match(html, /解析请求/);
  // Path-mode-only controls are hidden in request mode.
  assert.doesNotMatch(html, /aria-label="目标节点类型"/);
  assert.doesNotMatch(html, /aria-label="最大深度"/);
  assert.match(html, /请求链路按完整 URL 端到端解析/);
});

test('domain chain mode queries the staged API and renders all five layers', () => {
  const source = fs.readFileSync(SOURCE, 'utf8');
  assert.match(source, /fetch\('\/api\/topology\/domain-chain\?' \+ params\.toString\(\)/);
  assert.match(source, /new URLSearchParams\(\{ q: query\.trim\(\) \}\)/);
  assert.match(source, /<ChainView chain=\{chain\} topology=\{chainData\.topology\} \/>/);
  for (const marker of [
    '① DNS 解析',
    '② EIP 入口绑定（NAT 网关 / ECS / CLB）',
    '③ Nginx 接入层',
    '④ Upstream 后端落点（IP+端口 → DevOps 应用）',
    '⑤ 拓扑缺口 / 提示',
    '未匹配到同 IP+端口的 DevOps 部署',
    '同机其他端口（仅供排查，不构成匹配）',
    'http/unknown 协议标签已按 IP+端口归一',
  ]) {
    assert.match(source, new RegExp(marker.replace(/[（）+]/g, '\\$&')), `缺少 ${marker}`);
  }
});

test('request view shows all upstreams and preserves process-backed path candidates', () => {
  const source = fs.readFileSync(SOURCE, 'utf8');
  assert.match(source, /nginxUpstreams\.map/);
  assert.match(source, /候选路径/);
  assert.match(source, /processEvidenceCount/);
  assert.match(source, /不能单独证明流量实际经过该端口或应用归属/);
});

test('request view renders every upstream and favors the PID-backed backend without hiding alternatives', () => {
  const sandbox = { exports: {}, require(id) {
    if (id === 'react') return React;
    if (id === 'react/jsx-runtime') return require(id);
    if (id === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (id === '@/lib/datetime') return { formatBeijingTime: value => value };
    if (id === '@/lib/topology/request-path-display') return require('../lib/topology/request-path-display.ts');
    if (id === '@/lib/topology/nginx-proxy-target') return require('../lib/topology/nginx-proxy-target.ts');
    if (id.includes('button')) return { Button: ({ children }) => React.createElement('button', null, children) };
    if (id.includes('input')) return { Input: () => null };
    return {};
  }};
  const code = fs.readFileSync(SOURCE, 'utf8') + '\nexport { RequestView };\n';
  vm.runInNewContext(ts.transpileModule(code, {compilerOptions: {target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX}}).outputText, sandbox);
  const route = (id, host) => ({id, type:'NGINX_ROUTE', label:id, identity:{assetId:id,domains:[host],uri:'/sys/uaa',target:'http://up'}, attributes:{}});
  const upstream = name => ({id:'up-'+name,type:'UPSTREAM',label:name,identity:{name},attributes:{}});
  const makePath = (ip, observed) => {
    const nodes=[route('r1','front.example'),upstream('fsopuaa'),route('r2','uaa.example'),upstream('uaaserver'),
      {id:'end-'+ip,type:'ENDPOINT',label:ip+':7009',identity:{ip,port:'7009'},attributes:observed?{runtimePids:[7],runtimeAddresses:['*']}:{},evidence:observed?[{source:'jumpserver',reference:'inspection.appPorts'}]:[]},
      {id:'app-'+ip,type:'APPLICATION',label:'app-'+ip,identity:{}}];
    return {nodes,steps:nodes.map(n=>({resolver:'NginxResolver',rule:n.type==='UPSTREAM'?'nginx:upstream':'nginx:route',inputNodeIds:[],outputNodeIds:[n.id],confidence:'INFERRED',warnings:[],evidence:[]})),confidence:'INFERRED',status:'PARTIAL',terminalNodeId:null,warnings:[]};
  };
  const resolved = makePath('192.0.2.2',true);
  const duplicate = { ...resolved, status:'PARTIAL', reason:'no-candidate', nodes:[...resolved.nodes.slice(0,5),{id:'extra-host',type:'HOST'}] };
  const unmatched = makePath('192.0.2.3',false); unmatched.nodes = unmatched.nodes.slice(0,5); unmatched.reason = 'no-candidate';
  const request={query:{scheme:'http',host:'front.example',port:80,path:'/sys/uaa'},paths:[makePath('192.0.2.1',false),resolved,duplicate,unmatched],status:'PARTIAL',warnings:[]};
  const html=renderToStaticMarkup(React.createElement(sandbox.exports.RequestView,{request,topology:{id:'topology-test',generatedAt:'now'}}));
  assert.match(html,/upstream fsopuaa/); assert.match(html,/upstream uaaserver/);
  assert.match(html,/192\.0\.2\.1:7009/); assert.match(html,/192\.0\.2\.2:7009/);
  assert.match(html,/此端点有进程监听证据/); assert.match(html,/此端点无匹配进程监听证据/);
  assert.match(html,/已隐藏 1 条被完整应用路径覆盖的重复部分路径/);
  assert.match(html,/192\.0\.2\.3:7009/);
  assert.match(html,/停止于|候选路径/);

  const direct = makePath('192.0.2.1', false);
  direct.nodes[0].identity = { ...direct.nodes[0].identity, directive: 'proxy_pass', target: 'http://inner.example' };
  direct.nodes[1].attributes.recordedBackends = ['80', '443'].map(port => ({
    host: 'inner.example', port, resolution: 'hostname',
  }));
  const directHtml = renderToStaticMarkup(React.createElement(sandbox.exports.RequestView, {
    request: { ...request, paths: [direct] }, topology: { id: 'topology-test', generatedAt: 'now' },
  }));
  assert.match(directHtml, /直接代理目标 <code>http:\/\/inner\.example:80<\/code>/);
  assert.equal((directHtml.match(/正在读取配置归档/g) ?? []).length, 1);
});

test('request view lists every CLB backend endpoint and hides the unknown protocol suffix', () => {
  const sandbox = { exports: {}, require(id) {
    if (id === 'react') return React;
    if (id === 'react/jsx-runtime') return require(id);
    if (id === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (id === '@/lib/datetime') return { formatBeijingTime: value => value };
    if (id === '@/lib/topology/request-path-display') return require('../lib/topology/request-path-display.ts');
    if (id === '@/lib/topology/nginx-proxy-target') return require('../lib/topology/nginx-proxy-target.ts');
    if (id.includes('button')) return { Button: ({ children }) => React.createElement('button', null, children) };
    if (id.includes('input')) return { Input: () => null };
    return {};
  }};
  const code = fs.readFileSync(SOURCE, 'utf8') + '\nexport { RequestView };\n';
  vm.runInNewContext(ts.transpileModule(code, {compilerOptions: {target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX}}).outputText, sandbox);
  const node = (id, type, label, identity) => ({ id, type, label, identity: identity ?? {}, attributes: {}, evidence: [] });
  const clbStep = (rule, outputNodeIds, inputNodeIds) => ({
    resolver: 'ClbResolver', rule, inputNodeIds: inputNodeIds ?? [], outputNodeIds,
    confidence: 'EXACT', warnings: [], evidence: [],
  });
  const clb = node('clb:silk', 'CLB', 'silk_slb');
  const listener = node('clb-listener:silk:https:443', 'CLB_LISTENER', 'silk_slb https/443', { protocol: 'https', port: '443' });
  const group = node('clb-server-group:silk:default', 'SERVER_GROUP', 'thomascook_CN', { serverGroupId: 'default' });
  const backend147 = node('endpoint:10.58.6.147:80:unknown', 'ENDPOINT', '10.58.6.147:80:unknown', { ip: '10.58.6.147', port: '80', protocol: 'unknown' });
  const backend148 = node('endpoint:10.58.6.148:80:unknown', 'ENDPOINT', '10.58.6.148:80:unknown', { ip: '10.58.6.148', port: '80', protocol: 'unknown' });
  const clbSteps = [
    clbStep('clb:endpoint-ip', [clb.id]),
    clbStep('clb:listener', [listener.id], [clb.id]),
    clbStep('clb:default-group', [group.id], [listener.id]),
    // The shared backend step records both load-balanced candidates.
    clbStep('clb:backend', [backend147.id, backend148.id], [group.id]),
  ];
  const makeBranch = (backend, hostSuffix, file) => {
    const host = node(`host:${backend.identity.ip}`, 'HOST', backend.identity.ip, { ip: backend.identity.ip });
    const route = {
      id: `route:${hostSuffix}`, type: 'NGINX_ROUTE', label: `route:${hostSuffix}`,
      identity: { domains: ['silkapi.example.com'], uri: '/order/', target: 'http://orderapiserver/order/' },
      attributes: { files: [file] }, evidence: [],
    };
    const app = node(`app:fotour-orderapi:${hostSuffix}`, 'APPLICATION', 'fotour-orderapi');
    return {
      nodes: [clb, listener, group, backend, host, route, app],
      steps: [
        ...clbSteps,
        { resolver: 'NginxResolver', rule: 'nginx:host', inputNodeIds: [backend.id], outputNodeIds: [host.id], confidence: 'EXACT', warnings: [], evidence: [] },
        { resolver: 'NginxResolver', rule: 'nginx:route', inputNodeIds: [host.id], outputNodeIds: [route.id], confidence: 'EXACT', warnings: [], evidence: [] },
        { resolver: 'DeploymentResolver', rule: 'deployment:match', inputNodeIds: [route.id], outputNodeIds: [app.id], confidence: 'EXACT', warnings: [], evidence: [] },
      ],
      confidence: 'EXACT', status: 'RESOLVED', terminalNodeId: app.id, warnings: [],
    };
  };
  // The engine fans out one path per load-balanced backend; each host may run
  // a different Nginx config file.
  const path147 = makeBranch(backend147, '147', '/etc/nginx/conf.d/silkapi_147.conf');
  const path148 = makeBranch(backend148, '148', '/etc/nginx/conf.d/silkapi_148.conf');
  const request = { query: { scheme: 'https', host: 'silkapi.example.com', port: 443, path: '/order/booking' }, paths: [path147, path148], status: 'RESOLVED', warnings: [] };
  const html = renderToStaticMarkup(React.createElement(sandbox.exports.RequestView, { request, topology: { id: 'topology-test', generatedAt: 'now' } }));
  // Both load-balanced backends appear on the CLB backend line.
  assert.match(html, /10\.58\.6\.147:80、10\.58\.6\.148:80/);
  // Both Nginx hosts appear: the primary in the main order, the sibling as a branch.
  assert.match(html, /Nginx<\/strong> · 10\.58\.6\.147/);
  assert.match(html, /Nginx<\/strong> · 10\.58\.6\.148/);
  // Both per-host route config files are visible (configs may differ).
  assert.match(html, /silkapi_147\.conf/);
  assert.match(html, /silkapi_148\.conf/);
  assert.match(html, /分支路径/);
  // The trailing unknown protocol is stripped from endpoint labels.
  assert.doesNotMatch(html, /:unknown/);
});

test('request view groups equivalent Kong outcomes and retains a different gateway configuration', () => {
  const sandbox = { exports: {}, require(id) {
    if (id === 'react' || id === 'react/jsx-runtime') return require(id);
    if (id === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (id === '@/lib/datetime') return { formatBeijingTime: value => value };
    if (id === '@/lib/topology/request-path-display') return require('../lib/topology/request-path-display.ts');
    if (id === '@/lib/topology/nginx-proxy-target') return require('../lib/topology/nginx-proxy-target.ts');
    return {};
  }};
  const code = fs.readFileSync(SOURCE, 'utf8') + '\nexport { RequestView };\n';
  vm.runInNewContext(ts.transpileModule(code, {compilerOptions: {target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX}}).outputText, sandbox);
  const node = (id, type, label, identity = {}) => ({ id, type, label, identity });
  const endpoint = (ip, port) => node(`endpoint:${ip}:${port}:http`, 'ENDPOINT', `${ip}:${port}:http`, { ip, port, protocol: 'http' });
  const nginx = node('nginx', 'HOST', '10.179.4.42');
  const route = node('route', 'NGINX_ROUTE', 'route', { domains: ['apis.example.test'], uri: '/members', target: 'http://kong_servers' });
  const upstream = node('upstream', 'UPSTREAM', 'kong_servers');
  const gateways = [endpoint('10.179.4.73', 8000), endpoint('10.179.4.220', 8000)];
  const targets = [149, 150, 151, 152].map(ip => endpoint(`10.179.5.${ip}`, 7103));
  const app = node('app', 'APPLICATION', 'uc-online');
  const repo = node('repo', 'REPOSITORY', 'user-center');
  const step = (resolver, rule, input, outputs, extra = {}) => ({ resolver, rule, inputNodeIds: input ? [input.id] : [],
    outputNodeIds: outputs.map(n => n.id), confidence: 'INFERRED', warnings: [], evidence: [], ...extra });
  const path = (gateway, index, configurationKey = 'same') => {
    const target = targets[index];
    const deployId = String(18165 + index);
    const deploy = node(deployId, 'DEPLOYMENT', `uc-online PRODUCT ${deployId}`, { deployId, env: 'PRODUCT' });
    return { nodes: [nginx, route, upstream, gateway, target, deploy, app, repo],
      steps: [step('NginxResolver', 'nginx:host', null, [nginx]), step('NginxResolver', 'nginx:route', nginx, [route]),
        step('NginxResolver', 'nginx:upstream', route, [upstream]), step('NginxResolver', 'nginx:backend', upstream, gateways),
        step('KongResolver', 'kong:targets', gateway, targets, { configurationKey, warnings: ['matched route → service → upstream'] }),
        step('DeploymentResolver', 'deployment:endpoint:ip-port', target, [deploy]),
        step('DeploymentResolver', 'deployment:application', deploy, [app]), step('RepositoryResolver', 'repository:built-from', app, [repo])],
      confidence: 'INFERRED', status: 'RESOLVED', terminalNodeId: repo.id, warnings: [] };
  };
  const render = paths => renderToStaticMarkup(React.createElement(sandbox.exports.RequestView, {
    request: { query: { scheme: 'https', host: 'apis.example.test', port: 443, path: '/members' }, paths, status: 'RESOLVED', warnings: [] },
    topology: { id: 'topology-test', generatedAt: 'now' },
  }));
  const complete = gateways.flatMap(gateway => targets.map((_, index) => path(gateway, index)));
  const primary = complete[0];
  const host = node('backend-host', 'HOST', '10.179.5.149');
  const deadEnd = { ...primary, nodes: [...primary.nodes.slice(0, 5), host],
    steps: [...primary.steps.slice(0, 5), step('NginxResolver', 'nginx:host', targets[0], [host])],
    status: 'PARTIAL', terminalNodeId: null, reason: 'no-candidate' };
  const html = render([...complete, deadEnd]);
  assert.match(html, /<strong>Kong 网关<\/strong> · 10\.179\.4\.73:8000、10\.179\.4\.220:8000/);
  assert.match(html, /<strong>Kong<\/strong> · 10\.179\.5\.149:7103、10\.179\.5\.150:7103、10\.179\.5\.151:7103、10\.179\.5\.152:7103/);
  assert.match(html, /uc-online PRODUCT 18165、18166、18167、18168/);
  assert.doesNotMatch(html, /分支路径|<strong>Nginx<\/strong> · 10\.179\.(?:4\.(?:73|220)|5\.)/);
  const different = render([primary, path(gateways[1], 0, 'changed')]);
  assert.match(different, /分支路径[^<]+经 10\.179\.4\.220:8000/);
});
