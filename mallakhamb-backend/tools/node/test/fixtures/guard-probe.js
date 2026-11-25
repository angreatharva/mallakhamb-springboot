'use strict';
// Runs under twinrun/guard-preload.js (test/twinrun-guard.test.js): reports what the guard allows.
const net = require('node:net');
const dns = require('node:dns');
const out = { dotenv: require('dotenv').config({ path: 'Server/.env' }) };
const tryConnect = (port, host) =>
  new Promise((resolve) => {
    const s = net.connect(port, host);
    s.once('connect', () => { s.destroy(); resolve('connected'); });
    s.once('error', (e) => resolve(e.message));
  });
(async () => {
  const server = net.createServer().listen(0, '127.0.0.1');
  await new Promise((r) => server.once('listening', r));
  out.loopback = await tryConnect(server.address().port, '127.0.0.1');
  out.ownersMongo = await tryConnect(27017, '127.0.0.1');
  out.external = await tryConnect(443, '93.184.215.14');
  out.dns = await new Promise((r) => dns.lookup('example.com', (e) => r(e ? e.message : 'resolved')));
  server.close();
  process.stdout.write(JSON.stringify(out));
})();
