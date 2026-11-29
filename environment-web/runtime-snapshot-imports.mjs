import { basename, dirname, join, resolve } from 'node:path';
import { readFile } from 'node:fs/promises';

const names = new Set([
  'snapshot.json', 'repositories.json', 'jumpserver-snapshot.json', 'ecs-snapshot.json',
  'clb-snapshot.json', 'nat-snapshot.json', 'server-specs.json', 'dms-snapshot.json',
  'cloud-dns-snapshot.json', 'dns-snapshot.json', 'eip-snapshot.json',
]);
const jumpserverViews = new Set(['jumpserver-assets.json', 'jumpserver-routes.json']);
const suffix = '.js';
const prefix = '\0envscope-snapshot:';

// Preserve source typing and fixture imports for Node scripts. In the web
// module graph, the seed never reaches Vite's JSON loader or the output chunks.
export function runtimeSnapshotImports(root) {
  const lib = resolve(root, 'lib');
  const reader = join(lib, 'runtime-snapshots.ts');
  return {
    name: 'envscope-runtime-snapshot-imports',
    enforce: 'pre',
    resolveId(source, importer) {
      if (!importer) return;
      const name = basename(source);
      if (!names.has(name) && !jumpserverViews.has(name)) return;
      const file = source.startsWith('@/') ? resolve(root, source.slice(2))
        : source.startsWith('.') ? resolve(dirname(importer), source) : source;
      if (file === join(lib, name)) return prefix + name + suffix;
    },
    load(id) {
      if (!id.startsWith(prefix)) return;
      return `import { requireSnapshot } from ${JSON.stringify(reader)};
export default requireSnapshot(${JSON.stringify(id.slice(prefix.length, -suffix.length))});`;
    },
    configureServer(server) {
      // npm run dev has no Python gateway. Use the checked-in fixtures through
      // the same API contract; Docker always serves the configured data volume.
      server.middlewares.use('/api/runtime-snapshots', async (req, res, next) => {
        if (req.method !== 'GET') return next();
        const path = req.url?.split('?')[0] ?? '';
        const name = path === '/current' ? 'snapshot.json' : path.slice('/development/'.length);
        if (path !== '/current' && (!path.startsWith('/development/') || (!names.has(name) && !jumpserverViews.has(name)))) {
          res.statusCode = 404;
          return res.end();
        }
        try {
          const data = await readFile(join(lib, jumpserverViews.has(name) ? 'jumpserver-snapshot.json' : name));
          res.setHeader('Content-Type', 'application/json; charset=utf-8');
          res.setHeader('Cache-Control', 'no-store');
          res.end(path === '/current' ? JSON.stringify({
            version: 'development', inventoryDate: JSON.parse(data).collectedAt,
          }) : data);
        } catch {
          res.statusCode = 503;
          res.end();
        }
      });
    },
  };
}
