import { isIP } from 'node:net';
import { asArray, asRecord, normalizeDomain, normalizeIp, text, toIso } from '../common.ts';
import type { Evidence } from '../types.ts';

export type PrivateDnsAnswer = { ip: string; evidence: Evidence[] };

export function privateDnsKey(assetId: string, host: string): string {
  return JSON.stringify([assetId, host]);
}

/** Require both a source-host lookup and an enabled PrivateZone record in the same topology's source snapshot. */
export function confirmedPrivateDnsAnswers(snapshot: unknown, confirmations: unknown): Map<string, PrivateDnsAnswer> {
  const cloud = asRecord(snapshot);
  const answers = new Map<string, PrivateDnsAnswer>();
  if (cloud.available !== true) return answers;
  const zones = asArray(cloud.zones).filter(zone => zone.visibility === 'private');
  for (const item of asArray(confirmations)) {
    const asset = text(item.sourceAssetId);
    const host = normalizeDomain(item.hostname);
    const ip = normalizeIp(item.ip);
    const lookedUpAt = toIso(item.observedAt);
    const recordType = isIP(ip) === 4 ? 'A' : isIP(ip) === 6 ? 'AAAA' : '';
    if (!asset || !host || !recordType || !lookedUpAt || !text(item.zoneId)) continue;
    const matching = zones.filter(zone => zone.id === item.zoneId).flatMap(zone =>
      asArray(zone.records).filter(record => record.status === '启用' && record.type === recordType &&
        normalizeDomain(record.name) === host && normalizeIp(record.value) === ip).map(record => ({ zone, record })),
    );
    if (matching.length !== 1) continue;
    const [{ zone, record }] = matching;
    const key = privateDnsKey(asset, host);
    if (answers.has(key) && answers.get(key)?.ip !== ip) throw new Error('Conflicting source Nginx PrivateZone confirmations.');
    answers.set(key, { ip, evidence: [{
      source: 'dns',
      sourceId: text(record.resourceKey) || text(record.id),
      reference: `cloud-dns-snapshot.json (PrivateZone ${text(zone.id)})`,
      detail: `PrivateZone ${recordType} ${host} -> ${ip}`,
      observedAt: toIso(record.observedAt) ?? toIso(zone.observedAt),
      dnsAddress: ip,
      ...(zone.accountId ? { accountId: text(zone.accountId) } : {}),
    }, {
      source: 'dns',
      sourceId: key,
      reference: 'private-dns-confirmations.json',
      detail: `DNS lookup on source Nginx asset ${asset}: ${host} -> ${ip}`,
      observedAt: lookedUpAt,
      dnsAddress: ip,
    }] });
  }
  return answers;
}
