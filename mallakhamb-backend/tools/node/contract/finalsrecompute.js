#!/usr/bin/env node
'use strict';
/**
 * Finals recompute oracle (Stage 4 wave 4d, qualification Q2): Node's real server in production (contract/login.js's
 * settings) recomputing the finals from published Competition I scores (qualification.service.js
 * onCompetitionOneChange / recomputeAll, on the admin's and the Super Admin's recompute routes), and a Competition I
 * category lock recomputing them through scoring's hook (scoring.service.js _afterScoreChange):
 * contract/finalsrecompute.json.
 *
 * The admin's meet runs Competition II as one All ages final per gender; the second meet keeps one Competition II final
 * per age group (perAgeGroupFinals). The dumps show every final stored, kept, frozen, marked stale or deleted, and each
 * entry's Competition II / III apparatus written from the finalized finals.
 *
 *   node contract/finalsrecompute.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'finalsrecompute.json');
const COMP = '64c000000000000000000009'; // the admin's meet
const COMP_P = '64c00000000000000000000a'; // per age group Competition II finals
const COMP_L = '64c00000000000000000000b'; // legacy finals: left alone
const GONE = '64c0000000000000000000ee';
const C1 = '64a0000000000000000000c1';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000d${String(n).padStart(3, '0')}`;
const qid = (n) => `64d00000000000000000aa${String(n).padStart(2, '0')}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY) });
  // team 9's document is gone
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(3, 'Lions'), team(4, 'Bears'), team(5, 'Wolves'), team(6, 'Foxes'), team(7, 'Owls'), team(8, 'Draft')];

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
      ageGroups: [{ gender: 'Male', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'Under10' }, { gender: 'Female', ageGroup: 'Under10' }, { gender: 'Male', ageGroup: 'Under14' }],
      registeredTeams: [reg(1, [
        entry(40, 'Male', 'Under12', c1(POLE, ROPE)), entry(41, 'Male', 'Under12', c1(POLE, ROPE)), entry(42, 'Male', 'Under12', c1(POLE, ROPE)),
        entry(43, 'Male', 'Under14', c1(POLE)), entry(44, 'Male', 'Under14', c1(POLE)), entry(45, 'Male', 'Under14', c1(POLE)),
        entry(46, 'Female', 'Under12', c1(POLE)), // a qualifier of the finalized Female Under10 final: gets Competition II
      ])],
    }),
    meet(COMP_L, 'Legacy Meet', { legacyFinals: true, competitionTypes: ['competition_1', 'competition_3'], ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }], registeredTeams: [] }),
  ];

  let rowN = 0;
  const rid = () => L.oid(`64d00000000000000001${String(++rowN).padStart(4, '0')}`);
  const row = (p, apparatus, finalScore, extra = {}) => ({
    _id: rid(), playerId: L.oid(pid(p)), playerName: `P${p}`, apparatus, finalScore, isFinalized: true, ...extra,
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
    // the legacy meet's final: untouched
    q(8, COMP_L, 'competition_3', 'Male', 'Under14', POLE, { status: 'waiting' }),
  ];
  return s;
}

const UA = { 'User-Agent': 'twinrun-finals/1', 'X-Forwarded-For': '203.0.113.7' };
const post = (name, actor, userType, p, body) => ({ name, actor, method: 'POST', path: p, userType, sendHeaders: UA, ...(body === undefined ? {} : { body }) });
const A = '/api/admin/finals/recompute';
const S = '/api/superadmin/finals/recompute';

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'admin: locks Under16 (the hook recomputes that age group only)', actor: 'admin', method: 'PUT', path: `/api/admin/scores/lock?competitionId=${COMP}`, userType: 'admin', sendHeaders: UA, body: { ageGroup: 'Under16' } },
  post('admin: recompute the meet', 'admin', 'admin', `${A}?competitionId=${COMP}`),
  post('admin: again, nothing changes', 'admin', 'admin', `${A}?competitionId=${COMP}`),
  post('super admin: no meet', 'super', 'superadmin', S, {}),
  post('super admin: a bad meet', 'super', 'superadmin', `${S}?competitionId=nope`, {}),
  post('super admin: a bad query meet beats a good body one', 'super', 'superadmin', `${S}?competitionId=nope`, { competitionId: COMP_P }),
  post('super admin: per age group finals (the meet in the body)', 'super', 'superadmin', S, { competitionId: COMP_P }),
  post('super admin: a legacy meet is left alone', 'super', 'superadmin', `${S}?competitionId=${COMP_L}`),
  post('super admin: a meet that does not exist', 'super', 'superadmin', `${S}?competitionId=${GONE}`),
  // the category lock recomputes through scoring's hook: Hawks' Rope is published now
  { name: 'admin: locks Under14', actor: 'admin', method: 'PUT', path: `/api/admin/scores/lock?competitionId=${COMP}`, userType: 'admin', sendHeaders: UA, body: { ageGroup: 'Under14' } },
  { name: 'admin: the list after the lock', actor: 'admin', method: 'GET', path: `/api/admin/finals?competitionId=${COMP}`, userType: 'admin' },
  post('coach: refused', 'coach', 'coach', `${A}?competitionId=${COMP}`),
  post('admin: refused on the Super Admin route', 'admin', 'admin', `${S}?competitionId=${COMP}`),
];

recordSteps({
  label: 'finalsrecompute',
  script: 'finalsrecompute.js',
  out: OUT,
  mongoPort: 27208,
  nodePort: 5181,
  db: 'twin_test_finalsrecompute_e2e',
  // an upsert's base document takes the filter's equality fields in an order mongod does not fix
  unorderedFields: { qualifications: ['competition', 'competitionType', 'gender', 'ageGroup', 'apparatus'] },
  collections: ['qualifications', 'competitions', 'scores'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
