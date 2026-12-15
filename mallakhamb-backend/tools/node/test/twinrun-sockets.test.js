'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { tokensIn, standardScoringRooms, compareSockets, SOCKET_RULES } = require('../twinrun/sockets');
const { Bindings, Comparer } = require('../twinrun/compare');

const jwt = (claims) => `eyJhbGciOiJIUzI1NiJ9.${Buffer.from(JSON.stringify(claims)).toString('base64url')}.c2ln`;

test('tokensIn finds each token of a response once, headers first, with its claims', () => {
  const a = jwt({ userId: 'u1', userType: 'coach' });
  const b = jwt({ userId: 'u2', userType: 'judge', competitionId: 'c1' });
  const response = { headers: [['Set-Cookie', `coach_token=${a}; HttpOnly`]], body: { json: { data: { token: a, other: b } } } };
  assert.deepEqual(tokensIn(response).map((t) => t.claims.userId), ['u1', 'u2']);
  assert.deepEqual(tokensIn(null), []);
});

test('standardScoringRooms lists both forms of every category, raw first', () => {
  const rooms = standardScoringRooms();
  assert.ok(rooms.includes('scoring_Male_Under14_competition_1'));
  assert.ok(rooms.includes('scoring_Male_Under14_Competition I'));
  assert.ok(rooms.indexOf('scoring_Female_Under14_competition_3') < rooms.indexOf('scoring_Female_Under14_Competition III'));
  assert.equal(new Set(rooms).size, rooms.length);
});

const oid = (n) => n.toString(16).padStart(24, '0');

test('frames compare as a multiset, with ids in labels and payloads bound', () => {
  const recorded = [
    { event: 'team_created', data: { teamId: oid(1) }, to: [`coach:${oid(2)}`] },
    { event: 'scores_locked', data: { competitionId: oid(3) }, to: [`room:competition_${oid(3)}`, `room:competition_${oid(3)}`] },
  ];
  const replayed = [
    { event: 'scores_locked', data: { competitionId: oid(13) }, to: [`room:competition_${oid(13)}`, `room:competition_${oid(13)}`] },
    { event: 'team_created', data: { teamId: oid(11) }, to: [`coach:${oid(12)}`] },
  ];
  const cmp = new Comparer(new Bindings(), SOCKET_RULES);
  compareSockets(cmp, recorded, replayed);
  assert.deepEqual(cmp.diffs, []);
});

test('a missing frame or a different payload is a diff', () => {
  const frame = { event: 'room_joined', data: { roomId: 'scoring_Male_Under14_competition_1' }, to: ['room:scoring_Male_Under14_competition_1'] };
  let cmp = new Comparer(new Bindings(), SOCKET_RULES);
  compareSockets(cmp, [frame], []);
  assert.ok(cmp.diffs.length >= 1);
  cmp = new Comparer(new Bindings(), SOCKET_RULES);
  compareSockets(cmp, [frame], [{ ...frame, data: { roomId: 'scoring_Male_Under16_competition_1' } }]);
  assert.ok(cmp.diffs.length >= 1);
  cmp = new Comparer(new Bindings(), SOCKET_RULES);
  compareSockets(cmp, undefined, undefined);
  assert.deepEqual(cmp.diffs, []);
});

const { buildScenario, sampleIds } = require('../twinrun/socket-scenario');

test('buildScenario seats a judge and a Time Keeper in one room, and finds a room and a competition elsewhere', () => {
  const seat = (roomId, judgeType) => ({ roomId, judgeType, gender: 'Male', ageGroup: 'Under10', competitionType: 'competition_1', apparatus: 'pole' });
  const known = {
    admin: 'A',
    coaches: new Map([['c1|m1', { token: 'C', userId: 'c1', competitionId: 'm1' }], ['c2|m2', { token: 'C2', userId: 'c2', competitionId: 'm2' }]]),
    judges: new Map([
      ['j1|m1', { token: 'T', userId: 'j1', competitionId: 'm1', seats: [seat('R', 'Time Keeper')] }],
      ['j2|m1', { token: 'J', userId: 'j2', competitionId: 'm1', seats: [seat('R', 'Judge 1')] }],
      ['j3|m1', { token: 'K', userId: 'j3', competitionId: 'm1', seats: [seat('S', 'Judge 1')] }],
      ['j4|m2', { token: 'L', userId: 'j4', competitionId: 'm2', seats: [seat('S', 'Judge 2')] }],
    ]),
  };
  const { actions, reason } = buildScenario(known, { playerId: 'p', teamId: 't' });
  assert.equal(reason, null);
  assert.deepEqual(actions.slice(0, 2).map((a) => a.token), ['J', 'T']);
  assert.ok(actions.some((a) => a.event === 'join_scoring_room' && a.data.roomId === 'scoring_Male_Under10_competition_2'));
  assert.ok(actions.some((a) => a.as === 'actor:coach' && a.data?.competitionId === 'm2'));
  assert.equal(actions.at(-1).action, 'disconnect');
  assert.match(buildScenario({ ...known, judges: new Map() }, {}).reason, /Time Keeper/);
  const noClaim = buildScenario({ ...known, coaches: new Map([['c3|', { token: 'C3', userId: 'c3' }]]) }, {}).actions;
  assert.ok(noClaim.some((a) => a.as === 'actor:coach' && a.event === 'join_competition_room' && a.data.competitionId === 'm1'));
  assert.match(buildScenario({ ...known, coaches: new Map() }, {}).reason, /coach/);
});

test('sampleIds takes the first inserted player and team', () => {
  const entries = [{ db: [{ coll: 'teams', op: 'insert', key: { $oid: 't1' } }] }, { db: [{ coll: 'players', op: 'insert', key: { $oid: 'p1' } }, { coll: 'teams', op: 'insert', key: { $oid: 't2' } }] }];
  assert.deepEqual(sampleIds(entries), { playerId: 'p1', teamId: 't1' });
});

test('send retries a connection that never opened, then gives up', async () => {
  const { send } = require('../twinrun/proxy');
  const net = require('node:net');
  const probe = net.createServer();
  await new Promise((r) => probe.listen(0, '127.0.0.1', r));
  const { port } = probe.address();
  await new Promise((r) => probe.close(r));
  await assert.rejects(send(`http://127.0.0.1:${port}`, { method: 'GET', path: '/', headers: [], body: Buffer.alloc(0) }), (e) => e.twinNotConnected === true);
});

test('a first-line rule compares a stack by its message line only', () => {
  const rules = [{ compare: 'first-line', whereRe: /^body\.error\.stack$/ }];
  const cmp = new Comparer(new Bindings(), rules);
  cmp.string('body.error.stack', 'AuthenticationError: Invalid credentials\n    at a', 'AuthenticationError: Invalid credentials\n    at b');
  assert.deepEqual(cmp.diffs, []);
  cmp.string('body.error.stack', 'AuthenticationError: Invalid credentials\n    at a', 'ValidationError: x\n    at a');
  assert.equal(cmp.diffs.length, 1);
  cmp.string('body.error.message', 'x\n a', 'x\n b');
  assert.equal(cmp.diffs.length, 2);
});
