'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { parse } = require('@babel/parser');
const { SERVER } = require('../lib/server');
const { STEPS, selectSteps, nodeArgv } = require('../twinrun/steps');

/** setupApi.js's STEPS, read from its syntax tree (the script is never run): id -> command. */
function nodeSteps() {
  const ast = parse(fs.readFileSync(path.join(SERVER, 'scripts', 'setupApi.js'), 'utf8'), { sourceType: 'script' });
  const decl = ast.program.body.flatMap((s) => (s.type === 'VariableDeclaration' ? s.declarations : [])).find((d) => d.id.name === 'STEPS');
  const prop = (obj, key) => obj.properties.find((p) => p.key.name === key)?.value;
  return decl.init.elements.map((o) => ({ id: prop(o, 'id').value, command: prop(o, 'command').elements.map((e) => e.value) }));
}

test('the twin-run steps are setupApi.js steps, commands verbatim, in its order', () => {
  const node = nodeSteps();
  const byId = new Map(node.map((s) => [s.id, s]));
  for (const step of STEPS) assert.deepEqual(step.command, byId.get(step.id)?.command, step.id);
  const order = node.map((s) => s.id).filter((id) => STEPS.some((s) => s.id === id));
  assert.deepEqual(STEPS.map((s) => s.id), order);
  const left = node.map((s) => s.id).filter((id) => !STEPS.some((s) => s.id === id));
  assert.deepEqual(left, ['prepare', 'mail', 'owner-tools', 'coverage']);
});

test('npm scripts resolve to the node command they run', () => {
  assert.deepEqual(nodeArgv(['npm', 'run', 'seed:scores', '--', '--stage=one']), ['scripts/seedScores.js', '--all', '--stage=one']);
  assert.deepEqual(nodeArgv(['node', 'scripts/seedApi.js', 'admin']), ['scripts/seedApi.js', 'admin']);
  assert.deepEqual(selectSteps('panels..pay').map((s) => s.argv), [['scripts/seatPanels.js'], ['scripts/payWithDiscount.js']]);
  assert.throws(() => selectSteps('nope'), /unknown step/);
});
