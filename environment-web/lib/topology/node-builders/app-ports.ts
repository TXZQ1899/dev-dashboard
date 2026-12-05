import type { GraphCollector, SnapshotInput } from '../common.ts';
import { asArray, asRecord, endpointId, normalizeIp, normalizePort, text, toIso } from '../common.ts';
import type { Evidence, TopologyNode } from '../types.ts';

/**
 * JumpServer `inspection.appPorts` → topology endpoints.
 *
 * For each (host, port) observed at runtime by `ss -ltnp`, the running process
 * self-declares an application name (Java `-Dappid`, etc.). This builder turns
 * that ground truth into topology:
 *
 * - When an ENDPOINT node already exists at the same `ip:port` (built by the
 *   DevOps or Nginx builders), it is ENRICHED with the runtime app identity
 *   (`runtimeApp` / `runtimeKind` / `runtimePids`) and jumpserver evidence.
 *   This carries the self-declared app name onto the request resolver's main
 *   chain (which traverses the nginx `:http` / devops `:unknown` endpoint)
 *   instead of leaving it stranded on a parallel node.
 * - When no endpoint exists at `ip:port`, a concrete `endpoint:<ip>:<port>:tcp`
 *   node is created. These are returned so `buildAppPortEdges` can attach the
 *   `ON_HOST` edge; enriched nodes already carry their `ON_HOST` edge from the
 *   DevOps/Nginx edge builders.
 *
 * Only IPv4/IPv6 host IPs produce endpoints (the validator requires a valid
 * address); JumpServer assets with non-IP or multi-address fields are skipped.
 */
export type AppPortEndpoint = {
  endpointId: string;
  ip: string;
  evidence: Evidence[];
};

const IPv4 = /^(?:\d{1,3}\.){3}\d{1,3}$/;
const IPv6 = /^(?:[A-Fa-f0-9]{1,4}:){2,7}[A-Fa-f0-9]{1,4}$|^::1$|^(?:[A-Fa-f0-9]{1,4}:){1,7}:$/;

function isIp(value: string): boolean {
  return IPv4.test(value) || IPv6.test(value);
}

export function buildAppPortNodes(graph: GraphCollector, input: SnapshotInput): AppPortEndpoint[] {
  const root = asRecord(input.jumpserver);
  const jumpAt = toIso(root.collectedAt);

  // Index existing ENDPOINT nodes by normalized ip:port so appPorts enriches
  // them instead of spawning parallel :tcp nodes that fragment ip:port lookups.
  const byIpPort = new Map<string, TopologyNode[]>();
  for (const node of graph.getNodes()) {
    if (node.type !== 'ENDPOINT') continue;
    const ip = normalizeIp(node.identity.ip);
    const port = normalizePort(node.identity.port);
    if (!ip || port === 'unknown') continue;
    const key = `${ip}:${port}`;
    const list = byIpPort.get(key);
    if (list) list.push(node);
    else byIpPort.set(key, [node]);
  }

  const created: AppPortEndpoint[] = [];
  const assets = asArray(root.assets);
  const assetCounts = new Map<string, number>();
  for (const asset of assets) {
    const ip = normalizeIp(text(asset.ip));
    if (ip) assetCounts.set(ip, (assetCounts.get(ip) ?? 0) + 1);
  }
  for (const asset of assets) {
    const inspection = asRecord(asset.inspection);
    const appPorts = asArray(inspection.appPorts);
    if (!appPorts.length) continue;
    const ip = normalizeIp(text(asset.ip).split(/[\s,]+/)[0] ?? '');
    if (!isIp(ip)) continue;
    const assetId = text(asset.id);
    const checkedAt = toIso(inspection.checkedAt) ?? jumpAt;

    for (const entry of appPorts) {
      const port = normalizePort(entry.port);
      if (port === 'unknown' || port === 'any' || !/^\d+$/.test(port)) continue;
      const app = text(entry.app);
      const kind = text(entry.kind);
      const pids = asArray<number>(entry.pids);
      const addresses = asArray<string>(entry.addresses);
      const evidence: Evidence = {
        source: 'jumpserver',
        sourceId: `${assetId}:${app}:${port}`,
        reference: 'environment-web/lib/jumpserver-snapshot.json inspection.appPorts',
        detail: `Runtime ${kind} ${app} listening on ${ip}:${port}`,
        observedAt: checkedAt,
      };
      // A Tomcat business name is accepted only when a single directly owned
      // listener PID has agreeing explicit agent and Catalina instance names.
      const samePort = appPorts.filter(item => normalizePort(item.port) === port);
      const pid = pids.length === 1 && Number.isInteger(pids[0]) && pids[0] > 0 ? pids[0] : null;
      const matches = asArray(inspection.processes).filter(process => process.pid === pid);
      const process = matches.length === 1 ? matches[0] : null;
      const command = text(process?.command);
      const domain = command.match(/(?:^|\s)-Danchor\.domainName=([A-Za-z0-9._-]+)(?=\s|$)/)?.[1] ?? '';
      const base = command.match(/(?:^|\s)-Dcatalina\.base=([^\s]+)(?=\s|$)/)?.[1] ?? '';
      const leaf = base.replace(/\/+$/, '').split('/').pop() ?? '';
      const instance = leaf.match(/^(?:apache-)?tomcat[_-]([A-Za-z0-9._-]+)$/i)?.[1] ?? '';
      // Deployments can append a numeric instance ID to the explicit app name.
      const namedInstance = instance === domain || (instance.startsWith(`${domain}_`) && /^\d+$/.test(instance.slice(domain.length + 1)));
      const validAddress = addresses.some(address => ['*', '0.0.0.0', '::', '[::]', ip].includes(address));
      const tomcatApp = inspection.processStatus === 'complete' && assetCounts.get(ip) === 1 && samePort.length === 1 &&
        kind === 'Tomcat' && process?.kind === 'Tomcat' && pid !== null && validAddress &&
        asArray<number>(process.ports).includes(Number(port)) && domain && namedInstance ? domain : '';
      const processEvidence: Evidence[] = tomcatApp ? [{
        source: 'jumpserver', sourceId: `${assetId}:${pid}:${port}:tomcat-identity`,
        reference: 'environment-web/lib/jumpserver-snapshot.json inspection.processes and inspection.appPorts',
        detail: `PID ${pid} directly listens on ${ip}:${port}; Tomcat instance and anchor domain agree on ${tomcatApp} (Catalina instance ${instance})`,
        observedAt: checkedAt,
      }] : [];
      const attributes = {
        ...(tomcatApp ? { runtimeTomcatIdentity: { app: tomcatApp, pid, assetId, port } } : {}),
        runtimeApp: app,
        runtimeKind: kind,
        runtimePids: pids,
        runtimeAddresses: addresses,
        discoveredBy: ['jumpserver'],
      };

      const existing = byIpPort.get(`${ip}:${port}`) ?? [];
      if (existing.length) {
        for (const node of existing) {
          graph.node({
            id: node.id,
            type: 'ENDPOINT',
            label: node.label,
            evidence: [evidence, ...processEvidence],
            attributes,
          });
        }
        continue;
      }

      const id = endpointId(ip, port, 'tcp');
      graph.node({
        id,
        type: 'ENDPOINT',
        label: `${ip}:${port}:tcp`,
        identity: { ip, port, protocol: 'tcp' },
        status: 'active',
        environment: 'GLOBAL',
        evidence: [evidence, ...processEvidence],
        attributes,
      });
      created.push({ endpointId: id, ip, evidence: [evidence, ...processEvidence] });
    }
  }
  return created;
}
