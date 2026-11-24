'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { runInSandbox, FAKE_ENV } = require('../lib/sandbox');

test('the sandbox reads no .env, has only fake settings, and blocks the network', () => {
  const r = runInSandbox(path.join(__dirname, 'fixtures', 'sandbox-probe.js'));
  assert.deepEqual(r.dotenv, { parsed: {} });
  // Windows adds its own identity variables to every child process; they carry no app configuration.
  const WINDOWS_SYSTEM = ['HOMEDRIVE', 'HOMEPATH', 'LOGONSERVER', 'SYSTEMDRIVE', 'TEMP', 'TMP', 'USERDOMAIN', 'USERNAME', 'USERPROFILE', 'WINDIR', 'COMSPEC'];
  const allowed = new Set([...Object.keys(FAKE_ENV), 'SYSTEMROOT', 'PATH', ...WINDOWS_SYSTEM]);
  const extra = r.envKeys.filter((k) => !allowed.has(k) && !/^(NODE_|__|=)/.test(k));
  assert.deepEqual(extra, [], `unexpected environment variables in the sandbox: ${extra.join(', ')}`);
  for (const k of ['netConnect', 'socketConnect', 'dnsLookup']) assert.match(r[k], /sandbox: .* is blocked/, k);
});
