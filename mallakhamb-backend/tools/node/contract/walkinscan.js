#!/usr/bin/env node
'use strict';
/**
 * Walk-in page scan (Stage 4, walkin W7d): Node's real server in production (contract/login.js's settings,
 * COACH_PAPER_FORM_ENABLED=true, OCR_URL at the local fake sidecar, contract/ocr-fake.js) answering an Admin at
 * POST /api/desk/drafts/:draftId/scan and a coach at POST /api/coaches/paper-form/draft/:draftId/scan, on
 * walkinsave.js's seed: each scripted reading (contract/ocr-fake.json `reads`, taken in turn) merged into the form,
 * the sidecar's refusals, the route's own refusals, and what the server sent the sidecar: contract/walkinscan.json.
 * Then with no OCR_URL: contract/walkinscan-off.json.
 *
 *   node contract/walkinscan.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { startOcrFake } = require('./ocr-fake');
const { seed: saveSeed } = require('./walkinsave');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinscan.json');
const OUT_OFF = path.join(__dirname, '..', '..', '..', 'contract', 'walkinscan-off.json');
const MONGO_PORT = 27191;
const FAKE_PORT = 5165;
const DB = 'twin_test_walkinscan_e2e';
const COMP = '64c000000000000000000009';
const W = (n) => `64b10000000000000000000${n}`;

function seed() {
  const s = saveSeed();
  // Sai is registered from page 1, row 1 of the boys' Under 14: a re-scan keeps him
  Object.assign(s.walkinregistrations[0].rows[4], { source: 'ocr', page: 1, rowNo: 1, writtenAgeGroup: 'Under14' });
  s.walkinregistrations[0].scans = [{ page: 1, pages: 4, at: L.date(L.NOW - 864e5) }, { page: 3, pages: 4, at: L.date(L.NOW - 864e5) }];
  return s;
}

const PNG = { raw: { type: 'image/png', base64: Buffer.from('a page photo').toString('base64') }, keepHeaders: ['cache-control'] };
const step = (actor, userType) => (name, p, extra = PNG) => ({ name, actor, method: 'POST', path: p, userType, ...extra });
const ad = step('ada', 'admin');
const cy = step('cy', 'coach');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const scan = (n, q = '') => `/api/desk/drafts/${W(n)}/scan${q}`;
const PAPER = `/api/coaches/paper-form/draft/${W(1)}/scan`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ad('scan: page 1, every kind of row', scan(1)),
  ad('scan: page 1 again replaces its rows', scan(1, '?page=3')),
  ad('scan: no QR, the page from the hint', scan(1, '?page=2')),
  ad('scan: no QR and no hint', scan(1)),
  ad('scan: the old form', scan(1)),
  ad('scan: the reader cannot read it', scan(1)),
  ad('scan: the reader is busy', scan(1)),
  ad('scan: the reader breaks, with words', scan(1)),
  ad('scan: the reader breaks, no words', scan(1)),
  ad('scan: the page from the QR only', scan(1)),
  cy('paper form: the coach scans page 4', PAPER, { ...PNG, sendHeaders: { 'x-competition-id': COMP } }),
  ad('scan: unreadable, no reason given', scan(1)),
  ad('scan: a submitted form', scan(2)),
  ad('scan: the squad is submitted', scan(4)),
  ad('scan: a meet that has ended', scan(6)),
  ad('scan: no such form', scan('f')),
  ad('scan: no photo (JSON)', scan(1), { body: {} }),
  ad('scan: not an image type', scan(1), { raw: { type: 'text/plain', base64: PNG.raw.base64 } }),
  ad('scan: an empty photo', scan(1), { raw: { type: 'image/jpeg', base64: '' } }),
  ad('scan: page 0', scan(1, '?page=0')),
  ad('scan: page 51', scan(1, '?page=51')),
  ad('scan: page abc', scan(1, '?page=abc')),
  ad('scan: over 8 MB', scan(1), { raw: { type: 'image/webp', pkZeros: 8 * 1024 * 1024 } }),
  cy('desk: a coach may not', scan(1)),
  ad('paper form: an admin may not', PAPER),
];

(async () => {
  const fake = await startOcrFake({ port: FAKE_PORT, mongoUri: `mongodb://127.0.0.1:${MONGO_PORT}/${DB}` });
  try {
    await recordSteps({
      label: 'walkinscan',
      script: 'walkinscan.js',
      out: OUT,
      mongoPort: MONGO_PORT,
      nodePort: 5164,
      db: DB,
      collections: ['walkinregistrations', 'auditlogs', 'e2e_ocr'],
      nodeEnv: { COACH_PAPER_FORM_ENABLED: 'true', OCR_URL: `http://127.0.0.1:${FAKE_PORT}`, OCR_TOKEN: 'twinrun-only-ocr-token' },
      seed: seed(),
      steps: STEPS,
      settle: () => 0,
      recordIndexes: true,
    });
  } finally {
    await fake.stop();
  }
  await recordSteps({
    label: 'walkinscan-off',
    script: 'walkinscan.js',
    out: OUT_OFF,
    mongoPort: MONGO_PORT,
    nodePort: 5164,
    db: DB,
    collections: ['walkinregistrations', 'auditlogs'],
    seed: seed(),
    steps: [STEPS[0], ad('scan: no reader on this server', scan(1))],
    settle: () => 0,
  });
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
