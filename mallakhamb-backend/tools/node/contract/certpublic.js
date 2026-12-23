#!/usr/bin/env node
'use strict';
/**
 * Participation certificates, delivery (sync decb4c0, certificates part 3b): Node's real server in production
 * (contract/login.js's settings) answering the public Certificates page's routes (/api/public/certificates: the meets
 * that are on, a meet's list by its public code with the filters and pages, the ZIP, one certificate's PDF; their
 * `X-Robots-Tag`, `Cache-Control` and rate-limit headers; what stays hidden: a paused or switched-off meet, a revoked or
 * dry-run certificate) and the coach's own (/api/coaches/certificates: their meets, list, ZIP and PDF, the main coach's
 * certificates for a co-coach, nobody else's): contract/certpublic.json. The certificates are seeded, as issue-now left
 * them (contract/certmeets.js issues); downloads are counted, and the step waits for the count (written after the reply).
 *
 *   node contract/certpublic.js [--check]
 */
const path = require('node:path');
const S = require('./certs-seed');
const { recordSteps } = require('./browser-steps');

const { L, id, DAY, POLE, ROPE, HANGING } = S;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certpublic.json');
const COMP = S.COMP;
const M = (n) => id.meet(n);
const PUB = '/api/public/certificates';
const CO = '/api/coaches/certificates';
const COACH4 = '64a0000000000000000000c4'; // a co-coach of Tigers: no team of their own

function seed() {
  const s = S.accounts();
  s.coaches.push({ _id: L.oid(COACH4), firstName: 'Cleo', lastName: 'Cocoach', email: 'co@x.test', phone: '9000000004', password: L.hash('Coach-Pass-2'), isActive: true, ...S.at(DAY) });
  s.certificatetemplates = S.templates();
  s.teams = [{ ...S.team(1, 'Tigers', id.coach1), coCoaches: [L.oid(COACH4)] }, S.team(2, 'DSOM-A', id.coach2), S.team(3, 'Old Guard', id.coach3), S.team(4, 'Hawks', id.coach1), S.team(5, 'Owls', id.coach1)];
  const meet = (n, name, extra = {}) => S.meetDoc(M(n), name, { place: `Town ${n}`, ...extra });
  s.competitions = [...s.competitions,
    S.meetDoc(COMP, 'Late Bhausaheb Ranade Divisional Mallakhamb Championship'),
    meet(2, 'Paused Meet', { startDate: L.date(L.NOW - 20 * DAY), endDate: L.date(L.NOW - 19 * DAY) }),
    meet(3, 'Switched Off Meet', { startDate: L.date(L.NOW - 22 * DAY), endDate: L.date(L.NOW - 21 * DAY) }),
    // (the end date is past so the heartbeat never picks this meet)
    meet(4, 'Later Meet', { startDate: L.date(L.NOW + 20 * DAY), endDate: L.date(L.NOW - 10 * DAY), level: 'state' }),
    meet(5, 'Revoked Only Meet', { startDate: L.date(L.NOW - 30 * DAY), endDate: L.date(L.NOW - 29 * DAY) }),
    meet(7, 'Big Meet', { startDate: L.date(L.NOW - 5 * DAY), endDate: L.date(L.NOW - 4 * DAY) }),
    meet(8, 'Dry Only Meet', { startDate: L.date(L.NOW - 40 * DAY), endDate: L.date(L.NOW - 39 * DAY) }),
    meet(10, 'No Start Meet', { startDate: null, endDate: null }),
  ];
  const mk = (n, meetId, who, teamN, coachId, name, gender, ageGroup, apparatus, extra = {}) =>
    S.issueDoc(n, meetId, 20 + n, teamN, coachId, `${meetId === COMP ? 'LBRD26' : 'X'}-${String(n).padStart(4, '0')}`, { fullName: name, teamName: who, coachName: '', gender, ageGroup, ageGroupLabel: ageGroup === 'CustomVeterans35' ? 'Veterans 35+' : ageGroup.replace(/^(Under|Above)(\d+)$/, '$1 $2'), apparatus }, extra);
  const issues = [
    mk(1, COMP, 'Tigers', 1, id.coach1, 'Arya Patil', 'Male', 'Under14', [POLE]),
    mk(2, COMP, 'Tigers', 1, id.coach1, "O'Neil Smith-Jones", 'Female', 'Under12', [POLE, ROPE]),
    mk(3, COMP, 'DSOM-A', 2, id.coach2, 'Kiran', 'Male', 'Under14', [ROPE]),
    mk(4, COMP, 'DSOM-A', 2, id.coach2, 'Meera Kale', 'Female', 'CustomVeterans35', [HANGING]),
    mk(5, COMP, 'Old Guard', 3, id.coach3, 'Zoe Zed', 'Female', 'Under12', [POLE]),
    mk(6, COMP, 'Tigers', 1, id.coach1, 'Rina Revoked', 'Female', 'Under14', [ROPE], { status: 'revoked', revokedAt: L.date(L.NOW - DAY), revokedReason: 'Wrong person' }),
    mk(7, COMP, 'Tigers', 1, id.coach1, 'Dara Dry', 'Male', 'Under14', [POLE], { dryRun: true }),
    mk(8, COMP, 'Hawks', 4, id.coach1, '\u00c5nil \u00dcnal', 'Male', 'Under16', [POLE, HANGING]),
    mk(11, M(2), 'Tigers', 1, id.coach1, 'Pia Paused', 'Male', 'Under14', [POLE]),
    mk(12, M(3), 'Tigers', 1, id.coach1, 'Ora Off', 'Male', 'Under14', [POLE]),
    mk(15, M(5), 'Tigers', 1, id.coach1, 'Rex Revoked', 'Male', 'Under14', [POLE], { status: 'revoked', revokedReason: 'x' }),
    mk(18, M(8), 'Tigers', 1, id.coach1, 'Dan Dry', 'Male', 'Under14', [POLE], { dryRun: true }),
    mk(20, M(10), 'DSOM-A', 2, id.coach2, 'Nora Nodate', 'Female', 'Under14', [ROPE]),
  ];
  for (let i = 1; i <= 201; i += 1) {
    const tn = i <= 100 ? 1 : i <= 200 ? 4 : 5;
    issues.push(S.issueDoc(100 + i, M(7), 1000 + i, tn, id.coach1, `BIG-${String(i).padStart(4, '0')}`, { fullName: tn === 5 ? 'Zed Lonely' : `Zed ${String(i).padStart(3, '0')}`, teamName: tn === 1 ? 'Tigers' : tn === 4 ? 'Hawks' : 'Owls', gender: i % 2 ? 'Male' : 'Female', apparatus: [i % 3 ? POLE : ROPE] }));
  }
  s.certificateissues = issues;
  const row = (n, meetId, code, template, extra) => S.meetRow(n, meetId, code, template, extra);
  s.certificatemeets = [
    row(1, COMP, 'lbrd26', 2),
    row(2, M(2), 'paused-one', 2, { paused: true }),
    row(3, M(3), 'off-one', 2, { enabled: false }),
    row(4, M(4), 'later-meet', 2),
    row(5, M(5), 'revoked-only', 2),
    row(6, M(6), 'ghost-meet', 2), // its competition is gone
    row(7, M(7), 'big-meet', 2),
    row(8, M(8), 'dry-only', 2),
    row(10, M(10), 'no-start', 2),
  ];
  return s;
}

const pub = (name, p, extra = {}) => ({ name, actor: 'anon', method: 'GET', path: `${PUB}${p}`, keepHeaders: ['cache-control', 'x-robots-tag'], ...extra });
const co = (actor, name, p, extra = {}) => ({ name, actor, method: 'GET', path: `${CO}${p}`, userType: 'coach', keepHeaders: ['cache-control', 'x-robots-tag'], ...extra });
const PDF_KEEP = ['content-disposition', 'cache-control', 'x-robots-tag'];
// downloads are counted after the reply is sent: the step waits for the count
const PDF = { binary: true, keepHeaders: PDF_KEEP, settleMs: 300 };
const ZIP = { binary: true, keepHeaders: PDF_KEEP, settleMs: 300 };
const issue = (n) => id.issue(n);
const TEAM = (n) => id.team(n);

const STEPS = [
  { name: 'coach: signs in', actor: 'cy', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'second coach: signs in', actor: 'dee', method: 'POST', path: L.P.coach, body: { email: 'coach2@x.test', password: 'Coach-Pass-2' } },
  { name: 'old coach: signs in', actor: 'old', method: 'POST', path: L.P.coach, body: { email: 'oldcoach@x.test', password: 'Coach-Pass-2' } },
  { name: 'co-coach: signs in', actor: 'cleo', method: 'POST', path: L.P.coach, body: { email: 'co@x.test', password: 'Coach-Pass-2' } },
  { name: 'admin: signs in', actor: 'ada', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  // ---- the meets that are on
  pub('meets: those switched on and not paused, newest first', '/competitions'),
  pub('meets: on the v1 path too', '/competitions', { path: `${PUB.replace('/api/', '/api/v1/')}/competitions` }),
  // ---- a meet's list
  pub('list: a meet by its code', '/list?c=lbrd26'),
  pub('list: the code in capitals with spaces', '/list?c=%20LBRD26%20'),
  pub('list: no code', '/list'),
  pub('list: a code too short', '/list?c=ab'),
  pub('list: a code too long', `/list?c=${'x'.repeat(25)}`),
  pub('list: a code nobody has', '/list?c=nothing-here'),
  pub('list: a paused meet is not there', '/list?c=paused-one'),
  pub('list: a switched-off meet is not there', '/list?c=off-one'),
  pub('list: a meet whose competition is gone', '/list?c=ghost-meet'),
  pub('list: bad filters', `/list?c=lbrd26&team=nope&gender=Other&page=0`),
  pub('list: one team', `/list?c=lbrd26&team=${TEAM(2)}`),
  pub('list: girls', '/list?c=lbrd26&gender=Female'),
  pub('list: an age group', '/list?c=lbrd26&ageGroup=Under12'),
  pub('list: a custom age group shows its label', '/list?c=lbrd26&ageGroup=CustomVeterans35'),
  pub('list: an apparatus', '/list?c=lbrd26&apparatus=Pole%20Mallakhamb'),
  pub('list: a name', '/list?c=lbrd26&q=smith'),
  pub('list: a name with an accent', `/list?c=lbrd26&q=${encodeURIComponent('\u00dcnal')}`),
  pub('list: nobody', '/list?c=lbrd26&q=nobody'),
  pub('list: page 2 of a large meet', '/list?c=big-meet&page=2'),
  pub('list: a meet with only revoked certificates', '/list?c=revoked-only'),
  pub('list: a meet with only dry-run certificates', '/list?c=dry-only'),
  pub('list: a meet that has not started', '/list?c=later-meet'),
  // ---- one certificate
  pub('PDF: a certificate, inline', `/${issue(1)}/pdf`, PDF),
  pub('PDF: as a download', `/${issue(2)}/pdf?dl=1`, PDF),
  pub('PDF: a name with accents (the file name is encoded)', `/${issue(8)}/pdf?dl=1`, PDF),
  pub('PDF: dl=0', `/${issue(3)}/pdf?dl=0`, PDF),
  pub('PDF: a revoked one is not there', `/${issue(6)}/pdf`),
  pub('PDF: a dry-run one is not there', `/${issue(7)}/pdf`),
  pub('PDF: a paused meet\'s is not there', `/${issue(11)}/pdf`),
  pub('PDF: a switched-off meet\'s is not there', `/${issue(12)}/pdf`),
  pub('PDF: a bad id', '/nope/pdf'),
  pub('PDF: dl must be 0 or 1', `/${issue(1)}/pdf?dl=yes`),
  pub('PDF: nothing by that id', `/${S.MISSING}/pdf`),
  // ---- the ZIP
  pub('ZIP: one team', `/zip?c=lbrd26&team=${TEAM(2)}`, ZIP),
  pub('ZIP: a code nobody has', '/zip?c=nothing-here'),
  pub('ZIP: nobody matches', '/zip?c=lbrd26&q=zzz'),
  pub('ZIP: bad filters', '/zip?c=lbrd26&gender=Other'),
  pub('ZIP: more than 200 match', '/zip?c=big-meet'),
  pub('ZIP: a code that is not there', '/zip'),
  // ---- the coach
  co('cy', 'coach: their meets (only those with their certificates, newest first)', '/competitions'),
  co('dee', 'second coach: their meets', '/competitions'),
  co('old', 'old coach: their meets', '/competitions'),
  co('cleo', 'co-coach: acts as the main coach', '/competitions'),
  { name: 'signed out: their meets refused', actor: 'anon', method: 'GET', path: `${CO}/competitions` },
  { name: 'admin: the coach\'s meets refused', actor: 'ada', method: 'GET', path: `${CO}/competitions`, userType: 'admin' },
  co('cy', 'coach: their certificates in a meet', `?competition=${COMP}`),
  co('cy', 'coach: on the v1 path', `?competition=${COMP}`, { path: `${CO.replace('/api/', '/api/v1/')}?competition=${COMP}` }),
  co('dee', 'second coach: theirs in the same meet', `?competition=${COMP}`),
  co('cleo', 'co-coach: the main coach\'s', `?competition=${COMP}`),
  co('cy', 'coach: one team', `?competition=${COMP}&team=${TEAM(4)}`),
  co('cy', 'coach: a name', `?competition=${COMP}&q=arya`),
  co('cy', 'coach: a large meet, page 2', `?competition=${M(7)}&page=2`),
  co('cy', 'coach: a meet with none of theirs', `?competition=${M(10)}`),
  co('cy', 'coach: a meet with no certificate row', `?competition=${S.MISSING}`),
  co('cy', 'coach: no meet', ''),
  co('cy', 'coach: a bad meet id', '?competition=nope'),
  co('cy', 'coach: bad filters', `?competition=${COMP}&gender=Other&page=1001`),
  co('cy', 'coach: a certificate PDF', `/${issue(1)}/pdf`, PDF),
  co('cy', 'coach: as a download', `/${issue(2)}/pdf?dl=1`, PDF),
  co('cleo', 'co-coach: the main coach\'s certificate', `/${issue(8)}/pdf`, PDF),
  co('cy', 'coach: another coach\'s certificate is not there', `/${issue(3)}/pdf`),
  co('cy', 'coach: a revoked one is not there', `/${issue(6)}/pdf`),
  co('cy', 'coach: a dry-run one is not there', `/${issue(7)}/pdf`),
  co('cy', 'coach: a paused meet\'s is theirs still', `/${issue(11)}/pdf`, PDF),
  co('cy', 'coach: a bad certificate id', '/nope/pdf'),
  co('cy', 'coach: dl must be 0 or 1', `/${issue(1)}/pdf?dl=2`),
  co('cy', 'coach: nothing by that id', `/${S.MISSING}/pdf`),
  co('cy', 'coach: their ZIP of a meet (revoked and dry-run left out)', `/zip?competition=${COMP}`, ZIP),
  co('dee', 'second coach: their ZIP, one team', `/zip?competition=${COMP}&team=${TEAM(2)}`, ZIP),
  co('old', 'old coach: nothing of theirs in a meet', `/zip?competition=${M(10)}`),
  co('cy', 'coach: more than 200', `/zip?competition=${M(7)}`),
  co('cy', 'coach: a ZIP with no meet', '/zip'),
  { name: 'signed out: a coach certificate refused', actor: 'anon', method: 'GET', path: `${CO}/${issue(1)}/pdf` },
  { name: 'admin: a coach certificate refused', actor: 'ada', method: 'GET', path: `${CO}/${issue(1)}/pdf`, userType: 'admin' },
  // ---- the counts
  pub('count: the downloads are on the board', '/list?c=lbrd26'),
];

recordSteps({
  label: 'certpublic',
  script: 'certpublic.js',
  out: OUT,
  mongoPort: 27232,
  nodePort: 5207,
  db: 'twin_test_certpublic_e2e',
  collections: ['certificatemeets', 'certificateissues', 'certificatetemplates', 'competitions', 'teams'],
  seed: seed(),
  steps: STEPS,
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  maskPdfs: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
