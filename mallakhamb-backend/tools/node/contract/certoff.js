#!/usr/bin/env node
'use strict';
/**
 * Participation certificates in CERTIFICATES_MODE=off (sync decb4c0, certificates part 3b): Node's real server in
 * production with the mode set. Nothing is issued by itself (switching a meet on nudges a reconcile that answers
 * "mode-off"), but the Super Admin's issue now forces one and the certificates it makes are real (not dry-run), which
 * the public page then shows; the settings say the mode is off: contract/certoff.json.
 *
 *   node contract/certoff.js [--check]
 */
const path = require('node:path');
const S = require('./certs-seed');
const { recordSteps } = require('./browser-steps');

const { L, id } = S;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certoff.json');
const COMP = S.COMP;
const B = id.meet(2); // a second scored meet, switched off, with a template
const SA = '/api/superadmin/certificates';
const PUB = '/api/public/certificates';
const KEEP = ['content-disposition', 'cache-control', 'x-robots-tag'];

function seed() {
  const s = S.accounts();
  s.certificatetemplates = S.templates();
  S.scoredMeet(s, COMP);
  return S.scoredMeet(s, B, { code: 'second-meet', enabled: false, rowNo: 2, name: 'Second Meet', place: 'Nashik', first: 10 });
}

const sa = (name, method, p, extra = {}) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...extra });
const anon = (name, p, extra = {}) => ({ name, actor: 'anon', method: 'GET', path: p, keepHeaders: KEEP, ...extra });

const STEPS = [
  { name: 'super admin: signs in', actor: 'sam', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  sa('settings: the mode is off', 'GET', `${SA}/meets/${COMP}`),
  sa('save: switching a meet on (the reconcile that follows does nothing)', 'PUT', `${SA}/meets/${B}`, { body: { enabled: true }, settleMs: 400 }),
  sa('board: nothing was issued', 'GET', `${SA}/meets/${B}/list`),
  sa('issue now: forced, it issues anyway', 'POST', `${SA}/meets/${B}/issue-now`, { body: {} }),
  sa('board: real certificates, not dry-run', 'GET', `${SA}/meets/${B}/list`),
  anon('public list: they are shown', `${PUB}/list?c=second-meet`),
  anon('public PDF: one is served', `${PUB}/<body:board: real certificates, not dry-run|data.items.0.id>/pdf?dl=1`, { binary: true, settleMs: 300 }),
  sa('issue now: the first meet too', 'POST', `${SA}/meets/${COMP}/issue-now`, { body: {} }),
];

recordSteps({
  label: 'certoff',
  script: 'certoff.js',
  out: OUT,
  mongoPort: 27235,
  nodePort: 5210,
  db: 'twin_test_certoff_e2e',
  collections: ['certificatemeets', 'certificateissues', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  maskPdfs: true,
  unorderedDocs: ['auditlogs'],
  nodeEnv: { CERTIFICATES_MODE: 'off' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
