#!/usr/bin/env node
'use strict';
/**
 * Participation certificates in CERTIFICATES_MODE=dry-run (sync decb4c0, certificates part 3b): Node's real server in
 * production with the mode set, issuing certificates that only the admin side can see: issue now marks each `dryRun`,
 * the public page, the coach's tab and the public PDF do not show them, the admin board and ZIP do, and reset-dry-run
 * takes them away (numbers go on from where they were): contract/certdryrun.json.
 *
 *   node contract/certdryrun.js [--check]
 */
const path = require('node:path');
const S = require('./certs-seed');
const { recordSteps } = require('./browser-steps');

const { L, id } = S;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certdryrun.json');
const COMP = S.COMP;
const SA = '/api/superadmin/certificates';
const AD = '/api/admin/certificates';
const PUB = '/api/public/certificates';
const CO = '/api/coaches/certificates';
const KEEP = ['content-disposition', 'cache-control', 'x-robots-tag'];

function seed() {
  const s = S.accounts();
  s.certificatetemplates = S.templates();
  return S.scoredMeet(s, COMP);
}

const sa = (name, method, p, extra = {}) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...extra });
const ad = (name, method, p, extra = {}) => ({ name, actor: 'ada', method, path: p, userType: 'admin', ...extra });
const anon = (name, p, extra = {}) => ({ name, actor: 'anon', method: 'GET', path: p, keepHeaders: KEEP, ...extra });
const co = (name, p, extra = {}) => ({ name, actor: 'cy', method: 'GET', path: p, userType: 'coach', keepHeaders: KEEP, ...extra });
const FIRST = (step) => `<body:${step}|data.items.0.id>`;
const BINARY = { binary: true, keepHeaders: KEEP, settleMs: 300 };

const STEPS = [
  { name: 'super admin: signs in', actor: 'sam', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'ada', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'coach: signs in', actor: 'cy', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  sa('settings: the mode is shown', 'GET', `${SA}/meets/${COMP}`),
  sa('issue now: certificates are made, marked dry-run', 'POST', `${SA}/meets/${COMP}/issue-now`, { body: {} }),
  sa('board: they are flagged and counted', 'GET', `${SA}/meets/${COMP}/list`),
  anon('public meets: the meet is listed, with no certificates', `${PUB}/competitions`),
  anon('public list: nothing yet', `${PUB}/list?c=lbrd26`),
  anon('public PDF: not there', `${PUB}/<body:board: they are flagged and counted|data.items.0.id>/pdf`),
  anon('public ZIP: nobody matches', `${PUB}/zip?c=lbrd26`),
  co('coach: no meets', `${CO}/competitions`),
  co('coach: nothing listed', `${CO}?competition=${COMP}`),
  co('coach: a certificate is not there', `${CO}/<body:board: they are flagged and counted|data.items.0.id>/pdf`),
  ad('PDF: the admin sees one', 'GET', `${AD}/issues/<body:board: they are flagged and counted|data.items.0.id>/pdf`, { binary: true, keepHeaders: KEEP }),
  ad('ZIP: the admin\'s includes them', 'GET', `${AD}/meets/${COMP}/zip`, BINARY),
  sa('reset: the dry-run certificates go', 'POST', `${SA}/meets/${COMP}/reset-dry-run`, { body: {} }),
  sa('board: empty', 'GET', `${SA}/meets/${COMP}/list`),
  sa('issue now: the numbers go on from where they were', 'POST', `${SA}/meets/${COMP}/issue-now`, { body: {} }),
  sa('board: new numbers, dry-run again', 'GET', `${SA}/meets/${COMP}/list`),
];

recordSteps({
  label: 'certdryrun',
  script: 'certdryrun.js',
  out: OUT,
  mongoPort: 27234,
  nodePort: 5209,
  db: 'twin_test_certdryrun_e2e',
  collections: ['certificatemeets', 'certificateissues', 'certificateemails', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  maskPdfs: true,
  unorderedDocs: ['auditlogs'],
  nodeEnv: { CERTIFICATES_MODE: 'dry-run' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
