'use strict';
/**
 * The twin-run's private MongoDB: its own mongod (single-node replica set, as production) on its own port, with
 * its data under mallakhamb-backend/build/twinrun. It never touches a MongoDB on 27017 and only ever serves
 * databases named twin_test_*. Its TTL monitor is off: the servers under test run on a fake clock, mongod on the
 * real one, so TTL deletes (refresh tokens) would land at random points of a run. No request causes them.
 */
const fs = require('node:fs');
const path = require('node:path');
const net = require('node:net');
const { spawn } = require('node:child_process');
const { MongoClient } = require('mongodb');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const DEFAULT_PORT = 27117;

function mongodBinary() {
  const candidates = [process.env.TWINRUN_MONGOD, 'C:\\Program Files\\MongoDB\\Server\\8.2\\bin\\mongod.exe', '/usr/bin/mongod', '/usr/local/bin/mongod'].filter(Boolean);
  const found = candidates.find((p) => fs.existsSync(p));
  if (!found) throw new Error('twinrun: no mongod found (set TWINRUN_MONGOD)');
  return found;
}

/** Throws unless the URI is the twin-run's own MongoDB and a twin_test_* database. */
function assertTwinUri(uri, port = DEFAULT_PORT) {
  const m = String(uri).match(/^mongodb:\/\/127\.0\.0\.1:(\d+)\/(twin_test_[A-Za-z0-9_]+)(\?.*)?$/);
  if (!m || Number(m[1]) !== port || Number(m[1]) === 27017) {
    throw new Error(`twinrun: refusing database URI ${uri} (only mongodb://127.0.0.1:${port}/twin_test_*)`);
  }
  return m[2];
}

const portOpen = (port) =>
  new Promise((resolve) => {
    const s = net.connect(port, '127.0.0.1');
    s.once('connect', () => { s.destroy(); resolve(true); });
    s.once('error', () => resolve(false));
  });

async function waitFor(check, what, timeoutMs = 30000) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await check()) return;
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`twinrun: timed out waiting for ${what}`);
}

/** Start a fresh private mongod (data wiped) and return { port, uriFor(db), client(), stop() }. */
async function startMongo({ port = DEFAULT_PORT, name = 'default' } = {}) {
  if (port === 27017) throw new Error('twinrun: port 27017 is reserved for the owner\'s MongoDB');
  if (await portOpen(port)) throw new Error(`twinrun: something already listens on ${port}`);
  const dir = path.join(BACKEND, 'build', 'twinrun', `mongo-${name}`);
  fs.rmSync(dir, { recursive: true, force: true });
  fs.mkdirSync(dir, { recursive: true });
  const log = fs.openSync(path.join(dir, '..', `mongod-${name}.log`), 'w');
  const proc = spawn(mongodBinary(), ['--replSet', 'rs0', '--port', String(port), '--bind_ip', '127.0.0.1', '--dbpath', dir, '--quiet', '--setParameter', 'ttlMonitorEnabled=false'], { stdio: ['ignore', log, log], windowsHide: true });
  await waitFor(() => portOpen(port), `mongod on ${port}`);
  const admin = new MongoClient(`mongodb://127.0.0.1:${port}/?directConnection=true`);
  await admin.connect();
  await admin.db('admin').command({ replSetInitiate: { _id: 'rs0', members: [{ _id: 0, host: `127.0.0.1:${port}` }] } });
  await waitFor(async () => (await admin.db('admin').command({ hello: 1 })).isWritablePrimary, 'replica set primary');
  await admin.close();
  const uriFor = (db) => {
    const uri = `mongodb://127.0.0.1:${port}/${db}?replicaSet=rs0&directConnection=true`;
    assertTwinUri(uri, port);
    return uri;
  };
  let stopped = false;
  return {
    port,
    uriFor,
    client: (db) => new MongoClient(uriFor(db)),
    async stop() {
      if (stopped) return;
      stopped = true;
      proc.kill();
      await waitFor(async () => !(await portOpen(port)), `mongod on ${port} to stop`, 15000).catch(() => proc.kill('SIGKILL'));
    },
  };
}

module.exports = { startMongo, assertTwinUri, DEFAULT_PORT };
