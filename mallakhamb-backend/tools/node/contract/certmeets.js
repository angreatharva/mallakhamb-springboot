#!/usr/bin/env node
'use strict';
/**
 * Participation certificates, the meet side (sync decb4c0, certificates part 3b): Node's real server in production
 * (contract/login.js's settings, CERTIFICATES_MODE live) answering the admin's and the Super Admin's meet and issue
 * routes of /api/admin/certificates and /api/superadmin/certificates: a meet's settings (read, save, the default row made
 * on first look, the coverage warnings from both shapes of apparatusByGender), issue now (the rules: absent players,
 * unpublished scores, a score row published by the scorer's lock, once only, a player with no entry or no account,
 * a paused or disabled meet), the board and its filters and pages, one certificate's PDF, the ZIP (names, the 200 limit,
 * revoked ones left out), the QR and the poster, revoke and restore, correct, reset the dry-run ones; who may reach what
 * (a signed-out caller, a coach, an admin of another meet, an admin on a Super Admin route), the validators and the
 * refusals: contract/certmeets.json. The PDFs, the ZIPs and the QR images a reply carries are recorded as bytes; the
 * replay compares what they show.
 *
 * The meets that issue are `completed` and ended long ago, so the heartbeat (30 s after start, then every 5 minutes)
 * never picks one: only the steps issue. A save that switches a meet on nudges a reconcile (debounced 0 ms), which the
 * step waits for (`settleMs`).
 *
 *   node contract/certmeets.js [--check]
 */
const path = require('node:path');
const S = require('./certs-seed');
const { recordSteps } = require('./browser-steps');

const { L, id, DAY, POLE, ROPE, HANGING } = S;
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certmeets.json');
const COMP = S.COMP;
const M = (n) => id.meet(n);
const AD = '/api/admin/certificates';
const SA = '/api/superadmin/certificates';

function seed() {
  const s = S.accounts();
  s.certificatetemplates = S.templates();
  s.teams = [S.team(1, 'Tigers', id.coach1), S.team(2, 'DSOM-A', id.coach2), S.team(3, 'Old Guard', id.coach3), S.team(4, 'Hawks', id.coach1), S.team(5, 'Owls', id.coach1)];
  const names = [[1, 'ARYA', 'patil'], [2, "o'neil", 'SMITH-jones'], [3, 'Kiran', undefined], [4, 'Meera', 'Kale'], [5, 'Anil', 'Absent'], [6, 'Uma', 'Unpublished'], [7, 'Ravi', 'Ropeonly'],
    [8, 'Gone', 'Entry'], [10, 'Lata', 'Locked'], [11, 'Dev   Dup', 'Player'], [12, 'Existing', 'Issue']]; // player 9's account is gone
  s.players = [...s.players, ...names.map(([n, f, l]) => S.player(n, f, l))];
  const e = S.entry;
  s.competitions = [...s.competitions,
    S.meetDoc(COMP, 'Late Bhausaheb Ranade Divisional Mallakhamb Championship', {
      apparatusByGender: { competition_1: { Male: [POLE, ROPE], Female: [POLE, HANGING] } },
      customAgeGroups: [{ key: 'CustomVeterans35', label: 'Veterans 35+', minAge: 35, maxAge: 99 }],
      registeredTeams: [
        { team: L.oid(id.team(1)), coach: L.oid(id.coach1), isSubmitted: true, players: [e(1, 'Male', 'Under14', { competition_1: [POLE] }), e(2, 'Female', 'Under12', [POLE, ROPE]), e(11, 'Male', 'Under14', { competition_1: [POLE] }), e(5, 'Male', 'Under14', { competition_1: [POLE] }), e(6, 'Male', 'Under14', { competition_1: [POLE] }), e(7, 'Male', 'Under14', { competition_1: [ROPE] }), e(12, 'Male', 'Under14', { competition_1: [POLE] })] },
        { team: L.oid(id.team(2)), coach: L.oid(id.coach2), isSubmitted: true, players: [e(3, 'Male', 'Under14', ROPE), e(4, 'Female', 'CustomVeterans35', { competition_1: ['hanging'], competition_2: [POLE] }), e(9, 'Male', 'Under14', { competition_1: [POLE] }), e(10, 'Male', 'Under16', { competition_1: [ROPE, HANGING] })] },
        { team: L.oid(id.team(3)), coach: L.oid(id.coach3), isSubmitted: true, players: [e(11, 'Male', 'Under14', { competition_2: [ROPE] })] },
      ],
    }),
    S.meetDoc(M(2), 'The State Open Mallakhamb Cup'),
    S.meetDoc(M(3), 'Disabled Meet', { apparatusByGender: { competition_1: { Male: [POLE] } } }),
    S.meetDoc(M(4), 'Paused Meet', {
      apparatusByGender: { Male: [POLE] },
      registeredTeams: [{ team: L.oid(id.team(1)), coach: L.oid(id.coach1), isSubmitted: true, players: [e(1, 'Male', 'Under14', { competition_1: [POLE] })] }],
    }),
    S.meetDoc(M(5), 'No Scores Meet', { apparatusByGender: { competition_1: { Male: ['pole', 'rope', 'Hanging Mallakhamb'], Female: [HANGING, 'bogus'] } } }),
    S.meetDoc(M(6), 'The State Open Mallakhamb Cup', { place: 'Nashik' }),
    S.meetDoc(M(7), 'Big Meet'),
    S.meetDoc(M(8), 'Dry Run Meet'),
    S.meetDoc(M(9), '2026 The of Mallakhamb 12th National', { year: undefined, startDate: L.date(Date.parse('2025-03-04T12:00:00Z')) }),
    S.meetDoc(M(10), '\u0932\u093e\u0907\u0935'),
  ];
  const r = S.row;
  s.scores = [
    S.sheet(COMP, 'Male', 'Under14', 'Competition I', [r(1, POLE, 9.1), r(3, ROPE, 8), r(5, POLE, null, { isAbsent: true }), r(6, POLE, 7, { isFinalized: false }), r(8, POLE, 7.5), r(12, POLE, 8.8)]),
    S.sheet(COMP, 'Female', 'Under12', 'Competition I', [r(2, POLE, 8.2)]),
    S.sheet(COMP, 'Female', 'CustomVeterans35', 'Competition I', [r(4, POLE, 9), r(7, ROPE, 8.4)], { isLocked: false, lockedApparatus: [POLE], teamId: L.oid(id.team(2)) }),
    S.sheet(COMP, 'Male', 'Under16', 'Competition II', [r(10, ROPE, 9.2, { scorerLocked: true }), r(11, POLE, 9.9)], { isLocked: false, lockedApparatus: [], teamId: L.oid(id.team(2)) }),
    S.sheet(COMP, 'Male', 'Under14', 'Competition I', [r(11, POLE, 7), r(9, POLE, 6)], { teamId: L.oid(id.team(3)) }),
    S.sheet(M(4), 'Male', 'Under14', 'Competition I', [r(1, POLE, 9.1)]),
  ];
  const meet = (n, meetId, code, template, extra) => S.meetRow(n, meetId, code, template, extra);
  const snap = (fullName, teamName, gender, apparatus) => ({ fullName, teamName, gender, apparatus: [apparatus] });
  const issues = [
    S.issueDoc(1, COMP, 12, 1, id.coach1, 'LBRD26-0004', { fullName: 'Existing Issue', firstName: 'Existing', lastName: 'Issue', teamName: 'Tigers', coachName: 'Cy Coach', apparatus: [POLE] }),
    S.issueDoc(2, COMP, 13, 2, id.coach2, 'LBRD26-0003', snap('Rina Revoked', 'DSOM-A', 'Female', ROPE), { status: 'revoked', revokedAt: L.date(L.NOW - DAY), revokedReason: 'Wrong person' }),
    S.issueDoc(3, COMP, 14, 2, id.coach2, 'LBRD26-0002', snap('Dara Dry', 'DSOM-A', 'Male', POLE), { dryRun: true }),
  ];
  const big = [];
  for (let i = 1; i <= 201; i += 1) {
    const tn = i <= 100 ? 1 : i <= 200 ? 4 : 5;
    const teamName = tn === 1 ? 'Tigers' : tn === 4 ? 'Hawks' : 'Owls';
    big.push(S.issueDoc(100 + i, M(7), 1000 + i, tn, id.coach1, `BIG-${String(i).padStart(4, '0')}`, { fullName: tn === 5 ? 'Zed Lonely' : `Zed ${String(i).padStart(3, '0')}`, teamName, gender: i % 2 ? 'Male' : 'Female', apparatus: [i % 3 ? POLE : ROPE] }));
  }
  const dry = [
    S.issueDoc(901, M(8), 901, 1, id.coach1, 'DRY-0001', snap('Dry One', 'Tigers', 'Male', POLE), { dryRun: true }),
    S.issueDoc(902, M(8), 902, 1, id.coach1, 'DRY-0002', snap('Dry Two', 'Tigers', 'Male', POLE), { dryRun: true }),
    S.issueDoc(903, M(8), 903, 1, id.coach1, 'DRY-0003', snap('Real Three', 'Tigers', 'Male', POLE)),
  ];
  s.certificateissues = [...issues, ...big, ...dry];
  s.certificateemails = [1, 2, 3].map((n) => ({ _id: L.oid(id.email(n)), competition: L.oid(M(8)), coach: L.oid(id.coach1), status: 'sent', dryRun: n < 3, count: 1, ...S.at(DAY) }));
  s.certificatemeets = [
    meet(1, COMP, 'lbrd26', 2, { nextNumber: 5 }),
    meet(3, M(3), 'm3-off', null, { enabled: false, enabledAt: null }),
    meet(4, M(4), 'paused-meet', 6, { paused: true }),
    meet(5, M(5), 'no-scores', 5),
    meet(7, M(7), 'big-meet', 2, { nextNumber: 202 }),
    meet(8, M(8), 'dry-meet', 2, { nextNumber: 4 }),
  ];
  return s;
}

// ---- steps
const sa = (name, method, p, extra = {}) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...extra });
const ad = (name, method, p, extra = {}) => ({ name, actor: 'ada', method, path: p, userType: 'admin', ...extra });
const anon = (name, method, p, extra = {}) => ({ name, actor: 'anon', method, path: p, ...extra });
const coach = (name, method, p, extra = {}) => ({ name, actor: 'cy', method, path: p, userType: 'coach', ...extra });
const json = (body) => ({ body });
const PDF_HEADERS = { binary: true, keepHeaders: ['content-disposition', 'cache-control', 'x-robots-tag'] };
// the download counts are written after the reply is sent: the step waits for them
const ZIP_HEADERS = { binary: true, keepHeaders: ['content-disposition', 'cache-control', 'x-robots-tag'], settleMs: 300 };
const PNG_HEADERS = { binary: true, keepHeaders: ['content-disposition', 'cache-control', 'x-robots-tag'] };
const meetUrl = (base, meetId, rest = '') => `${base}/meets/${meetId}${rest}`;
const issueUrl = (base, issueId, rest = '') => `${base}/issues/${issueId}${rest}`;
const issue = (n) => id.issue(n);
const FIRST = (step) => `<body:${step}|data.items.0.id>`;

const STEPS = [
  { name: 'super admin: signs in', actor: 'sam', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'ada', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'coach: signs in', actor: 'cy', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- who may reach what
  anon('signed out: settings refused', 'GET', meetUrl(AD, COMP)),
  anon('signed out: save refused', 'PUT', meetUrl(AD, COMP), json({ paused: true })),
  anon('signed out: issue now refused', 'POST', meetUrl(AD, COMP, '/issue-now'), json({})),
  anon('signed out: the board refused', 'GET', meetUrl(AD, COMP, '/list')),
  anon('signed out: the ZIP refused', 'GET', meetUrl(AD, COMP, '/zip')),
  anon('signed out: the QR refused', 'GET', meetUrl(AD, COMP, '/qr.png')),
  anon('signed out: the poster refused', 'GET', meetUrl(AD, COMP, '/poster.pdf')),
  anon('signed out: a PDF refused', 'GET', issueUrl(AD, issue(1), '/pdf')),
  anon('signed out: revoke refused', 'POST', issueUrl(AD, issue(1), '/revoke'), json({ reason: 'x' })),
  anon('signed out: correct refused', 'PUT', issueUrl(AD, issue(1)), json({ reason: 'x', fullName: 'X' })),
  anon('signed out: Super Admin settings refused', 'GET', meetUrl(SA, COMP)),
  coach('coach: settings refused', 'GET', meetUrl(AD, COMP)),
  coach('coach: the board refused', 'GET', meetUrl(AD, COMP, '/list')),
  coach('coach: Super Admin settings refused', 'GET', meetUrl(SA, COMP)),
  ad('admin: Super Admin settings refused', 'GET', meetUrl(SA, COMP)),
  ad('admin: Super Admin board refused', 'GET', meetUrl(SA, COMP, '/list')),
  ad('admin: another meet\'s settings refused', 'GET', meetUrl(AD, M(2))),
  ad('admin: another meet\'s board refused', 'GET', meetUrl(AD, M(7), '/list')),
  ad('admin: another meet\'s ZIP refused', 'GET', meetUrl(AD, M(7), '/zip')),
  ad('admin: another meet\'s QR refused', 'GET', meetUrl(AD, M(2), '/qr.png')),
  ad('admin: another meet\'s poster refused', 'GET', meetUrl(AD, M(2), '/poster.pdf')),
  ad('admin: issue now in another meet refused', 'POST', meetUrl(AD, M(7), '/issue-now'), json({})),
  ad('admin: another meet\'s certificate PDF refused', 'GET', issueUrl(AD, issue(101), '/pdf')),
  ad('admin: saving settings is the Super Admin\'s', 'PUT', meetUrl(AD, COMP), json({ paused: true })),
  ad('admin: saving settings of another meet, the Super Admin\'s first', 'PUT', meetUrl(AD, M(2)), json({ paused: true })),
  ad('admin: revoke is the Super Admin\'s', 'POST', issueUrl(AD, issue(1), '/revoke'), json({ reason: 'x' })),
  ad('admin: correct is the Super Admin\'s', 'PUT', issueUrl(AD, issue(1)), json({ reason: 'x', fullName: 'Y' })),
  ad('admin: reset is the Super Admin\'s', 'POST', meetUrl(AD, M(8), '/reset-dry-run'), json({})),
  // ---- validators and missing things
  sa('settings: a bad meet id', 'GET', meetUrl(SA, 'nope')),
  sa('settings: a meet that does not exist', 'GET', meetUrl(SA, S.MISSING)),
  ad('admin: a meet that does not exist is out of scope', 'GET', meetUrl(AD, S.MISSING)),
  sa('board: bad filters', 'GET', meetUrl(SA, COMP, '/list?team=nope&gender=Other&ageGroup=' + 'a'.repeat(41) + '&apparatus=' + 'b'.repeat(41) + '&q=' + 'c'.repeat(61) + '&page=0')),
  sa('board: page too high', 'GET', meetUrl(SA, COMP, '/list?page=1001')),
  sa('board: page not a number', 'GET', meetUrl(SA, COMP, '/list?page=two')),
  sa('board: blank filters are none', 'GET', meetUrl(SA, COMP, '/list?team=&gender=&ageGroup=&apparatus=&q=&page=')),
  sa('save: bad values', 'PUT', meetUrl(SA, COMP), json({ enabled: 'maybe', paused: 5, templateId: 'abc', publicCode: 'ab' })),
  sa('save: a public code too long', 'PUT', meetUrl(SA, COMP), json({ publicCode: 'x'.repeat(25) })),
  sa('save: a template id of the wrong type', 'PUT', meetUrl(SA, COMP), json({ templateId: 12 })),
  sa('save: enabled null', 'PUT', meetUrl(SA, COMP), json({ enabled: null })),
  sa('issue PDF: a bad id', 'GET', issueUrl(SA, 'nope', '/pdf')),
  sa('issue PDF: a certificate that does not exist', 'GET', issueUrl(SA, S.MISSING, '/pdf')),
  sa('issue PDF: dl must be 0 or 1', 'GET', issueUrl(SA, issue(1), '/pdf?dl=2')),
  sa('revoke: a bad id', 'POST', issueUrl(SA, 'nope', '/revoke'), json({ reason: 'x' })),
  sa('revoke: a certificate that does not exist', 'POST', issueUrl(SA, S.MISSING, '/revoke'), json({ reason: 'x' })),
  sa('revoke: bad values', 'POST', issueUrl(SA, issue(1), '/revoke'), json({ reason: 'r'.repeat(201), restore: 'x' })),
  sa('revoke: a reason that is not text', 'POST', issueUrl(SA, issue(1), '/revoke'), json({ reason: 5 })),
  sa('correct: bad values', 'PUT', issueUrl(SA, issue(1)), json({ fullName: '', teamName: 't'.repeat(121), gender: 'Other', apparatus: [], reason: '' })),
  sa('correct: no reason', 'PUT', issueUrl(SA, issue(1)), json({ fullName: 'Someone' })),
  sa('correct: four apparatus', 'PUT', issueUrl(SA, issue(1)), json({ apparatus: [POLE, ROPE, HANGING, POLE], reason: 'x' })),
  sa('correct: a certificate that does not exist', 'PUT', issueUrl(SA, S.MISSING), json({ fullName: 'A', reason: 'x' })),
  // ---- the settings, and the default row made on first look
  sa('settings: an existing row, all apparatus covered', 'GET', meetUrl(SA, COMP)),
  ad('admin: settings of the meet it runs (v1 path)', 'GET', meetUrl(AD, COMP).replace('/api/', '/api/v1/')),
  sa('settings: a meet with no template', 'GET', meetUrl(SA, M(3))),
  sa('settings: no gender field, Hanging missing (old and new shapes of apparatusByGender)', 'GET', meetUrl(SA, M(5))),
  sa('settings: no apparatus field, the old shape', 'GET', meetUrl(SA, M(4))),
  sa('settings: first look makes the row (initials and the year)', 'GET', meetUrl(SA, M(2))),
  sa('settings: a second meet with the same name gets another code', 'GET', meetUrl(SA, M(6))),
  sa('settings: digits dropped, the year from the start date', 'GET', meetUrl(SA, M(9))),
  sa('settings: a name with no Latin letters', 'GET', meetUrl(SA, M(10))),
  // ---- saving
  sa('save: switching on with no template', 'PUT', meetUrl(SA, M(2)), json({ enabled: true })),
  sa('save: a draft template', 'PUT', meetUrl(SA, M(2)), json({ templateId: id.tpl(1) })),
  sa('save: an archived template', 'PUT', meetUrl(SA, M(2)), json({ templateId: id.tpl(3) })),
  sa('save: a template that does not exist', 'PUT', meetUrl(SA, M(2)), json({ templateId: '64d0000000000000000000ff' })),
  sa('save: a public code with spaces and capitals inside', 'PUT', meetUrl(SA, M(2)), json({ publicCode: 'Bad Code!' })),
  sa('save: a public code another meet uses', 'PUT', meetUrl(SA, M(2)), json({ publicCode: 'LBRD26' })),
  sa('save: a public code, trimmed and lower-cased', 'PUT', meetUrl(SA, M(2)), json({ publicCode: '  New-Code  ' })),
  sa('save: a template, paused', 'PUT', meetUrl(SA, M(2)), json({ templateId: id.tpl(2), paused: true })),
  sa('save: switched on (a reconcile follows)', 'PUT', meetUrl(SA, M(2)), { ...json({ enabled: true, paused: false }), settleMs: 400 }),
  sa('save: switched off', 'PUT', meetUrl(SA, M(2)), json({ enabled: false })),
  sa('save: the string "false" is truthy', 'PUT', meetUrl(SA, M(2)), { ...json({ enabled: 'false' }), settleMs: 400 }),
  sa('save: the template cleared with null', 'PUT', meetUrl(SA, M(2)), json({ templateId: null, enabled: 0 })),
  sa('save: and again with an empty string', 'PUT', meetUrl(SA, M(2)), json({ templateId: '' })),
  sa('save: the same code, on the meet that owns it, paused (no reconcile follows)', 'PUT', meetUrl(SA, COMP), json({ publicCode: 'lbrd26', paused: true })),
  sa('save: an empty body (the meet is on, so a reconcile follows)', 'PUT', meetUrl(SA, M(5)), { ...json({}), settleMs: 400 }),
  sa('save: a meet that does not exist', 'PUT', meetUrl(SA, S.MISSING), json({ paused: true })),
  // ---- issuing
  sa('issue now: a meet that is switched off', 'POST', meetUrl(SA, M(3), '/issue-now'), json({})),
  sa('issue now: a meet with no row at all', 'POST', meetUrl(SA, M(6), '/issue-now'), json({})),
  sa('issue now: a meet that does not exist (no row either)', 'POST', meetUrl(SA, S.MISSING, '/issue-now'), json({})),
  sa('issue now: nothing public yet', 'POST', meetUrl(SA, M(5), '/issue-now'), json({})),
  sa('issue now: a paused meet is issued when forced', 'POST', meetUrl(SA, M(4), '/issue-now'), json({})),
  ad('issue now: the admin issues their meet (numbers go on from 5)', 'POST', meetUrl(AD, COMP, '/issue-now'), json({})),
  sa('issue now: again, nothing new', 'POST', meetUrl(SA, COMP, '/issue-now'), json({})),
  sa('save: unpaused again (a reconcile follows and finds nothing to issue)', 'PUT', meetUrl(SA, COMP), { ...json({ paused: false }), settleMs: 400 }),
  sa('issue now: a meet whose certificates are all issued', 'POST', meetUrl(SA, M(7), '/issue-now'), json({})),
  // ---- the board
  sa('board: everything, revoked and dry-run too', 'GET', meetUrl(SA, COMP, '/list')),
  ad('board: the admin sees the same (v1 path)', 'GET', meetUrl(AD, COMP, '/list').replace('/api/', '/api/v1/')),
  sa('board: one team', 'GET', meetUrl(SA, COMP, `/list?team=${id.team(2)}`)),
  sa('board: girls', 'GET', meetUrl(SA, COMP, '/list?gender=Female')),
  sa('board: an age group', 'GET', meetUrl(SA, COMP, '/list?ageGroup=Under14')),
  sa('board: an apparatus', 'GET', meetUrl(SA, COMP, '/list?apparatus=Rope%20Mallakhamb')),
  sa('board: an apparatus by its short name', 'GET', meetUrl(SA, COMP, '/list?apparatus=hanging')),
  sa('board: an apparatus nobody knows is no filter', 'GET', meetUrl(SA, COMP, '/list?apparatus=bogus')),
  sa('board: a name, any case', 'GET', meetUrl(SA, COMP, '/list?q=ARYA')),
  sa('board: the one name, for its id', 'GET', meetUrl(SA, COMP, '/list?q=neil')),
  sa('board: a name with regular-expression characters', 'GET', meetUrl(SA, COMP, '/list?q=(.*')),
  sa('board: filters together, none match', 'GET', meetUrl(SA, COMP, `/list?gender=Male&ageGroup=Under12&team=${id.team(3)}`)),
  sa('board: the second page is empty', 'GET', meetUrl(SA, COMP, '/list?page=2')),
  sa('board: a large meet, page 1', 'GET', meetUrl(SA, M(7), '/list')),
  sa('board: a large meet, page 2', 'GET', meetUrl(SA, M(7), '/list?page=2')),
  sa('board: a large meet, page 3', 'GET', meetUrl(SA, M(7), '/list?page=3')),
  sa('board: dry-run certificates are flagged', 'GET', meetUrl(SA, M(8), '/list')),
  sa('board: a meet with none', 'GET', meetUrl(SA, M(3), '/list')),
  // ---- one certificate
  ad('PDF: a certificate, inline', 'GET', issueUrl(AD, issue(1), '/pdf'), PDF_HEADERS),
  ad('PDF: as a download', 'GET', issueUrl(AD, issue(1), '/pdf?dl=1'), PDF_HEADERS),
  sa('PDF: dl=0 is inline', 'GET', issueUrl(SA, issue(1), '/pdf?dl=0'), PDF_HEADERS),
  sa('PDF: a revoked certificate is still there for the admin', 'GET', issueUrl(SA, issue(2), '/pdf'), PDF_HEADERS),
  sa('PDF: a dry-run one too', 'GET', issueUrl(SA, issue(3), '/pdf'), PDF_HEADERS),
  sa('PDF: one just issued (apostrophe, hyphen, two names)', 'GET', `${SA}/issues/${FIRST('board: the one name, for its id')}/pdf?dl=1`, PDF_HEADERS),
  // ---- the ZIP
  sa('ZIP: the meet\'s certificates (revoked left out, dry-run in)', 'GET', meetUrl(SA, COMP, '/zip'), ZIP_HEADERS),
  ad('ZIP: one team, by the admin', 'GET', meetUrl(AD, COMP, `/zip?team=${id.team(3)}`), ZIP_HEADERS),
  sa('ZIP: nobody matches', 'GET', meetUrl(SA, COMP, '/zip?q=zzz')),
  sa('ZIP: bad filters', 'GET', meetUrl(SA, COMP, '/zip?gender=Other')),
  sa('ZIP: a meet with none', 'GET', meetUrl(SA, M(3), '/zip')),
  sa('ZIP: more than 200 match', 'GET', meetUrl(SA, M(7), '/zip')),
  sa('ZIP: a filter under the limit', 'GET', meetUrl(SA, M(7), `/zip?team=${id.team(5)}`), ZIP_HEADERS),
  // ---- the QR and the poster
  sa('QR: the meet\'s link', 'GET', meetUrl(SA, COMP, '/qr.png'), PNG_HEADERS),
  ad('QR: by the admin', 'GET', meetUrl(AD, COMP, '/qr.png'), PNG_HEADERS),
  sa('QR: a meet with no row yet gets one', 'GET', meetUrl(SA, M(9), '/qr.png'), PNG_HEADERS),
  sa('QR: a bad id', 'GET', meetUrl(SA, 'nope', '/qr.png')),
  sa('poster: the A4 page', 'GET', meetUrl(SA, COMP, '/poster.pdf'), PDF_HEADERS),
  ad('poster: by the admin', 'GET', meetUrl(AD, COMP, '/poster.pdf'), PDF_HEADERS),
  sa('poster: a name with no Latin letters', 'GET', meetUrl(SA, M(10), '/poster.pdf'), PDF_HEADERS),
  sa('poster: a meet that does not exist', 'GET', meetUrl(SA, S.MISSING, '/poster.pdf')),
  // ---- revoke and restore
  sa('revoke: a reason is needed', 'POST', issueUrl(SA, issue(1), '/revoke'), json({})),
  sa('revoke: blank is no reason', 'POST', issueUrl(SA, issue(1), '/revoke'), json({ reason: '   ' })),
  sa('revoke: a certificate', 'POST', issueUrl(SA, issue(1), '/revoke'), json({ reason: '  Issued to the wrong child  ' })),
  sa('revoke: twice', 'POST', issueUrl(SA, issue(1), '/revoke'), json({ reason: 'Still wrong' })),
  sa('revoke: the board shows it', 'GET', meetUrl(SA, COMP, '/list?q=Existing')),
  sa('revoke: restored (no reason needed)', 'POST', issueUrl(SA, issue(1), '/revoke'), json({ restore: true })),
  sa('revoke: restore "false" still restores', 'POST', issueUrl(SA, issue(2), '/revoke'), json({ restore: 'false' })),
  sa('revoke: a generated certificate', 'POST', `${SA}/issues/${FIRST('board: the one name, for its id')}/revoke`, json({ reason: 'x'.repeat(200) })),
  // ---- correct
  sa('correct: nothing to change', 'PUT', issueUrl(SA, issue(1)), json({ reason: 'Looked again' })),
  sa('correct: a blank name', 'PUT', issueUrl(SA, issue(1)), json({ fullName: '   ', reason: 'x' })),
  sa('correct: a blank team', 'PUT', issueUrl(SA, issue(1)), json({ teamName: ' ', reason: 'x' })),
  sa('correct: apparatus nobody knows', 'PUT', issueUrl(SA, issue(1)), json({ apparatus: ['Floor', 'Vault'], reason: 'x' })),
  sa('correct: a name and a team (spaces collapsed)', 'PUT', issueUrl(SA, issue(1)), json({ fullName: '  Exist\u00a0ing   Issue  ', teamName: 'Tigers  Pune', reason: '  Spelling  ' })),
  sa('correct: gender and apparatus (sorted, once each)', 'PUT', issueUrl(SA, issue(1)), json({ gender: 'Female', apparatus: ['hanging', 'Pole', 'POLE'], reason: 'Entry fixed' })),
  sa('correct: a name at the 120 limit', 'PUT', issueUrl(SA, issue(2)), json({ fullName: 'N'.repeat(120), reason: 'x' })),
  sa('correct: the PDF shows the correction', 'GET', issueUrl(SA, issue(1), '/pdf'), PDF_HEADERS),
  // ---- the template in force when a certificate is drawn
  sa('template: a verified one in place of the meet\'s', 'PUT', meetUrl(SA, COMP), { ...json({ templateId: id.tpl(4) }), settleMs: 400 }),
  sa('template: certificates are drawn with it now', 'GET', issueUrl(SA, issue(1), '/pdf'), PDF_HEADERS),
  sa('template: the ZIP too', 'GET', meetUrl(SA, COMP, `/zip?team=${id.team(3)}`), ZIP_HEADERS),
  sa('template: back to the first', 'PUT', meetUrl(SA, COMP), { ...json({ templateId: id.tpl(2) }), settleMs: 400 }),
  // ---- reset the dry-run ones
  sa('reset: the dry-run certificates and emails go', 'POST', meetUrl(SA, M(8), '/reset-dry-run'), json({})),
  sa('reset: nothing left', 'POST', meetUrl(SA, M(8), '/reset-dry-run'), json({})),
  sa('reset: a bad meet id', 'POST', meetUrl(SA, 'nope', '/reset-dry-run'), json({})),
  sa('reset: a meet that does not exist', 'POST', meetUrl(SA, S.MISSING, '/reset-dry-run'), json({})),
];

recordSteps({
  label: 'certmeets',
  script: 'certmeets.js',
  out: OUT,
  mongoPort: 27231,
  nodePort: 5206,
  db: 'twin_test_certmeets_e2e',
  collections: ['certificatemeets', 'certificateissues', 'certificateemails', 'certificatetemplates', 'auditlogs', 'scores', 'competitions'],
  seed: seed(),
  steps: STEPS,
  settle: (step) => step.settleMs || 0,
  recordIndexes: true,
  maskPdfs: true,
  unorderedDocs: ['auditlogs'],
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
