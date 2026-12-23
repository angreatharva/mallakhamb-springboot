#!/usr/bin/env node
'use strict';
/**
 * Participation certificates, the Email coaches desk (sync decb4c0, certificates part 3c): Node's real server in
 * production (CERTIFICATES_MODE live, EMAIL_PROVIDER none with the outbox) answering the desk's five routes on both the
 * admin and the Super Admin mounts: the status (the Gmail picture first, one row per coach with its state), a send
 * that the daily limit cuts short (limit 104, reserve 100, one already used: three mails), Continue, Cancel (all, or
 * some coaches), Retry (failed and uncertain rows, not those with a newer row), the refused address (the failed row, the
 * slot it keeps), auto-continue rows, and who may reach what, the validators and the refusals: contract/certemail.json.
 * The reservation rows (emailsendlogs), the outbox and the desk's rows are all recorded. The random batch id is masked.
 *
 *   node contract/certemail.js [--check]
 */
const path = require('node:path');
const E = require('./certemail-seed');
const { recordSteps } = require('./browser-steps');

const { L, id, COMP, COACHES: C, SA, AD } = E;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certemail.json');
const { sa, ad } = E;
const coach = (name, method, p, extra = {}) => ({ name, actor: 'cy', method, path: p, userType: 'coach', ...extra });
const anon = (name, method, p, extra = {}) => ({ name, actor: 'anon', method, path: p, ...extra });
const M3 = id.meet(3);
const desk = (base, meet, rest = '') => `${base}/meets/${meet}/email${rest}`;
const json = (body) => ({ body });
// mongod's $group does not fix the key order of byKind
const KEYS = { sortKeys: ['byKind'] };
const many = (n) => Array.from({ length: n }, (_, i) => `64b0000000000000000${String(i).padStart(5, '0')}`);

const STEPS = [
  ...E.login,
  { name: 'coach: signs in', actor: 'cy', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- who may look
  anon('status: signed out', 'GET', desk(AD, COMP)),
  coach('status: a coach is not an admin', 'GET', desk(AD, COMP)),
  ad('status: another admin\'s meet', 'GET', desk(AD, M3)),
  ad('status: a super admin route for an admin', 'GET', desk(SA, COMP)),
  sa('status: a bad meet id', 'GET', desk(SA, 'nope')),
  sa('status: a meet that does not exist (no coaches)', 'GET', desk(SA, S_MISSING()), KEYS),
  ad('status: the admin\'s first look', 'GET', desk(AD, COMP), KEYS),
  sa('status: the Super Admin\'s', 'GET', desk(SA, COMP), KEYS),
  // ---- the validators and refusals of send
  sa('send: nothing in the body', 'POST', desk(SA, COMP, '/send'), json({})),
  sa('send: an empty list', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [] })),
  sa('send: not a list', 'POST', desk(SA, COMP, '/send'), json({ coachIds: 'abc' })),
  sa('send: a bad id', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [C.c1, 'nope', 5] })),
  sa('send: 1001 coaches', 'POST', desk(SA, COMP, '/send'), json({ coachIds: many(1001) })),
  sa('send: sendNow below 0', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [C.c1], sendNow: -1 })),
  sa('send: sendNow above 5000', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [C.c1], sendNow: 5001 })),
  sa('send: sendNow a word', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [C.c1], sendNow: 'x' })),
  sa('send: sendNow a fraction', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [C.c1], sendNow: 1.5 })),
  sa('send: autoContinue a word', 'POST', desk(SA, COMP, '/send'), json({ coachIds: [C.c1], autoContinue: 'maybe' })),
  sa('send: a bad meet id with a bad body', 'POST', desk(SA, 'nope', '/send'), json({})),
  coach('send: a coach', 'POST', desk(AD, COMP, '/send'), json({ coachIds: [C.c1] })),
  ad('send: another admin\'s meet', 'POST', desk(AD, M3, '/send'), json({ coachIds: [C.c1] })),
  sa('send: a meet whose certificates are off', 'POST', desk(SA, M3, '/send'), json({ coachIds: [C.c1] })),
  sa('send: a meet with no settings', 'POST', desk(SA, S_MISSING(), '/send'), json({ coachIds: [C.c1] })),
  ad('continue: sendNow below 0', 'POST', desk(AD, COMP, '/continue'), json({ sendNow: -1 })),
  ad('continue: another admin\'s meet', 'POST', desk(AD, M3, '/continue'), json({})),
  sa('cancel: not a list', 'POST', desk(SA, COMP, '/cancel'), json({ coachIds: 'abc' })),
  sa('cancel: 1001 ids', 'POST', desk(SA, COMP, '/cancel'), json({ coachIds: many(1001) })),
  ad('cancel: another admin\'s meet', 'POST', desk(AD, M3, '/cancel'), json({})),
  ad('retry: another admin\'s meet', 'POST', desk(AD, M3, '/retry'), json({})),
  coach('retry: a coach', 'POST', desk(AD, COMP, '/retry'), json({})),
  // ---- a send the daily limit cuts short
  ad('send: eight coaches (one without an address, one unknown, one twice); the limit allows three', 'POST', desk(AD, COMP, '/send'),
    json({ coachIds: [C.c1, C.c2, C.c3, C.c4, C.c5, C.c9, '64a0000000000000000000ee', C.c1] })),
  sa('status: three emailed, two waiting (carried over)', 'GET', desk(SA, COMP), KEYS),
  ad('continue: no room left', 'POST', desk(AD, COMP, '/continue'), json({ sendNow: 5 })),
  sa('cancel: one coach', 'POST', desk(SA, COMP, '/cancel'), json({ coachIds: [C.c9] })),
  sa('cancel: ids that are not ids drop out, nothing cancelled', 'POST', desk(SA, COMP, '/cancel'), json({ coachIds: ['nope', 5] })),
  ad('send: a coach already queued, sendNow 0', 'POST', desk(AD, COMP, '/send'), json({ coachIds: [C.c5], sendNow: 0 })),
  // ---- more room
  sa('limit: the Super Admin raises the daily limit', 'PUT', '/api/superadmin/helpdesk/email-settings', { ...json({ dailyLimit: 130, reserve: 100, reason: 'More room' }), ...KEYS }),
  ad('continue: one, and the refused address fails', 'POST', desk(AD, COMP, '/continue'), json({ sendNow: 1 })),
  sa('status: the failed row and its error', 'GET', desk(SA, COMP), KEYS),
  ad('retry: failed and uncertain rows go back (not the one with a newer row)', 'POST', desk(AD, COMP, '/retry'), json({})),
  sa('status: queued again', 'GET', desk(SA, COMP), KEYS),
  sa('continue: everything', 'POST', desk(SA, COMP, '/continue'), json({})),
  ad('status: the refused address fails again', 'GET', desk(AD, COMP), KEYS),
  ad('retry: the refused one only', 'POST', desk(AD, COMP, '/retry'), json({})),
  ad('cancel: everything queued', 'POST', desk(AD, COMP, '/cancel'), json({})),
  ad('retry: nothing left to retry', 'POST', desk(AD, COMP, '/retry'), json({})),
  // ---- no limit given, and automatic continuation
  ad('send: the rest, no limit (sendNow null)', 'POST', desk(AD, COMP, '/send'), json({ coachIds: [C.c11, C.c7, C.c8], sendNow: null })),
  ad('send: queued for the morning (autoContinue, sendNow 0)', 'POST', desk(AD, COMP, '/send'), json({ coachIds: [C.c9], sendNow: 0, autoContinue: true })),
  sa('status: queued, waiting for the morning', 'GET', desk(SA, COMP), KEYS),
  sa('continue: sendNow 0 only marks the queue as carried over', 'POST', desk(SA, COMP, '/continue'), json({ sendNow: 0 })),
  sa('status: carried over', 'GET', desk(SA, COMP), KEYS),
  sa('continue: sendNow a numeric text', 'POST', desk(SA, COMP, '/continue'), json({ sendNow: '3' })),
  ad('status: all done', 'GET', desk(AD, COMP), KEYS),
];

function S_MISSING() { return require('./certs-seed').MISSING; }

recordSteps({
  label: 'certemail',
  script: 'certemail.js',
  out: OUT,
  mongoPort: 27241,
  nodePort: 5211,
  db: 'twin_test_certemail_e2e',
  collections: ['certificateemails', 'emailsendlogs', 'emailsettings', 'e2e_outbox', 'auditlogs'],
  seed: E.seed(),
  steps: STEPS.map((s) => ({ ...KEYS, ...s })),
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  unorderedDocs: ['auditlogs', 'emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
