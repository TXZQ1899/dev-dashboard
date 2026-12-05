import { normalizeDomain, normalizeIp } from '../../common.ts';
import { resolveEndpointNodes } from '../endpoint.ts';
import { RESERVED_RESOLVER_NAMES, type PathResolver, type ResolutionResult, type ResolverContext } from '../resolver.ts';

export class WafResolver implements PathResolver {
  readonly name = RESERVED_RESOLVER_NAMES.WAF;
  canResolve(context: ResolverContext): boolean {
    return context.current?.type === 'DOMAIN' || context.current?.type === 'WAF' || context.current?.type === 'WAF_ORIGIN';
  }
  resolve(context: ResolverContext): ResolutionResult {
    const current = context.current!;
    if (current.type === 'WAF_ORIGIN') {
      const previous = context.trail.at(-1);
      const waf = previous?.rule === 'waf:origin' ? context.index.nodeById.get(previous.inputNodeIds[0]) : undefined;
      // WAF 2.0's standard HTTP 80 mapping is a documented default, not an
      // observed connection or an explicitly collected back-to-origin port.
      if (waf?.type !== 'WAF' || waf.attributes.apiVersion !== '2019-09-10' ||
          waf.attributes.coverage !== 'waf2-mainland-default-resource-group' || context.query.scheme !== 'http' || context.query.port !== 80 ||
          waf.attributes.httpsRedirect !== 0 || !Array.isArray(waf.attributes.httpPorts) ||
          !waf.attributes.httpPorts.some(p => Number(p) === 80))
        return { rule: 'waf:origin-unresolved', confidence: 'UNKNOWN', moves: [],
          warnings: ['WAF 回源端口或协议无法确认，保留未解析路径。'] };
      const entries = (context.index.adjacency.get(current.id) ?? [])
        .filter(s => s.direction === 'forward' && s.edge.type === 'SERVED_BY' && context.edgeAllowed(s.edge))
        .map(s => ({ edge: s.edge, node: context.index.nodeById.get(s.neighborId) }))
        .filter((item): item is { edge: typeof item.edge; node: NonNullable<typeof item.node> } => item.node?.type === 'HOST');
      if (entries.length !== 1) return { rule: 'waf:origin-unresolved', confidence: 'UNKNOWN', moves: [],
        warnings: ['WAF 源站没有唯一可关联的 JumpServer 资产，保留未解析路径。'] };
      const host = entries[0].node;
      const ip = normalizeIp(host.identity.ip);
      const assetIds = Array.isArray(host.identity.jumpserverAssetIds) ? host.identity.jumpserverAssetIds : [];
      const endpoint = resolveEndpointNodes(context.index, ip, 80, 'tcp', [], 'internal');
      const observed = endpoint.nodes.find(node => {
        const pids = node.attributes.runtimePids;
        const addresses = node.attributes.runtimeAddresses;
        const ownerEvidence = node.evidence.some(e => e.source === 'jumpserver' &&
          e.reference === 'environment-web/lib/jumpserver-snapshot.json inspection.appPorts' &&
          assetIds.some(id => e.sourceId === `${id}:${String(node.attributes.runtimeApp)}:80`) &&
          e.detail === `Runtime Nginx ${String(node.attributes.runtimeApp)} listening on ${ip}:80`);
        return node.attributes.runtimeKind === 'Nginx' && Array.isArray(pids) && pids.some(pid => Number.isInteger(pid) && Number(pid) > 0) &&
          Array.isArray(addresses) && addresses.some(addr => ['*', '0.0.0.0', '::', '[::]', ip].includes(String(addr))) && ownerEvidence;
      });
      const evidence = [...entries[0].edge.evidence, ...(observed?.evidence.filter(e => e.reference === 'environment-web/lib/jumpserver-snapshot.json inspection.appPorts') ?? [])];
      return { rule: 'waf:origin-host', confidence: 'INFERRED', moves: [{ node: host }], evidence,
        warnings: [observed ? '进程观察显示 Nginx 直接监听候选端口 80；WAF 实际回源端口和网络可达性仍未验证。' :
          '未找到匹配的 Nginx 进程监听证据，按 WAF 2.0 HTTP 80 默认规则推断；实际回源端口和网络可达性未验证。'] };
    }
    if (current.type === 'DOMAIN') {
      const last = context.trail.at(-1);
      const hostId = `domain:${normalizeDomain(context.query.host)}`;
      if (last?.resolver !== 'DNSResolver' || last.rule !== 'dns:records' || !last.inputNodeIds.includes(hostId))
        return { rule: 'waf:cname', moves: [] };
      const entries = (context.index.adjacency.get(current.id) ?? []).filter(s => s.direction === 'forward' && s.edge.type === 'ROUTES_TO' && context.edgeAllowed(s.edge))
        .map(s => ({ edge: s.edge, node: context.index.nodeById.get(s.neighborId) }))
        .filter((item): item is { edge: typeof item.edge; node: NonNullable<typeof item.node> } => item.node?.type === 'WAF' && item.node.identity.domain === normalizeDomain(context.query.host));
      return { rule: 'waf:cname', moves: entries.map(item => ({ node: item.node })),
        confidence: entries.length > 1 ? 'AMBIGUOUS' : 'INFERRED', evidence: entries.flatMap(item => item.edge.evidence),
        warnings: entries.length > 1 ? ['多个 WAF 配置符合当前域名与 CNAME，保留全部候选。'] : [] };
    }
    const ports = context.query.scheme === 'https' ? current.attributes.httpsPorts : current.attributes.httpPorts;
    if (!Array.isArray(ports) || !ports.some(p => Number(p) === context.query.port))
      return { rule: 'waf:listener', moves: [], confidence: 'UNKNOWN', warnings: ['WAF 未采集或未配置当前协议及端口的监听。'] };
    if (context.query.scheme === 'http' && current.attributes.httpsRedirect !== 0)
      return { rule: 'waf:redirect', moves: [], confidence: 'UNKNOWN', warnings: ['WAF HTTP 到 HTTPS 强制跳转开启或状态未知，无法确定回源路径。'] };
    const entries = (context.index.adjacency.get(current.id) ?? []).filter(s => s.direction === 'forward' && s.edge.type === 'FORWARDS_TO' && context.edgeAllowed(s.edge))
      .map(s => ({ edge: s.edge, node: context.index.nodeById.get(s.neighborId) }))
      .filter((item): item is { edge: typeof item.edge; node: NonNullable<typeof item.node> } => item.node?.type === 'WAF_ORIGIN');
    return { rule: 'waf:origin', moves: entries.map(item => ({ node: item.node })), confidence: entries.length > 1 ? 'AMBIGUOUS' : 'INFERRED',
      evidence: entries.flatMap(item => item.edge.evidence), warnings: ['WAF 源站为配置地址，未验证健康状态或可达性；回源端口未单独采集。'] };
  }
}
