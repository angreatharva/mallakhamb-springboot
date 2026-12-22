#!/usr/bin/env node
'use strict';
/**
 * Finals finalize oracle (Stage 4 wave 4d, qualification Q3): Node's real server in production (contract/login.js's
 * settings, email captured to e2e_outbox) finalizing one final and every ready final (qualification.service.js
 * finalize / finalizeAll / _tellCoaches, otp.service.js notifyCoachOfQualifiers) on the admin's and the Super Admin's
 * routes: contract/finalsfinalize.json.
 *
 * The seed is contract/finalsrecompute.js's (an All ages meet, a per-age-group meet with a custom age group, a legacy
 * meet), with a second coach (no first name) and a third (no address). The dumps show each final finalized, each
 * entry's Competition II / III apparatus written, and each coach's email.
 *
 *   node contract/finalsfinalize.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'finalsfinalize.json');
const COMP = '64c000000000000000000009'; // the admin's meet
const COMP_P = '64c00000000000000000000a'; // per age group Competition II finals
const COMP_L = '64c00000000000000000000b'; // legacy finals: left alone
const GONE = '64c0000000000000000000ee';
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2'; // no first name
const C3 = '64a0000000000000000000c3'; // no address
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000d${String(n).padStart(3, '0')}`;
const qid = (n) => `64d00000000000000000aa${String(n).padStart(2, '0')}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name, coach = C1) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY) });
  s.coaches.push(
    { _id: L.oid(C2), firstName: '', lastName: 'Hawk', email: 'hawk@x.io', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) },
    { _id: L.oid(C3), firstName: 'Leo', lastName: 'Lion', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) },
  );
  // team 9's document is gone
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks', C2), team(3, 'Lions', C3), team(4, 'Bears'), team(5, 'Wolves'), team(6, 'Foxes'), team(7, 'Owls'), team(8, 'Draft')];

  const entry = (p, gender, ageGroup, apparatus) => ({ player: L.oid(pid(p)), gender, ageGroup, apparatus });
  const c1 = (...a) => ({ competition_1: a });
  const reg = (n, players, extra = {}) => ({ team: L.oid(tid(n)), coach: L.oid(C1), players, isSubmitted: true, ...extra });
  const meet = (id, name, extra) => ({
    _id: L.oid(id), name, level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), admins: [], customAgeGroups: [], isDeleted: false,
    apparatusConfig: { competition_1: [POLE, ROPE], competition_2: [POLE, ROPE], competition_3: [POLE, ROPE] }, ...at(DAY), ...extra,
  });

  // Male Under14: Pole set (a team over its cap, a withdrawal, a replacement); Rope waits for Hawks and the gone team.
  // Male Under16: Pole has a tie at the last of ten places; nobody is on Rope.
  // Female Under14: both finalized before; Pole's list would now change (stale), Rope has started.
  const u16 = [1, 2, 3, 4, 5, 6, 1, 2, 3, 4, 5]; // eleven athletes, two a team
  const u16For = (t) => u16.map((tt, i) => (tt === t ? entry(30 + i, 'Male', 'Under16', c1(POLE)) : null)).filter(Boolean);
  s.competitions = [...s.competitions,
    meet(COMP, 'Admin Meet', {
      competitionTypes: ['competition_1', 'competition_2', 'competition_3'],
      ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }, { gender: 'Male', ageGroup: 'Under16' }, { gender: 'Female', ageGroup: 'Under14' }],
      registeredTeams: [
        reg(1, [
          entry(1, 'Male', 'Under14', c1(POLE, ROPE)), entry(2, 'Male', 'Under14', c1(POLE)), entry(3, 'Male', 'Under14', { competition_1: [POLE], competition_2: [POLE, ROPE] }),
          entry(4, 'Male', 'Under14', [POLE]), // the old flat shape
          entry(20, 'Female', 'Under14', c1(POLE, ROPE)), entry(21, 'Female', 'Under14', { competition_1: [POLE], competition_3: [ROPE] }),
          { gender: 'Male', ageGroup: 'Under14', apparatus: c1(POLE) }, // no player
          ...u16For(1),
        ]),
        reg(2, [entry(5, 'Male', 'Under14', c1(POLE, ROPE)), entry(6, 'Male', 'Under14', c1(POLE)), entry(22, 'Female', 'Under14', c1(POLE)), ...u16For(2)]),
        reg(9, [entry(7, 'Male', 'Under14', c1(ROPE))]),
        reg(3, u16For(3)), reg(4, u16For(4)), reg(5, u16For(5)), reg(6, u16For(6)),
        // a draft and an inactive registration: never expected to lock, never written
        reg(8, [entry(8, 'Male', 'Under14', c1(POLE, ROPE))], { isSubmitted: false }),
        reg(7, [entry(9, 'Male', 'Under14', c1(ROPE)), entry(10, 'Male', 'Under14', { competition_1: [POLE], competition_2: [POLE] })], { isActive: false }),
      ],
    }),
    meet(COMP_P, 'Per Age Meet', {
      competitionTypes: ['competition_1', 'competition_2'], perAgeGroupFinals: true,
      customAgeGroups: [{ key: 'CustomVeterans35', label: 'Veterans 35+', minAge: 35, maxAge: null }],
      ageGroups: [{ gender: 'Male', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'Under10' }, { gender: 'Female', ageGroup: 'Under10' }, { gender: 'Male', ageGroup: 'Under14' }, { gender: 'Male', ageGroup: 'CustomVeterans35' }],
      registeredTeams: [reg(1, [
        entry(47, 'Male', 'CustomVeterans35', c1(POLE)),
        entry(40, 'Male', 'Under12', c1(POLE, ROPE)), entry(41, 'Male', 'Under12', c1(POLE, ROPE)), entry(42, 'Male', 'Under12', c1(POLE, ROPE)),
        entry(43, 'Male', 'Under14', c1(POLE)), entry(44, 'Male', 'Under14', c1(POLE)), entry(45, 'Male', 'Under14', c1(POLE)),
        entry(46, 'Female', 'Under12', c1(POLE)), // a qualifier of the finalized Female Under10 final: gets Competition II
      ]),
      // Lions' coach has no address: their qualifier is entered, nobody emailed
      reg(3, [entry(48, 'Male', 'CustomVeterans35', c1(POLE))])],
    }),
    meet(COMP_L, 'Legacy Meet', { legacyFinals: true, competitionTypes: ['competition_1', 'competition_3'], ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }], registeredTeams: [] }),
  ];

  let rowN = 0;
  const rid = () => L.oid(`64d00000000000000001${String(++rowN).padStart(4, '0')}`);
  const row = (p, apparatus, finalScore, extra = {}) => ({
    _id: rid(), playerId: L.oid(pid(p)), playerName: p === 5 ? 'O&#x27;Neil' : `P${p}`, apparatus, finalScore, isFinalized: true, ...extra,
  });
  let sheetN = 0;
  const sheet = (comp, gender, ageGroup, type, team, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000b${String(++sheetN).padStart(4, '0')}`), competition: L.oid(comp), gender, ageGroup, competitionType: type,
    teamId: L.oid(tid(team)), playerScores, isLocked: false, lockedApparatus: [], ...at(DAY), ...extra,
  });
  s.scores = [
    // Male Under14, Tigers: locked whole; three on Pole (the third over the cap), an absent one, one not final
    sheet(COMP, 'Male', 'Under14', 'Competition I', 1, [
      row(1, POLE, 9.5), row(2, POLE, 9.25), row(3, POLE, 9.1), row(4, POLE, 0, { isAbsent: true }),
      row(1, ROPE, 8.5), row(11, POLE, 9.9, { isFinalized: false }),
    ], { isLocked: true }),
    // Hawks: Pole published, Rope not
    sheet(COMP, 'Male', 'Under14', 'Competition I', 2, [row(5, POLE, 9.4), row(6, POLE, 8.75), row(5, ROPE, 9)], { lockedApparatus: [POLE] }),
    // Male Under16 Pole: the 10th and 11th the same in every respect
    ...[1, 2, 3, 4, 5, 6].map((t) => sheet(COMP, 'Male', 'Under16', 'Competition I', t,
      u16.map((tt, i) => (tt === t ? row(30 + i, POLE, i >= 9 ? 7 : 9.9 - i * 0.25) : null)).filter(Boolean), { isLocked: true })),
    // Female Under14: Pole published both teams (a new order), Rope published
    sheet(COMP, 'Female', 'Under14', 'Competition I', 1, [row(20, POLE, 8), row(21, POLE, 9), row(20, ROPE, 9.5), row(21, ROPE, 9.2)], { isLocked: true }),
    sheet(COMP, 'Female', 'Under14', 'Competition I', 2, [row(22, POLE, 9.6), row(22, ROPE, 9.9)], { lockedApparatus: [POLE] }),
    // Female Under14 Rope's Competition III has started
    sheet(COMP, 'Female', 'Under14', 'Competition III', 1, [row(21, ROPE, 9)]),
    // Male Under16 Competition III: a Rope row only (Pole has not started)
    sheet(COMP, 'Male', 'Under16', 'Competition III', 1, [row(30, ROPE, 8)]),
    // the per-age meet: Under12 locked, two of three tied for second
    sheet(COMP_P, 'Male', 'Under12', 'Competition I', 1, [
      row(40, POLE, 9.5), row(40, ROPE, 9.5), row(41, POLE, 9), row(41, ROPE, 9), row(42, POLE, 9.25), row(42, ROPE, 8.75),
    ], { isLocked: true }),
    // the per-age meet: Under14, a tie for second nobody has drawn
    sheet(COMP_P, 'Male', 'Under14', 'Competition I', 1, [row(43, POLE, 9.5), row(44, POLE, 9), row(45, POLE, 9)], { isLocked: true }),
    // the per-age meet: the custom age group, locked
    sheet(COMP_P, 'Male', 'CustomVeterans35', 'Competition I', 1, [row(47, POLE, 9)], { isLocked: true }),
    sheet(COMP_P, 'Male', 'CustomVeterans35', 'Competition I', 3, [row(48, POLE, 8.5)], { isLocked: true }),
  ];

  const who = (p, team, rank, score, sourceAgeGroup, extra = {}) => ({ player: L.oid(pid(p)), team: team ? L.oid(tid(team)) : null, playerName: `P${p}`, rank, score, sourceAgeGroup, ...extra });
  const q = (n, comp, competitionType, gender, ageGroup, apparatus, extra = {}) => ({
    _id: L.oid(qid(n)), competition: L.oid(comp), competitionType, gender, ageGroup, apparatus,
    status: 'set', qualifiers: [], tied: [], skipped: [], slices: [], waitingFor: [], withdrawn: [], drawOrders: [],
    computedAt: L.date(L.NOW - DAY), finalizedAt: null, finalizedBy: null, frozenAt: null, staleSince: null, staleNote: '', ...at(DAY), ...extra,
  });
  s.qualifications = [
    // Male Under14 Pole: computed before, P2 withdrew; P6 comes in as a replacement, P1 keeps its replacement mark
    q(1, COMP, 'competition_3', 'Male', 'Under14', POLE, {
      qualifiers: [who(1, 1, 1, 9.5, 'Under14', { replacement: true }), who(5, 2, 2, 9.4, 'Under14')],
      withdrawn: [{ player: L.oid(pid(2)), at: L.date(L.NOW - 3600e3), by: null, reason: 'injured' }],
    }),
    // Female Under14 Pole: finalized with another order: now stale
    q(2, COMP, 'competition_3', 'Female', 'Under14', POLE, {
      finalizedAt: L.date(L.NOW - 3600e3), qualifiers: [who(20, 1, 1, 8, 'Under14'), who(22, 2, 2, 9.6, 'Under14')],
    }),
    // Female Under14 Rope: finalized, then started (a score exists): kept, frozen, another order (stale)
    q(3, COMP, 'competition_3', 'Female', 'Under14', ROPE, {
      finalizedAt: L.date(L.NOW - 3600e3), qualifiers: [who(21, 1, 1, 9.5, 'Under14'), who(20, 1, 2, 9.2, 'Under14')],
      staleSince: L.date(L.NOW - 600e3), staleNote: 'old note',
    }),
    // Male Under16 Rope: started before any list was computed: gets its list now, frozen
    q(4, COMP, 'competition_3', 'Male', 'Under16', ROPE, { status: 'waiting', computedAt: null }),
    // the per-age meet: Under10 has nobody entered (deleted); Female Under10 finalized (kept, waiting);
    // Under12 has a drawn order for its tie
    q(5, COMP_P, 'competition_2', 'Male', 'Under10', null),
    q(6, COMP_P, 'competition_2', 'Female', 'Under10', null, { finalizedAt: L.date(L.NOW - 3600e3), qualifiers: [who(46, 1, 1, 9, 'Under10')] }),
    q(7, COMP_P, 'competition_2', 'Male', 'Under12', null, {
      drawOrders: [{ ageGroup: 'Under12', order: [L.oid(pid(42)), L.oid(pid(41))], by: null, at: L.date(L.NOW - 600e3) }],
    }),
    // the per-age meet: Under14 (computed before; its tie for second waits for a draw)
    q(9, COMP_P, 'competition_2', 'Male', 'Under14', null, { status: 'waiting' }),
    // Male Under14 Rope (computed before; waits on two teams)
    q(10, COMP, 'competition_3', 'Male', 'Under14', ROPE, { status: 'waiting' }),
    // the legacy meet's final: untouched
    q(8, COMP_L, 'competition_3', 'Male', 'Under14', POLE, { status: 'waiting' }),
  ];
  return s;
}

const UA = { 'User-Agent': 'twinrun-finals/1', 'X-Forwarded-For': '203.0.113.7' };
const post = (name, actor, userType, p, body) => ({ name, actor, method: 'POST', path: p, userType, sendHeaders: UA, ...(body === undefined ? {} : { body }) });
const A = '/api/admin/finals';
const S = '/api/superadmin/finals';
const inA = `?competitionId=${COMP}`;
// the finals' ids (the seed's, or the one recompute creates first for Male Under14 Rope: found by the admin's list)
const ad = (name, p, body) => post(`admin: ${name}`, 'admin', 'admin', `${A}${p}${inA}`, body);
const su = (name, p, body) => post(`super admin: ${name}`, 'super', 'superadmin', `${S}${p}`, body);

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  ad('a bad final id', '/nope/finalize'),
  ad('a final that does not exist', `/${qid(99)}/finalize`),
  ad('another meet\'s final', `/${qid(7)}/finalize`),
  ad('a final that has started', `/${qid(3)}/finalize`),
  ad('a final already finalized', `/${qid(2)}/finalize`),
  ad('a started final with no list yet', `/${qid(4)}/finalize`),
  ad('Male Under14 Rope waits on two teams (two blockers)', `/${qid(10)}/finalize`),
  ad('Male Under14 Pole: finalized (entered, coaches emailed)', `/${qid(1)}/finalize`),
  ad('Male Under14 Pole again: already finalized', `/${qid(1)}/finalize`),
  post('coach: refused', 'coach', 'coach', `${A}/${qid(1)}/finalize${inA}`),
  post('coach: refused finalize-all', 'coach', 'coach', `${A}/finalize-all${inA}`),
  ad('finalize every ready final', '/finalize-all'),
  ad('finalize-all again: nothing left ready', '/finalize-all'),
  { name: 'admin: the list after', actor: 'admin', method: 'GET', path: `${A}${inA}`, userType: 'admin' },
  su('no meet and a bad final id', '/nope/finalize', {}),
  su('a bad final id', `/nope/finalize?competitionId=${COMP_P}`, {}),
  su('a bad query meet beats a good body one', `/${qid(7)}/finalize?competitionId=nope`, { competitionId: COMP_P }),
  su('a final of another meet', `/${qid(7)}/finalize?competitionId=${COMP}`, {}),
  su('Under14 waits for a draw', `/${qid(9)}/finalize?competitionId=${COMP_P}`, {}),
  su('Under12 (a drawn tie): finalized (the meet in the body)', `/${qid(7)}/finalize`, { competitionId: COMP_P }),
  su('finalize-all: no meet', '/finalize-all', {}),
  su('finalize-all: the per age meet (the custom age group)', `/finalize-all?competitionId=${COMP_P}`, {}),
  su('finalize-all: a legacy meet is left alone', `/finalize-all?competitionId=${COMP_L}`, {}),
  su('finalize-all: a meet that does not exist', `/finalize-all?competitionId=${GONE}`, {}),
  su('finalize-all: a bad query meet beats a good body one', '/finalize-all?competitionId=nope', { competitionId: COMP_P }),
  post('admin: refused on the Super Admin route', 'admin', 'admin', `${S}/finalize-all${inA}`),
];

if (require.main === module) recordSteps({
  label: 'finalsfinalize',
  script: 'finalsfinalize.js',
  out: OUT,
  mongoPort: 27209,
  nodePort: 5182,
  db: 'twin_test_finalsfinalize_e2e',
  // an upsert's base document takes the filter's equality fields in an order mongod does not fix
  unorderedFields: { qualifications: ['competition', 'competitionType', 'gender', 'ageGroup', 'apparatus'] },
  collections: ['qualifications', 'competitions', 'e2e_outbox', 'emailsendlogs'],
  // the coaches' emails go out side by side: their order is a race
  unorderedDocs: ['e2e_outbox', 'emailsendlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  nodeEnv: { EMAIL_CAPTURE: 'true' },
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});

module.exports = { seed, COMP, COMP_P, COMP_L, C1, tid, pid, qid, POLE, ROPE };
