'use strict';
/**
 * Browsers against Node's real server (contract/session.js, contract/register.js): a private mongod, Node in
 * production with a frozen clock (contract/login.js's settings), seeded collections, then steps by actors with their
 * own cookie jars (cookie paths honoured, cleared cookies dropped). A step is { name, actor, method, path, sortKeys (key names whose object value is put in alphabetical key order), userType
 * (X-User-Type), sendHeaders (more request headers), body, bearer (the actor's last login token as Authorization), keepHeaders (more reply headers to
 * record, lower-case), settleData (fields of the reply's `data` an upsert orders as mongod pleases: put in this order, as
 * settleFields does for a dump), settleTies (the key a `data` list is sorted by: neighbours with the same value, which mongod
 * returns in any order, are put in _id order), server (another server calls, as Razorpay does: no cookies, no CSRF token), metrics (a /metrics scrape: compared as
 * lib/metrics-text.js normalises it), prep }. A socket step is { name, socket: 'connect' | 'emit' | 'disconnect', as (the
 * socket's label), actor (whose login token or cookies it uses), auth ({ token: '<token>' } for the actor's token, a raw
 * token, or { userType } for the cookie), cookie (send the actor's cookies), origin, event, data }; from the first one on,
 * every step also records `frames`: what each socket received, by label, in arrival order. prep copies another actor's jar
 * ({ copy }) or puts a cookie in ({ cookie: [name, value] }, value '<seed:NAME>' for a seeded refresh token or
 * '<cookie:ACTOR:NAME>' for another jar's cookie). Recorded per step: status, Set-Cookie, the rate-limit headers,
 * Content-Type, body and the collections that changed, masked as contract/login.js masks.
 *
 * Emailed codes: a code goes out only by email, and only its SHA-256 is stored: a reset code in `resetPasswordToken`
 * (labelled `otp`), an account request's code in `codeHash` (`code`). After each step the runner finds every new stored
 * hash, recovers its six-digit code by trying them all (codes are 100000-999999), numbers it per label (`otp#n`,
 * shown as <sha256(otp#n)>) and puts it into later requests for `<otp#n>` or `<code#n>`.
 */
const CODE_HASH = /"(resetPasswordToken|codeHash)":"([0-9a-f]{64})"/g;
const LABEL = { resetPasswordToken: 'otp', codeHash: 'code' };

/** The six-digit code whose SHA-256 is `hash`, or null. */
function recoverCode(hash) {
  for (let n = 100000; n <= 999999; n++) {
    if (crypto.createHash('sha256').update(String(n)).digest('hex') === hash) return String(n);
  }
  return null;
}

const fs = require('node:fs');
const crypto = require('node:crypto');
const { MongoClient, BSON } = require('mongodb');
const { startMongo } = require('../lib/mongo');
const { startNodeServer, DEFAULT_SEED } = require('../twinrun/node-server');
const L = require('./login');
const { normalizeMetrics } = require('../lib/metrics-text');
const { io } = require('socket.io-client');

const SOCKET_SETTLE_MS = 250;

/** A browser's cookie jar: name -> { value, path }; a cleared cookie is dropped. */
class Jar {
  constructor() {
    this.cookies = new Map();
  }

  take(setCookies) {
    for (const c of setCookies) {
      const [pair, ...attrs] = c.split(';').map((x) => x.trim());
      const i = pair.indexOf('=');
      const name = pair.slice(0, i);
      const value = pair.slice(i + 1);
      const p = (attrs.find((a) => /^path=/i.test(a)) || 'Path=/').slice(5);
      const expires = attrs.find((a) => /^expires=/i.test(a));
      if (value === '' || (expires && Date.parse(expires.slice(8)) <= 1000)) this.cookies.delete(name);
      else this.cookies.set(name, { value, path: p });
    }
  }

  header(pathname) {
    const bare = pathname.split('?')[0];
    return [...this.cookies]
      .filter(([, c]) => c.path === '/' || bare === c.path || bare.startsWith(`${c.path}/`))
      .map(([n, c]) => `${n}=${c.value}`)
      .join('; ');
  }
}

/**
 * A raw request body (express.raw routes: a workbook, a photo): `{ type, file }` (a file under contract/), `{ type,
 * base64 }`, or `{ type, pkZeros: n }` for "PK" and n zero bytes (the size limits, without megabytes in the
 * recording). The step keeps `raw` as it is; the Java replay builds the same bytes.
 */
function rawBytes(raw) {
  // `pad`: that many zero bytes after the file (a valid PDF that is over a size limit)
  if (raw.file !== undefined) return Buffer.concat([require('node:fs').readFileSync(require('node:path').join(__dirname, '..', '..', '..', 'contract', raw.file)), Buffer.alloc(raw.pad || 0)]);
  if (raw.pkZeros !== undefined) return Buffer.concat([Buffer.from('PK'), Buffer.alloc(raw.pkZeros)]);
  return Buffer.from(raw.base64, 'base64');
}

/** Runs the steps and writes (or --check's) `out`; `label` names the file in messages. */
/** `"key":<number>` (or a 32-hex digest, `"fingerprint"`) as `"key":"<n>"` for each key named (the replay does the same). */
function maskNumbers(text, keys) {
  return keys.reduce((t, k) => t.replace(new RegExp(`"${k}":(?:-?[0-9.e+]+|"[0-9a-f]{32}")`, 'g'), `"${k}":"<n>"`), text);
}

/**
 * The fields of `keys` that a document has, put back in `keys`' order in the slots they hold: an upsert's base document
 * takes its filter's equality fields in an order mongod does not fix (it differs run to run), the rest stays exact.
 */
/**
 * A collection whose documents are inserted in an order Node does not fix (background emails sent side by side):
 * sorted by their content without the leading _id, so the dump is the same run to run. StepsContractTestBase sorts the
 * same way.
 */
const LEADING_ID = /^\{"_id":\{"\$oid":"[0-9a-f]{24}"\},/;
/**
 * A stored PDF (a template's `pdf`) as `<pdf SHA>` when it is the very bytes that were uploaded (the document's own
 * `sha256`), else `<generated pdf>`: another library writes a re-built page differently (StepsContractTestBase does the same).
 */
function maskPdf(doc) {
  return doc.replace(/"pdf":\{"\$binary":\{"base64":"([^"]*)","subType":"00"\}\}/, (m, b64) => {
    const sha = crypto.createHash('sha256').update(Buffer.from(b64, 'base64')).digest('hex');
    return doc.includes(`"sha256":"${sha}"`) ? `"pdf":"<pdf ${sha.slice(0, 16)}>"` : '"pdf":"<generated pdf>"';
  });
}

function settleDocs(docs) {
  const key = (d) => d.replace(LEADING_ID, '');
  return [...docs].sort((a, b) => (key(a) < key(b) ? -1 : key(a) > key(b) ? 1 : 0));
}

function sortKeysUnder(value, names) {
  if (Array.isArray(value)) return value.map((v) => sortKeysUnder(v, names));
  if (value === null || typeof value !== 'object') return value;
  return Object.fromEntries(Object.entries(value).map(([k, v]) => {
    const inner = sortKeysUnder(v, names);
    return [k, names.includes(k) && inner && typeof inner === 'object' ? Object.fromEntries(Object.entries(inner).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))) : inner];
  }));
}

function settleFields(doc, keys) {
  if (!keys) return doc;
  const names = Object.keys(doc);
  const held = keys.filter((k) => names.includes(k));
  let i = 0;
  const out = {};
  for (const k of names) {
    const key = keys.includes(k) ? held[i++] : k;
    out[key] = doc[key];
  }
  return out;
}

async function recordSteps({ label, script, out, mongoPort, nodePort, db: dbName, collections, seed, seeded = {}, steps, settle = () => 0, recordIndexes = false, nodeEnv = {}, unorderedFields = {}, unorderedDocs = [], maskPdfs = false }) {
  const check = process.argv.includes('--check');
  const mongo = await startMongo({ port: mongoPort, name: label });
  let json;
  try {
    const client = new MongoClient(mongo.uriFor(dbName), { directConnection: true });
    await client.connect();
    const db = client.db(dbName);
    await db.dropDatabase();
    const node = await startNodeServer({ port: nodePort, mongoUri: mongo.uriFor(dbName), mongoPort: mongo.port, clockStart: L.CLOCK, seed: DEFAULT_SEED, name: `contract-${label}`, env: { ...L.PRODUCTION, ...nodeEnv } });
    const sockets = new Map(); // label -> { socket, frames }
    try {
      for (const [coll, docs] of Object.entries(seed)) {
        await db.collection(coll).insertMany(docs.map((d) => BSON.EJSON.parse(JSON.stringify(d), { relaxed: false })));
      }
      const csrf = await L.csrfToken(node.url);
      const masker = L.makeMasker();
      for (const [name, raw] of Object.entries(seeded)) masker.known(raw, `seed:${name}`);
      const jars = new Map();
      const tokens = new Map();
      const jarOf = (actor) => {
        if (!jars.has(actor)) {
          const j = new Jar();
          j.cookies.set('csrf-token', { value: encodeURIComponent(csrf.cookie), path: '/' });
          jars.set(actor, j);
        }
        return jars.get(actor);
      };
      const dump = async () => {
        const o = {};
        for (const c of collections) o[c] = (await db.collection(c).find({}).sort({ _id: 1 }).toArray()).map((d) => BSON.EJSON.stringify(settleFields(d, unorderedFields[c]), { relaxed: false }));
        for (const c of unorderedDocs) if (o[c]) o[c] = settleDocs(o[c]);
        if (maskPdfs) for (const c of collections) o[c] = o[c].map(maskPdf);
        return o;
      };
      // a replay that reads without a sort gets Node's order only on Node's indexes, the migrations' included
      // (startup.js --migrate builds them; Java runs no migration, ADR-008)
      const indexes = {};
      if (recordIndexes) {
        for (const c of collections) {
          // a collection only the run creates (e2e_outbox) has none yet
          const found = await db.collection(c).indexes().catch((e) => { if (e.code === 26) return []; throw e; });
          indexes[c] = found.filter((i) => i.name !== '_id_').map(({ v, ns, ...i }) => i);
        }
      }
      let before = await dump();
      const codes = { otp: new Map(), code: new Map() }; // label -> (hash -> code), in the order found
      const learnCodes = (snapshot) => {
        for (const docs of Object.values(snapshot)) for (const d of docs) for (const m of d.matchAll(CODE_HASH)) {
          const found = codes[LABEL[m[1]]];
          if (found.has(m[2])) continue;
          const code = recoverCode(m[2]);
          if (!code) continue; // a seeded hash of something else stays as it is
          found.set(m[2], code);
          masker.knownHash(m[2], `${LABEL[m[1]]}#${found.size}`, code);
        }
      };
      learnCodes(before);
      const withCodes = (s) => s.replace(/<(otp|code)#(\d+)>/g, (m, label, i) => {
        const code = [...codes[label].values()][Number(i) - 1];
        if (!code) throw new Error(`${m}: no such code yet`);
        return code;
      });
      const recorded = [];
      const repliesByName = new Map(); // step name -> its reply's parsed body (see <body:...> in a path)
      const usesSockets = steps.some((s) => s.socket);
      const frames = () => {
        const out = {};
        for (const label of [...sockets.keys()].sort()) {
          const got = sockets.get(label).frames.splice(0);
          if (got.length) out[label] = got;
        }
        return masker.exchange({ setCookie: [], db: {}, body: JSON.stringify(out) }).body;
      };
      const authOf = (step) => {
        const a = step.auth || {};
        return a.token === '<token>' ? { ...a, token: tokens.get(step.actor) } : a;
      };
      for (let step of steps) {
        if (step.socket) {
          const jar = jarOf(step.actor);
          let result = null;
          if (step.socket === 'connect') {
            const extraHeaders = { Origin: step.origin === undefined ? L.ORIGIN : step.origin };
            if (step.cookie) extraHeaders.Cookie = jar.header('/socket.io/');
            const socket = io(node.url, { transports: ['websocket'], reconnection: false, forceNew: true, timeout: 5000, auth: authOf(step), extraHeaders });
            const entry = { socket, frames: [] };
            socket.onAny((event, ...args) => entry.frames.push({ event, data: args.length === 1 ? args[0] : args }));
            result = await new Promise((resolve) => {
              socket.once('connect', () => resolve({ connected: true }));
              socket.once('connect_error', (e) => resolve({ connected: false, message: e.message }));
            });
            if (result.connected) sockets.set(step.as, entry);
            else socket.close();
          } else if (step.socket === 'emit') {
            for (const [event, data] of step.emits || [[step.event, step.data]]) sockets.get(step.as).socket.emit(event, data);
          } else if (step.socket === 'disconnect') {
            sockets.get(step.as).socket.disconnect();
          }
          await new Promise((r) => setTimeout(r, settle(step) || SOCKET_SETTLE_MS));
          const got = frames();
          if (step.socket === 'disconnect') sockets.delete(step.as);
          const after = await dump();
          const changed = {};
          for (const c of collections) if (JSON.stringify(after[c]) !== JSON.stringify(before[c])) changed[c] = after[c];
          before = after;
          const { auth, ...rest } = step;
          recorded.push({ ...rest, ...(auth ? { auth } : {}), result, frames: JSON.parse(got), db: masker.exchange({ setCookie: [], db: changed, body: '' }).db });
          continue;
        }
        // a path may carry <body:STEP NAME|data.some.path>: a value from an earlier step's reply (a preview's fingerprint);
        // the recording keeps the path as it was sent, so the replay needs no such lookup
        if (/<body:/.test(step.path)) {
          step = { ...step, path: step.path.replace(/<body:([^|>]+)\|([^>]+)>/g, (m, name, keys) => {
            const reply = repliesByName.get(name);
            if (reply === undefined) throw new Error(`${m}: no such step yet`);
            return String(keys.split('.').reduce((o, k) => o?.[k], reply));
          }) };
        }
        const jar = jarOf(step.actor);
        if (step.prep?.copy) {
          for (const [n, c] of jarOf(step.prep.copy).cookies) jar.cookies.set(n, { ...c });
        }
        if (step.prep?.cookie) {
          const [n, v] = step.prep.cookie;
          const seededRaw = /^<seed:(\w+)>$/.exec(v);
          const other = /^<cookie:(\w+):(\w+)>$/.exec(v);
          const value = seededRaw ? seeded[seededRaw[1]] : other ? jarOf(other[1]).cookies.get(other[2]).value : v;
          jar.cookies.set(n, { value, path: n.startsWith('refresh_token') ? '/api/auth/refresh' : '/' });
        }
        const headers = { Host: L.HOST, 'X-Forwarded-Proto': 'https', Origin: L.ORIGIN, ...(step.server ? {} : { 'X-CSRF-Token': csrf.token }) };
        const cookie = jar.header(step.path);
        if (cookie && !step.server) headers.Cookie = cookie;
        if (step.userType) headers['X-User-Type'] = step.userType;
        if (step.bearer) headers.Authorization = `Bearer ${tokens.get(step.bearer)}`;
        Object.assign(headers, step.sendHeaders || {});
        if (step.method !== 'GET') headers['Content-Type'] = step.raw ? step.raw.type : 'application/json';
        const res = await fetch(`${node.url}${step.path}`, { method: step.method, headers, body: step.method === 'GET' ? undefined : step.raw ? rawBytes(step.raw) : withCodes(JSON.stringify(step.body || {})) });
        // a binary answer (a PDF, a workbook) is kept as base64; the replay compares it in its own way
        // `digest`: the bytes only as their SHA-256 ("sha256:<hex>"), for a reply that must be the very file that was stored
        let body;
        if (step.digest) body = `sha256:${crypto.createHash('sha256').update(Buffer.from(await res.arrayBuffer())).digest('hex')}`;
        else body = step.binary ? Buffer.from(await res.arrayBuffer()).toString('base64') : await res.text();
        const setCookie = res.headers.getSetCookie();
        jar.take(setCookie);
        try {
          const t = JSON.parse(body)?.data?.token;
          if (t && /\/(login|register)$/.test(step.path)) tokens.set(step.actor, t);
        } catch { /* not JSON */ }
        const kept = {};
        for (const [k, v] of res.headers) if (/^(ratelimit|retry-after|content-type|x-new-token)/i.test(k) || (step.keepHeaders || []).includes(k)) kept[k] = v;
        const wait = settle(step) || (usesSockets && sockets.size ? SOCKET_SETTLE_MS : 0);
        if (wait) await new Promise((r) => setTimeout(r, wait));
        const after = await dump();
        learnCodes(after);
        const changed = {};
        for (const c of collections) if (JSON.stringify(after[c]) !== JSON.stringify(before[c])) changed[c] = after[c];
        before = after;
        if (step.metrics) body = normalizeMetrics(body);
        // a value that is the process's own (uptime, heap) is compared by its place only
        if (step.maskNumbers) body = maskNumbers(body, step.maskNumbers);
        // an object mongod builds in an order it does not fix (a $group's keys): its keys in alphabetical order
        if (step.sortKeys) body = JSON.stringify(sortKeysUnder(JSON.parse(body), step.sortKeys));
        if (step.settleData) {
          const parsed = JSON.parse(body);
          if (parsed.data && typeof parsed.data === 'object') parsed.data = settleFields(parsed.data, step.settleData);
          body = JSON.stringify(parsed);
        }
        if (step.settleTies) {
          const parsed = JSON.parse(body);
          const key = step.settleTies;
          for (let i = 1; i < parsed.data.length; i++) {
            for (let j = i; j > 0 && parsed.data[j][key] && parsed.data[j][key] === parsed.data[j - 1][key] && parsed.data[j]._id < parsed.data[j - 1]._id; j--) {
              [parsed.data[j - 1], parsed.data[j]] = [parsed.data[j], parsed.data[j - 1]];
            }
          }
          body = JSON.stringify(parsed);
        }
        try { repliesByName.set(step.name, JSON.parse(body)); } catch { /* not JSON */ }
        const exchange = masker.exchange({ ...step, request: step.method === 'GET' ? null : step.raw ? null : JSON.stringify(step.body || {}), status: res.status, setCookie, headers: kept, body, db: changed });
        recorded.push(usesSockets ? { ...exchange, frames: JSON.parse(frames()) } : exchange);
      }
      json = `${JSON.stringify({
        about: `Generated by tools/node/contract/${script} from Node's server in production on a private mongod; do not edit.`,
        clock: L.CLOCK,
        origin: L.ORIGIN,
        host: L.HOST,
        seed,
        seededTokens: seeded,
        ...(recordIndexes ? { indexes } : {}),
        steps: recorded,
      }, null, 1)}\n`;
    } finally {
      for (const s of sockets.values()) s.socket.close();
      await node.stop();
      await client.close();
    }
  } finally {
    await mongo.stop();
  }
  if (check) {
    const current = fs.existsSync(out) ? fs.readFileSync(out, 'utf8') : null;
    if (current !== json) {
      console.error(`contract/${label}.json differs from what Node answers now`);
      process.exitCode = 1;
    } else console.log(`${label}: up to date`);
  } else {
    fs.writeFileSync(out, json);
    console.log(`${label}: ${JSON.parse(json).steps.length} steps`);
  }
}

const DISPLAY = { competition_1: 'Competition I', competition_2: 'Competition II', competition_3: 'Competition III' };

/**
 * A socket that watches broadcasts (Stage 5): `actor`'s socket (an admin or the super admin), joined to both forms of
 * each category's scoring room ([gender, ageGroup, slug]) and to each competition's room, in one emit step.
 */
function watcher(actor, as, categories = [], competitions = []) {
  const emits = [];
  for (const [g, a, t] of categories) for (const form of [t, DISPLAY[t]]) emits.push(['join_scoring_room', { roomId: `scoring_${g}_${a}_${form}` }]);
  for (const c of competitions) emits.push(['join_competition_room', { competitionId: c }]);
  return [
    { name: `${actor}: a socket that watches`, socket: 'connect', as, actor, auth: { token: '<token>' } },
    { name: `${actor}: joins the rooms it watches`, socket: 'emit', as, emits },
  ];
}

module.exports = { recordSteps, Jar, watcher };
