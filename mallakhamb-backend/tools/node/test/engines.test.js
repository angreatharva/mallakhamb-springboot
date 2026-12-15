'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');

test('the golden environment freezes the clock and pins UTC', () => {
  const { FIXED_NOW } = require('../golden/env');
  assert.equal(new Date().toISOString(), FIXED_NOW);
  assert.equal(Date.now(), Date.parse(FIXED_NOW));
  assert.equal(new Date('2026-12-12T00:00').toISOString(), '2026-12-12T00:00:00.000Z');
  assert.equal(new Date(0).toISOString(), '1970-01-01T00:00:00.000Z');
});

test('every engine loads under the guard and defines its operations', () => {
  const engines = require('../golden/engines');
  for (const [name, load] of Object.entries(engines)) {
    const engine = load();
    assert.ok(Object.keys(engine.operations).length > 0, name);
    for (const [op, def] of Object.entries(engine.operations)) {
      assert.equal(typeof def.run, 'function', `${name}/${op}`);
      assert.ok(def.args, `${name}/${op} has arguments`);
    }
  }
});
