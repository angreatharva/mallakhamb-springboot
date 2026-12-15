'use strict';
/**
 * The Node app, loaded in a sandbox so the port kit can read what only the running code knows (the Express
 * route stack with each route's middleware, the config schema, limiter and metric names), without ever
 * reaching real data:
 *
 * - runs in a child process with an EMPTY environment plus fake values (FAKE_ENV), never Server/.env;
 * - `dotenv` is replaced by a stub, so no .env file is read even if code calls `require('dotenv').config()`;
 * - every outbound network connection (net, tls, dns) throws;
 * - the child prints one JSON document and exits.
 *
 * Usage: runInSandbox('<module exporting run()>') -> parsed JSON.
 */
const { execFileSync } = require('node:child_process');
const path = require('node:path');
const { SERVER } = require('./server');

/** Fake configuration. Nothing here is a real credential; the Mongo URI is never dialled (network is blocked). */
const FAKE_ENV = {
  NODE_ENV: 'development',
  PORT: '5999',
  MONGODB_URI: 'mongodb://127.0.0.1:27017/twin_test_sandbox',
  BACKUP_URI: 'mongodb://127.0.0.1:27017/twin_test_sandbox',
  JWT_SECRET: 'sandbox-only-not-a-secret-0123456789abcdef0123456789abcdef',
  JWT_REFRESH_SECRET: 'sandbox-only-not-a-secret-fedcba9876543210fedcba9876543210',
  CSRF_SECRET: 'sandbox-only-not-a-secret-csrf-0123456789abcdef0123456789',
  EMAIL_PROVIDER: 'none',
  RAZORPAY_KEY_ID: '',
  RAZORPAY_KEY_SECRET: '',
  MIGRATE_ON_START: 'false',
  KEEP_ALIVE: 'false',
  RATE_LIMIT_ENABLED: 'true',
};

function runInSandbox(script, extraEnv = {}) {
  const preload = path.join(__dirname, 'sandbox-preload.js');
  const env = { ...FAKE_ENV, ...extraEnv, SYSTEMROOT: process.env.SYSTEMROOT || '', PATH: process.env.PATH || '' };
  const out = execFileSync(process.execPath, ['--require', preload, script], {
    cwd: SERVER,
    env,
    encoding: 'utf8',
    maxBuffer: 64 * 1024 * 1024,
    stdio: ['ignore', 'pipe', 'pipe'],
    timeout: 120000,
  });
  const start = out.indexOf('\u0001SANDBOX-JSON\u0001');
  if (start < 0) throw new Error(`sandbox: no JSON from ${script}`);
  return JSON.parse(out.slice(start + '\u0001SANDBOX-JSON\u0001'.length));
}

module.exports = { runInSandbox, FAKE_ENV };
