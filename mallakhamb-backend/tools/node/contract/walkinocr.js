#!/usr/bin/env node
'use strict';
/**
 * Walk-in OCR status (Stage 4, walkin W7a): Node's real server in production (contract/login.js's settings,
 * COACH_PAPER_FORM_ENABLED=true, OCR_URL at a local fake sidecar, contract/ocr-fake.js) answering an Admin at
 * GET /api/desk/ocr/status and a coach at GET /api/coaches/paper-form/ocr/status: healthy, unavailable and degraded
 * readings (a redirect, a body that is not JSON, a timeout, a redirect nowhere), and what the server sent the
 * sidecar: contract/walkinocr.json. Then with the twin-run's own settings (OCR off): contract/walkinocr-off.json.
 *
 *   node contract/walkinocr.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { startOcrFake } = require('./ocr-fake');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinocr.json');
const OUT_OFF = path.join(__dirname, '..', '..', '..', 'contract', 'walkinocr-off.json');
const MONGO_PORT = 27187;
const FAKE_PORT = 5161;
const DB = 'twin_test_walkinocr_e2e';

const step = (actor, userType) => (name, method, p) => ({ name, actor, method, path: p, userType });
const ad = step('ada', 'admin');
const cy = step('cy', 'coach');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const DESK = '/api/desk/ocr/status';
const PAPER = '/api/coaches/paper-form/ocr/status';

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ad('desk: healthy', 'GET', DESK),
  ad('desk: the sidecar is warming up', 'GET', DESK),
  cy('paper form: answering, but not ok', 'GET', PAPER),
  ad('desk: a 202 with status ok is healthy', 'GET', DESK),
  ad('desk: a 500 with status ok is not', 'GET', DESK),
  ad('desk: nor a 503 with status ok', 'GET', DESK),
  ad('desk: a redirect is followed', 'GET', DESK),
  ad('desk: a body that is not JSON reads as {}', 'GET', DESK),
  ad('desk: a null body', 'GET', DESK),
  ad('desk: a repeated key, the last one wins', 'GET', DESK),
  ad('desk: no answer within 5 s', 'GET', DESK),
  ad('desk: a redirect to a broken address', 'GET', DESK),
  cy('paper form: healthy again', 'GET', PAPER),
  cy('desk: a coach may not', 'GET', DESK),
  ad('paper form: an admin may not', 'GET', PAPER),
];

// the twin-run's own settings: no OCR_URL, the paper form off
const OFF_STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ad('desk: no reader configured', 'GET', DESK),
  step('sam', 'superadmin')('desk: no reader configured, super admin', 'GET', DESK),
  cy('paper: the paper form is off', 'GET', PAPER),
];

(async () => {
  const fake = await startOcrFake({ port: FAKE_PORT, mongoUri: `mongodb://127.0.0.1:${MONGO_PORT}/${DB}` });
  try {
    await recordSteps({
      label: 'walkinocr',
      script: 'walkinocr.js',
      out: OUT,
      mongoPort: MONGO_PORT,
      nodePort: 5160,
      db: DB,
      collections: ['e2e_ocr'],
      nodeEnv: { COACH_PAPER_FORM_ENABLED: 'true', OCR_URL: `http://127.0.0.1:${FAKE_PORT}/`, OCR_TOKEN: 'twinrun-only-ocr-token' },
      seed: L.accounts(),
      steps: STEPS,
      settle: () => 0,
      recordIndexes: true,
    });
  } finally {
    await fake.stop();
  }
  await recordSteps({
    label: 'walkinocr-off',
    script: 'walkinocr.js',
    out: OUT_OFF,
    mongoPort: MONGO_PORT,
    nodePort: 5160,
    db: DB,
    collections: [],
    seed: L.accounts(),
    steps: OFF_STEPS,
    settle: () => 0,
  });
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
