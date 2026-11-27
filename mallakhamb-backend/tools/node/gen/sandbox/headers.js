'use strict';
/**
 * Runs inside the sandbox (lib/sandbox.js): the response headers Node's security middleware sets, read by running
 * it (middleware/security.middleware.js, as createApp mounts it) on fake requests that record every header call:
 *
 * - Helmet, as `createHelmetMiddleware` configures it for production and for development (header order and values;
 *   the per-request CSP nonce replaced by `{nonce}`, and its generator's byte count);
 * - CORS, as `createCorsMiddleware` configures it: the headers of an allowed simple request and of an allowed
 *   preflight (their order and the configured values), and what a refused origin gets in production;
 * - mime-db's compressible flags, which compression's default filter reads.
 */
const path = require('node:path');

const SERVER = process.cwd();
const security = require(path.join(SERVER, 'src', 'middleware', 'security.middleware.js'));
const quiet = { info() {}, warn() {}, error() {}, debug() {} };

function container(nodeEnv, corsOrigins) {
  const values = { 'server.nodeEnv': nodeEnv, 'server.corsOrigins': corsOrigins };
  return { resolve: (name) => (name === 'config' ? { get: (k) => values[k] } : quiet) };
}

/** A response that records setHeader/removeHeader in order, as Node's ServerResponse keeps them. */
function recorder() {
  const order = [];
  const res = {
    locals: {},
    statusCode: 200,
    headers: new Map(),
    setHeader(k, v) {
      const key = k.toLowerCase();
      if (!this.headers.has(key)) order.push(key);
      this.headers.set(key, [k, Array.isArray(v) ? v.join(', ') : String(v)]);
    },
    getHeader(k) { const h = this.headers.get(k.toLowerCase()); return h && h[1]; },
    removeHeader(k) { const key = k.toLowerCase(); this.headers.delete(key); const i = order.indexOf(key); if (i >= 0) order.splice(i, 1); },
    end() { this.ended = true; },
  };
  res.list = () => order.map((k) => res.headers.get(k));
  return res;
}

function run(mw, req, res) {
  let error = null;
  mw(req, res, (e) => { error = e || null; });
  return error;
}

function helmet(nodeEnv) {
  const req = { method: 'GET', url: '/', headers: {}, secure: true };
  const res = recorder();
  run(security.generateNonceMiddleware, req, res);
  const nonce = res.locals.nonce;
  run(security.createHelmetMiddleware(container(nodeEnv, [])), req, res);
  return {
    nonceBytes: Buffer.from(nonce, 'base64').length,
    headers: res.list().map(([k, v]) => [k, v.split(nonce).join('{nonce}')]),
  };
}

const ORIGIN = 'https://app.example.test';
function cors(nodeEnv, method, origin, extra = {}) {
  const headers = { ...extra };
  if (origin) headers.origin = origin;
  const req = { method, url: '/api/x', headers };
  const res = recorder();
  const error = run(security.createCorsMiddleware(container(nodeEnv, [ORIGIN])), req, res);
  return {
    status: res.ended ? res.statusCode : null,
    headers: res.list(),
    error: error && { name: error.name, message: error.message, statusCode: error.statusCode, code: error.code },
  };
}

const db = require(require.resolve('mime-db', { paths: [path.dirname(require.resolve('compression', { paths: [SERVER] }))] }));
const compressible = Object.keys(db).filter((t) => db[t].compressible !== undefined).sort().map((t) => [t, db[t].compressible]);

global.sandboxEmit({
  helmet: { production: helmet('production'), staging: helmet('staging'), development: helmet('development') },
  cors: {
    origin: ORIGIN,
    simple: cors('production', 'GET', ORIGIN),
    simpleNoOrigin: cors('production', 'GET', null),
    preflight: cors('production', 'OPTIONS', ORIGIN, { 'access-control-request-method': 'POST', 'access-control-request-headers': 'x-anything' }),
    refused: cors('production', 'GET', 'https://evil.example.test'),
    refusedPreflight: cors('production', 'OPTIONS', 'https://evil.example.test', { 'access-control-request-method': 'POST' }),
    stagingRefused: cors('staging', 'GET', 'https://evil.example.test'),
    developmentAnyOrigin: cors('development', 'GET', 'https://evil.example.test'),
  },
  compressible,
});
