'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { clusters, trimJson, exchangesFor, RECIPES } = require('../context/pack');

test('clusters group operations whose entry calls are the same set', () => {
  const graph = {
    operations: {
      a: { calls: [['entry', 's.save', 1], ['s.save', 'r.find', 2]] },
      b: { calls: [['entry', 's.save', 3]] },
      c: { calls: [['entry', 's.other', 1]] },
      d: { calls: [] },
    },
  };
  const c = clusters(graph);
  assert.deepEqual(c.get('a'), ['b']);
  assert.deepEqual(c.get('b'), ['a']);
  assert.equal(c.has('c'), false);
  assert.equal(c.has('d'), false);
});

test('trimJson keeps two array items and cuts long strings', () => {
  assert.deepEqual(trimJson({ xs: [1, 2, 3, 4], s: 'x'.repeat(200) }), { xs: [1, 2, '…(2 more)'], s: `${'x'.repeat(160)}…(200 chars)` });
});

test('exchangesFor matches /api and /api/v1 by path shape, picks a success, an error and one more status', () => {
  const ex = (path, status, db) => ({ kind: 'http', step: 's', request: { method: 'POST', path, headers: [] }, response: { status, headers: [] }, db });
  const corpus = [
    ex('/api/judge/scores/abc/lock', 200, [{ op: 'update' }]),
    ex('/api/v1/judge/scores/abc/lock', 403),
    ex('/api/judge/scores/abc/lock?x=1', 409),
    ex('/api/judge/scores/abc/lock', 200),
    ex('/api/judge/scores/abc/unlock', 200),
  ];
  const r = exchangesFor({ method: 'POST', path: '/api/judge/scores/{scoreId}/lock' }, corpus);
  assert.equal(r.count, 4);
  assert.deepEqual(r.picked.map((e) => e.response.status), [200, 403, 409]);
  assert.equal(r.write, corpus[0]);
});

test('recipe rules tag what the slice does', () => {
  const tags = (code, op) => RECIPES.filter(([, , rule]) => rule(code, op)).map(([id]) => id);
  const post = { method: 'POST', path: '/api/x', operationId: 'x' };
  assert.deepEqual(tags('await Score.updateOne({ _id, __v }, { $inc: { __v: 1 } }); // retry on attempt', post), ['P0', 'P2', 'P5']);
  assert.ok(tags('this.socketManager.emitToRoom(room, "score_updated")', post).includes('P6'));
  assert.ok(tags("db.collection('c').updateOne({}, {}, { arrayFilters: [] }); registeredTeams", post).includes('P4'));
});

test('a pack for a traced operation and a static one, from the real Node source', { timeout: 120000 }, () => {
  const { spawnSync } = require('node:child_process');
  const path = require('node:path');
  const fs = require('node:fs');
  const run = spawnSync(process.execPath, [path.join(__dirname, '..', 'context', 'pack.js'), 'judgeSaveScores', 'adminEndAgeGroup'], { encoding: 'utf8' });
  assert.equal(run.status, 0, run.stderr);
  const dir = path.join(__dirname, '..', '..', '..', 'build', 'context-packs');
  const traced = fs.readFileSync(path.join(dir, 'judgeSaveScores.md'), 'utf8');
  assert.match(traced, /\*\*Slice:\*\* traced/);
  assert.match(traced, /### saveScores \(handler\) `Server\/src\/controllers\/admin\.controller\.js:\d+-\d+`/);
  const statics = fs.readFileSync(path.join(dir, 'adminEndAgeGroup.md'), 'utf8');
  assert.match(statics, /\*\*static\*\*/);
  assert.match(statics, /### scoringService\.endAgeGroup \(member\)/); // reached through adminService's `get scoring()`
  for (const f of fs.readdirSync(dir).filter((x) => /^(judgeSaveScores|adminEndAgeGroup)/.test(x))) {
    assert.ok(fs.readFileSync(path.join(dir, f), 'utf8').length / 4 <= 12000, `${f} is over the cap`);
  }
});
