const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');

const sandbox = { exports: {} };
vm.runInNewContext(ts.transpileModule(fs.readFileSync('lib/jvm-gc-path.ts', 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS },
}).outputText, sandbox);
const { suggestGcLogPath } = sandbox.exports;
const jar = 'java -Xmx2G -jar /var/www/webapps/uc-facade/uc-facade-exec.jar --server.port=8000';

test('suggests the path from available instances when others are missing or unidentifiable', () => {
  assert.equal(suggestGcLogPath([jar, '', 'java -jar relative.jar']), '/var/www/webapps/uc-facade/logs/gc.log');
  assert.equal(suggestGcLogPath([jar, jar]), '/var/www/webapps/uc-facade/logs/gc.log');
});

test('leaves the suggestion empty when no path is identified or identified directories conflict', () => {
  assert.equal(suggestGcLogPath(['', 'java -jar relative.jar']), '');
  assert.equal(suggestGcLogPath([jar, 'java -jar /opt/other/service.jar']), '');
});
