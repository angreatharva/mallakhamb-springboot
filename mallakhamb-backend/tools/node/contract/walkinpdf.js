#!/usr/bin/env node
'use strict';
/**
 * The walk-in paper form PDF (Stage 4, walkin W7b): Node's real server in production (contract/login.js's settings,
 * COACH_PAPER_FORM_ENABLED=true) answering an Admin at GET /api/desk/form and a coach at
 * GET /api/coaches/paper-form/form: contract/walkinpdf.json, the PDFs kept as base64 (`binary` steps). The Java
 * replay compares their layout, not their bytes (01-AUDIT: PDFBox + ZXing, layout parity). Also writes
 * buildFormLayout() as contract/form-layout.json, the geometry the OCR sidecar is sent with every photo.
 *
 *   node contract/walkinpdf.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { buildFormLayout } = require('../../../../Server/src/utils/walk-in/form-layout.util');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinpdf.json');
const LAYOUT = path.join(__dirname, '..', '..', '..', 'contract', 'form-layout.json');
const MONGO_PORT = 27188;
const DB = 'twin_test_walkinpdf_e2e';

const step = (actor, userType) => (name, p, extra = {}) => ({ name, actor, method: 'GET', path: p, userType, ...extra });
const ad = step('ada', 'admin');
const cy = step('cy', 'coach');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const DESK = '/api/desk/form';
const PAPER = '/api/coaches/paper-form/form';
const PDF = { binary: true, keepHeaders: ['content-disposition'] };

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ad('desk: the form', DESK, PDF),
  cy('paper form: the same form', PAPER, PDF),
  cy('desk: a coach may not', DESK),
  ad('paper form: an admin may not', PAPER),
];

(async () => {
  const layout = `${JSON.stringify(buildFormLayout(), null, 1)}\n`;
  if (process.argv.includes('--check')) {
    if (fs.readFileSync(LAYOUT, 'utf8') !== layout) throw new Error('contract/form-layout.json differs from Node');
  } else {
    fs.writeFileSync(LAYOUT, layout);
  }
  await recordSteps({
    label: 'walkinpdf',
    script: 'walkinpdf.js',
    out: OUT,
    mongoPort: MONGO_PORT,
    nodePort: 5162,
    db: DB,
    collections: [],
    nodeEnv: { COACH_PAPER_FORM_ENABLED: 'true' },
    seed: L.accounts(),
    steps: STEPS,
    settle: () => 0,
  });
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
