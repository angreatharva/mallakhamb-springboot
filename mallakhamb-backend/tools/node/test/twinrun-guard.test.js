'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { GUARD } = require('../twinrun/node-server');
const { assertTwinUri } = require('../lib/mongo');

test('the twin-run guard: no .env, loopback only, never 27017, no DNS', () => {
  const out = JSON.parse(execFileSync(process.execPath, ['--require', GUARD, path.join(__dirname, 'fixtures', 'guard-probe.js')], { encoding: 'utf8' }));
  assert.deepEqual(out.dotenv, { parsed: {} });
  assert.equal(out.loopback, 'connected');
  assert.match(out.ownersMongo, /twinrun guard: connection to 127\.0\.0\.1:27017 refused/);
  assert.match(out.external, /twinrun guard: connection to 93\.184\.215\.14:443 refused/);
  assert.match(out.dns, /twinrun guard: DNS lookup of example\.com refused/);
});

test('only the private MongoDB and twin_test_* databases are accepted', () => {
  assert.equal(assertTwinUri('mongodb://127.0.0.1:27117/twin_test_a_e2e'), 'twin_test_a_e2e');
  for (const bad of ['mongodb://127.0.0.1:27017/twin_test_a', 'mongodb://127.0.0.1:27117/mallakhamb', 'mongodb+srv://cluster.example.net/twin_test_a', 'mongodb://10.0.0.5:27117/twin_test_a']) {
    assert.throws(() => assertTwinUri(bad), /refusing database URI/, bad);
  }
});
