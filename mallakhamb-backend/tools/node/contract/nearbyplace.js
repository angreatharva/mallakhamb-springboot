#!/usr/bin/env node
'use strict';
/**
 * Nearby place (re-sync 46781c7): Node's real server in production (contract/login.js's settings) with a geocoding key
 * and a local fake Google (contract/geocoding-fake.js) answering POST /api/auth/nearby-place: a town and its district,
 * one name for both, a district alone, nothing found, Google refusing, an answer that is not JSON, the validators,
 * the user limiter's headers and no session: contract/nearbyplace.json. The lookup switched off is in
 * contract/competitionrequests.json.
 *
 *   node contract/nearbyplace.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { startGeocodingFake } = require('./geocoding-fake');

const MONGO_PORT = 27271;
const FAKE_PORT = 5241;
const DB = 'twin_test_nearbyplace_e2e';
const at = (name, latitude, longitude) => ({ name, actor: 'admin', method: 'POST', path: '/api/auth/nearby-place', userType: 'admin', body: { latitude, longitude } });

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  at('a town and its district', 18.5204, 73.8567),
  at('one name for both, numbers as text', '17.6805', '-74.0'),
  at('a district alone, exponents and whole numbers', 1.5e-7, 73),
  at('nothing found, at the limits', -90, 180),
  at('Google refuses', 18.5, 73.8),
  at('not JSON', 18.5, 73.8),
  at('missing', undefined, undefined),
  at('out of range', 90.01, -180.01),
  at('not numbers', 'abc', '.'),
  at('null and an empty text', null, ''),
  { ...at('no session', 18.5, 73.8), actor: 'nobody' },
];

(async () => {
  const fake = await startGeocodingFake({ port: FAKE_PORT, mongoUri: `mongodb://127.0.0.1:${MONGO_PORT}/${DB}` });
  try {
    await recordSteps({
      label: 'nearbyplace',
      script: 'nearbyplace.js',
      out: path.join(__dirname, '..', '..', '..', 'contract', 'nearbyplace.json'),
      mongoPort: MONGO_PORT,
      nodePort: 5240,
      db: DB,
      collections: ['e2e_geocoding'],
      seed: L.accounts(),
      steps: STEPS,
      nodeEnv: { GOOGLE_GEOCODING_API_KEY: 'twinrun only+key', TWINRUN_GEOCODING_HOST: fake.url },
    });
  } finally {
    await fake.stop();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
