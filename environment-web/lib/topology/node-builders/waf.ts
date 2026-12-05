import type { GraphCollector, SnapshotInput } from '../common.ts';
import { asArray, asRecord, domainId, normalizeDomain, text, toIso } from '../common.ts';
import type { DnsBuildResult } from './dns.ts';
import type { HostIndex } from './hosts.ts';
import type { Evidence } from '../types.ts';

/** Configured WAF origins are not endpoint or reachability observations. */
export function buildWafNodes(graph: GraphCollector, input: SnapshotInput, dns: DnsBuildResult, hosts: HostIndex): void {
  const root = asRecord(input.waf);
  if (root.available !== true) return;
  for (const row of asArray(root.instances)) {
    const domain = normalizeDomain(row.domain);
    const cname = normalizeDomain(row.Cname);
    const key = text(row.resourceKey);
    const scope = asArray(root.tenants).find(item => item.tenantId === row.tenantId && item.region === '');
    if (!domain || !cname || !key || row.AccessType !== 'waf-cloud-dns') continue;
    const records = dns.records.filter(r => r.status === '启用' && r.type === 'CNAME' && r.name === domain && normalizeDomain(r.value) === cname);
    const evidence: Evidence = {
      source: 'waf', sourceId: key, tenantId: text(row.tenantId), accountId: text(row.accountId),
      reference: `waf-snapshot.json (${text(row.tenantId)}/${text(row.instanceId)}/${domain})`,
      detail: `WAF 2.0 ${domain} CNAME ${cname}; configured origins: ${asArray<string>(row.SourceIps).join(', ')}`,
      observedAt: toIso(row.observedAt),
    };
    const id = `waf:${encodeURIComponent(key)}`;
    graph.node({ id, type: 'WAF', label: domain, identity: { domain, cname, tenantId: text(row.tenantId), instanceId: text(row.instanceId) },
      status: 'unknown', evidence: [evidence], attributes: { httpPorts: row.HttpPort, httpsPorts: row.HttpsPort,
        httpsRedirect: row.HttpsRedirect, httpToUserIp: row.HttpToUserIp, observedAt: row.observedAt,
        apiVersion: scope?.apiVersion, coverage: scope?.coverage } });
    if (records.length) {
      const shared = dns.records.some(r => r.status === '启用' && r.type === 'CNAME' && r.name !== domain && normalizeDomain(r.value) === cname);
      graph.edge({ id: `edge:ROUTES_TO:${domainId(cname)}:${id}`, from: domainId(cname), to: id, type: 'ROUTES_TO',
        evidence: [evidence, ...records.map(r => r.evidence)], confidence: shared ? 'AMBIGUOUS' : 'INFERRED' });
    }
    for (const value of asArray<string>(row.SourceIps)) {
      const origin = text(value);
      if (!origin) continue;
      const originId = `${id}:origin:${encodeURIComponent(origin)}`;
      graph.node({ id: originId, type: 'WAF_ORIGIN', label: origin, identity: { address: origin }, status: 'unresolved',
        evidence: [evidence], attributes: { unresolvedReason: 'WAF snapshot does not provide an explicit origin port; origin health and reachability are unknown.' } });
      graph.edge({ id: `edge:FORWARDS_TO:${id}:${originId}`, from: id, to: originId, type: 'FORWARDS_TO',
        evidence: [evidence], confidence: 'EXACT' });
      const octets = origin.split('.');
      if (octets.length !== 4 || octets.some(part => !/^\d{1,3}$/.test(part) || Number(part) > 255)) continue;
      const host = hosts.byIp.get(octets.map(Number).join('.'));
      const assets = host?.identity.jumpserverAssetIds;
      const instances = host?.identity.cloudInstanceIds;
      const hostTenant = text(host?.identity.tenantId);
      if (!host || !Array.isArray(assets) || assets.length !== 1 || (Array.isArray(instances) && instances.length > 1) ||
          (hostTenant && hostTenant !== text(row.tenantId)) ||
          host.evidence.some(item => item.source === 'ecs' && item.tenantId && item.tenantId !== text(row.tenantId))) continue;
      graph.edge({ id: `edge:SERVED_BY:${originId}:${host.id}`, from: originId, to: host.id, type: 'SERVED_BY',
        evidence: [evidence, ...host.evidence], confidence: 'INFERRED' });
    }
  }
}
