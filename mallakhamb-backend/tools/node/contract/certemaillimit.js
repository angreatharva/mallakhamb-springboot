#!/usr/bin/env node
'use strict';
/**
 * The Email coaches desk while Gmail's own daily limit is reached (sync decb4c0, certificates part 3c): the shared flag
 * emailsettings.main.quotaExhaustedUntil is in the future, so the desk reports an allowance of 0 and every send queues
 * the coaches and stops at once (stoppedBy gmail-limit, no slot reserved, no mail); Continue the same; a coach's
 * queued row can still be cancelled: contract/certemaillimit.json.
 *
 *   node contract/certemaillimit.js [--check]
 */
const path = require('node:path');
const E = require('./certemail-seed');
const { recordSteps } = require('./browser-steps');

const { L, COMP, COACHES: C, SA, AD, sa, ad } = E;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certemaillimit.json');
const desk = (base, rest = '') => `${base}/meets/${COMP}/email${rest}`;
const json = (body) => ({ body });

function seed() {
  const s = E.seed();
  s.emailsettings = [{ _id: 'main', dailyLimit: 500, reserve: 100, quotaExhaustedUntil: L.date(L.NOW + 2 * 36e5), reservingUntil: null, reservingBy: null, updatedAt: null, updatedBy: null }];
  return s;
}

const STEPS = [
  ...E.login,
  ad('status: the flag is up, the allowance is 0', 'GET', desk(AD)),
  sa('send: three coaches are queued, nothing is sent', 'POST', desk(SA, '/send'), json({ coachIds: [C.c1, C.c2, C.c3] })),
  ad('continue: still held', 'POST', desk(AD, '/continue'), json({})),
  sa('status: queued and carried over', 'GET', desk(SA)),
  sa('cancel: one coach', 'POST', desk(SA, '/cancel'), json({ coachIds: [C.c1] })),
  ad('continue: sendNow 0', 'POST', desk(AD, '/continue'), json({ sendNow: 0 })),
  ad('cancel: the rest', 'POST', desk(AD, '/cancel'), json({})),
];

recordSteps({
  label: 'certemaillimit',
  script: 'certemaillimit.js',
  out: OUT,
  mongoPort: 27242,
  nodePort: 5212,
  db: 'twin_test_certemaillimit_e2e',
  collections: ['certificateemails', 'emailsendlogs', 'emailsettings', 'e2e_outbox', 'auditlogs'],
  seed: seed(),
  steps: STEPS.map((s) => ({ sortKeys: ['byKind'], ...s })),
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  unorderedDocs: ['auditlogs', 'emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
