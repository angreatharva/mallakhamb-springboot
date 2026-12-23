#!/usr/bin/env node
'use strict';
/**
 * Finals actions oracle (Stage 4 wave 4d, qualification Q4): Node's real server in production (contract/login.js's
 * settings, email captured to e2e_outbox) withdrawing and reinstating a qualifier, recording a Competition II draw and
 * reopening a final (qualification.service.js withdraw / _recomputeKeepingFinalized / reinstate / recordAllRoundDraw /
 * reopen) on the admin's and the Super Admin's routes: contract/finalsactions.json.
 *
 * The seed is contract/finalsfinalize.js's, with: Female Under14 Rope frozen; Male Under16 Rope finalized and started
 * but not frozen; a finalized Male Under16 Pole whose withdrawn athlete, once reinstated, ties the last place; the
 * per-age meet's Male Under14 waiting for a draw of its two tied athletes (an older order of theirs and another age
 * group's order on file).
 *
 *   node contract/finalsactions.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const F = require('./finalsfinalize');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'finalsactions.json');
const { COMP, COMP_P, tid, pid, qid, POLE, ROPE } = F;
const DAY = 864e5;

function seed() {
  const s = F.seed();
  const who = (p, team, rank, score, sourceAgeGroup) => ({ player: L.oid(pid(p)), team: L.oid(tid(team)), playerName: `P${p}`, rank, score, sourceAgeGroup });
  const at = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  const byId = (n) => s.qualifications.find((d) => d._id.$oid === qid(n));
  Object.assign(byId(3), { frozenAt: L.date(L.NOW - 600e3) });
  // the legacy meet's final (never recomputed): finalized and frozen, no score saved
  Object.assign(byId(8), { finalizedAt: L.date(L.NOW - 3600e3), frozenAt: L.date(L.NOW - 600e3) });
  Object.assign(byId(4), {
    status: 'set', computedAt: L.date(L.NOW - DAY), finalizedAt: L.date(L.NOW - 3600e3), qualifiers: [who(30, 1, 1, 9.9, 'Under16')],
  });
  Object.assign(byId(9), {
    status: 'waiting_draw', computedAt: L.date(L.NOW - DAY),
    qualifiers: [who(43, 1, 1, 9.5, 'Under14')], tied: [who(44, 1, 2, 9, 'Under14'), who(45, 1, 2, 9, 'Under14')],
    drawOrders: [
      { ageGroup: 'Under12', order: [L.oid(pid(41)), L.oid(pid(42))], by: null, at: L.date(L.NOW - 600e3) },
      { ageGroup: 'Under14', order: [L.oid(pid(44)), L.oid(pid(45))], by: null, at: L.date(L.NOW - 600e3) },
    ],
  });
  // Male Under16 Pole: P30 withdrew, the other ten fill the ten places; finalized
  const u16 = [1, 2, 3, 4, 5, 6, 1, 2, 3, 4, 5];
  s.qualifications.push({
    _id: L.oid(qid(11)), competition: L.oid(COMP), competitionType: 'competition_3', gender: 'Male', ageGroup: 'Under16', apparatus: POLE,
    status: 'set', qualifiers: u16.slice(1).map((t, k) => who(31 + k, t, k + 1, k >= 8 ? 7 : 9.9 - (k + 1) * 0.25, 'Under16')),
    tied: [], skipped: [], slices: [], waitingFor: [],
    withdrawn: [{ player: L.oid(pid(30)), at: L.date(L.NOW - 3600e3), by: null, reason: 'ill' }], drawOrders: [],
    computedAt: L.date(L.NOW - DAY), finalizedAt: L.date(L.NOW - 3600e3), finalizedBy: null, frozenAt: null, staleSince: null, staleNote: '', ...at,
  });
  return s;
}

const UA = { 'User-Agent': 'twinrun-finals/1', 'X-Forwarded-For': '203.0.113.7' };
const post = (name, actor, userType, p, body) => ({ name, actor, method: 'POST', path: p, userType, sendHeaders: UA, ...(body === undefined ? {} : { body }) });
const A = '/api/admin/finals';
const S = '/api/superadmin/finals';
const inA = `?competitionId=${COMP}`;
const ad = (name, p, body) => post(`admin: ${name}`, 'admin', 'admin', `${A}${p}${inA}`, body);
const su = (name, p, body) => post(`super admin: ${name}`, 'super', 'superadmin', `${S}${p}`, body);
const inP = `?competitionId=${COMP_P}`;
const inC = `?competitionId=${COMP}`;

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // reopen's "has a score been saved" check, before any recompute freezes Male Under16 Rope
  su('reopen: a finalized final with a score saved', `/${qid(4)}/reopen${inC}`, {}),
  ad('withdraw: a bad final, player and reason', '/nope/withdraw', { playerId: 'x', reason: 5 }),
  ad('withdraw: a reason over 300', `/${qid(1)}/withdraw`, { playerId: pid(5), reason: 'y'.repeat(301) }),
  ad('withdraw: a null reason', `/${qid(1)}/withdraw`, { playerId: pid(5), reason: null }),
  ad('withdraw: a final that does not exist', `/${qid(99)}/withdraw`, { playerId: pid(5) }),
  ad('withdraw: another meet\'s final', `/${qid(7)}/withdraw`, { playerId: pid(5) }),
  ad('withdraw: a final that has started', `/${qid(3)}/withdraw`, { playerId: pid(21) }),
  ad('reinstate: a final that has started', `/${qid(3)}/reinstate`, { playerId: pid(21) }),
  ad('reinstate: a bad final and player', '/nope/reinstate', { playerId: 7 }),
  ad('withdraw: not a qualifier (already withdrawn)', `/${qid(1)}/withdraw`, { playerId: pid(2) }),
  ad('withdraw: P5 from an open final (the next fills in)', `/${qid(1)}/withdraw`, { playerId: pid(5), reason: 'sprained' }),
  ad('reinstate: P5', `/${qid(1)}/reinstate`, { playerId: pid(5) }),
  ad('finalize Male Under14 Pole', `/${qid(1)}/finalize`),
  ad('withdraw: P1 from the finalized final (stays finalized, replacement emailed)', `/${qid(1)}/withdraw`, { playerId: pid(1) }),
  ad('reinstate: P1 (stays finalized, P1 emailed again)', `/${qid(1)}/reinstate`, { playerId: pid(1) }),
  ad('withdraw: P20 from Female Under14 Pole (finalized an hour ago: that time kept)', `/${qid(2)}/withdraw`, { playerId: pid(20) }),
  ad('reinstate: P30 ties the last place (no longer finalized)', `/${qid(11)}/reinstate`, { playerId: pid(30) }),
  ad('draw: a bad final, age group and order', '/nope/draw', { ageGroup: 5, order: ['x'] }),
  ad('draw: a Competition III final', `/${qid(10)}/draw`, { ageGroup: 'Under14', order: [pid(5), pid(1)] }),
  ad('draw: a finalized final', `/${qid(1)}/draw`, { ageGroup: 'Under14', order: [pid(5), pid(1)] }),
  ad('draw: another meet\'s final', `/${qid(9)}/draw`, { ageGroup: 'Under14', order: [pid(45), pid(44)] }),
  post('coach: refused', 'coach', 'coach', `${A}/${qid(1)}/withdraw${inA}`, { playerId: pid(1) }),
  su('withdraw: no meet, a bad final, no player', '/nope/withdraw', {}),
  // Female Under10 has nobody entered: the recompute deletes the final, then Node reads its status (F-row: a 500)
  su('withdraw: P46, the final deleted under it', `/${qid(6)}/withdraw${inP}`, { playerId: pid(46) }),
  su('withdraw: P6 with a long reason', `/${qid(1)}/withdraw${inC}`, { playerId: pid(6), reason: 'z'.repeat(310) }),
  su('reinstate: P6 (the meet in the body)', `/${qid(1)}/reinstate`, { playerId: pid(6), competitionId: COMP }),
  su('withdraw: P3 with an object reason', `/${qid(1)}/withdraw${inC}`, { playerId: pid(3), reason: { a: 1 } }),
  su('reinstate: another meet\'s final', `/${qid(1)}/reinstate${inP}`, { playerId: pid(1) }),
  su('draw: no array', `/${qid(9)}/draw${inP}`, { order: 'x' }),
  su('draw: a finalized final', `/${qid(1)}/draw${inC}`, { ageGroup: 'Under14', order: [pid(5), pid(1)] }),
  su('draw: the wrong players', `/${qid(9)}/draw${inP}`, { ageGroup: 'Under14', order: [pid(43), pid(44)] }),
  su('draw: the wrong age group', `/${qid(9)}/draw${inP}`, { ageGroup: 'Under12', order: [pid(44), pid(45)] }),
  su('draw: a player twice', `/${qid(9)}/draw${inP}`, { ageGroup: 'Under14', order: [pid(45), pid(44), pid(45)] }),
  su('draw: recorded (the older order replaced)', `/${qid(9)}/draw${inP}`, { ageGroup: 'Under14', order: [pid(45), pid(44)] }),
  su('reopen: no meet and a bad final', '/nope/reopen', {}),
  su('reopen: a frozen final', `/${qid(3)}/reopen${inC}`, {}),
  su('reopen: a frozen final with no score', `/${qid(8)}/reopen?competitionId=${F.COMP_L}`, {}),
  su('reopen: Female Under14 Pole (only Rope has started)', `/${qid(2)}/reopen${inC}`, {}),
  su('reopen: again (not finalized)', `/${qid(2)}/reopen${inC}`, {}),
  su('reopen: Male Under14 Pole', `/${qid(1)}/reopen${inC}`, {}),
  su('reopen: another meet\'s final', `/${qid(6)}/reopen${inC}`, {}),
  post('admin: refused on the Super Admin route', 'admin', 'admin', `${S}/${qid(1)}/reopen${inA}`),
  { name: 'admin: the list after', actor: 'admin', method: 'GET', path: `${A}${inA}`, userType: 'admin' },
];

recordSteps({
  label: 'finalsactions',
  script: 'finalsactions.js',
  out: OUT,
  mongoPort: 27210,
  nodePort: 5183,
  db: 'twin_test_finalsactions_e2e',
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
