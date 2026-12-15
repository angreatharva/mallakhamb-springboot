'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const enums = require('../gen/enums');
const catalogues = require('../gen/catalogues');

test('gen-enums reads every model without a database and finds the known age-group split', () => {
  const r = enums.report();
  // 18 models; Coach and SessionRevocation have no enum fields.
  assert.equal(new Set(r.fields.map((f) => f.model)).size, 16);
  const age = r.fields.filter((f) => /ageGroup$/i.test(f.path.replace(/\[\]/g, '')));
  const patterns = new Set(age.map((f) => f.pattern));
  assert.ok(patterns.size >= 2, 'entry and category age-group patterns differ (AllAges)');
  const gender = r.fields.find((f) => f.model === 'Player' && f.path === 'gender');
  assert.deepEqual(gender.equals, ['cop-rules.GENDERS']);
});

test('gen-catalogues sees the registries and the literals around them', () => {
  const r = catalogues.report();
  assert.ok(r.errorCodes.defined.includes('VALIDATION_ERROR'));
  assert.ok(r.errorCodes.literalNotDefined.some((x) => x.code === 'IDENTITY_MISMATCH'));
  assert.ok(r.socketEvents.defined.includes('score_updated'));
  assert.ok(r.socketEvents.webEvents.includes('join_scoring_room'));
});

for (const gen of ['kernel', 'errors', 'realtime', 'fields', 'access', 'config', 'messages', 'names', 'routes']) {
  test(`the generated ${gen} files match what gen-${gen} produces from Node now`, () => {
    const { execFileSync } = require('node:child_process');
    const out = execFileSync(process.execPath, [require.resolve(`../gen/${gen}.js`), '--check'], { encoding: 'utf8' });
    assert.match(out, /up to date/);
  });
}
