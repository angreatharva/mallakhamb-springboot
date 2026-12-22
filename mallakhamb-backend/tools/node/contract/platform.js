#!/usr/bin/env node
'use strict';
/**
 * Platform oracle: Node's real server in production (contract/login.js's settings) answering the anonymous platform
 * routes of routes/index.js: GET /api/csrf-token (csrf.middleware.js csrfTokenHandler), the health probes
 * (health.routes.js, health.controller.js, infrastructure/health-monitor.js) and /api/health-legacy:
 * contract/platform.json.
 *
 * The clock is frozen, so every timestamp is the recording's; liveness's uptime is the process's own and is compared by
 * its place only. Anonymous callers get the public summary of /health and /health/ready (statuses only).
 *
 *   node contract/platform.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'platform.json');
const KEEP = { keepHeaders: ['cache-control', 'pragma', 'expires'] };
const get = (name, p, extra = {}) => ({ name, actor: 'anon', method: 'GET', path: p, ...KEEP, ...extra });
const UPTIME = { maskNumbers: ['uptime'] };

const STEPS = [
  get('csrf-token: a token in the body and in the cookie', '/api/csrf-token'),
  get('csrf-token: versioned', '/api/v1/csrf-token'),
  get('health: the public summary', '/api/health'),
  get('health/live: alive', '/api/health/live', UPTIME),
  get('health/ping: alive, never cached', '/api/health/ping', UPTIME),
  get('health/ready: the public summary', '/api/health/ready'),
  get('health: versioned', '/api/v1/health/live', UPTIME),
  get('health-legacy: the message', '/api/health-legacy'),
];

recordSteps({
  label: 'platform',
  script: 'platform.js',
  out: OUT,
  mongoPort: 27216,
  nodePort: 5189,
  db: 'twin_test_platform_e2e',
  collections: [],
  seed: L.accounts(),
  steps: STEPS,
  settle: () => 0,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
