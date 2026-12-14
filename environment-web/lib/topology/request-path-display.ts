import { KONG_GATEWAYS, matchesKongGateway } from './request/kong-gateways.ts';

type DisplayNode = { id: string; type: string; identity?: Record<string, unknown> };

/** Hide only dead-end host branches already covered by a path to an application. */
type DisplayPath = {
  status: string;
  reason?: string;
  nodes: readonly DisplayNode[];
  steps: readonly { resolver: string; rule: string }[];
};

export function visibleRequestPaths<T extends DisplayPath>(paths: readonly T[]): { path: T; index: number }[] {
  const applicationPaths = paths.filter(path => path.nodes.some(node => node.type === 'APPLICATION'));
  return paths.map((path, index) => ({ path, index })).filter(({ path }) => {
    if (path.status !== 'PARTIAL' || path.reason !== 'no-candidate' || path.nodes.some(node => node.type === 'APPLICATION')) return true;
    let endpointIndex = -1;
    for (let i = path.nodes.length - 1; i >= 0; i--) {
      if (path.nodes[i].type === 'ENDPOINT') { endpointIndex = i; break; }
    }
    if (endpointIndex < 0 || path.nodes.slice(endpointIndex + 1).some(node => node.type !== 'HOST')) return true;
    return !applicationPaths.some(other => other.nodes.length > endpointIndex + 1 &&
      path.nodes.slice(0, endpointIndex + 1).every((node, index) => other.nodes[index]?.id === node.id &&
        path.steps[index] && other.steps[index] && path.steps[index].resolver === other.steps[index].resolver &&
        path.steps[index].rule === other.steps[index].rule));
  });
}

type DisplayStep = {
  resolver: string;
  rule: string;
  confidence: string;
  inputNodeIds: readonly string[];
  outputNodeIds: readonly string[];
  configurationKey?: string;
};

export function requestStepKey(step: DisplayStep): string {
  return JSON.stringify([step.resolver, step.rule, step.confidence, step.inputNodeIds, step.outputNodeIds, step.configurationKey]);
}

export function isKongProxyEndpoint(node: DisplayNode): boolean {
  return KONG_GATEWAYS.some(gateway => matchesKongGateway(node, gateway));
}

type KongDisplayPath = Omit<DisplayPath, 'steps'> & { steps: readonly DisplayStep[]; confidence: string; warnings: readonly string[] };

function kongPathKey(path: KongDisplayPath): string | null {
  if (path.status !== 'RESOLVED' || path.nodes.length !== path.steps.length) return null;
  const kong = path.steps.findIndex(step => step.resolver === 'KongResolver' && step.rule === 'kong:targets');
  if (kong < 1) return null;
  const [target, deployment, application, repo] = path.nodes.slice(kong);
  const [gateway, deployStep, appStep, repoStep] = path.steps.slice(kong);
  if (target.type !== 'ENDPOINT' || deployment?.type !== 'DEPLOYMENT' || application?.type !== 'APPLICATION' ||
      deployStep.resolver !== 'DeploymentResolver' || appStep.rule !== 'deployment:application' ||
      path.nodes.length > kong + 4 || (repo && (repo.type !== 'REPOSITORY' || repoStep.resolver !== 'RepositoryResolver'))) return null;
  return JSON.stringify([
    path.nodes.slice(0, kong - 1).map(node => node.id), path.steps.slice(0, kong).map(requestStepKey),
    gateway.configurationKey ?? gateway.inputNodeIds, [...gateway.outputNodeIds].sort(), gateway.confidence,
    deployStep.rule, deployStep.confidence, deployment.identity?.env, appStep.confidence, repoStep?.confidence, application.id, repo?.id,
    path.confidence, path.reason, path.warnings,
  ]);
}

/** Compact the presentation only; keep every member path and its endpoint evidence. */
export function groupKongRequestPaths<T extends KongDisplayPath>(entries: readonly { path: T; index: number }[]) {
  const groups: { path: T; index: number; paths: T[] }[] = [];
  const byKey = new Map<string, typeof groups[number]>();
  for (const entry of entries) {
    const key = kongPathKey(entry.path);
    const existing = key === null ? undefined : byKey.get(key);
    if (existing) {
      existing.paths.push(entry.path);
      continue;
    }
    const group = { ...entry, paths: [entry.path] };
    groups.push(group);
    if (key !== null) byKey.set(key, group);
  }
  return groups;
}
