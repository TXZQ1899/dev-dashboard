/**
 * DeploymentResolver (TASK-05 Steps 1-3).
 *
 * Resolves the application owning a backend endpoint using DevOps deployment
 * data:
 *
 * 1. ENDPOINT -> DEPLOYMENT (`deployment:endpoint`): match the endpoint's
 *    IP/port against DEPLOYMENT nodes. Precedence mirrors the task spec:
 *      Level 1  IP + Port + Environment  -> EXACT   (unique)
 *      Level 2  IP + Port (no env)       -> EXACT   (unique)
 *      Level 3  IP only, single deploy   -> INFERRED
 *      Level 4  IP only, multiple        -> AMBIGUOUS
 *    With a known endpoint port, use a matching declaration first. If none
 *    exists, a PID-owned Tomcat listener can identify a deployment whose port
 *    is unrecorded. Unknown/any endpoint ports use host-wide matching.
 *    When the query carries an environment, only deployments of that
 *    environment are considered; an empty env-filtered pool returns no
 *    candidates rather than leaking a foreign-environment deployment.
 * 2. DEPLOYMENT -> APPLICATION (`deployment:application`): follow the reverse
 *    HAS_DEPLOYMENT edge. The APPLICATION move is intentionally not terminal so
 *    the RepositoryResolver (TASK-05 Step 4) can extend the chain to the
 *    source repository.
 *
 * The resolver scans DEPLOYMENT nodes directly (cached by IP per GraphIndex)
 * rather than relying on the endpoint's LISTENS_ON edges, because a backend
 * endpoint reached through nginx/CLB carries a concrete protocol (e.g. http)
 * while the DevOps endpoint identity uses protocol 'unknown', so the node ids
 * differ even though ip:port is the same.
 */
import { asRecord, normalizeIp, normalizePort, text } from '../../common.ts';
import type { Confidence, Evidence, TopologyNode } from '../../types.ts';
import type { GraphIndex } from '../../path-explorer.ts';
import { protocolMatches } from '../endpoint.ts';
import {
  RESERVED_RESOLVER_NAMES,
  type PathResolver,
  type ResolutionResult,
  type ResolverContext,
} from '../resolver.ts';

const MAX_STEP_EVIDENCE = 10;
const CONFIDENCE_RANK: Record<Confidence, number> = { EXACT: 3, INFERRED: 2, AMBIGUOUS: 1, UNKNOWN: 0 };

function capEvidence(evidence: Evidence[], warnings: string[]): Evidence[] {
  if (evidence.length <= MAX_STEP_EVIDENCE) return evidence;
  warnings.push(`Step evidence truncated to the first ${MAX_STEP_EVIDENCE} of ${evidence.length} records.`);
  return evidence.slice(0, MAX_STEP_EVIDENCE);
}

// ---------------------------------------------------------------------------
// Deployment lookup cache (WeakMap per GraphIndex, mirroring endpoint.ts)
// ---------------------------------------------------------------------------

const deploymentsByIpCache = new WeakMap<GraphIndex, Map<string, TopologyNode[]>>();

/** DEPLOYMENT nodes grouped by normalized IP, built once per GraphIndex. */
function deploymentsByIp(index: GraphIndex, ip: string): TopologyNode[] {
  let byIp = deploymentsByIpCache.get(index);
  if (!byIp) {
    byIp = new Map<string, TopologyNode[]>();
    for (const node of index.topology.nodes) {
      if (node.type !== 'DEPLOYMENT') continue;
      const deploymentIp = normalizeIp(node.identity.ip);
      if (!deploymentIp) continue;
      const list = byIp.get(deploymentIp);
      if (list) list.push(node);
      else byIp.set(deploymentIp, [node]);
    }
    deploymentsByIpCache.set(index, byIp);
  }
  return byIp.get(normalizeIp(ip)) ?? [];
}

function observedTomcat(endpoint: TopologyNode, port: string) {
  if (!protocolMatches(endpoint.identity.protocol, 'tcp')) return null;
  const identity = asRecord(endpoint.attributes.runtimeTomcatIdentity);
  const app = text(identity.app);
  const assetId = text(identity.assetId);
  const pid = identity.pid;
  if (!app || !assetId || typeof pid !== 'number' || !Number.isInteger(pid) || pid <= 0 || text(identity.port) !== port) return null;

  const listener = endpoint.evidence.filter(e => e.source === 'jumpserver' && e.reference === 'environment-web/lib/jumpserver-snapshot.json inspection.appPorts');
  const process = endpoint.evidence.filter(e => e.source === 'jumpserver' && e.reference === 'environment-web/lib/jumpserver-snapshot.json inspection.processes and inspection.appPorts');
  if (listener.length !== 1 || process.length !== 1 || listener[0].sourceId !== `${assetId}:Tomcat:${port}` ||
      process[0].sourceId !== `${assetId}:${pid}:${port}:tomcat-identity`) return null;
  return { app, pid, evidence: [...listener, ...process] };
}

// ---------------------------------------------------------------------------
// Resolver
// ---------------------------------------------------------------------------

export class DeploymentResolver implements PathResolver {
  readonly name = RESERVED_RESOLVER_NAMES.DEPLOYMENT;

  canResolve(context: ResolverContext): boolean {
    const node = context.current;
    if (!node) return false;
    if (node.type === 'DEPLOYMENT') return true;
    if (node.type === 'ENDPOINT') return Boolean(normalizeIp(node.identity.ip));
    return false;
  }

  resolve(context: ResolverContext): ResolutionResult {
    const node = context.current;
    if (!node) return { rule: 'deployment:none', moves: [] };
    switch (node.type) {
      case 'ENDPOINT':
        return this.resolveEndpointToDeployment(context, node);
      case 'DEPLOYMENT':
        return this.resolveDeploymentToApplication(context, node);
      default:
        return { rule: 'deployment:none', moves: [] };
    }
  }

  // Step 1-2: ENDPOINT -> DEPLOYMENT by IP (+ port + environment precedence).
  private resolveEndpointToDeployment(context: ResolverContext, endpoint: TopologyNode): ResolutionResult {
    const ip = normalizeIp(endpoint.identity.ip);
    const candidates = deploymentsByIp(context.index, ip);
    if (candidates.length === 0) {
      return {
        rule: 'deployment:endpoint',
        moves: [],
        warnings: [`No DevOps deployment is recorded for host IP ${ip}; application cannot be resolved from endpoint ${endpoint.id}.`],
      };
    }

    const endpointPort = normalizePort(endpoint.identity.port);
    const hasNumericPort = endpointPort !== 'unknown' && endpointPort !== 'any' && /^\d+$/.test(endpointPort);
    const queryEnv = context.environment;
    const tomcat = hasNumericPort ? observedTomcat(endpoint, endpointPort) : null;
    const appName = (deployment: TopologyNode) => context.index.nodeById.get(`application:${text(deployment.identity.appId)}`)?.label;

    let pool = candidates;
    let tomcatFallback = false;
    if (hasNumericPort) {
      pool = candidates.filter(deployment => normalizePort(deployment.identity.port) === endpointPort);
      if (pool.length === 0 && tomcat) {
        pool = candidates.filter(deployment => (!queryEnv || deployment.environment === queryEnv) &&
          normalizePort(deployment.identity.port) === 'unknown' && appName(deployment) === tomcat.app);
        tomcatFallback = pool.length > 0;
      }
      if (pool.length === 0) {
        const unknownPortCount = candidates.filter(d => normalizePort(d.identity.port) === 'unknown').length;
        return {
          rule: 'deployment:endpoint',
          moves: [],
          warnings: [
            `No DevOps deployment on host ${ip} listens on port ${endpointPort}; ` +
              `${candidates.length} deployment(s) on this host use other ports${unknownPortCount ? ` (${unknownPortCount} with unknown ports)` : ''}, ` +
              `e.g. a shared nginx/process host; the application cannot be inferred by host IP alone.`,
          ],
        };
      }
    }

    // Environment filter: only the requested environment is eligible.
    if (queryEnv) {
      const envFiltered = pool.filter(deployment => deployment.environment === queryEnv);
      if (envFiltered.length === 0) {
        return {
          rule: 'deployment:endpoint',
          moves: [],
          warnings: [
            `No DevOps deployment on ${ip}${hasNumericPort ? `:${endpointPort}` : ''} matches environment ${queryEnv}; the host has deployments in other environments only.`,
          ],
        };
      }
      pool = envFiltered;
    }

    // Runtime appPorts can disambiguate overlapping DevOps declarations only
    // when every recorded listener observation agrees on one Java app name.
    let runtimeSelected = false;
    if (hasNumericPort && pool.length > 1 && endpoint.attributes.runtimeKind === 'Java' && Array.isArray(endpoint.attributes.runtimePids) && endpoint.attributes.runtimePids.length > 0) {
      const observations = endpoint.evidence.filter(e => e.source === 'jumpserver' && e.reference === 'environment-web/lib/jumpserver-snapshot.json inspection.appPorts');
      const app = typeof endpoint.attributes.runtimeApp === 'string' ? endpoint.attributes.runtimeApp : '';
      const expected = `Runtime Java ${app} listening on ${ip}:${endpointPort}`;
      if (app && observations.length > 0 && observations.every(e => e.detail === expected)) {
        const matched = pool.filter(deployment => appName(deployment) === app);
        if (matched.length === 1) {
          pool = matched;
          runtimeSelected = true;
        }
      }
    }

    let selectedTomcat = tomcatFallback ? tomcat : null;
    if (tomcat && !tomcatFallback && pool.length > 1) {
      const matched = pool.filter(deployment => appName(deployment) === tomcat.app);
      if (matched.length === 1) {
        pool = matched;
        selectedTomcat = tomcat;
      }
    }

    // Runtime-name correlation is inferred even when the observation is direct.
    const confidence: Confidence =
      pool.length > 1 ? 'AMBIGUOUS' : hasNumericPort && !runtimeSelected && !selectedTomcat ? 'EXACT' : 'INFERRED';

    const warnings: string[] = [];
    const evidence: Evidence[] = selectedTomcat
      ? [...selectedTomcat.evidence, ...endpoint.evidence.filter(e => !selectedTomcat.evidence.includes(e))]
      : [...endpoint.evidence];
    for (const deployment of pool) evidence.push(...deployment.evidence);

    if (selectedTomcat) {
      const observation = `PID ${selectedTomcat.pid} owns ${ip}:${endpointPort}; its Tomcat instance and anchor domain identify ${selectedTomcat.app}.`;
      if (tomcatFallback) {
        warnings.push(`${observation} ${pool.length === 1 ? 'The deployment port is unrecorded; deployment ownership is inferred from the process observation.' : `${pool.length} matching deployments have unrecorded ports; all are kept as AMBIGUOUS candidates.`}`);
      } else {
        warnings.push(`${observation} Deployment ownership is inferred from the process observation.`);
      }
    } else if (runtimeSelected) {
      warnings.push(`Runtime Java listener ${endpoint.attributes.runtimeApp} on ${ip}:${endpointPort} uniquely matches the application name; deployment ownership is inferred from the observed process name.`);
    } else if (pool.length > 1) {
      const detail = hasNumericPort
        ? `${pool.length} deployments on ${ip}:${endpointPort}`
        : `${pool.length} deployments on host ${ip} (port ${endpointPort} is unknown or unmatched)`;
      warnings.push(`${detail} equally match endpoint ${endpoint.id}; all are kept as AMBIGUOUS candidates.`);
    } else if (!hasNumericPort) {
      warnings.push(
        `Endpoint ${endpoint.id} port ${endpointPort} has no exact numeric port match; deployment ${pool[0].id} inferred by host IP only (INFERRED).`,
      );
    }

    return {
      rule: `deployment:endpoint:${tomcatFallback ? 'tomcat-listener' : hasNumericPort ? 'ip-port' : 'ip-only'}`,
      confidence,
      evidence: capEvidence(evidence, warnings),
      moves: pool
        .sort((a, b) => a.id.localeCompare(b.id))
        .map(deployment => ({ node: deployment })),
      warnings,
    };
  }

  // Step 3: DEPLOYMENT -> APPLICATION via reverse HAS_DEPLOYMENT edge.
  private resolveDeploymentToApplication(context: ResolverContext, deployment: TopologyNode): ResolutionResult {
    const warnings: string[] = [];
    const evidence: Evidence[] = [...deployment.evidence];
    const moves = [];
    let weakest: Confidence = 'EXACT';

    for (const step of context.index.adjacency.get(deployment.id) ?? []) {
      if (step.direction !== 'reverse') continue;
      if (step.edge.type !== 'HAS_DEPLOYMENT') continue;
      if (!context.edgeAllowed(step.edge)) continue;
      const application = context.index.nodeById.get(step.neighborId);
      if (application?.type !== 'APPLICATION') continue;
      moves.push({ node: application });
      evidence.push(...step.edge.evidence, ...application.evidence);
      if (CONFIDENCE_RANK[step.edge.confidence] < CONFIDENCE_RANK[weakest]) weakest = step.edge.confidence;
    }

    // Fallback when the HAS_DEPLOYMENT edge is absent: derive from appId identity.
    if (moves.length === 0) {
      const appId = text(deployment.identity.appId);
      if (appId) {
        const application = context.index.nodeById.get(`application:${appId}`);
        if (application?.type === 'APPLICATION') {
          moves.push({ node: application });
          evidence.push(...application.evidence);
          weakest = 'INFERRED';
          warnings.push(`Deployment ${deployment.id} has no HAS_DEPLOYMENT edge; application ${application.id} derived from appId identity (INFERRED).`);
        }
      }
    }

    if (moves.length === 0) {
      return {
        rule: 'deployment:application',
        moves: [],
        warnings: [`Deployment ${deployment.id} cannot be linked to an APPLICATION node.`],
      };
    }

    if (moves.length > 1) {
      warnings.push(`${moves.length} applications are linked to deployment ${deployment.id}; all are kept as candidates.`);
      weakest = 'AMBIGUOUS';
    }

    return {
      rule: 'deployment:application',
      confidence: weakest,
      evidence: capEvidence(evidence, warnings),
      // Not terminal: RepositoryResolver extends the chain to the repository.
      moves: moves.sort((a, b) => a.node.id.localeCompare(b.node.id)),
      warnings,
    };
  }
}
