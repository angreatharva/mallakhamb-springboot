#!/usr/bin/env node
'use strict';
/**
 * Admin roster oracle (Stage 4 wave 4b, registration R3a): Node's real server in production (contract/login.js's
 * settings) answering the admin's GET /api/admin/teams, /teams/:teamId, PUT /teams/:teamId/approve and /reject, and
 * GET /api/admin/players, /players/:playerId, PUT /players/:playerId/status and /team: contract/adminroster.json.
 *
 * The two lists read the meet's entries (teams paged by the team's createdAt, athletes by age group then id); the six
 * by-id routes are the Super Admin's (the SPA calls none of them) and write through updateById, whose strict $set keeps
 * only the paths the schema has.
 *
 *   node contract/adminroster.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'adminroster.json');
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.coaches.push({ _id: L.oid(C2), firstName: 'Dee', lastName: '', email: 'dee@x.io', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) });
  const team = (n, name, coach, ms, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(ms), ...extra });
  s.teams = [
    team(1, 'Tigers', C1, 3 * DAY, { description: 'Pune club' }),
    team(2, 'Hawks', C2, 2 * DAY),
    team(3, 'Lions', C1, DAY),
    team(4, 'Withdrawn', C2, DAY / 2),
    team(5, 'Gone', C2, DAY / 4, { isDeleted: true }),
  ];
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const place = (p, ageGroup, gender, extra = {}) => ({ _id: sid(), player: L.oid(p), ageGroup, gender, ...extra });
  const entry = (t, coach, players, extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(coach), players, isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  s.competitions = [{
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'upcoming',
    startDate: L.date(L.NOW + 5 * DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1'], admins: [], ageGroups: [], customAgeGroups: [],
    playerFee: 500, isDeleted: false, ...at(DAY),
    registeredTeams: [
      entry(1, C1, [
        place(pid(1), 'Under12', 'Female', { apparatus: { competition_1: ['Pole Mallakhamb'] } }),
        place(pid(2), 'Under14', 'Male'),
        place('64a00000000000000000ee01', 'Under10', 'Male'), // the athlete's account was removed
      ], { isSubmitted: true, paymentStatus: 'completed' }),
      entry(2, C2, [place(pid(3), 'Under14', 'Male'), place(pid(4), 'Under12', 'Female')]),
      entry(3, C1, []),
      entry(4, C2, [place(pid(5), 'Under14', 'Male')], { isActive: false }),
    ],
  }, {
    _id: L.oid(mid(2)), name: 'Other Meet', level: 'state', place: 'Pune', year: 2026, status: 'upcoming',
    startDate: L.date(L.NOW + 5 * DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1'], admins: [], ageGroups: [], customAgeGroups: [],
    registeredTeams: [], playerFee: 500, isDeleted: false, ...at(DAY),
  }];
  const kid = (n, first, gender, dob, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', loginId: `${first.toLowerCase()}.kid.010110`, emailType: 'none', gender,
    dateOfBirth: L.date(Date.parse(dob)), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY * (10 - n)), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Pia', 'Female', '2015-02-03', { team: L.oid(tid(1)), email: 'pia@x.io', emailType: 'self', stateUnit: 'Pune', registrationNumber: 'R-1', resetPasswordToken: 'tok' }),
    kid(2, 'Pat', 'Male', '2013-05-06', { team: L.oid(tid(1)) }),
    kid(3, 'Raj', 'Male', '2013-05-06', { team: L.oid(tid(2)), isActive: false }),
    kid(4, 'Ria', 'Female', '2015-05-06', { team: L.oid(tid(2)) }),
    kid(5, 'Om', 'Male', '2013-05-06', { team: L.oid(tid(4)) }),
    kid(6, 'Ned', '', '2013-05-06'), // no gender, no team: the one an assign can take
  ];
  s.scores = [
    { _id: L.oid('64d0000000000000000000a1'), competition: L.oid(COMP), gender: 'Female', ageGroup: 'Under12', competitionType: 'Competition I', playerScores: [{ playerId: L.oid(pid(1)), playerName: 'Pia Kid', finalScore: 9.1 }], isLocked: false, ...at(DAY) },
    { _id: L.oid('64d0000000000000000000a2'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'Competition I', playerScores: [{ playerId: L.oid(pid(2)), playerName: 'Pat Kid', finalScore: 8 }], isLocked: false, ...at(DAY) },
  ];
  s.transactions = [
    { _id: L.oid('64d0000000000000000000b1'), team: L.oid(tid(1)), coach: L.oid(C1), competition: L.oid(COMP), amount: 1000, paymentStatus: 'completed', ...at(DAY) },
  ];
  return s;
}

const ad = (name, method, p, body) => ({ name, actor: 'admin', method, path: p, userType: 'admin', ...(body !== undefined ? { body } : {}) });
const sa = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const A = '/api/admin';
const q = (rest = '') => `?competitionId=${COMP}${rest}`;

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  // a super admin's socket in the room Node sends team approvals to (Stage 5): a team has no competition path
  ...watcher('super', 'watch', [], ['undefined']),
  // ---- the team list
  ad('teams: the meet\'s active entries, newest team first', 'GET', `${A}/teams${q()}`),
  ad('teams: a page of one', 'GET', `${A}/teams${q('&page=2&limit=1')}`),
  ad('teams: the last page of one (the oldest)', 'GET', `${A}/teams${q('&page=3&limit=1')}`),
  ad('teams: past the last page', 'GET', `${A}/teams${q('&page=9')}`),
  ad('teams: by a player category', 'GET', `${A}/teams${q('&gender=Female&ageGroup=Under12')}`),
  ad('teams: no entry in the category', 'GET', `${A}/teams${q('&gender=Female&ageGroup=Under18')}`),
  ad('teams: by name, literally', 'GET', `${A}/teams${q('&teamName=TIG')}`),
  ad('teams: a regex character is a character', 'GET', `${A}/teams${q('&teamName=t.gers')}`),
  ad('teams: by status (a path Team has not)', 'GET', `${A}/teams${q('&status=approved')}`),
  ad('teams: by coach name (a path Team has not)', 'GET', `${A}/teams${q('&coachName=Cy')}`),
  ad('teams: bad paging and filters', 'GET', `${A}/teams${q('&page=0&limit=500&gender=X&ageGroup=Old&status=done&teamName=')}`),
  // ---- one team
  ad('team: in the admin\'s meet', 'GET', `${A}/teams/${tid(1)}${q()}`),
  ad('team: a category inside it', 'GET', `${A}/teams/${tid(1)}${q('&gender=Male')}`),
  ad('team: not entered in the meet', 'GET', `${A}/teams/${tid(3)}${q()}`),
  ad('team: no such team', 'GET', `${A}/teams/${tid(9)}${q()}`),
  ad('team: a bad id', 'GET', `${A}/teams/nope${q()}`),
  ad('team: a meet the admin may not act on', 'GET', `${A}/teams/${tid(1)}${q(`&competition=${mid(2)}`)}`),
  // ---- the athlete list
  ad('players: every entered athlete, by group then id', 'GET', `${A}/players${q()}`),
  ad('players: a page', 'GET', `${A}/players${q('&page=2&limit=2')}`),
  ad('players: one team', 'GET', `${A}/players${q(`&teamId=${tid(2)}`)}`),
  ad('players: a category', 'GET', `${A}/players${q('&ageGroup=Under14&gender=Male')}`),
  ad('players: active accounts', 'GET', `${A}/players${q('&status=active')}`),
  ad('players: inactive accounts', 'GET', `${A}/players${q('&status=inactive')}`),
  ad('players: bad filters', 'GET', `${A}/players${q('&teamId=nope&status=disqualified&limit=0')}`),
  // ---- the Super Admin's by-id routes
  ad('player detail: an admin is refused', 'GET', `${A}/players/${pid(1)}`),
  sa('player detail', 'GET', `${A}/players/${pid(1)}`),
  sa('player detail: no such player', 'GET', `${A}/players/${pid(9)}`),
  sa('player detail: a bad id', 'GET', `${A}/players/nope`),
  sa('status: none given', 'PUT', `${A}/players/${pid(2)}/status`, {}),
  sa('status: not a status', 'PUT', `${A}/players/${pid(2)}/status`, { status: 'gone' }),
  sa('status: no such player', 'PUT', `${A}/players/${pid(9)}/status`, { status: 'inactive' }),
  sa('status: set (a path Player has not)', 'PUT', `${A}/players/${pid(2)}/status`, { status: ' disqualified ' }),
  sa('assign: no team id', 'PUT', `${A}/players/${pid(6)}/team`, {}),
  sa('assign: a bad team id', 'PUT', `${A}/players/${pid(6)}/team`, { teamId: 'nope' }),
  sa('assign: no such player', 'PUT', `${A}/players/${pid(9)}/team`, { teamId: tid(3) }),
  sa('assign: no such team', 'PUT', `${A}/players/${pid(6)}/team`, { teamId: tid(9) }),
  sa('assign: a gendered player never matches a team', 'PUT', `${A}/players/${pid(2)}/team`, { teamId: tid(3) }),
  sa('assign: a player with no gender and no team', 'PUT', `${A}/players/${pid(6)}/team`, { teamId: tid(3) }),
  sa('approve: a bad id', 'PUT', `${A}/teams/nope/approve`, {}),
  sa('approve: no such team', 'PUT', `${A}/teams/${tid(9)}/approve`, {}),
  sa('approve: a deleted team', 'PUT', `${A}/teams/${tid(5)}/approve`, {}),
  sa('approve: notes too long', 'PUT', `${A}/teams/${tid(2)}/approve`, { notes: 'x'.repeat(501) }),
  sa('approve', 'PUT', `${A}/teams/${tid(2)}/approve`, { notes: 'fine <b>' }),
  sa('approve: again (status is not stored, so never "already")', 'PUT', `${A}/teams/${tid(2)}/approve`, {}),
  sa('reject: no reason', 'PUT', `${A}/teams/${tid(2)}/reject`, {}),
  sa('reject: too short', 'PUT', `${A}/teams/${tid(2)}/reject`, { reason: 'short' }),
  sa('reject: no such team', 'PUT', `${A}/teams/${tid(9)}/reject`, { reason: 'long enough reason' }),
  sa('reject', 'PUT', `${A}/teams/${tid(2)}/reject`, { reason: ' Missing <forms> here ' }),
  ad('reject: an admin is refused', 'PUT', `${A}/teams/${tid(2)}/reject`, { reason: 'long enough reason' }),
];

recordSteps({
  label: 'adminroster',
  script: 'adminroster.js',
  out: OUT,
  mongoPort: 27170,
  nodePort: 5142,
  db: 'twin_test_adminroster_e2e',
  collections: ['players', 'teams', 'competitions'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
