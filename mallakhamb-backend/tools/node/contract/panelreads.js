#!/usr/bin/env node
'use strict';
/**
 * Panel reads oracle (Stage 4 wave 4b, panel P1): Node's real server in production (contract/login.js's settings)
 * answering who sits on a meet's judging panels: GET /api/admin/judges, /judges/summary, /judge-accounts (and the
 * Super Admin's same three), /api/judge/judges and /judges/summary, /api/public/judges: contract/panelreads.json.
 *
 *   node contract/panelreads.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'panelreads.json');
const COMP = '64c000000000000000000009';
const OTHER = '64c0000000000000000000cb';
const acc = (n) => `64a0000000000000000000b${n}`;
const seat = (n) => `64e00000000000000000e${String(n).padStart(3, '0')}`;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  const person = (n, firstName, lastName, email, extra = {}) => ({
    _id: L.oid(acc(n)), firstName, ...(lastName ? { lastName } : {}), email, password: L.hash(`Judge-Pass-${n}`),
    stateUnit: 'MH', certificationLevel: 'State', isActive: true, ...base, ...extra,
  });
  s.judges.push(
    person(6, 'Ann', 'Lee', 'ann@x.test'),
    person(7, 'Bo', null, 'bo@x.test'),
    person(8, 'Cy', 'Jones', 'cy.jo@x.test', { isActive: false }),
    person(9, 'Di', 'Joshi', 'di@x.test', { stateUnit: undefined }),
  );
  s.judges.push(person('a', 'Ed', 'Noemail', ''));
  delete s.judges.find((j) => j.firstName === 'Di').stateUnit;
  let k = 0;
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const put = (account, competition, gender, ageGroup, judgeType, judgeNo, extra = {}) => ({
    _id: L.oid(seat(++k)), judgeAccount: account ? L.oid(acc(account)) : null, competition: L.oid(competition), competitionTypes: ['competition_1'],
    gender, ageGroup, apparatus: null, judgeNo, judgeType, isActive: Boolean(account), ...at(k * 6e4), ...extra,
  });
  s.judgeassignments = [
    put(1, COMP, 'Male', 'Under12', 'Senior Judge', 0),
    put(6, COMP, 'Male', 'Under12', 'Judge 1', 1, { apparatus: POLE }),
    put(7, COMP, 'Male', 'Under12', 'Judge 2', 2),
    put(9, COMP, 'Male', 'Under12', 'Scorer', 7),
    put(6, COMP, 'Male', 'Under12', 'Time Keeper', 8, { apparatus: POLE }),
    put(null, COMP, 'Male', 'Under12', 'Judge 3', 3),
    put(7, COMP, 'Female', 'Under12', 'Judge 1', 1, { competitionTypes: ['competition_1', 'competition_2'], isActive: false }),
    put(9, COMP, 'Male', 'Under16', 'Judge 1', 1, { competitionTypes: ['competition_3'], apparatus: '' }),
    put(5, COMP, 'Male', 'All ages', 'Senior Judge', 0, { competitionTypes: ['competition_2'], judgeAccount: L.oid('64a0000000000000000000bf') }),
    put(6, COMP, 'Female', 'Under12', 'Judge 2', 2, { competitionTypes: ['competition_2'], apparatus: ROPE }),
    put(1, OTHER, 'Male', 'Under12', 'Judge 1', 1),
    put('a', COMP, 'Male', 'Under14', 'Judge 1', 1),
  ];
  s.competitions.push({
    _id: L.oid(COMP), name: 'District Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW), endDate: L.date(L.NOW + 864e5), competitionTypes: ['competition_1', 'competition_2'],
    ageGroups: [{ gender: 'Male', ageGroup: 'Under12' }, { gender: 'Female', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'Under14' }],
    customAgeGroups: [], apparatusConfig: { competition_1: [POLE, ROPE], competition_2: [POLE] },
    startedAgeGroups: [{ gender: 'Male', ageGroup: 'Under12', competitionType: 'competition_1' }, { gender: 'Female', ageGroup: 'Under99', competitionType: 'competition_1' }],
    admins: [], registeredTeams: [], isDeleted: false, ...base,
  });
  return s;
}

const inMeet = { sendHeaders: { 'x-competition-id': COMP } };
const as = (actor, userType, extra = {}) => (name, p) => ({ name, actor, method: 'GET', path: p, userType, ...extra });
const admin = as('admin', 'admin', inMeet);
const judge = as('judge', 'judge', inMeet);
const sup = as('super', 'superadmin');
const enc = encodeURIComponent;

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- the seats
  admin('judges: every live seat, newest first', '/api/admin/judges'),
  admin('judges: a category', '/api/admin/judges?gender=Male&ageGroup=Under12'),
  admin('judges: one competition type', '/api/admin/judges?competitionTypes=competition_2'),
  admin('judges: two competition types', '/api/admin/judges?competitionTypes=competition_2&competitionTypes=competition_3'),
  admin('judges: an apparatus (category-wide seats too)', `/api/admin/judges?apparatus=${enc(ROPE)}`),
  admin('judges: nothing matches', '/api/admin/judges?gender=Female&ageGroup=Under14'),
  // ---- the summary
  admin('summary', '/api/admin/judges/summary'),
  // ---- registered judges to seat
  admin('accounts: no query', '/api/admin/judge-accounts'),
  admin('accounts: too short', '/api/admin/judge-accounts?q=%20j%20'),
  admin('accounts: a word start (active only, by last then first name)', '/api/admin/judge-accounts?q=jo'),
  admin('accounts: an email start', '/api/admin/judge-accounts?q=ann%40'),
  admin('accounts: not a word start', '/api/admin/judge-accounts?q=nn'),
  admin('accounts: regex characters are literal', '/api/admin/judge-accounts?q=a.n'),
  // ---- the judge's view
  judge('judge: the panel for a category and apparatus', `/api/judge/judges?gender=Male&ageGroup=Under12&competitionTypes=competition_1&apparatus=${enc(ROPE)}`),
  judge('judge: summary', '/api/judge/judges/summary'),
  // ---- public (signed in)
  as('judge', 'judge')('public: by query competition', `/api/public/judges?competitionId=${COMP}&gender=Female&ageGroup=Under12`),
  as('coach', 'coach')('public: a coach is refused', `/api/public/judges?competitionId=${COMP}`),
  // ---- the Super Admin
  sup('super: judges of a meet', `/api/superadmin/judges?competition=${COMP}&gender=Male`),
  sup('super: summary', `/api/superadmin/judges/summary?competitionId=${COMP}`),
  sup('super: summary of no such meet', '/api/superadmin/judges/summary?competitionId=64c0000000000000000000ff'),
  sup('super: accounts', '/api/superadmin/judge-accounts?q=di'),
  admin('admin: the Super Admin\'s list is refused', `/api/superadmin/judges?competition=${COMP}`),
];

recordSteps({
  label: 'panelreads',
  script: 'panelreads.js',
  out: OUT,
  mongoPort: 27175,
  nodePort: 5147,
  db: 'twin_test_panelreads_e2e',
  collections: ['judgeassignments'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
