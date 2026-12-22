#!/usr/bin/env node
'use strict';
/**
 * Entries and lots exports oracle (sync decb4c0): Node's real server in production (contract/login.js's settings)
 * answering GET /api/admin/lots/export, /api/superadmin/lots/export (a ZIP of one workbook per category) and
 * /api/superadmin/entries/export (the paid teams' workbook), as `binary` steps: contract/exports.json. The replay
 * compares the ZIP's entry names and every workbook's cells and styles (as the walk-in template is compared), and the
 * headers, Content-Disposition included.
 *
 *   node contract/exports.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'exports.json');
const DAY = 864e5;
const M = (n) => `64c0000000000000000000a${n}`;
const COMP = M(1); // Admin Meet: Competition I and a single All-ages final
const COMP_P = M(2); // finals per age group, a custom age group, a name that needs care
const COMP_E = M(3); // nothing entered
const COMP_X = M(4); // not the admin's
const COMP_D = M(5); // deleted
const GONE = M(9);
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C3 = '64a0000000000000000000c3';
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000a${String(n).padStart(3, '0')}`;
const POLE = 'Pole Mallakhamb';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(COMP), L.oid(COMP_P), L.oid(COMP_E), L.oid(COMP_D)] };
  s.coaches.push(
    { _id: L.oid(C2), firstName: 'Dee', lastName: 'Coach', email: 'c2@x.test', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base },
    { _id: L.oid(C3), email: 'c3@x.test', password: L.hash('Coach-Pass-3'), isActive: true, ...base },
  );
  const teamNames = { 1: 'Tigers', 2: 'Hawks', 3: 'élan', 4: 'Zebras', 5: 'Late Entry', 6: 'Owls', 7: 'Eagle', 8: 'Lions' };
  s.teams = Object.entries(teamNames).map(([n, name]) => ({ _id: L.oid(T(n)), name, coach: L.oid(n % 2 ? C1 : C2), coCoaches: [], isActive: true, ...base }));
  const kids = [];
  for (let i = 1; i <= 30; i++) {
    kids.push({ _id: L.oid(P(i)), firstName: ['Arun', 'Bala', 'Chitra', 'Dev', 'Eko', 'Fia'][i % 6], lastName: `Rao${i}`, gender: i % 3 === 0 ? 'Female' : 'Male', isActive: true, levelTeams: [], ...base });
  }
  s.players.push(...kids);
  const place = (n, gender, ageGroup, extra = {}) => ({ player: L.oid(P(n)), gender, ageGroup, apparatus: { competition_1: [POLE], competition_2: [POLE] }, ...extra });
  const reg = (team, coach, players, extra = {}) => ({ team: L.oid(T(team)), coach: L.oid(coach), isSubmitted: true, isActive: true, players, ...extra });
  const meet = (id, name, extra) => ({
    _id: L.oid(id), name, level: 'district', place: 'Pune', year: 2026, status: 'upcoming',
    startDate: L.date(Date.parse('2026-12-29T00:00:00Z')), endDate: L.date(Date.parse('2026-12-30T00:00:00Z')),
    competitionTypes: ['competition_1', 'competition_2'], admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, ...base, ...extra,
  });
  const groups = (list) => list.map(([gender, ageGroup]) => ({ gender, ageGroup }));
  s.competitions.push(
    meet(COMP, 'Admin Meet', {
      ageGroups: groups([['Male', 'Under14'], ['Female', 'Under12'], ['Male', 'Under16'], ['Female', 'Under14']]),
      registeredTeams: [
        reg(1, C1, [place(1, 'Male', 'Under14'), place(2, 'Male', 'Under14'), place(4, 'Male', 'Under16'), place(3, 'Female', 'Under12')], {
          paymentStatus: 'completed', paymentAmount: 2400, paymentVerifiedAt: L.date(Date.parse('2026-12-20T05:00:00Z')), submittedAt: L.date(Date.parse('2026-12-19T05:00:00Z')),
        }),
        reg(2, C2, [place(5, 'Male', 'Under14'), place(6, 'Female', 'Under12'), place(7, 'Male', 'Under14', { ageGroup: 'Under10' })], {
          paymentAmount: 900, submittedAt: L.date(Date.parse('2026-12-21T05:00:00Z')),
        }),
        // reopened after paying: only the stamped athlete counts; the amount is the stamped sum
        reg(3, C1, [place(8, 'Male', 'Under14'), place(9, 'Female', 'Under12'), place(10, 'Male', 'Under14')], {
          isSubmitted: false, paymentStatus: 'completed', paymentAmount: 111,
          paidEntries: [{ player: L.oid(P(8)), amount: 500 }, { player: L.oid(P(9)), amount: 450.5 }], paymentVerifiedAt: L.date(Date.parse('2026-12-22T01:00:00Z')),
        }),
        // reopened from before paidEntries: the squad counts
        reg(4, C3, [place(11, 'Male', 'Under14'), place(12, 'Female', 'Under14')], { isSubmitted: false, paymentStatus: 'completed', paymentAmount: 700 }),
        // not paid, and inactive
        reg(5, C2, [place(13, 'Male', 'Under14')], { isSubmitted: false }),
        reg(6, C1, [place(14, 'Male', 'Under14')], { isActive: false }),
        // a registration whose team document is gone
        { team: L.oid(T(9)), coach: L.oid(C2), isSubmitted: true, isActive: true, players: [place(15, 'Male', 'Under14')], paymentAmount: 300 },
      ],
    }),
    meet(COMP_P, 'Mallakhamb Open — 2026/27: "Finals"', {
      place: 'Nagpur', perAgeGroupFinals: true,
      ageGroups: groups([['Male', 'Under14'], ['Male', 'CustomVeterans'], ['Female', 'Under14']]),
      customAgeGroups: [{ key: 'CustomVeterans', label: 'Veterans', minAge: 35, maxAge: null }],
      registeredTeams: [
        reg(7, C1, [place(16, 'Male', 'Under14'), place(17, 'Male', 'CustomVeterans'), place(18, 'Female', 'Under14')], { paymentStatus: 'completed', paymentAmount: 1800 }),
        reg(8, C2, [place(19, 'Male', 'Under14'), place(20, 'Male', 'Under14'), place(21, 'Female', 'Under14')]),
      ],
    }),
    meet(COMP_E, 'Empty Meet', { competitionTypes: ['competition_1'] }),
    meet(COMP_X, 'Not Hers', { ageGroups: groups([['Male', 'Under14']]), registeredTeams: [reg(1, C1, [place(1, 'Male', 'Under14')])] }),
    meet(COMP_D, 'Deleted Meet', { isDeleted: true, ageGroups: groups([['Male', 'Under14']]), registeredTeams: [reg(1, C1, [place(1, 'Male', 'Under14')], { paymentAmount: 50 })] }),
  );
  const order = (n, comp, gender, ageGroup, competitionType, extra) => ({
    _id: L.oid(`64e00000000000000000ab0${n}`), competition: L.oid(comp), gender, ageGroup, competitionType, teamOrder: [], playerOrders: [], athleteOrder: [],
    lotsDrawnAt: null, lotsDrawnBy: null, lotsDrawnByName: '', updatedBy: null, updatedByRole: '', updatedByName: '', ...base, ...extra,
  });
  s.performanceorders = [
    // the boys' Under14: Hawks drawn first, Tigers second, the reopened teams not sequenced
    order(1, COMP, 'Male', 'Under14', 'competition_1', {
      teamOrder: [{ team: L.oid(T(2)), lotNo: 1, position: 0 }, { team: L.oid(T(1)), lotNo: 2, position: 1 }],
      lotsDrawnAt: L.date(Date.parse('2026-12-23T04:30:00Z')), lotsDrawnBy: L.oid('64a0000000000000000000a1'), lotsDrawnByName: 'Ada Admin',
    }),
    // the one All-ages final, drawn athlete by athlete
    order(2, COMP, 'Male', 'All ages', 'competition_2', {
      athleteOrder: [{ player: L.oid(P(5)), team: L.oid(T(2)), lotNo: 2, position: 1 }, { player: L.oid(P(1)), team: L.oid(T(1)), lotNo: 1, position: 0 }],
      lotsDrawnAt: L.date(Date.parse('2026-12-23T04:31:00Z')),
    }),
    order(3, COMP_P, 'Male', 'Under14', 'competition_2', {
      athleteOrder: [{ player: L.oid(P(20)), team: L.oid(T(8)), lotNo: 1, position: 0 }], // a lot, no draw stamp
    }),
  ];
  return s;
}

const BIN = { binary: true, keepHeaders: ['content-disposition', 'cache-control'] };
// a refusal is JSON (kept as text, so its correlation id is masked); a file is `binary`
const ad = (name, p, extra = {}) => ({ name, actor: 'admin', method: 'GET', path: p, userType: 'admin', ...(extra.json ? {} : BIN), ...extra });
const sa = (name, p, extra = {}) => ({ name, actor: 'sam', method: 'GET', path: p, userType: 'superadmin', ...(extra.json ? {} : BIN), ...extra });
const no = { json: true };
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const LA = '/api/admin/lots/export';
const LS = '/api/superadmin/lots/export';
const ES = '/api/superadmin/entries/export';
const q = (id) => `?competitionId=${id}`;

const STEPS = [
  signIn('admin', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ad('admin lots: the meet (drawn, not drawn, a final)', `${LA}${q(COMP)}`),
  ad('admin lots: finals per age group, a custom group, a name to clean', `${LA}${q(COMP_P)}`),
  ad('admin lots: nothing entered', `${LA}${q(COMP_E)}`),
  ad('admin lots: the meet in a header', LA, { sendHeaders: { 'X-Competition-Id': COMP_P } }),
  ad('admin lots: a meet not hers', `${LA}${q(COMP_X)}`, no),
  ad('admin lots: no meet', LA, no),
  ad('admin lots: a deleted meet is exported all the same', `${LA}${q(COMP_D)}`),
  { name: 'coach lots: refused', actor: 'cy', method: 'GET', path: `${LA}${q(COMP)}`, userType: 'coach' },
  { name: 'signed out lots: refused', actor: 'anon', method: 'GET', path: `${LA}${q(COMP)}` },
  sa('super lots: the meet', `${LS}${q(COMP)}`),
  sa('super lots: any meet', `${LS}${q(COMP_X)}`),
  sa('super lots: no meet', LS, no),
  sa('super lots: not an id', `${LS}?competitionId=nope`, no),
  sa('super lots: an unknown meet', `${LS}${q(GONE)}`, no),
  sa('super entries: the paid teams', `${ES}${q(COMP)}`),
  sa('super entries: another meet', `${ES}${q(COMP_P)}`),
  sa('super entries: nobody paid', `${ES}${q(COMP_E)}`),
  sa('super entries: a deleted meet', `${ES}${q(COMP_D)}`),
  sa('super entries: no meet', ES, no),
  sa('super entries: not an id', `${ES}?competitionId=nope`, no),
  sa('super entries: an unknown meet', `${ES}${q(GONE)}`, no),
  ad('admin entries: refused', `${ES}${q(COMP)}`, no),
  { name: 'coach entries: refused', actor: 'cy', method: 'GET', path: `${ES}${q(COMP)}`, userType: 'coach' },
  { name: 'signed out entries: refused', actor: 'anon', method: 'GET', path: `${ES}${q(COMP)}` },
];

recordSteps({
  label: 'exports',
  script: 'exports.js',
  out: OUT,
  mongoPort: 27221,
  nodePort: 5194,
  db: 'twin_test_exports_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
