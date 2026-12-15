#!/usr/bin/env node
'use strict';
/**
 * Contract capture (06 Stage 1): the exact wire contract of the Node reference in PRODUCTION mode - Helmet's header
 * set, the session and CSRF cookies with their attributes, the CSRF token format, CORS, the HTTPS backstop, and the
 * error envelopes of the platform edge cases - written to mallakhamb-backend/contract/ (K39).
 *
 *   node contract/capture.js            # write contract/cases.json and contract/CONTRACT.md
 *   node contract/capture.js --check    # capture again and fail if anything differs from the committed files
 *
 * The season corpus (twinrun) is recorded in development, and these are exactly the things that change with
 * NODE_ENV (cookie Secure/SameSite, CSP nonces, the https redirect, sanitised errors), so they are captured here
 * from a production-mode Node configured as deploy/oci/app.env.example. Accounts of every role come from the season's
 * own first steps (superadmin..judges), seeded in development; the logins they made give the credentials. Then Node is
 * restarted in production on the same database and the cases below run against it.
 *
 * Volatile values (JWTs, CSRF tokens, nonces, ids, dates) are masked by their class, so the output is the same on
 * every run and `--check` can hold the Java side and later Node syncs to it.
 */
const fs = require('node:fs');
const path = require('node:path');
const { startMongo } = require('../lib/mongo');
const { startNodeServer, DEFAULT_SEED } = require('../twinrun/node-server');
const { startProxy, send, bodyOf, headerOf } = require('../twinrun/proxy');
const { selectSteps } = require('../twinrun/steps');
const { clientEnv, runScript, DEFAULT_CLOCK } = require('../twinrun/record');
const { buildCases, ROLES } = require('./cases');
const { maskExchange, renderMarkdown } = require('./render');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const OUT = path.join(BACKEND, 'contract');
const MONGO_PORT = 27119;
const PORTS = { seed: 5110, proxy: 5111, prod: 5112 };
const DB = 'twin_test_contract_e2e';
const SEED_STEPS = 'superadmin..judges';

/** Production, as deploy/oci/app.env.example, on a host name of its own (TWIN_SETTINGS already match the rest). */
const ORIGIN = 'https://app.twinrun.test';
const HOST = 'api.twinrun.test';
const PRODUCTION = { NODE_ENV: 'production', CORS_ORIGINS: ORIGIN, CLIENT_URL: ORIGIN, FRONTEND_URL: ORIGIN, PRODUCTION_URL: ORIGIN, CSRF_ENABLED: 'true', RATE_LIMIT_ENABLED: 'false', ENABLE_API_DOCS: 'false', ENABLE_DEBUG_ROUTES: 'false' };

const LOGIN = /^\/api\/(superadmin|admin|coaches|judge|players)\/login$/;
const ROLE_OF_LOGIN = { superadmin: 'superadmin', admin: 'admin', coaches: 'coach', judge: 'judge', players: 'player' };

/** Seed every role in development and return the first successful login body of each. */
async function seed(mongo, logDir) {
  const node = await startNodeServer({ port: PORTS.seed, mongoUri: mongo.uriFor(DB), mongoPort: mongo.port, clockStart: DEFAULT_CLOCK, seed: DEFAULT_SEED, name: 'contract-seed' });
  const logins = {};
  const proxy = await startProxy({
    port: PORTS.proxy,
    target: node.url,
    onExchange({ request, response }) {
      if (request.method !== 'POST' || response.status >= 300) return;
      const m = request.path.match(LOGIN);
      const body = () => JSON.parse(request.body.toString('utf8'));
      if (m && !logins[ROLE_OF_LOGIN[m[1]]]) logins[ROLE_OF_LOGIN[m[1]]] = { path: request.path, body: body() };
      // Judges only register in the season (seedApi seedJudges); they sign in with the same email and password.
      if (request.path === '/api/judge/register' && !logins.judge) {
        const { email, password } = body();
        logins.judge = { path: '/api/judge/login', body: { email, password } };
      }
    },
  });
  try {
    const env = clientEnv({ mongoUri: mongo.uriFor(DB), apiUrl: proxy.url, clockStart: DEFAULT_CLOCK });
    // The admin is created by the superadmin with the seed's own credentials and never signs in during these steps.
    logins.admin = { path: '/api/admin/login', body: { email: env.SEED_ADMIN_EMAIL, password: env.SEED_ADMIN_PASSWORD } };
    for (const step of selectSteps(SEED_STEPS)) {
      const started = Date.now();
      await runScript(step.argv, env, path.join(logDir, `${step.id}.log`));
      if (proxy.failure) throw proxy.failure;
      console.log(`  seed ${step.id.padEnd(13)} ${((Date.now() - started) / 1000).toFixed(1)}s`);
    }
  } finally {
    await proxy.close();
    await node.stop();
  }
  const missing = ROLES.filter((r) => !logins[r]);
  if (missing.length) throw new Error(`contract: the seed steps logged in no ${missing.join(', ')}`);
  return logins;
}

/** A client of one jar: cookies set by responses are sent back, as a browser on the SPA's origin would. */
class Client {
  constructor(url) {
    this.url = url;
    this.jar = new Map();
  }

  cookie(name) {
    return this.jar.get(name);
  }

  async request({ method, path: p, headers = {}, body, raw, jar = true, forwarded = true, host = HOST }) {
    const list = [];
    if (host) list.push(['Host', host]);
    if (forwarded) list.push(['X-Forwarded-Proto', 'https']);
    for (const [k, v] of Object.entries(headers)) if (v !== undefined && v !== null) list.push([k, v]);
    if (jar && this.jar.size) list.push(['Cookie', [...this.jar].map(([k, v]) => `${k}=${v}`).join('; ')]);
    let buffer = Buffer.alloc(0);
    if (raw !== undefined) buffer = Buffer.from(raw, 'utf8');
    else if (body !== undefined) {
      buffer = Buffer.from(JSON.stringify(body), 'utf8');
      list.push(['Content-Type', 'application/json']);
    }
    const res = await sendRaw(this.url, { method, path: p, headers: list, body: buffer });
    for (const [k, v] of res.headers) {
      if (k.toLowerCase() !== 'set-cookie') continue;
      const [pair, ...attrs] = v.split(';');
      const i = pair.indexOf('=');
      const name = pair.slice(0, i).trim();
      const value = pair.slice(i + 1).trim();
      const expired = !value || attrs.some((a) => /^\s*expires=thu, 01 jan 1970/i.test(a)) || attrs.some((a) => /^\s*max-age=0\s*$/i.test(a));
      if (expired) this.jar.delete(name);
      else this.jar.set(name, value);
    }
    return { request: { method, path: p, headers: list, body: buffer.length ? bodyOf(buffer, list) : undefined }, response: { status: res.status, headers: res.headers, body: bodyOf(res.body, res.headers) } };
  }
}

/** `send` adds its own Host from the target; the cases set theirs (the redirect and BAD_HOST read it). */
function sendRaw(url, { method, path: p, headers, body }) {
  const own = headers.find(([k]) => k.toLowerCase() === 'host');
  const rest = headers.filter(([k]) => k.toLowerCase() !== 'host');
  return send(url, { method, path: p, headers: rest, body, host: own ? own[1] : undefined });
}

async function capture() {
  const logDir = path.join(BACKEND, 'build', 'contract');
  fs.mkdirSync(logDir, { recursive: true });
  const mongo = await startMongo({ port: MONGO_PORT, name: 'contract' });
  let node;
  try {
    const logins = await seed(mongo, logDir);
    node = await startNodeServer({ port: PORTS.prod, mongoUri: mongo.uriFor(DB), mongoPort: mongo.port, clockStart: DEFAULT_CLOCK, seed: DEFAULT_SEED, name: 'contract-production', env: PRODUCTION });
    const results = [];
    for (const c of buildCases({ logins, origin: ORIGIN, newClient: () => new Client(node.url) })) {
      const exchange = await c.client.request(c.request(c.client));
      if (c.record) results.push({ id: c.id, about: c.about, ...exchange });
    }
    return results.map(maskExchange);
  } finally {
    if (node) await node.stop();
    await mongo.stop();
  }
}

async function main() {
  const check = process.argv.includes('--check');
  const cases = await capture();
  const json = `${JSON.stringify({ about: 'Generated by tools/node/contract/capture.js from Node in production mode; do not edit. Volatile values are masked as <class>.', cases }, null, 2)}\n`;
  const md = renderMarkdown(cases, { origin: ORIGIN, host: HOST });
  const files = { 'cases.json': json, 'CONTRACT.md': md };
  if (check) {
    const stale = Object.entries(files).filter(([f, text]) => !fs.existsSync(path.join(OUT, f)) || fs.readFileSync(path.join(OUT, f), 'utf8').replace(/\r\n/g, '\n') !== text);
    if (stale.length) {
      fs.mkdirSync(path.join(BACKEND, 'build', 'contract'), { recursive: true });
      for (const [f, text] of stale) fs.writeFileSync(path.join(BACKEND, 'build', 'contract', f), text);
      console.error(`contract: ${stale.map(([f]) => f).join(', ')} differ from what Node produces now (new copies in build/contract)`);
      process.exitCode = 1;
      return;
    }
    console.log(`  contract: ${cases.length} cases match`);
    return;
  }
  fs.mkdirSync(OUT, { recursive: true });
  for (const [f, text] of Object.entries(files)) fs.writeFileSync(path.join(OUT, f), text);
  console.log(`  contract: ${cases.length} cases -> ${path.relative(BACKEND, OUT)}`);
}

if (require.main === module) {
  main().catch((error) => {
    console.error(error.stack || error.message);
    process.exitCode = 1;
  });
}

module.exports = { Client, PRODUCTION, ORIGIN, HOST, headerOf };
