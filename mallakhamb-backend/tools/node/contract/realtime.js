#!/usr/bin/env node
'use strict';
/**
 * Realtime oracle (Stage 5, RT1): Node's real server in production (contract/login.js's settings) answering Socket.IO
 * clients (socket.io-client 4.8, the React app's): the handshake (token from auth or the role cookie, refusals), the
 * judge's auto-join, the scoring and competition rooms, and the client events (score_update, time_record, time_received,
 * scores_saved) with what every socket receives: contract/realtime.json.
 *
 *   node contract/realtime.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { requireServer } = require('../lib/server');
const { TWIN_SETTINGS } = require('../twinrun/node-server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'realtime.json');
const COMP = '64c000000000000000000009';
const NIA = '64a0000000000000000000b2';
const TIA = '64a0000000000000000000b6';
const SIA = '64a0000000000000000000b7';
const DAY = 864e5;
const ROOM = 'scoring_Male_Under14_competition_1';
const ROOM_DISPLAY = 'scoring_Male_Under14_Competition I';
const jwt = requireServer('node_modules/jsonwebtoken');
// a valid token for an account that is switched off (it could not sign in to get one)
const INACTIVE = jwt.sign({ userId: '64a0000000000000000000b3', userType: 'judge', iat: Math.floor(L.NOW / 1000), auth_time: Math.floor(L.NOW / 1000) }, TWIN_SETTINGS.JWT_SECRET, { expiresIn: '24h' });

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.judges.push({ _id: L.oid(TIA), firstName: 'Tia', lastName: 'Timer', email: 'timer@x.test', password: L.hash('Judge-Pass-6'), isActive: true, ...at(DAY) });
  s.judges.push({ _id: L.oid(SIA), firstName: 'Sia', lastName: 'Scorer', email: 'scorer@x.test', password: L.hash('Judge-Pass-7'), isActive: true, ...at(DAY) });
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'],
    admins: [], ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(DAY),
  }];
  const seat = (n, account, judgeType, extra) => ({
    _id: L.oid(`64e00000000000000000af0${n}`), judgeAccount: L.oid(account), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14',
    apparatus: 'Pole Mallakhamb', judgeNo: n, judgeType, isActive: true, ...at(DAY), ...extra,
  });
  s.judgeassignments.push(
    seat(4, NIA, 'Judge 3', { ageGroup: undefined, competitionTypes: ['competition_1'] }), // no age group: no room, the rest still joined
    seat(1, NIA, 'Judge 1', { competitionTypes: ['competition_1', 'competition_2'] }),
    seat(2, TIA, 'Time Keeper', { competitionTypes: [] }),
    seat(5, SIA, 'Scorer', { competitionTypes: ['competition_1'] }),
    seat(3, NIA, 'Judge 2', { ageGroup: 'Under12', competitionTypes: ['competition_1'], isActive: false }), // an old seat: not a room
  );
  return s;
}

const login = (actor, p, body) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body });
const connect = (name, as, actor, extra = {}) => ({ name, socket: 'connect', as, actor, auth: { token: '<token>' }, ...extra });
const emit = (name, as, event, data) => ({ name, socket: 'emit', as, event, data });
const score = (extra = {}) => ({ roomId: ROOM, playerId: '64a00000000000000000dd01', teamId: '64f0000000000000000000f1', judgeType: 'Judge 1', score: 8.75, breakdown: { execution: 3.5 }, apparatus: 'Pole Mallakhamb', playerName: 'P1', ...extra });

const STEPS = [
  login('admin', L.P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }),
  login('super', L.P.superadmin, { email: 'super@x.test', password: 'Super-Pass-1' }),
  login('nia', L.P.judge, { email: 'nopanel@x.test', password: 'Judge-Pass-2' }),
  login('tia', L.P.judge, { email: 'timer@x.test', password: 'Judge-Pass-6' }),
  login('sia', L.P.judge, { email: 'scorer@x.test', password: 'Judge-Pass-7' }),
  login('coach', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  // ---- the handshake
  connect('no token', 'none', 'anon', { auth: {} }),
  connect('a forged token', 'forged', 'anon', { auth: { token: 'eyJhbGciOiJIUzI1NiJ9.eyJ1c2VySWQiOiJ4In0.bad' } }),
  connect('a switched-off account', 'off', 'anon', { auth: { token: INACTIVE } }),
  connect('an origin not allowed', 'stranger', 'admin', { origin: 'https://evil.example' }),
  connect('admin: by token', 'adm', 'admin'),
  connect('super admin: by token', 'sup', 'super'),
  connect('judge: auto-joins its seats', 'nia', 'nia'),
  connect('Time Keeper: auto-joins (no types: Competition I)', 'tia', 'tia'),
  connect('coach: by the role cookie', 'coach', 'coach', { auth: { userType: 'coach' }, cookie: true }),
  // ---- rooms
  emit('admin: joins a scoring room', 'adm', 'join_scoring_room', { roomId: ROOM }),
  emit('admin: no room id', 'adm', 'join_scoring_room', {}),
  emit('coach: a scoring room is refused', 'coach', 'join_scoring_room', { roomId: ROOM }),
  emit('judge: another category is refused', 'nia', 'join_scoring_room', { roomId: 'scoring_Female_Under12_competition_1' }),
  emit('judge: a room that is not a scoring room', 'nia', 'join_scoring_room', { roomId: 'lobby' }),
  emit('super admin: a room id that is not a string', 'sup', 'join_scoring_room', { roomId: 42 }),
  // the judge's token names the meet, so its socket is already in competition_<id>: it hears this, the admin (not yet in the room) does not
  { name: 'admin: starts an age group (to the competition room)', actor: 'admin', method: 'POST', path: `/api/admin/age-groups/start?competitionId=${COMP}`, userType: 'admin', body: { gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1' } },
  emit('admin: joins the competition room', 'adm', 'join_competition_room', { competitionId: COMP }),
  emit('coach: another competition is refused', 'coach', 'join_competition_room', { competitionId: COMP }),
  emit('judge: its own competition', 'nia', 'join_competition_room', { competitionId: COMP }),
  emit('judge: no competition id', 'nia', 'join_competition_room', {}),
  // ---- live scores
  emit('judge: a score (to the room and its other form, not back to the judge)', 'nia', 'score_update', score()),
  emit('judge: a score in the display form of the room', 'nia', 'score_update', score({ roomId: ROOM_DISPLAY, judgeNo: 2, notes: 'x' })),
  emit('judge: missing fields', 'nia', 'score_update', { roomId: ROOM, playerId: 'p' }),
  emit('judge: no score key', 'nia', 'score_update', { roomId: ROOM, playerId: 'p', judgeType: 'Judge 1' }),
  emit('judge: a null score is a score', 'nia', 'score_update', { roomId: ROOM, playerId: 'p', judgeType: 'Judge 1', score: null }),
  emit('judge: a Senior Judge override of another seat', 'nia', 'score_update', score({ judgeType: 'Judge 3', overrideBySenior: true })),
  emit('judge: its claimed seat is replaced by its own', 'nia', 'score_update', score({ judgeType: 'Senior Judge' })),
  emit('judge: a category not its own', 'nia', 'score_update', score({ roomId: 'scoring_Female_Under12_competition_1' })),
  emit('admin: only judges update scores', 'adm', 'score_update', score()),
  // ---- times
  emit('Time Keeper: a time (relayed, and an ack back)', 'tia', 'time_record', { roomId: ROOM, playerId: 'p1', teamId: 't1', apparatus: 'Pole Mallakhamb', seconds: '75' }),
  emit('Time Keeper: a fractional time', 'tia', 'time_record', { roomId: ROOM, playerId: 'p1', seconds: 75.5 }),
  emit('Time Keeper: not a scoring room', 'tia', 'time_record', { roomId: 'lobby', playerId: 'p1', seconds: 10 }),
  emit('judge: not the Time Keeper', 'nia', 'time_record', { roomId: ROOM, playerId: 'p1', seconds: 10 }),
  // ---- the Scorer's sheet took the time
  connect('Scorer: auto-joins', 'sia', 'sia'),
  emit('Scorer: took a time (relayed, nothing back)', 'sia', 'time_received', { roomId: ROOM, playerId: 'p1', teamId: 't1', apparatus: 'Pole Mallakhamb', seconds: 75, notes: 'x' }),
  emit('Scorer: the display form, no team or apparatus', 'sia', 'time_received', { roomId: ROOM_DISPLAY, playerId: 'p1', seconds: 0 }),
  emit('Scorer: seconds as text', 'sia', 'time_received', { roomId: ROOM, playerId: 'p1', seconds: '75' }),
  emit('Scorer: a fractional time', 'sia', 'time_received', { roomId: ROOM, playerId: 'p1', seconds: 75.5 }),
  emit('Scorer: no player', 'sia', 'time_received', { roomId: ROOM, seconds: 75 }),
  emit('Scorer: not a scoring room', 'sia', 'time_received', { roomId: 'lobby', playerId: 'p1', seconds: 75 }),
  emit('Scorer: a category not its own', 'sia', 'time_received', { roomId: 'scoring_Female_Under12_competition_1', playerId: 'p1', seconds: 75 }),
  emit('Time Keeper: cannot confirm its own time', 'tia', 'time_received', { roomId: ROOM, playerId: 'p1', seconds: 75 }),
  emit('admin: cannot confirm a time', 'adm', 'time_received', { roomId: ROOM, playerId: 'p1', seconds: 75 }),
  { name: 'Scorer: disconnects', socket: 'disconnect', as: 'sia' },
  // ---- saved scores
  emit('admin: scores saved (to the room and its other form)', 'adm', 'scores_saved', { roomId: ROOM, playerId: 'p1', scores: { finalScore: 9 } }),
  emit('admin: missing scores', 'adm', 'scores_saved', { roomId: ROOM, playerId: 'p1' }),
  emit('coach: cannot save scores', 'coach', 'scores_saved', { roomId: ROOM, playerId: 'p1', scores: {} }),
  // ---- leaving
  emit('admin: leaves the scoring room', 'adm', 'leave_scoring_room', { roomId: ROOM }),
  emit('admin: leaves with no room id', 'adm', 'leave_scoring_room', {}),
  emit('judge: a score after the admin left', 'nia', 'score_update', score()),
  emit('admin: leaves the competition room', 'adm', 'leave_competition_room', { competitionId: COMP }),
  { name: 'judge: disconnects', socket: 'disconnect', as: 'nia' },
  emit('Time Keeper: a time after the judge left', 'tia', 'time_record', { roomId: ROOM, playerId: 'p2', seconds: 61 }),
];

recordSteps({
  label: 'realtime',
  script: 'realtime.js',
  out: OUT,
  mongoPort: 27218,
  nodePort: 5191,
  db: 'twin_test_realtime_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
