#!/usr/bin/env node
'use strict';
/**
 * Nearby place (re-sync d76d6eb): Node's real server in production (contract/login.js's settings) answering
 * POST /api/auth/nearby-place from its India town list: big cities, a border of the 50 km, no town in reach, every
 * corner of India on a grid, the validators, the user limiter's headers and no session: contract/nearbyplace.json.
 *
 *   node contract/nearbyplace.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const at = (name, latitude, longitude) => ({ name, actor: 'admin', method: 'POST', path: '/api/auth/nearby-place', userType: 'admin', body: { latitude, longitude } });
// uneven steps, so the points land between towns and near the 50 km edge
const GRID = [];
for (let lat = 8.337; lat < 35; lat += 2.713) for (let lon = 69.271; lon < 96; lon += 3.137) GRID.push(at(`grid ${lat.toFixed(3)}, ${lon.toFixed(3)}`, lat, lon));

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  at('Pune', 18.5204, 73.8567),
  at('Virar sees Mumbai', 19.47, 72.8),
  at('Satara, numbers as text', '17.6805', '74.0183'),
  at('the sea', 1.5e-7, 73),
  at('the limits', -90, 180),
  ...GRID,
  at('missing', undefined, undefined),
  at('out of range', 90.01, -180.01),
  at('not numbers', 'abc', '.'),
  at('null and an empty text', null, ''),
  { ...at('no session', 18.5, 73.8), actor: 'nobody' },
];

recordSteps({
  label: 'nearbyplace',
  script: 'nearbyplace.js',
  out: path.join(__dirname, '..', '..', '..', 'contract', 'nearbyplace.json'),
  mongoPort: 27271,
  nodePort: 5240,
  db: 'twin_test_nearbyplace_e2e',
  collections: [],
  seed: L.accounts(),
  steps: STEPS,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
