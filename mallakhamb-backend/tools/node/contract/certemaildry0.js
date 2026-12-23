#!/usr/bin/env node
'use strict';
/**
 * The Email coaches desk in CERTIFICATES_MODE=dry-run with no CERTIFICATES_DRYRUN_TO (sync decb4c0, certificates part
 * 3c): nothing can be mailed, so each queued row fails with "Dry run: CERTIFICATES_DRYRUN_TO is not set" and the slot
 * it reserved is given back (no emailsendlogs row stays): contract/certemaildry0.json.
 *
 *   node contract/certemaildry0.js [--check]
 */
const path = require('node:path');
const E = require('./certemail-seed');
const { recordSteps } = require('./browser-steps');

const { COMP, COACHES: C, SA, sa } = E;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certemaildry0.json');
const desk = (rest = '') => `${SA}/meets/${COMP}/email${rest}`;

const STEPS = [
  ...E.login,
  sa('send: two coaches, both fail, no slot is kept', 'POST', desk('/send'), { body: { coachIds: [C.c1, C.c2] } }),
  sa('status: failed, with the reason', 'GET', desk()),
  sa('retry: both go back in the queue', 'POST', desk('/retry'), { body: {} }),
];

recordSteps({
  label: 'certemaildry0',
  script: 'certemaildry0.js',
  out: OUT,
  mongoPort: 27244,
  nodePort: 5214,
  db: 'twin_test_certemaildry0_e2e',
  collections: ['certificateemails', 'emailsendlogs', 'emailsettings', 'e2e_outbox', 'auditlogs'],
  seed: E.seed({ dryRun: true }),
  steps: STEPS.map((s) => ({ sortKeys: ['byKind'], ...s })),
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  unorderedDocs: ['auditlogs', 'emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true', CERTIFICATES_MODE: 'dry-run', CERTIFICATES_DRYRUN_TO: '' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
