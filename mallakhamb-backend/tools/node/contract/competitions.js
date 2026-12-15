#!/usr/bin/env node
'use strict';
/**
 * Competition reads oracle (Stage 4 wave 4a, competition C1a): Node's real server in production (contract/login.js's
 * settings) answering GET /api/competitions (list), /upcoming, /status/:status and /:id: contract/competitions.json.
 *
 * The list pages, sorts by any field, searches name and place literally and caches each query for five minutes;
 * /status ignores the page; /:id hides the entries unless ?include=registeredTeams.
 *
 *   node contract/competitions.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'competitions.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const C = '/api/competitions';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const meet = (n, name, place, level, year, startIn, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place, year, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + startIn + DAY),
    status: startIn > 0 ? 'upcoming' : 'completed', competitionTypes: ['competition_1'], admins: [], ageGroups: [], customAgeGroups: [],
    registeredTeams: [], isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.teams = [{ _id: L.oid('64f0000000000000000000f1'), name: 'Tigers', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) }];
  s.coaches.push({ _id: L.oid('64a0000000000000000000c2'), firstName: 'Dee', lastName: 'Coach', email: 'dee@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, team: null, ...at(DAY) });
  s.competitions = [
    meet(1, 'Pune District Open', 'Pune', 'district', 2026, 3 * DAY, {
      admins: [L.oid('64a0000000000000000000a1'), L.oid('64a0000000000000000000a2'), L.oid('64a00000000000000000a0ff')],
      registeredTeams: [
        { team: L.oid('64f0000000000000000000f1'), coach: L.oid('64a0000000000000000000c1'), players: [], isSubmitted: true, paymentStatus: 'completed' },
        { team: L.oid('64f00000000000000000f0ff'), coach: L.oid('64a00000000000000000c0ff'), players: [], isSubmitted: false },
      ],
    }),
    meet(2, 'State Cup', 'Mumbai', 'state', 2026, DAY, { admins: [L.oid('64a0000000000000000000a1')] }),
    // a place longer than a search is kept: the first 100 characters of a search are what is matched
    meet(3, 'Old Nationals', `Ujjain ${'x'.repeat(100)}`, 'national', 2025, -300 * DAY),
    meet(4, 'Winter T.N Meet', 'Nagpur', 'state', 2026, -2 * DAY, { status: 'ongoing' }),
    meet(5, 'Deleted Open', 'Pune', 'district', 2026, 5 * DAY, { isDeleted: true }),
    // no isDeleted at all: the repository's { $ne: true } keeps it, the service's isDeleted: false is overwritten
    (({ isDeleted, ...m }) => m)(meet(6, 'Legacy Meet', 'Thane', 'zonal', 2026, 10 * DAY)),
    meet(7, 'Tin Trophy', 'Pune', 'district', 2026, 2 * DAY), // 'T.N' as a pattern would match 'Tin'
    // more than ten live meets, so the default limits show
    ...[1, 2, 3, 4, 5, 6].map((n) => ({ ...meet(8, `Filler ${n}`, 'Satara', 'district', 2026, (20 + n) * DAY), _id: L.oid(`64e00000000000000000ee0${n}`), ...at(10000 + n) })),
  ];
  return s;
}

const as = (actor, userType) => (name, p) => ({ name, actor, method: 'GET', path: p, userType });
const su = as('super', 'superadmin');
const co = as('coach', 'coach');

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- list
  su('list: defaults (newest first, 10)', C),
  su('list: a page of two', `${C}?limit=2`),
  su('list: a search past 100 characters', `${C}?search=${'x'.repeat(100)}y`),
  su('list: page two of two', `${C}?limit=2&page=2`),
  su('list: past the end', `${C}?limit=2&page=9`),
  su('list: page not a number', `${C}?page=abc&limit=2`),
  su('list: limit not a number', `${C}?limit=abc`),
  su('list: limit 0', `${C}?limit=0`),
  su('list: page 0', `${C}?page=0`),
  su('list: by name, ascending', `${C}?sortBy=name&sortOrder=asc`),
  su('list: by start date, any other order is ascending', `${C}?sortBy=startDate&sortOrder=down`),
  su('list: a name or place', `${C}?search=pune`),
  su('list: regex characters are literal', `${C}?search=T.N`),
  su('list: a level', `${C}?level=state`),
  su('list: a status', `${C}?status=completed`),
  su('list: a year', `${C}?year=2025`),
  su('list: a year that is not one', `${C}?year=abc&limit=3`),
  su('list: everything at once', `${C}?search=t&level=district&status=upcoming&year=2026abc&sortBy=year&sortOrder=asc`),
  co('list: a coach may read it', `${C}?limit=1`),
  { name: 'list: signed out', actor: 'anon', method: 'GET', path: C },
  // ---- upcoming (no sign-in)
  { name: 'upcoming: signed out', actor: 'anon', method: 'GET', path: `${C}/upcoming` },
  { name: 'upcoming: one', actor: 'anon', method: 'GET', path: `${C}/upcoming?limit=1` },
  { name: 'upcoming: limit not a number', actor: 'anon', method: 'GET', path: `${C}/upcoming?limit=x` },
  su('upcoming: signed in', `${C}/upcoming?limit=2`),
  // ---- by status
  su('status: upcoming', `${C}/status/upcoming`),
  su('status: the page is ignored', `${C}/status/upcoming?limit=1&page=3`),
  su('status: completed', `${C}/status/completed`),
  su('status: not a status', `${C}/status/bogus`),
  { name: 'status: signed out', actor: 'anon', method: 'GET', path: `${C}/status/upcoming` },
  // ---- by id
  su('get: one', `${C}/${mid(1)}`),
  su('get: again (cached)', `${C}/${mid(1)}`),
  su('get: with its entries', `${C}/${mid(1)}?include=registeredTeams`),
  su('get: with its entries, in a list', `${C}/${mid(2)}?include=admins,%20registeredTeams`),
  su('get: an unknown include', `${C}/${mid(2)}?include=everything`),
  su('get: a deleted meet', `${C}/${mid(5)}`),
  su('get: no isDeleted', `${C}/${mid(6)}`),
  su('get: no such meet', `${C}/64e00000000000000000e0ff`),
  su('get: not an id', `${C}/nope`),
  su('get: twelve characters', `${C}/abcdefghijkl`),
  co('get: a coach may read it', `${C}/${mid(4)}`),
  // ---- a write elsewhere that moves entries without clearing the competition caches: the reads stay stale
  { name: 'super admin: changes the team coach', actor: 'super', method: 'POST', path: '/api/superadmin/fix/teams/64f0000000000000000000f1/change-coach', userType: 'superadmin', body: { coachId: '64a0000000000000000000c2', reason: 'New season' } },
  su('list: defaults again (cached, the old coach)', C),
  su('get: with its entries again (cached)', `${C}/${mid(1)}?include=registeredTeams`),
  su('list: a new query reads the new coach', `${C}?limit=4`),
];

recordSteps({
  label: 'competitions',
  script: 'competitions.js',
  out: OUT,
  mongoPort: 27152,
  nodePort: 5132,
  db: 'twin_test_competitions_e2e',
  collections: ['competitions', 'admins'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
