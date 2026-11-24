#!/usr/bin/env node
'use strict';
require('./env'); // the same fixed clock and time zone the vectors were generated in
/**
 * Re-runs the Node engines on every committed golden input and checks the
 * stored output still matches, byte for byte. A mismatch means the Node
 * reference changed (after a re-sync, for example): a finding to explain
 * before the vectors are regenerated.
 */
const fs = require('node:fs');
const path = require('node:path');
const { decode, line } = require('./codec');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const ROOT = path.join(BACKEND, 'golden');
const ENGINES = require('./engines');

let checked = 0;
let mismatches = 0;
for (const edition of fs.readdirSync(ROOT)) {
  for (const [engineName, load] of Object.entries(ENGINES)) {
    const dir = path.join(ROOT, edition, engineName);
    if (!fs.existsSync(dir)) continue;
    const { operations } = load();
    for (const file of fs.readdirSync(dir).filter((f) => f.endsWith('.jsonl'))) {
      const opName = path.basename(file, '.jsonl');
      const op = operations[opName];
      if (!op) {
        console.error(`${edition}/${engineName}/${file}: no such operation`);
        mismatches += 1;
        continue;
      }
      const lines = fs.readFileSync(path.join(dir, file), 'utf8').split('\n').filter(Boolean);
      lines.forEach((stored, i) => {
        const again = line(opName, decode(JSON.parse(stored).args), op.run);
        checked += 1;
        if (again !== stored) {
          mismatches += 1;
          if (mismatches <= 10) console.error(`${edition}/${engineName}/${file}:${i + 1}\n  stored: ${stored}\n  now:    ${again}`);
        }
      });
    }
  }
}
console.log(`golden:verify: ${checked} cases checked, ${mismatches} mismatches`);
process.exitCode = mismatches ? 1 : 0;
