const { test } = require('node:test');
const assert = require('node:assert/strict');
const lib = import('../lib/api-monitoring.mjs');

test('classifies only the two requested application explanations as valid', async () => {
  const { validApi } = await lib;
  assert.equal(validApi({ '应用匹配说明': '进程匹配成功' }), true);
  assert.equal(validApi({ '应用匹配说明': '未能匹配应用' }), true);
  for (const value of ['', '端口未监听', '未能匹配应用、端口未监听']) assert.equal(validApi({ '应用匹配说明': value }), false);
});

test('groups by the full exported domain and preserves unknown and wildcard names', async () => {
  const { domainGroups } = await lib;
  const groups = domainGroups([{ 域名: 'm-trip.folidaymall.com' }, { 域名: 'other.m-trip.folidaymall.com' }, { 域名: '' }, { 域名: '*.folidaymall.com' }, { 域名: 'm-trip.folidaymall.com' }]);
  assert.equal(groups.length, 4);
  assert.equal(groups.find(group => group.domain === 'm-trip.folidaymall.com').rows.length, 2);
});

test('counts distinct known IPs and URIs, with static server taking precedence', async () => {
  const { groupStats, endpointIps } = await lib;
  assert.deepEqual(endpointIps('[2001:db8::1]:80 | 10.0.0.1:8001 | unknown'), ['2001:db8::1', '10.0.0.1']);
  const rows = [
    { URI: '/a', 'Nginx服务器IP': '10.0.0.1', '静态文件服务器IP+端口': '10.0.0.2:80', '服务IP+端口': '10.0.0.3:80', 'Kong Admin': '10.0.0.4:8001 | 10.0.0.4:8001' },
    { URI: '/a', 'Nginx服务器IP': '10.0.0.1', '服务IP+端口': '10.0.0.3:81', 'Kong Admin': '' },
    { URI: '/b', 'Nginx服务器IP': '10.0.0.5', '服务IP+端口': '', 'Kong Admin': '' },
  ];
  assert.deepEqual(groupStats(rows, 'frontend'), { uris: 2, servers: 3, nginx: 2, kong: 1 });
  assert.deepEqual(groupStats(rows, 'backend'), { uris: 2, servers: 1, nginx: 2, kong: 1 });
});

test('groups by application identity or unmatched endpoint without merging different ports', async () => {
  const { applicationGroups } = await lib;
  const groups = applicationGroups([
    { '应用ID': '1489', '应用名': 'merchant-api', '服务IP+端口': '10.0.0.1:80' },
    { '应用ID': '1489', '应用名': 'merchant-api', '服务IP+端口': '10.0.0.2:80' },
    { '应用ID': '', '服务IP+端口': '10.0.0.1:80' },
    { '应用ID': '', '服务IP+端口': '10.0.0.1:81' },
    { '应用ID': '', '服务IP+端口': '' },
  ]);
  assert.equal(groups.length, 4);
  assert.equal(groups.find(group => group.id === '1489').rows.length, 2);
  assert.ok(groups.some(group => group.endpoint === '10.0.0.1:80'));
});

test('environment uses endpoint and app ID, retaining ambiguous and unknown matches', async () => {
  const { environmentForRow } = await lib;
  const deployments = [
    { ip: '10.0.0.1', port: 80, appId: '1489', environment: 'PRODUCT' },
    { ip: '10.0.0.1', port: 80, appId: 'other', environment: 'TEST' },
    { ip: '10.0.0.1', port: 81, appId: '1489', environment: 'SIMULATION' },
  ];
  assert.deepEqual(environmentForRow({ '应用ID': '1489', '服务IP+端口': '10.0.0.1:80' }, deployments), ['PRODUCT']);
  assert.deepEqual(environmentForRow({ '应用ID': '', '服务IP+端口': '10.0.0.1:80' }, deployments), ['PRODUCT', 'TEST']);
  assert.deepEqual(environmentForRow({ '应用ID': 'other', '服务IP+端口': '10.0.0.1:81' }, deployments), []);
  assert.deepEqual(environmentForRow({ '服务IP+端口': '10.0.0.1' }, deployments), []);
});

test('sorts matched applications by name before unmatched endpoints', async () => {
  const { applicationGroups } = await lib;
  const groups = applicationGroups([
    { '应用ID': '', '服务IP+端口': '10.0.0.1:80' },
    { '应用ID': '2', '应用名': 'zebra' },
    { '应用ID': '3', '应用名': '' },
    { '应用ID': '1', '应用名': 'alpha' },
    { '应用ID': '', '服务IP+端口': '' },
    { '应用ID': '4', '应用名': '' },
    { '应用ID': '4', '应用名': 'beta' },
  ]);
  assert.deepEqual(groups.map(group => group.key), ['app:1', 'app:4', 'app:2', 'app:3', 'endpoint:10.0.0.1:80', 'unknown']);
});

test('sorts application details by environment, IP, port and URI without changing input', async () => {
  const { sortApplicationDetails } = await lib;
  const deployments = [
    { ip: '10.0.0.10', port: 80, appId: '1', environment: 'PRODUCT' },
    { ip: '10.0.0.2', port: 81, appId: '1', environment: 'PRODUCT' },
    { ip: '10.0.0.2', port: 80, appId: '1', environment: 'PRODUCT' },
    { ip: '10.0.0.3', port: 80, appId: '1', environment: 'SIMULATION' },
    { ip: '10.0.0.4', port: 80, appId: '1', environment: 'TEST' },
    { ip: '10.0.0.5', port: 80, appId: '1', environment: 'TEST' },
    { ip: '10.0.0.5', port: 80, appId: '1', environment: 'PRODUCT' },
  ];
  const row = (endpoint, uri) => ({ '应用ID': '1', '服务IP+端口': endpoint, URI: uri });
  const rows = [row('', '/unknown'), row('10.0.0.4:80', '/test'), row('10.0.0.2:81', '/port'), row('10.0.0.10:80', '/ip'), row('10.0.0.2:80', '/z'), row('10.0.0.3:80', '/simulation'), row('10.0.0.2:80', '/a'), row('10.0.0.5:80', '/ambiguous')];
  const sorted = sortApplicationDetails(rows, deployments);
  assert.deepEqual(sorted.map(item => item.URI), ['/a', '/z', '/port', '/ip', '/simulation', '/test', '/ambiguous', '/unknown']);
  assert.equal(rows[0].URI, '/unknown');
});


test('sorts equal environment, endpoint and URI by domain', async () => {
  const { sortApplicationDetails } = await lib;
  const deployments = [{ ip: '10.0.0.1', port: 80, appId: '1', environment: 'PRODUCT' }];
  const rows = ['z.example.com', 'a.example.com'].map(domain => ({ '应用ID': '1', '服务IP+端口': '10.0.0.1:80', URI: '/api', '域名': domain }));
  assert.deepEqual(sortApplicationDetails(rows, deployments).map(row => row['域名']), ['a.example.com', 'z.example.com']);
});

test('moves only valid rows with directly classified non-Java endpoints to frontend', async () => {
  const { classifyApplicationLists } = await lib;
  const valid = { '域名': 'example.com', URI: '/a', '后端URL': 'example.com/a', '服务IP+端口': '192.0.2.1:3000', '应用匹配说明': '未能匹配应用', 'Nginx服务器IP': '192.0.2.2' };
  const java = { ...valid, '服务IP+端口': '192.0.2.3:8080' };
  const unknown = { ...valid, '服务IP+端口': '192.0.2.4:80' };
  const invalid = { ...valid, '应用匹配说明': '端口未监听' };
  const result = classifyApplicationLists([valid, java, unknown, invalid], [], [
    { ip: '192.0.2.1', port: 3000, category: 'NON_JAVA', kinds: ['Node.js'], observedAt: 'now' },
    { ip: '192.0.2.3', port: 8080, category: 'JAVA', kinds: ['Java'], observedAt: 'now' },
  ]);
  assert.equal(result.moved, 1);
  assert.deepEqual(result.backend, [java, unknown, invalid]);
  assert.equal(result.frontend[0]['前端URL'], 'example.com/a');
  assert.equal(result.frontend[0]['本地部署目录'], '');
  assert.equal(result.frontend[0]['静态文件服务器IP+端口'], '192.0.2.1:3000');
  assert.equal(result.frontend[0].__process, 'Node.js');
});
