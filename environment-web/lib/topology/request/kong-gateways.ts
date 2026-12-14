import type { RequestEnvironment } from './query.ts';

export type KongGateway = { environment: RequestEnvironment; ip: string; proxyPort: number; adminPort: number; viaJumpserver?: boolean };

export const KONG_GATEWAYS: readonly KongGateway[] = [
  { environment: 'PRODUCT', ip: '10.179.4.220', proxyPort: 8000, adminPort: 8001 },
  { environment: 'PRODUCT', ip: '10.179.4.73', proxyPort: 8000, adminPort: 8001 },
  { environment: 'PRODUCT', ip: '10.58.16.5', proxyPort: 8000, adminPort: 8001, viaJumpserver: true },
  { environment: 'PRODUCT', ip: '10.58.6.145', proxyPort: 8000, adminPort: 8001, viaJumpserver: true },
  { environment: 'TEST', ip: '10.179.2.144', proxyPort: 8000, adminPort: 8001 },
];

export function matchesKongGateway(node: { type: string; identity?: Record<string, unknown> }, gateway: KongGateway): boolean {
  return node.type === 'ENDPOINT' && node.identity?.ip === gateway.ip && Number(node.identity.port) === gateway.proxyPort &&
    (node.identity.protocol == null || ['http', 'https', 'tcp', 'unknown'].includes(String(node.identity.protocol)));
}
