import { asArray, normalizeDomain, text } from './common.ts';

export type NginxBackend = { host: string; port: string; resolution: string };
type RouteTarget = { identity?: Record<string, unknown>; attributes?: Record<string, unknown> };

export function httpProxyTarget(route: RouteTarget | undefined) {
  if (route?.identity?.directive !== 'proxy_pass') return null;
  const raw = text(route.identity.target);
  if (!/^https?:\/\//i.test(raw) || /[$?#]/.test(raw)) return null;
  try {
    const url = new URL(raw);
    if (url.username || url.password || url.port === '0') return null;
    const scheme = url.protocol === 'https:' ? 'https' : 'http';
    return {
      host: normalizeDomain(url.hostname),
      port: url.port || (scheme === 'https' ? '443' : '80'),
      scheme,
      uri: /^https?:\/\/[^/]+\//i.test(raw) ? url.pathname : null,
    } as const;
  } catch {
    return null;
  }
}

export function directHostnameBackend(route: RouteTarget | undefined, legacyBackends: unknown): NginxBackend | undefined {
  const target = httpProxyTarget(route);
  if (!target) return undefined;
  const scoped = route?.attributes?.recordedBackends;
  const backends = asArray<NginxBackend>(scoped ?? legacyBackends);
  // Old graphs merged direct targets by hostname. Only narrow that list when
  // every entry describes the literal hostname of this proxy_pass.
  if (scoped !== undefined && backends.length !== 1) return undefined;
  if (!backends.every(b => b.resolution === 'hostname' && normalizeDomain(b.host) === target.host)) return undefined;
  return backends.find(b => b.port === target.port);
}
