export const snapshotNames = [
  'snapshot.json', 'repositories.json', 'jumpserver-snapshot.json', 'ecs-snapshot.json',
  'clb-snapshot.json', 'nat-snapshot.json', 'server-specs.json', 'dms-snapshot.json',
  'cloud-dns-snapshot.json', 'dns-snapshot.json', 'eip-snapshot.json',
  'jumpserver-assets.json', 'jumpserver-routes.json',
] as const;
export type SnapshotName = (typeof snapshotNames)[number];

type Manifest = { version: string; inventoryDate?: string };
let manifest: Promise<Manifest> | undefined;
const pending = new Map<SnapshotName, Promise<void>>();
const snapshots = new Map<SnapshotName, unknown>();

async function fetchJson<T>(path: string): Promise<T> {
  const response = await fetch('/api/runtime-snapshots/' + path, { cache: 'no-store' });
  if (!response.ok) throw new Error('快照读取失败');
  return response.json() as Promise<T>;
}

// All data loaded by this browser document uses one ready version, including
// requests that finish after a new version becomes active.
export function currentSnapshot(): Promise<Manifest> {
  manifest ??= fetchJson<Manifest>('current').catch(error => {
    manifest = undefined;
    throw error;
  });
  return manifest;
}

export async function loadSnapshots(names: readonly SnapshotName[]): Promise<void> {
  const { version } = await currentSnapshot();
  await Promise.all(names.map(name => {
    let request = pending.get(name);
    if (!request) {
      request = fetchJson<unknown>(`${encodeURIComponent(version)}/${name}`).then(data => {
        snapshots.set(name, data);
      }).catch(error => {
        pending.delete(name);
        throw error;
      });
      pending.set(name, request);
    }
    return request;
  }));
}

export function loadedSnapshot<T>(name: SnapshotName): T | undefined {
  return snapshots.get(name) as T | undefined;
}

// The build replaces seed JSON imports with this lookup. Page code is imported
// only after its snapshot requests complete in the browser.
export function requireSnapshot(name: SnapshotName): unknown {
  if (!snapshots.has(name)) throw new Error(`Runtime snapshot is not loaded: ${name}`);
  return snapshots.get(name);
}
