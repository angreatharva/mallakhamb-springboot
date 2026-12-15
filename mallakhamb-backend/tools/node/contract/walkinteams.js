#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, a coach's entry and the forms (Stage 4, walkin W2): Node's real server in production (contract/login.js's
 * settings) answering an Admin or Super Admin at /api/desk: the team's status at a meet, unlocking a submitted team,
 * the unfinished forms at a meet and discarding one: contract/walkinteams.json.
 *
 *   node contract/walkinteams.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinteams.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const COMP_E = '64c0000000000000000000ce';
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C3 = '64a0000000000000000000c3';
const C9 = '64a0000000000000000000c9';
const T1 = '64f0000000000000000000f1';
const T2 = '64f0000000000000000000f2';
const T3 = '64f0000000000000000000f3';
const D = (n) => `64a0000000000000000000d${n}`;
const W = (n) => `64b10000000000000000000${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0].competitions.push(L.oid(COMP_C));
  s.coaches.push(
    { _id: L.oid(C2), firstName: 'Dee', lastName: 'Desk', email: 'dee@x.test', password: L.hash('Coach-Pass-2'), isActive: true, ...base },
    { _id: L.oid(C3), firstName: 'Cyra', email: 'cyra@x.test', password: L.hash('Coach-Pass-3'), isActive: true, ...base },
  );
  s.players.push(
    { _id: L.oid(D(3)), firstName: 'D&#x27;Arcy', lastName: 'Three', loginId: 'darcy.three.030310', gender: 'Male', isActive: true, levelTeams: [], ...base },
    { _id: L.oid(D(4)), firstName: 'Solo', loginId: 'solo.040410', gender: 'Female', isActive: true, levelTeams: [], ...base },
  );
  s.teams = [
    { _id: L.oid(T1), name: 'Tigers', coach: L.oid(C1), isActive: true, ...base },
    { _id: L.oid(T2), name: 'Lions', coach: L.oid(C2), isActive: true, ...base },
    { _id: L.oid(T3), name: 'Hawks', coach: L.oid(C3), isActive: true, ...base },
  ];
  const meet = (id) => s.competitions.find((c) => c._id.$oid === id);
  Object.assign(meet(COMP_A), {
    isDeleted: false, feeDueDate: L.date(L.NOW - 2 * DAY), playerFee: 500,
    registeredTeams: [
      { team: L.oid(T2), coach: L.oid(C2), isSubmitted: true, paymentStatus: 'pending', players: [{ player: L.oid(D(2)), gender: 'Male', ageGroup: 'Under14' }] },
    ],
  });
  meet(COMP_B).registeredTeams = [{ team: L.oid(T1), coach: L.oid(C1), isSubmitted: false, players: [] }];
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), playerFee: 300, lateFee: 50, isDeleted: false, ...base,
      registeredTeams: [
        {
          team: L.oid(T1), coach: L.oid(C1), isSubmitted: true, paymentStatus: 'completed', paymentAmount: 900, paymentId: 'pay_1', submittedAt: L.date(L.NOW - 2 * DAY),
          players: [
            { player: L.oid(D(1)), gender: 'Female', ageGroup: 'Under12' },
            { player: L.oid(D(3)), gender: 'Male', ageGroup: 'Under14', apparatus: ['pole'] },
            { player: L.oid('64a0000000000000000000df'), gender: 'Male', ageGroup: 'Under14' },
            { gender: 'Male', ageGroup: 'Under10' },
          ],
          paidEntries: [],
        },
        {
          team: L.oid(T3), coach: L.oid(C3), isSubmitted: false, paymentStatus: 'completed', paymentAmount: 300,
          players: [{ player: L.oid(D(4)), gender: 'Female', ageGroup: 'Under16' }, { player: L.oid(D(2)), gender: 'Male', ageGroup: 'Under14' }, { player: L.oid(D(1)) }],
          paidEntries: [{ player: L.oid(D(4)), gender: 'Female', ageGroup: 'Under16', amount: 300, paidAt: L.date(L.NOW - 5 * DAY) }],
        },
      ],
    },
    { _id: L.oid(COMP_C), name: 'Last Week', level: 'state', place: 'Pune', startDate: L.date(L.NOW - 8 * DAY), endDate: L.date(L.NOW - 7 * DAY), isDeleted: false, ...base,
      registeredTeams: [{ team: L.oid(T1), coach: L.oid(C1), isSubmitted: true, paymentStatus: 'completed', players: [] }] },
    { _id: L.oid(COMP_E), name: 'Next Year', level: 'national', place: 'Delhi', startDate: L.date(L.NOW + 60 * DAY), endDate: L.date(L.NOW + 61 * DAY), registrationOpenDate: L.date(L.NOW + 20 * DAY), isDeleted: false, ...base,
      registeredTeams: [{ team: L.oid(T1), coach: L.oid(C1), isSubmitted: true, players: [] }] },
  );
  const at = (h) => L.date(L.NOW - DAY + h * 36e5);
  const draft = (n, competition, coach, team, status, rows, h) => ({
    _id: L.oid(W(n)), competition: L.oid(competition), coach: L.oid(coach), team: L.oid(team), createdBy: L.oid('64a0000000000000000000a1'),
    status, guardianConsent: false, rows, scans: [], imports: [], submitLockedAt: null, createdAt: at(0), updatedAt: at(h), __v: 0,
  });
  const row = (n, extra = {}) => ({ _id: L.oid(`64b20000000000000000000${n}`), source: 'manual', firstName: 'ASHA', lastName: 'RAO', dateOfBirth: '2014-02-03', dobRaw: '', gender: 'Female', writtenAgeGroup: null, ageGroup: 'Under12', apparatus: ['pole'], confirmDuplicate: false, matchChoice: null, matchPlayer: null, player: null, loginId: null, entered: false, ...extra });
  s.walkinregistrations = [
    draft(1, COMP, C1, T1, 'submitted', [row(1, { player: L.oid(D(1)), loginId: 'pia.one.010110', entered: true })], 1),
    draft(2, COMP, C3, T3, 'draft', [row(2), row(3, { firstName: 'RAVI' })], 5),
    draft(3, COMP, C2, T2, 'draft', [row(4, { player: L.oid(D(2)) })], 3),
    draft(4, COMP, C2, T2, 'cancelled', [], 9),
    draft(5, COMP_C, C1, T1, 'draft', [], 2),
    draft(6, COMP_B, C1, T1, 'draft', [], 2),
    draft(7, COMP, C9, '64f0000000000000000000f9', 'draft', [], 4),
    draft(8, COMP_A, C2, T2, 'submitted', [], 6),
    draft(9, COMP, C3, T3, 'paid', [], 7),
    // the coach paid from their dashboard: listing the meet finishes this form
    { ...draft(1, COMP_E, C1, T1, 'submitted', [], 8), _id: L.oid('64b10000000000000000000a') },
    // waiting for payment, so it stays
    { ...draft(1, COMP, C3, T3, 'submitted', [row(5)], 8), _id: L.oid('64b10000000000000000000b') },
  ];
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}) });
const ad = step('ada', 'admin');
const su = step('sam', 'superadmin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const status = (comp, coach) => `/api/desk/teams/status?competitionId=${comp}&coachId=${coach}`;
const unlock = (competitionId, coachId, reason = 'Two more players came') => ({ competitionId, coachId, reason });
const drafts = (comp) => `/api/desk/drafts?competitionId=${comp}`;
const draft = (n) => `/api/desk/drafts/${W(n)}`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  // ---- the team's status
  ad('status: no ids', 'GET', '/api/desk/teams/status'),
  ad('status: not my meet', 'GET', status(COMP_B, C1)),
  su('status: no such meet', 'GET', status('64c0000000000000000000ff', C1)),
  su('status: a deleted meet', 'GET', status('64c0000000000000000000cd', C1)),
  ad('status: submitted and paid, the squad by name', 'GET', status(COMP, C1)),
  ad('status: reopened (paid players kept)', 'GET', status(COMP, C3)),
  ad('status: not entered', 'GET', status(COMP, C2)),
  ad('status: an ended meet may still be read', 'GET', status(COMP_C, C1)),
  su('status: late window', 'GET', status(COMP_A, C2)),
  // ---- unlocking
  ad('unlock: nothing given', 'POST', '/api/desk/teams/unlock', {}),
  ad('unlock: reason too short', 'POST', '/api/desk/teams/unlock', unlock(COMP, C1, ' ok ')),
  ad('unlock: not my meet', 'POST', '/api/desk/teams/unlock', unlock(COMP_B, C1)),
  ad('unlock: not entered', 'POST', '/api/desk/teams/unlock', unlock(COMP, C2)),
  ad('unlock: already open', 'POST', '/api/desk/teams/unlock', unlock(COMP, C3)),
  ad('unlock: an ended meet is locked', 'POST', '/api/desk/teams/unlock', unlock(COMP_C, C1)),
  su('unlock: the Super Admin passes the lock, but the window is shut', 'POST', '/api/desk/teams/unlock', unlock(COMP_C, C1)),
  su('unlock: not open yet', 'POST', '/api/desk/teams/unlock', unlock(COMP_E, C1)),
  ad('unlock: a paid team (its squad stamped as paid; its submitted form finished)', 'POST', '/api/desk/teams/unlock', unlock(COMP, C1, '  Two more players came at the desk  ')),
  ad('unlock: again, now open', 'POST', '/api/desk/teams/unlock', unlock(COMP, C1)),
  su('unlock: an unpaid team, nothing stamped', 'POST', '/api/desk/teams/unlock', unlock(COMP_A, C2)),
  // ---- the forms at a meet
  ad('drafts: no meet', 'GET', '/api/desk/drafts'),
  ad('drafts: not my meet', 'GET', drafts(COMP_B)),
  ad('drafts: newest first, with coach and team', 'GET', drafts(COMP)),
  su('drafts: another meet', 'GET', drafts(COMP_A)),
  su('drafts: a paid team\'s submitted form is finished', 'GET', drafts(COMP_E)),
  // ---- discarding a form
  ad('cancel: not an id', 'DELETE', '/api/desk/drafts/nope'),
  ad('cancel: no such form', 'DELETE', draft(0)),
  ad('cancel: not my meet', 'DELETE', draft(6)),
  ad('cancel: an ended meet is locked', 'DELETE', draft(5)),
  ad('cancel: already cancelled', 'DELETE', draft(4)),
  ad('cancel: already paid', 'DELETE', draft(9)),
  ad('cancel: a player was registered from it', 'DELETE', draft(3)),
  ad('cancel: discarded', 'DELETE', draft(2)),
  su('cancel: the Super Admin on an ended meet', 'DELETE', draft(5)),
  ad('drafts: after', 'GET', drafts(COMP)),
];

recordSteps({
  label: 'walkinteams',
  script: 'walkinteams.js',
  out: OUT,
  mongoPort: 27179,
  nodePort: 5151,
  db: 'twin_test_walkinteams_e2e',
  collections: ['competitions', 'walkinregistrations', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
