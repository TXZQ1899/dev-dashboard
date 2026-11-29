// Preserve the exported hostname; wildcard and unknown names must not be invented or merged.
export function domainGroups(rows) {
  const groups = new Map();
  for (const row of rows) {
    const domain = (row['域名'] || '').trim();
    if (!groups.has(domain)) groups.set(domain, []);
    groups.get(domain).push(row);
  }
  return [...groups].map(([domain, items]) => ({ domain, rows: items })).sort((a, b) => a.domain.localeCompare(b.domain, 'zh-CN'));
}

export function validApi(row) {
  return row['应用匹配说明'] === '未能匹配应用' || row['应用匹配说明'] === '进程匹配成功';
}

// Export endpoints use IP:port and join multiple values with " | ".
export function endpointIps(value = '') {
  return value.split(/[\s,|]+/).map(part => {
    const endpoint = part.trim();
    const bracketed = endpoint.match(/^\[([^\]]+)\](?::\d+)?$/);
    if (bracketed) return bracketed[1];
    const ipv4 = endpoint.match(/^(\d{1,3}(?:\.\d{1,3}){3})(?::\d+)?$/);
    if (ipv4 && ipv4[1].split('.').every(n => Number(n) <= 255)) return ipv4[1];
    return '';
  }).filter(Boolean);
}

export function groupStats(rows, kind) {
  const uris = new Set(), servers = new Set(), nginx = new Set(), kong = new Set();
  for (const row of rows) {
    if (row.URI?.trim()) uris.add(row.URI.trim());
    for (const ip of endpointIps(row['Nginx服务器IP'])) nginx.add(ip);
    const addresses = kind === 'frontend'
      ? endpointIps(row['静态文件服务器IP+端口'] || row['Nginx服务器IP'])
      : endpointIps(row['服务IP+端口']);
    for (const ip of addresses) servers.add(ip);
    for (const ip of endpointIps(row['Kong Admin'])) kong.add(ip);
  }
  return { uris: uris.size, servers: servers.size, nginx: nginx.size, kong: kong.size };
}

export function applicationGroups(rows) {
  const groups = new Map();
  for (const row of rows) {
    const id = (row['应用ID'] || '').trim();
    const endpoint = (row['服务IP+端口'] || '').trim();
    const key = id ? `app:${id}` : endpoint ? `endpoint:${endpoint}` : 'unknown';
    if (!groups.has(key)) groups.set(key, { key, id, name: id ? (row['应用名'] || '').trim() : '', endpoint: id ? '' : endpoint, rows: [] });
    const group = groups.get(key);
    if (id && !group.name) group.name = (row['应用名'] || '').trim();
    group.rows.push(row);
  }
  return [...groups.values()].sort((a, b) => {
    if (Boolean(a.id) !== Boolean(b.id)) return a.id ? -1 : 1;
    if (a.id) return Number(!a.name) - Number(!b.name) || a.name.localeCompare(b.name, 'zh-CN') || a.id.localeCompare(b.id, 'zh-CN');
    return Number(!a.endpoint) - Number(!b.endpoint) || a.endpoint.localeCompare(b.endpoint, 'zh-CN');
  });
}

export function environmentForRow(row, deployments) {
  const endpoint = (row['服务IP+端口'] || '').trim();
  const match = endpoint.match(/^(?:\[([^\]]+)\]|(\d{1,3}(?:\.\d{1,3}){3})):(\d+)$/);
  if (!match) return [];
  const ip = (match[1] || match[2]).toLowerCase();
  const port = Number(match[3]);
  const appId = (row['应用ID'] || '').trim();
  return [...new Set(deployments.filter(item => item.ip.toLowerCase() === ip && item.port === port && (!appId || item.appId === appId)).map(item => item.environment))].sort((a, b) => a.localeCompare(b));
}

export function sortApplicationDetails(rows, deployments) {
  const rank = { PRODUCT: 0, SIMULATION: 1, TEST: 2 };
  const collator = new Intl.Collator('zh-CN', { numeric: true });
  const order = rows.map((row, index) => {
    const environments = environmentForRow(row, deployments);
    const endpoint = (row['服务IP+端口'] || '').trim();
    const match = endpoint.match(/^(?:\[([^\]]+)\]|(\d{1,3}(?:\.\d{1,3}){3})):(\d+)$/);
    return { row, index, environment: environments.length === 1 ? (rank[environments[0]] ?? 4) : environments.length > 1 ? 3 : 4,
      ip: match?.[1] || match?.[2] || '', port: match ? Number(match[3]) : 0 };
  });
  order.sort((a, b) => a.environment - b.environment || Number(!a.ip) - Number(!b.ip) ||
    collator.compare(a.ip, b.ip) || a.port - b.port || collator.compare(a.row.URI || '', b.row.URI || '') || collator.compare(a.row['域名'] || '', b.row['域名'] || '') || a.index - b.index);
  return order.map(item => item.row);
}

export function classifyApplicationLists(backend, frontend, observations) {
  const byEndpoint = new Map(observations.map(item => [`${item.ip.includes(':') ? `[${item.ip}]` : item.ip}:${item.port}`, item]));
  const remaining = [], moved = [];
  for (const row of backend) {
    const observation = byEndpoint.get((row['服务IP+端口'] || '').trim());
    if (!validApi(row) || observation?.category !== 'NON_JAVA') {
      remaining.push(row);
      continue;
    }
    moved.push({ '域名': row['域名'], URI: row.URI, '前端URL': row['后端URL'], 'Nginx服务器IP': row['Nginx服务器IP'],
      '本地部署目录': '', '静态文件服务器IP+端口': row['服务IP+端口'],
      '__process': observation.kinds.join('、'), '__observedAt': observation.observedAt });
  }
  return { backend: remaining, frontend: [...frontend, ...moved], moved: moved.length };
}
