/** Hide only dead-end host branches already covered by a path to an application. */
type DisplayPath = {
  status: string;
  reason?: string;
  nodes: readonly { id: string; type: string }[];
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
