#!/usr/bin/env node
'use strict';
/**
 * The public Certificates page's rate limits (sync decb4c0, certificates part 3b): Node's real server in production
 * (contract/login.js's settings; the limiters are not the RATE_LIMIT_ENABLED ones, only a test environment skips them)
 * answering a visitor who asks too often: 120 a minute for the meets and for a meet's list, 6 for the ZIP, 60 for one
 * certificate; the refusal's body, `Retry-After` and `RateLimit-*` headers, and the `X-Robots-Tag: noindex` every public
 * answer carries, refused or not: contract/certlimits.json. Each limiter counts on its own, validators and not-found
 * answers included, so every request is a cheap one (no certificates exist).
 *
 *   node contract/certlimits.js [--check]
 */
const path = require('node:path');
const S = require('./certs-seed');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certlimits.json');
const PUB = '/api/public/certificates';
const KEEP = ['x-robots-tag', 'cache-control'];

const run = (label, p, limit) => Array.from({ length: limit + 1 }, (_, i) => ({
  name: `${label} #${i + 1}${i === limit ? ' (over the limit)' : ''}`, actor: 'anon', method: 'GET', path: `${PUB}${p}`, keepHeaders: KEEP,
}));

const STEPS = [
  ...run('meets', '/competitions', 120),
  ...run('list', '/list?c=nothing-here', 120),
  ...run('ZIP', '/zip?c=nothing-here', 6),
  ...run('PDF', `/${S.MISSING}/pdf`, 60),
  // one limiter's refusal does not close another's door
  { name: 'meets after the others are spent: still refused (its own bucket)', actor: 'anon', method: 'GET', path: `${PUB}/competitions`, keepHeaders: KEEP },
  { name: 'another public route is not limited by them', actor: 'anon', method: 'GET', path: '/api/public/competitions', keepHeaders: KEEP },
];

recordSteps({
  label: 'certlimits',
  script: 'certlimits.js',
  out: OUT,
  mongoPort: 27233,
  nodePort: 5208,
  db: 'twin_test_certlimits_e2e',
  collections: [],
  seed: {},
  steps: STEPS,
  settle: () => 0,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
