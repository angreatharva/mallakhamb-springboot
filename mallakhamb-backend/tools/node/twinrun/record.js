#!/usr/bin/env node
'use strict';
/**
 * Record a twin-run corpus from the Node reference server (04 §2).
 *
 *   node twinrun/record.js --name=season-start --steps=superadmin..players
 *
 * Starts a private MongoDB (127.0.0.1:27117, data under build/twinrun) and the Node server on a fresh
 * twin_test_<name>_e2e database, puts the recording proxy in front of it, and runs Node's own season scripts
 * (Server/scripts, see steps.js) against the proxy, one step at a time, every process under the twin-run guard and
 * clock. Writes mallakhamb-backend/twinrun/corpus/<name>/{meta.json,exchanges.jsonl.gz}: each HTTP exchange in order
 * with the database changes and socket frames it caused (sockets.js), and each bootstrap step with its direct writes.
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const zlib = require('node:zlib');
const { spawn } = require('node:child_process');
const { SERVER } = require('../lib/server');
const { startMongo } = require('../lib/mongo');
const { startNodeServer, twinEnv, GUARD, DEFAULT_SEED } = require('./node-server');
const { watchChanges } = require('./changes');
const { startProxy, bodyOf } = require('./proxy');
const { selectSteps } = require('./steps');
const { createObservers } = require('./sockets');
const { buildScenario, sampleIds } = require('./socket-scenario');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const CORPUS_ROOT = path.join(BACKEND, 'twinrun', 'corpus');
const CLOCK = path.join(__dirname, 'clock-preload.js');
// 14 days before the first seed meet (Server/scripts/seed/meets.json, 2026-10-03), as Node's nightly e2e seeds it:
// every entry window is still open. The season file is used as is (no SEED_SEASON_LEAD_DAYS shift).
const DEFAULT_CLOCK = '2026-09-19T09:00:00.000Z';
const PORTS = { node: 5100, proxy: 5101 };
const SKIPPED = 78;
// The scripted socket step runs after this one: judges are seated and logged in, and nothing is locked yet.
const SOCKETS_AFTER = 'scores';

const arg = (name) => {
  const hit = process.argv.slice(2).find((a) => a.startsWith(`--${name}=`));
  return hit ? hit.slice(name.length + 3) : undefined;
};

/** A digest of the Node code under test, so a corpus says which reference it came from. */
function referenceDigest() {
  const hash = crypto.createHash('sha256');
  const walk = (dir) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
      if (entry.name === 'node_modules' || entry.name === '.env' || entry.name.startsWith('.')) continue;
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) walk(full);
      else {
        hash.update(path.relative(SERVER, full).split(path.sep).join('/'));
        hash.update(fs.readFileSync(full));
      }
    }
  };
  for (const dir of ['src', 'scripts']) walk(path.join(SERVER, dir));
  return hash.digest('hex');
}

/** The environment of a client script: the twin settings, the private database, and the proxy as its API. */
function clientEnv({ mongoUri, apiUrl, clockStart }) {
  return twinEnv({
    MONGODB_URI: mongoUri,
    SEED_API_URL: `${apiUrl}/api`,
    PERF_BASE_URL: apiUrl,
    PERF_API_URL: apiUrl,
    TWINRUN_CLOCK_START: clockStart,
    SEED_SUPERADMIN_EMAIL: 'Superadmin@gmail.com',
    SEED_SUPERADMIN_PASSWORD: 'Superadmin@2026',
    SEED_ADMIN_EMAIL: 'admin@gmail.com',
    SEED_ADMIN_PASSWORD: 'Admin@2026',
  });
}

function runScript(argv, env, logFile) {
  return new Promise((resolve, reject) => {
    const log = fs.openSync(logFile, 'w');
    const proc = spawn(process.execPath, ['--require', GUARD, '--require', CLOCK, ...argv], { cwd: SERVER, env, stdio: ['ignore', log, log], windowsHide: true });
    proc.once('error', reject);
    proc.once('exit', (code) => {
      fs.closeSync(log);
      // 78 is the season scripts' "skipped" (EX_CONFIG: e.g. the walk-in desk without the OCR sidecar); the chain
      // reports it and carries on, and so does the twin-run. What it sent before skipping is still recorded.
      if (code === 0 || code === SKIPPED) resolve(code === SKIPPED ? 'skipped' : 'ok');
      else reject(new Error(`twinrun: ${argv.join(' ')} exited ${code}; see ${logFile}`));
    });
  });
}

/** Socket frames go on the entry only when there are some. */
function withSockets(entry, frames) {
  if (frames.length) entry.sockets = frames;
}

async function record({ name, steps, clockStart, trace = false }) {
  if (!/^[a-z0-9-]+$/.test(name)) throw new Error('twinrun: --name must be lowercase letters, digits and dashes');
  const db = `twin_test_${name.replace(/-/g, '_')}_e2e`;
  const outDir = path.join(CORPUS_ROOT, name);
  const logDir = path.join(BACKEND, 'build', 'twinrun', `record-${name}`);
  fs.mkdirSync(logDir, { recursive: true });

  const mongo = await startMongo({ name: `record-${name}` });
  let node;
  let client;
  let changes;
  let proxy;
  let observers;
  const entries = [];
  try {
    // --trace: the call tracer writes one line per request and socket event (K40); the wire is unchanged.
    const traceFile = path.join(BACKEND, 'build', 'twinrun', `trace-${name}.jsonl`);
    if (trace) fs.rmSync(traceFile, { force: true });
    node = await startNodeServer({ port: PORTS.node, mongoUri: mongo.uriFor(db), mongoPort: mongo.port, clockStart, seed: DEFAULT_SEED, name: `record-${name}`, env: trace ? { TWINRUN_TRACE: traceFile } : {} });
    client = mongo.client(db);
    await client.connect();
    changes = await watchChanges(client, db);
    // Sockets talk to the server directly: the proxy carries the HTTP exchanges only.
    observers = createObservers(node.url);

    let current = null;
    const skipped = [];
    proxy = await startProxy({
      port: PORTS.proxy,
      target: node.url,
      async onExchange({ request, response }) {
        const entry = {
          seq: entries.length + 1,
          step: current,
          kind: 'http',
          request: { method: request.method, path: request.path, headers: request.headers, body: bodyOf(request.body, request.headers) },
          response: { status: response.status, headers: response.headers, body: bodyOf(response.body, response.headers) },
          db: await changes.fence(),
        };
        withSockets(entry, await observers.after({ method: request.method, response: entry.response, db: entry.db }));
        entries.push(entry);
      },
    });

    const env = clientEnv({ mongoUri: mongo.uriFor(db), apiUrl: proxy.url, clockStart });
    for (const step of steps) {
      current = step.id;
      const before = entries.length;
      const started = Date.now();
      const outcome = await runScript(step.argv, env, path.join(logDir, `${step.id}.log`));
      if (outcome === 'skipped') skipped.push(step.id);
      if (proxy.failure) throw proxy.failure;
      if (step.bootstrap) {
        const entry = { seq: entries.length + 1, step: step.id, kind: 'bootstrap', argv: step.argv, db: await changes.fence() };
        withSockets(entry, await observers.after({ db: entry.db }));
        entries.push(entry);
      }
      if (step.id === SOCKETS_AFTER) {
        const { actions, reason } = buildScenario(observers.known, sampleIds(entries));
        if (!actions) throw new Error(`twinrun: the socket step cannot run: ${reason}`);
        for (const action of actions) {
          await observers.act(action);
          const entry = { seq: entries.length + 1, step: 'sockets', kind: 'socket', action, db: await changes.fence() };
          withSockets(entry, await observers.after({ method: 'SOCKET', db: entry.db }));
          entries.push(entry);
        }
      }
      const writes = entries.slice(before).reduce((n, e) => n + e.db.length, 0);
      const frames = entries.slice(before).reduce((n, e) => n + (e.sockets?.length ?? 0), 0);
      console.log(`  ${step.id.padEnd(15)} ${String(entries.length - before).padStart(5)} entries ${String(writes).padStart(6)} db changes ${String(frames).padStart(5)} frames (${observers.size} sockets)  ${((Date.now() - started) / 1000).toFixed(1)}s${outcome === 'skipped' ? '  (skipped by the script)' : ''}`);
    }

    fs.rmSync(outDir, { recursive: true, force: true });
    fs.mkdirSync(outDir, { recursive: true });
    // Gzipped: the season is thousands of exchanges. Same input, same bytes (zlib is deterministic). The file is not
    // committed (K34); meta.json is, with the file's sha256, so a replay knows it has the corpus that was recorded.
    const jsonl = entries.map((e) => JSON.stringify(e)).join('\n') + '\n';
    const gz = zlib.gzipSync(jsonl, { level: 9 });
    fs.writeFileSync(path.join(outDir, 'exchanges.jsonl.gz'), gz);
    const meta = {
      format: 2, // 2: entries carry `sockets`
      name,
      clockStart,
      seed: DEFAULT_SEED,
      steps: steps.map((s) => s.id),
      skipped,
      database: db,
      reference: referenceDigest(),
      entries: entries.length,
      sha256: crypto.createHash('sha256').update(gz).digest('hex'),
    };
    fs.writeFileSync(path.join(outDir, 'meta.json'), `${JSON.stringify(meta, null, 2)}\n`);
    console.log(`\n  ${entries.length} entries -> ${path.relative(BACKEND, outDir)}`);
    return meta;
  } catch (error) {
    // What was recorded up to the failure, for diagnosis; never a corpus.
    fs.writeFileSync(path.join(logDir, 'partial.jsonl'), entries.map((e) => JSON.stringify(e)).join('\n') + '\n');
    throw error;
  } finally {
    if (proxy) await proxy.close();
    if (observers) observers.close();
    if (changes) await changes.close().catch(() => {});
    if (client) await client.close().catch(() => {});
    if (node) await node.stop();
    await mongo.stop();
  }
}

if (require.main === module) {
  const name = arg('name') || 'season';
  const steps = selectSteps(arg('steps'));
  record({ name, steps, clockStart: arg('clock') || DEFAULT_CLOCK, trace: process.argv.includes('--trace') }).catch((error) => {
    console.error(error.stack || error.message);
    process.exitCode = 1;
  });
}

module.exports = { record, withSockets, clientEnv, runScript, referenceDigest, CORPUS_ROOT, PORTS, DEFAULT_CLOCK };
