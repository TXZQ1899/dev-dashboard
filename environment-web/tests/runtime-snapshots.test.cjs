const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

const source = ts.transpileModule(fs.readFileSync('lib/runtime-snapshots.ts', 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText;

test('a document pins its first version across overlapping page loads and retries', async () => {
  const paths = [];
  let active = 'v1';
  let failed = false;
  const sandbox = { exports: {}, fetch: async path => {
    paths.push(path);
    if (path.endsWith('/current')) return { ok: true, json: async () => ({ version: active }) };
    if (path.endsWith('/repositories.json') && !failed) {
      failed = true;
      return { ok: false };
    }
    return { ok: true, json: async () => ({ path }) };
  } };
  vm.runInNewContext(source, sandbox);
  const { loadSnapshots, requireSnapshot } = sandbox.exports;
  assert.throws(() => requireSnapshot('snapshot.json'), /not loaded/);

  await Promise.all([loadSnapshots(['snapshot.json']), loadSnapshots(['snapshot.json'])]);
  active = 'v2';
  await assert.rejects(loadSnapshots(['repositories.json']), /快照读取失败/);
  await loadSnapshots(['repositories.json', 'snapshot.json']);
  assert.equal(requireSnapshot('repositories.json').path, '/api/runtime-snapshots/v1/repositories.json');
  assert.deepEqual(paths, [
    '/api/runtime-snapshots/current', '/api/runtime-snapshots/v1/snapshot.json',
    '/api/runtime-snapshots/v1/repositories.json', '/api/runtime-snapshots/v1/repositories.json',
  ]);
});
