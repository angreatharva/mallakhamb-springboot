#!/usr/bin/env node
'use strict';
/**
 * Super Admin team tools oracle (Stage 4 wave 4a, team T3a): Node's real server in production (contract/login.js's
 * settings) answering /api/superadmin/fix/teams (search, detail, rename, delete, restore, change coach, remove a
 * co-coach): contract/teamadmin.json.
 *
 * A coach change moves every entry of the team in every meet (deleted ones too), the old coach's open paper-form
 * drafts for those meets, and both coaches' Coach.team; each change is a correction in auditlogs.
 *
 *   node contract/teamadmin.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'teamadmin.json');
const cid = (n) => `64a0000000000000000000c${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const mid = (n) => `64e0000000000000000000e${n}`;
const F = '/api/superadmin/fix/teams';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  const coach = (n, first, extra = {}) => ({
    _id: L.oid(cid(n)), firstName: first, lastName: 'Coach', email: `${first.toLowerCase()}@x.io`, phone: `900000000${n}`,
    password: L.hash(`Coach-Pass-${n}`), isActive: true, team: null, ...base, ...extra,
  });
  s.coaches = [
    { ...s.coaches[0], team: L.oid(tid(1)) },
    coach(2, 'Co'), coach(3, 'Other', { team: L.oid(tid(4)) }), coach(4, 'Dee'), coach(5, 'Off', { isActive: false }),
  ];
  delete s.coaches[3].lastName; // a coach with one name: the card's lastName is ''
  const team = (n, name, coachN, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(cid(coachN)), coCoaches: [], isActive: true, stateUnit: null, sex: null, teamAgeGroup: null, ...base, ...extra });
  s.teams = [
    team(1, 'Tigers', 1, { coCoaches: [L.oid(cid(2))] }),
    team(2, 'Cubs', 1),
    team(3, 'Old', 1, { isActive: false }),
    team(4, 'Hawks', 3, { coCoaches: [L.oid(cid(2))], createdAt: L.date(L.NOW - 3e5) }),
    // a co-coach whose account is gone: shown as 'Unknown coach'
    team(5, 'Lynx', 3, { coCoaches: [L.oid('64a00000000000000000c0ee')] }),
    team(6, 'Tigers', 4, { isActive: false }),
  ];
  const reg = (t, c, extra = {}) => ({ team: L.oid(tid(t)), coach: L.oid(cid(c)), players: [], isSubmitted: false, ...extra });
  const meet = (n, name, startDate, endDate, regs, extra = {}) => ({
    _id: L.oid(mid(n)), name, level: 'district', place: 'Pune', year: 2026, startDate: L.date(Date.parse(startDate)), endDate: L.date(Date.parse(endDate)),
    playerFee: 0, status: 'upcoming', ageGroups: [], customAgeGroups: [], registeredTeams: regs, isDeleted: false, ...base, ...extra,
  });
  const player = (n) => ({ player: L.oid(`64a0000000000000000000d${n}`), gender: 'Male', ageGroup: 'Under14' });
  s.competitions = [
    meet(1, 'Winter Open', '2026-12-01', '2026-12-02', [reg(4, 3, { isActive: false }), reg(1, 1, { isActive: true, players: [{ ...player(1), gender: 'Female', ageGroup: 'Under12', apparatus: ['pole'] }, player(2)], isSubmitted: true, paymentStatus: 'completed' })]),
    meet(2, 'Spring Cup', '2027-03-01', '2027-03-02', [reg(1, 1, { isActive: true })]),
    meet(3, 'Gone Meet', '2027-04-01', '2027-04-02', [reg(1, 1)], { isDeleted: true }),
  ];
  const draft = (n, coachN, meetN, status) => ({ _id: L.oid(`64b0000000000000000000b${n}`), coach: L.oid(cid(coachN)), competition: L.oid(mid(meetN)), status, ...base });
  s.walkinregistrations = [draft(1, 1, 1, 'draft'), draft(2, 1, 2, 'submitted'), draft(3, 1, 1, 'approved'), draft(4, 1, 3, 'draft'), draft(5, 3, 1, 'draft')];
  // rosters: Pia by her old team, Pat by a level team, Raj on two teams
  s.players = [
    { ...s.players[0], team: L.oid(tid(1)), ageGroup: 'Under14', dateOfBirth: L.date(Date.parse('2014-02-03')) },
    { ...s.players[1], levelTeams: [{ level: 'district', team: L.oid(tid(1)), setAt: L.date(L.NOW - 5e5), via: 'coach' }] },
    { _id: L.oid('64a0000000000000000000d3'), firstName: 'Raj', lastName: 'Two', loginId: 'raj.two.030310', emailType: 'self', email: 'raj@kid.io', password: L.hash('Player-Pass-3'), gender: 'Male', isActive: true,
      team: L.oid(tid(4)), levelTeams: [{ level: 'state', team: L.oid(tid(1)), setAt: L.date(L.NOW - 5e5), via: 'coach' }], ...base },
  ];
  s.transactions = [
    { _id: L.oid('64c00000000000000000000a'), team: L.oid(tid(1)), competition: L.oid(mid(1)), amount: 500, paymentStatus: 'completed', ...base },
    { _id: L.oid('64c00000000000000000000b'), team: L.oid(tid(4)), competition: L.oid(mid(1)), amount: 500, paymentStatus: 'pending', ...base },
  ];
  s.scores = [{ _id: L.oid('64d00000000000000000000a'), teamId: L.oid(tid(1)), competition: L.oid(mid(1)), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1', playerScores: [], ...base }];
  return s;
}

const st = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const R = 'A correction';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- search
  st('search: everything, by name', 'GET', F),
  st('search: a team name', 'GET', `${F}?q=%20tig%20`),
  st('search: a coach name', 'GET', `${F}?q=other`),
  st('search: a coach email', 'GET', `${F}?q=dee@x`),
  st('search: regex characters are literal', 'GET', `${F}?q=t.g`),
  st('search: deleted left out', 'GET', `${F}?q=tig&includeDeleted=false`),
  { name: 'coach: the Super Admin tools refused', actor: 'coach', method: 'GET', path: F, userType: 'coach' },
  // ---- detail
  st('detail: not an id', 'GET', `${F}/nope`),
  st('detail: no such team', 'GET', `${F}/64f00000000000000000f0ff`),
  st('detail: a team with coaches and meets', 'GET', `${F}/${tid(1)}`),
  st('detail: a deleted team', 'GET', `${F}/${tid(3)}`),
  st('detail: a co-coach with no account', 'GET', `${F}/${tid(5)}`),
  // ---- super-admin.routes.js /teams (super-admin.service.js getAllTeams, admin.service.js getTeamDetails)
  st('teams: all, newest first', 'GET', '/api/superadmin/teams'),
  st('teams: one meet', 'GET', `/api/superadmin/teams?competition=${mid(1)}`),
  st('teams: one meet, women', 'GET', `/api/superadmin/teams?competition=${mid(1)}&gender=Female`),
  st('teams: one meet, a group nobody is in', 'GET', `/api/superadmin/teams?competition=${mid(1)}&ageGroup=Under18`),
  st('teams: no such meet', 'GET', '/api/superadmin/teams?competition=64e00000000000000000e0ff'),
  st('teams: a meet id that is not one', 'GET', '/api/superadmin/teams?competition=nope'),
  st('teams: a gender without a meet is ignored', 'GET', '/api/superadmin/teams?gender=Female'),
  st('team details', 'GET', `/api/superadmin/teams/${tid(1)}`),
  st('team details: in one meet', 'GET', `/api/superadmin/teams/${tid(1)}?competition=${mid(1)}`),
  st('team details: a meet with no players for it', 'GET', `/api/superadmin/teams/${tid(1)}?competition=${mid(2)}`),
  st('team details: a meet it is not in (roster emptied, payment pending)', 'GET', `/api/superadmin/teams/${tid(4)}?competition=${mid(2)}`),
  st('team details: men only', 'GET', `/api/superadmin/teams/${tid(1)}?gender=Male`),
  st('team details: a deleted team', 'GET', `/api/superadmin/teams/${tid(3)}`),
  st('team details: no such team', 'GET', '/api/superadmin/teams/64f00000000000000000f0ff'),
  st('team details: not an id', 'GET', '/api/superadmin/teams/nope'),
  { name: 'coach: the super admin list refused', actor: 'coach', method: 'GET', path: '/api/superadmin/teams', userType: 'coach' },
  // ---- rename
  st('rename: no reason', 'PUT', `${F}/${tid(2)}`, { name: 'Cubs Two' }),
  st('rename: too short', 'PUT', `${F}/${tid(2)}`, { name: ' C ', reason: R }),
  st('rename: the same name', 'PUT', `${F}/${tid(2)}`, { name: ' Cubs ', reason: R }),
  st('rename: a name the coach has', 'PUT', `${F}/${tid(2)}`, { name: 'Tigers', reason: R }),
  st('rename: a deleted team', 'PUT', `${F}/${tid(3)}`, { name: 'Older', reason: R }),
  st('rename', 'PUT', `${F}/${tid(2)}`, { name: '  Cubs Two ', reason: '  Spelling  ' }),
  // ---- delete and restore
  st('delete: no reason', 'POST', `${F}/${tid(2)}/delete`, {}),
  st('delete', 'POST', `${F}/${tid(2)}/delete`, { reason: R, deleted: false }),
  st('delete: again', 'POST', `${F}/${tid(2)}/delete`, { reason: R }),
  st('restore', 'POST', `${F}/${tid(2)}/restore`, { reason: R }),
  st('restore: again', 'POST', `${F}/${tid(2)}/restore`, { reason: R }),
  // ---- change coach
  st('change coach: no reason', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: cid(4) }),
  st('change coach: what of the old coach', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: cid(4), oldCoach: 'keep', reason: R }),
  st('change coach: not a coach id', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: 'x', reason: R }),
  st('change coach: no such coach', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: '64a00000000000000000c0ff', reason: R }),
  st('change coach: the same coach', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: cid(1), reason: R }),
  st('change coach: a deactivated coach', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: cid(5), reason: R }),
  st('change coach: the new coach has the name', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: cid(4), reason: R }),
  st('change coach: a deleted team', 'POST', `${F}/${tid(3)}/change-coach`, { coachId: cid(4), reason: R }),
  st('change coach: kept as co-coach', 'POST', `${F}/${tid(4)}/change-coach`, { coachId: cid(1), reason: 'New season' }),
  st('change coach: the old coach removed', 'POST', `${F}/${tid(1)}/change-coach`, { coachId: cid(2), oldCoach: 'remove', reason: R }),
  // ---- co-coaches
  st('co-coach: not an id', 'POST', `${F}/${tid(4)}/co-coaches/nope/remove`, { reason: R }),
  st('co-coach: no reason', 'POST', `${F}/${tid(4)}/co-coaches/${cid(3)}/remove`, {}),
  st('co-coach: not one of them', 'POST', `${F}/${tid(4)}/co-coaches/${cid(4)}/remove`, { reason: R }),
  st('co-coach: removed', 'POST', `${F}/${tid(4)}/co-coaches/${cid(3)}/remove`, { reason: R }),
  st('detail: after it all', 'GET', `${F}/${tid(4)}`),
  st('teams: delete', 'DELETE', `/api/superadmin/teams/${tid(5)}`),
  st('teams: delete, no such team', 'DELETE', '/api/superadmin/teams/64f00000000000000000f0ff'),
  st('teams: delete, not an id', 'DELETE', '/api/superadmin/teams/nope'),
];

recordSteps({
  label: 'teamadmin',
  script: 'teamadmin.js',
  out: OUT,
  mongoPort: 27150,
  nodePort: 5131,
  db: 'twin_test_teamadmin_e2e',
  collections: ['teams', 'coaches', 'players', 'competitions', 'walkinregistrations', 'transactions', 'scores', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
