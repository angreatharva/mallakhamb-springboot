#!/usr/bin/env node
'use strict';
/**
 * Replay a recorded twin-run corpus and compare (04 §2).
 *
 *   node twinrun/replay.js --name=probe            # against a fresh Node server, once
 *   node twinrun/replay.js --name=probe --runs=2   # the Stage 1 gate: twice, zero diffs each time
 *   node twinrun/replay.js --name=probe --recompare=1   # compare a saved replay again, no servers
 *
 * Each run starts a fresh private MongoDB and server at the corpus's clock, re-runs the bootstrap steps, then sends
 * every recorded request in order - with the identities learned so far (ids, tokens, CSRF) translated to the replay's
 * own - and compares status, headers, body, the database changes and the socket frames (sockets.js) with compare.js. Differences listed in
 * twinrun/allowed-diffs.json (by step, method, route pattern and where) are reported but do not fail the run.
 * Report: build/twinrun/replay-<name>-<run>.json.
 *
 * Stage 2 adds `--side=java`: the same, with the Spring Boot war as the server (java-server.js; build it first with
 * ./gradlew :app:bootWar). While Java has only some modules, an exchange Java answers with ROUTE_NOT_FOUND is counted
 * as not ported (report.notPorted) instead of as diffs; what follows from it (state Java never built) still diffs.
 * `--until=<step>` stops after that corpus step.
 *
 *   node twinrun/replay.js --name=season --side=java --until=players
 */
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const crypto = require('node:crypto');
const { startMongo } = require('../lib/mongo');
const { startNodeServer } = require('./node-server');
const { startJavaServer } = require('./java-server');
const { watchChanges } = require('./changes');
const { send, decodeBody, bodyOf } = require('./proxy');
const { Bindings, Comparer } = require('./compare');
const { compareNetEffect } = require('./db-diff');
const { clientEnv, runScript, referenceDigest, withSockets, CORPUS_ROOT } = require('./record');
const { createObservers, compareSockets, SOCKET_RULES } = require('./sockets');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const ALLOWED = path.join(BACKEND, 'twinrun', 'allowed-diffs.json');
const RULES = path.join(BACKEND, 'twinrun', 'compare-rules.json');
// per side, so both replays can run at once
const PORTS = { node: 5102, java: 5104 };
const MONGO_PORTS = { node: 27118, java: 27120 }; // their own, so a replay can run beside a recording

const arg = (name) => {
  const hit = process.argv.slice(2).find((a) => a.startsWith(`--${name}=`));
  return hit ? hit.slice(name.length + 3) : undefined;
};

/** JSON lines from a buffer, one line at a time (a season does not fit in one string). */
function readJsonl(buf) {
  const out = [];
  let start = 0;
  for (let i = buf.indexOf(10); i !== -1; i = buf.indexOf(10, start)) {
    if (i > start) out.push(JSON.parse(buf.toString('utf8', start, i)));
    start = i + 1;
  }
  if (start < buf.length) out.push(JSON.parse(buf.toString('utf8', start)));
  return out;
}

function loadCorpus(name) {
  const dir = path.join(CORPUS_ROOT, name);
  const meta = JSON.parse(fs.readFileSync(path.join(dir, 'meta.json'), 'utf8'));
  const file = path.join(dir, 'exchanges.jsonl.gz');
  if (!fs.existsSync(file)) throw new Error(`twinrun: ${file} is missing; it is not committed (K34): record it with npm run twin:record -- --name=${name}`);
  const gz = fs.readFileSync(file);
  const sha256 = crypto.createHash('sha256').update(gz).digest('hex');
  if (sha256 !== meta.sha256) throw new Error(`twinrun: ${file} is not the corpus meta.json describes (sha256 ${sha256}, meta ${meta.sha256})`);
  const entries = readJsonl(zlib.gunzipSync(gz));
  if (entries.length !== meta.entries) throw new Error(`twinrun: corpus ${name} has ${entries.length} entries, meta says ${meta.entries}`);
  return { meta, entries };
}

function loadAllowed() {
  if (!fs.existsSync(ALLOWED)) return [];
  return JSON.parse(fs.readFileSync(ALLOWED, 'utf8')).allowed.map((a) => {
    if (!a.finding) throw new Error(`twinrun: allowed diff for ${a.route} names no finding or decision`);
    return { ...a, route: new RegExp(a.route), where: new RegExp(a.where) };
  });
}

const isAllowed = (allowed, entry, diff, side = 'node') =>
  allowed.some((a) => (!a.side || a.side === side)
    && (!a.seqs || a.seqs.includes(entry.seq))
    && (!a.step || a.step === entry.step)
    && (!a.method || a.method === entry.request?.method)
    && a.route.test(entry.request?.path ?? `<${entry.kind}>`)
    && a.where.test(diff.where));

/** The request to send: the recorded one, with identities seen so far replaced by the replay's own. */
function translateRequest(request, bindings) {
  const body = decodeBody(request.body);
  const text = request.body?.text !== undefined ? bindings.translate(request.body.text) : null;
  return {
    method: request.method,
    path: bindings.translate(request.path),
    headers: request.headers.map(([k, v]) => [k, bindings.translate(v)]),
    body: text !== null ? Buffer.from(text, 'utf8') : body,
  };
}

/**
 * The route-specific relaxations of twinrun/compare-rules.json, each tied to a finding:
 * [{ method?, route, where, compare: 'multiset' | 'key-order', finding }].
 */
function loadRules() {
  if (!fs.existsSync(RULES)) return [];
  return JSON.parse(fs.readFileSync(RULES, 'utf8')).rules.map((r) => {
    if (!r.finding) throw new Error(`twinrun: compare rule for ${r.route} names no finding`);
    return { ...r, routeRe: new RegExp(r.route), whereRe: new RegExp(r.where) };
  });
}

const rulesFor = (rules, entry) => [
  ...(entry.kind === 'http' ? rules.filter((r) => (!r.method || r.method === entry.request.method) && r.routeRe.test(entry.request.path)) : []),
  ...SOCKET_RULES,
];

/**
 * Captured email (e2e_outbox) is left out of the per-entry net effect: Node writes it in the background after the
 * response, so the recorder pins it to whichever entry is open then, and Java's capture runs inline (K149). The mail
 * itself is compared by contract:notifications.
 */
const withoutOutbox = (db) => (Array.isArray(db) ? db.filter((c) => c.coll !== 'e2e_outbox') : db);

/** Compare what one entry produced on replay (`got`: { status, headers, body, db }) with what was recorded. */
function compareEntry(cmp, entry, got) {
  if (entry.kind === 'http') {
    if (got.status !== entry.response.status) cmp.diff('status', entry.response.status, got.status, 'status differs');
    cmp.headers('headers', entry.response.headers, got.headers);
    cmp.body('body', entry.response.body, got.body);
  }
  compareNetEffect(cmp, withoutOutbox(entry.db), withoutOutbox(got.db));
  compareSockets(cmp, entry.sockets, got.sockets);
}

/** One entry compared and classified; on the Java side, what is not ported yet is counted instead (see forJava). */
function evaluate({ report, allowed, cmp, entry, got, side }) {
  if (side === 'java' && entry.kind === 'http' && notPortedOnJava(got) && !notPortedOnJava(entry.response)) { // Node's own 404 is compared
    const route = `${entry.request.method} ${entry.request.path.split('?')[0].replace(/[0-9a-f]{24}/g, ':id')}`;
    report.notPorted[route] = (report.notPorted[route] || 0) + 1;
    return;
  }
  const held = side === 'java' ? forJava(entry, report) : entry;
  compareEntry(cmp, held, got);
  // Stage 5: Java's socket frames are compared like Node's (K149)
  classify(report, allowed, held, cmp.diffs);
}

/** Diffs of one entry as report rows, split into allowed and not. */
function classify(report, allowed, entry, diffs) {
  for (const d of diffs) {
    const row = { seq: entry.seq, step: entry.step, request: entry.request ? `${entry.request.method} ${entry.request.path}` : `<${entry.kind}>`, ...d };
    (isAllowed(allowed, entry, d, report.side) ? report.allowedDiffs : report.diffs).push(row);
  }
}

/**
 * What Java is held to, from what Node recorded (counted in the report, each tied to a decision):
 * - the email Node captured (e2e_outbox) is counted here; withoutOutbox leaves it out of every entry (K149);
 * - Node in development adds `stack` and `name` to an error body; Java never sends a stack trace (K79, drift).
 */
function forJava(entry, report) {
  let out = entry;
  if (Array.isArray(entry.db) && entry.db.some((c) => c.coll === 'e2e_outbox')) {
    report.emailNotPorted += entry.db.filter((c) => c.coll === 'e2e_outbox').length;
    out = { ...out, db: entry.db.filter((c) => c.coll !== 'e2e_outbox') };
  }
  const text = entry.response?.body?.text;
  if (typeof text === 'string' && text.includes('"stack"')) {
    try {
      const body = JSON.parse(text);
      if (body?.error && typeof body.error === 'object' && 'stack' in body.error) {
        delete body.error.stack;
        delete body.error.name;
        report.devStackStripped += 1;
        const stripped = JSON.stringify(body);
        out = { ...out, response: { ...out.response, body: { ...out.response.body, text: stripped } } };
        // the stack is what put Node's body over compression's 1 KB threshold: without it, no gzip either
        if (Buffer.byteLength(stripped) < 1024) {
          const { encoding: _gzip, ...plain } = out.response.body;
          const headers = out.response.headers.filter(([k]) => k.toLowerCase() !== 'content-encoding');
          out = { ...out, response: { ...out.response, headers, body: plain } };
        }
      }
    } catch {
      /* not JSON */
    }
  }
  return out;
}

/** Did Java answer this exchange as a route it does not have? */
const notPortedOnJava = (got) => {
  if (got.status !== 404 || typeof got.body?.text !== 'string') return false;
  try {
    return JSON.parse(got.body.text)?.error?.code === 'ROUTE_NOT_FOUND';
  } catch {
    return false;
  }
};

async function replayOnce({ name, run, corpus, side = 'node', until = null }) {
  const { meta } = corpus;
  const entries = stepsUntil(meta, corpus.entries, until);
  const db = `twin_test_${name.replace(/-/g, '_')}_replay_e2e`;
  const mongo = await startMongo({ port: MONGO_PORTS[side], name: side === 'java' ? `replay-${name}-java` : `replay-${name}` });
  const logDir = path.join(BACKEND, 'build', 'twinrun', `replay-${name}`);
  fs.mkdirSync(logDir, { recursive: true });
  const allowed = loadAllowed();
  const rules = loadRules();
  const bindings = new Bindings();
  const received = [];
  const report = { name, run, side, until, reference: referenceDigest(), recordedFrom: meta.reference, entries: entries.length, diffs: [], allowedDiffs: [], notPorted: {}, socketDiffs: 0, emailNotPorted: 0, devStackStripped: 0 };
  let node;
  let client;
  let changes;
  let observers;
  const started = Date.now();
  try {
    const start = side === 'java' ? startJavaServer : startNodeServer;
    node = await start({ port: PORTS[side], mongoUri: mongo.uriFor(db), mongoPort: mongo.port, clockStart: meta.clockStart, seed: meta.seed, name: `replay-${name}-${side}-${run}` });
    client = mongo.client(db);
    await client.connect();
    changes = await watchChanges(client, db);
    observers = createObservers(node.socketUrl || node.url);
    const env = clientEnv({ mongoUri: mongo.uriFor(db), apiUrl: node.url, clockStart: meta.clockStart });

    let step = null;
    for (const entry of entries) {
      if (entry.step !== step) {
        step = entry.step;
        console.log(`    run ${run} ${step.padEnd(15)} from #${entry.seq}  ${report.diffs.length} diffs so far  ${Math.round((Date.now() - started) / 1000)}s`);
      }
      const cmp = new Comparer(bindings, rulesFor(rules, entry));
      let got;
      if (entry.kind === 'bootstrap') {
        await runScript(entry.argv, env, path.join(logDir, `${entry.step}-${run}.log`));
        got = { db: await changes.fence() };
        withSockets(got, await observers.after({ db: got.db }));
      } else if (entry.kind === 'socket') {
        await observers.act(JSON.parse(bindings.translate(JSON.stringify(entry.action))));
        got = { db: await changes.fence() };
        withSockets(got, await observers.after({ method: 'SOCKET', db: got.db }));
      } else {
        const response = await send(node.url, translateRequest(entry.request, bindings));
        got = { status: response.status, headers: response.headers, body: bodyOf(response.body, response.headers), db: await changes.fence() };
        withSockets(got, await observers.after({ method: entry.request.method, response: got, db: got.db }));
      }
      received.push({ seq: entry.seq, ...got });
      evaluate({ report, allowed, cmp, entry, got, side });
    }
  } finally {
    if (observers) observers.close();
    if (changes) await changes.close().catch(() => {});
    if (client) await client.close().catch(() => {});
    if (node) await node.stop();
    await mongo.stop();
  }
  report.seconds = Math.round((Date.now() - started) / 100) / 10;
  report.bindings = bindings.forward.size;
  writeReport(report);
  // What the server answered, so a change to the comparison can be re-checked offline (twinrun/recompare.js).
  // Line by line: the season's answers do not fit in one string.
  const gzip = zlib.createGzip();
  const done = new Promise((resolve, reject) => gzip.pipe(fs.createWriteStream(receivedFile(name, run, side))).on('finish', resolve).on('error', reject));
  for (const r of received) if (!gzip.write(`${JSON.stringify(r)}\n`)) await new Promise((resolve) => gzip.once('drain', resolve));
  gzip.end();
  await done;
  return report;
}

const receivedFile = (name, run, side = 'node') => path.join(BACKEND, 'build', 'twinrun', `replay-${name}${side === 'node' ? '' : `-${side}`}-${run}.received.jsonl.gz`);
const writeReport = (report) =>
  fs.writeFileSync(path.join(BACKEND, 'build', 'twinrun', `replay-${report.name}${!report.side || report.side === 'node' ? '' : `-${report.side}`}-${report.run}.json`), `${JSON.stringify(report, null, 2)}\n`);

/** Compare a saved replay again (after a change to compare.js): no servers, same bindings logic. */
function stepsUntil(meta, entries, until) {
  if (!until) return entries;
  const last = meta.steps.indexOf(until);
  if (last === -1) throw new Error(`twinrun: --until=${until} is not a step of ${meta.name} (${meta.steps.join(', ')})`);
  return entries.filter((e) => meta.steps.indexOf(e.step) !== -1 && meta.steps.indexOf(e.step) <= last);
}

function recompare({ name, run, side = 'node', until = null }) {
  const corpus = loadCorpus(name);
  const { meta } = corpus;
  const entries = stepsUntil(meta, corpus.entries, until);
  const received = readJsonl(zlib.gunzipSync(fs.readFileSync(receivedFile(name, run, side))));
  if (received.length !== entries.length) throw new Error(`twinrun: saved replay has ${received.length} entries, corpus ${entries.length}`);
  const allowed = loadAllowed();
  const rules = loadRules();
  const bindings = new Bindings();
  const report = { name, run, side, until, recompared: true, recordedFrom: meta.reference, entries: entries.length, diffs: [], allowedDiffs: [], notPorted: {}, socketDiffs: 0, emailNotPorted: 0, devStackStripped: 0 };
  entries.forEach((entry, i) => {
    const cmp = new Comparer(bindings, rulesFor(rules, entry));
    evaluate({ report, allowed, cmp, entry, got: received[i], side });
  });
  report.bindings = bindings.forward.size;
  writeReport(report);
  return report;
}

async function replay({ name, runs, side = 'node', until = null }) {
  const corpus = loadCorpus(name);
  const reports = [];
  for (let run = 1; run <= runs; run++) {
    const report = await replayOnce({ name, run, corpus, side, until });
    reports.push(report);
    const notPorted = Object.values(report.notPorted).reduce((a, b) => a + b, 0);
    console.log(`  run ${run} (${side}${until ? `, until ${until}` : ''}): ${report.entries} entries, ${report.diffs.length} diffs, ${report.allowedDiffs.length} allowed, ${notPorted} not ported${side === 'java' ? `, ${report.emailNotPorted} captured emails not compared, ${report.devStackStripped} dev stack traces stripped` : ''}, ${report.bindings} identities bound, ${report.seconds}s`);
    for (const [route, n] of Object.entries(report.notPorted)) console.log(`    not ported: ${route} x${n}`);
    if (report.reference !== report.recordedFrom) console.log('  note: Node reference changed since the corpus was recorded');
    for (const d of report.diffs.slice(0, 20)) {
      console.log(`    #${d.seq} ${d.step} ${d.request} ${d.where}: ${d.why}\n      recorded ${JSON.stringify(d.recorded)?.slice(0, 200)}\n      replayed ${JSON.stringify(d.replayed)?.slice(0, 200)}`);
    }
  }
  return reports;
}

if (require.main === module && arg('recompare')) {
  const report = recompare({ name: arg('name') || 'season', run: Number(arg('recompare')), side: arg('side') || 'node', until: arg('until') || null });
  console.log(`  recompared run ${report.run} (${report.side}): ${report.diffs.length} diffs, ${report.allowedDiffs.length} allowed, ${Object.values(report.notPorted).reduce((a, b) => a + b, 0)} not ported, ${report.bindings} identities bound`);
  if (report.diffs.length) process.exitCode = 1;
} else if (require.main === module) {
  replay({ name: arg('name') || 'season', runs: Number(arg('runs') || 1), side: arg('side') || 'node', until: arg('until') || null })
    .then((reports) => { if (reports.some((r) => r.diffs.length)) process.exitCode = 1; })
    .catch((error) => {
      console.error(error.stack || error.message);
      process.exitCode = 1;
    });
}

module.exports = { replay, replayOnce, recompare, loadCorpus, translateRequest, loadRules };
