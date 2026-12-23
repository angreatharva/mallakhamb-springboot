#!/usr/bin/env node
'use strict';
/**
 * The Email coaches desk in CERTIFICATES_MODE=dry-run with CERTIFICATES_DRYRUN_TO set (sync decb4c0, certificates part
 * 3c): the certificates are dry-run ones, the desk shows them, its rows are dry-run rows, every mail goes to the test
 * address with "[DRY RUN for <coach>]" in the subject, the settings row does not exist yet (the first reservation makes
 * it), and reset-dry-run takes the certificates and the desk's dry-run rows away: contract/certemaildry.json.
 *
 *   node contract/certemaildry.js [--check]
 */
const path = require('node:path');
const E = require('./certemail-seed');
const { recordSteps } = require('./browser-steps');

const { COMP, COACHES: C, SA, AD, sa, ad } = E;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certemaildry.json');
const desk = (base, rest = '') => `${base}/meets/${COMP}/email${rest}`;
const json = (body) => ({ body });

const STEPS = [
  ...E.login,
  sa('status: the dry-run certificates are counted', 'GET', desk(SA)),
  ad('send: dry-run rows, mailed to the test address', 'POST', desk(AD, '/send'), json({ coachIds: [C.c1, C.c2, C.c11], sendNow: null })),
  sa('status: emailed', 'GET', desk(SA)),
  sa('reset: the dry-run certificates and the desk\'s rows go', 'POST', `${SA}/meets/${COMP}/reset-dry-run`, json({})),
  sa('status: nothing left', 'GET', desk(SA)),
];

recordSteps({
  label: 'certemaildry',
  script: 'certemaildry.js',
  out: OUT,
  mongoPort: 27243,
  nodePort: 5213,
  db: 'twin_test_certemaildry_e2e',
  collections: ['certificateemails', 'certificateissues', 'emailsendlogs', 'emailsettings', 'e2e_outbox', 'auditlogs'],
  seed: E.seed({ emailSettings: false, dryRun: true }),
  steps: STEPS.map((s) => ({ sortKeys: ['byKind'], ...s })),
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  unorderedDocs: ['auditlogs', 'emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true', CERTIFICATES_MODE: 'dry-run', CERTIFICATES_DRYRUN_TO: 'Dry.Run@x.test' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
