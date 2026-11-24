#!/usr/bin/env node
'use strict';
const { FIXED_NOW, TZ } = require('./env'); // first: fixed clock and time zone before any engine loads
/**
 * Writes golden vectors from the Node engines.
 *
 *   node golden/generate.js --set committed   curated + 2,000 generated cases per operation
 *                                             -> mallakhamb-backend/golden/<edition>/<engine>/<op>.jsonl + MANIFEST.json
 *   node golden/generate.js --set full        200,000 generated cases per operation
 *                                             -> mallakhamb-backend/build/golden-full/... (not committed);
 *                                             each file's sha256 must equal MANIFEST.json "full"
 *   --write-manifest                          (with --set full) record the full-set hashes instead of checking them
 *   --engine scoring                          one engine only
 *
 * Same seed, same Node code -> byte-identical files. A changed hash means the
 * Node engine changed (or the generator did): a finding to explain.
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const fc = require('fast-check');
const { line } = require('./codec');

const EDITION = 'cop-2022-11';
const SEED = 20261124;
const COUNTS = { committed: 2000, full: 200000 };
const BACKEND = path.resolve(__dirname, '..', '..', '..');
const COMMITTED_DIR = path.join(BACKEND, 'golden', EDITION);
const FULL_DIR = path.join(BACKEND, 'build', 'golden-full', EDITION);
const MANIFEST = path.join(COMMITTED_DIR, 'MANIFEST.json');
const ENGINES = require('./engines');

function args(argv) {
  const out = { set: 'committed', engine: null, writeManifest: false };
  for (let i = 2; i < argv.length; i += 1) {
    if (argv[i] === '--set') out.set = argv[(i += 1)];
    else if (argv[i] === '--engine') out.engine = argv[(i += 1)];
    else if (argv[i] === '--write-manifest') out.writeManifest = true;
    else throw new Error(`unknown argument ${argv[i]}`);
  }
  if (!(out.set in COUNTS)) throw new Error(`--set must be one of ${Object.keys(COUNTS).join(', ')}`);
  return out;
}

/** A stable per-operation seed, so adding an operation never reshuffles another's cases. */
const seedFor = (engine, op) => (SEED ^ crypto.createHash('sha256').update(`${engine}/${op}`).digest().readUInt32BE(0)) | 0;

function writeOperation(file, engineName, opName, op, curated, count) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const fd = fs.openSync(file, 'w');
  const hash = crypto.createHash('sha256');
  let n = 0;
  let allThrew = true;
  let firstThrow = null;
  const emit = (a) => {
    const text = `${line(opName, a, op.run)}\n`;
    if (text.includes('"throws":{')) firstThrow = firstThrow || JSON.parse(text).throws.message;
    else allThrew = false;
    fs.writeSync(fd, text);
    hash.update(text);
    n += 1;
  };
  try {
    (curated || []).forEach(emit);
    const seed = seedFor(engineName, opName);
    const batch = 10000;
    for (let done = 0, round = 0; done < count; round += 1) {
      const size = Math.min(batch, count - done);
      fc.sample(op.args, { seed: seed + round, numRuns: size }).forEach(emit);
      done += size;
    }
  } finally {
    fs.closeSync(fd);
  }
  if (allThrew && n > 0) {
    throw new Error(`${engineName}/${opName}: every case threw (${firstThrow}). The operation is wired wrong; nothing to pin.`);
  }
  return { cases: n, sha256: hash.digest('hex') };
}

function main() {
  const opts = args(process.argv);
  const manifest = fs.existsSync(MANIFEST) ? JSON.parse(fs.readFileSync(MANIFEST, 'utf8')) : { edition: EDITION, seed: SEED, committed: {}, full: {} };
  Object.assign(manifest, { clock: FIXED_NOW, tz: TZ });
  const names = opts.engine ? [opts.engine] : Object.keys(ENGINES);
  let failures = 0;

  for (const engineName of names) {
    const engine = ENGINES[engineName]();
    const curated = engine.curated();
    for (const [opName, op] of Object.entries(engine.operations)) {
      const key = `${engineName}/${opName}`;
      const count = { ...COUNTS, ...((engine.counts || {})[opName] || {}) };
      if (opts.set === 'committed') {
        const file = path.join(COMMITTED_DIR, engineName, `${opName}.jsonl`);
        manifest.committed[key] = writeOperation(file, engineName, opName, op, curated[opName], count.committed);
        console.log(`${key}: ${manifest.committed[key].cases} cases`);
      } else {
        const file = path.join(FULL_DIR, engineName, `${opName}.jsonl`);
        const result = writeOperation(file, engineName, opName, op, curated[opName], count.full);
        const expected = manifest.full[key];
        if (opts.writeManifest) {
          manifest.full[key] = result;
          console.log(`${key}: ${result.cases} cases, recorded ${result.sha256.slice(0, 12)}`);
        } else if (!expected) {
          failures += 1;
          console.error(`${key}: no recorded hash (run with --write-manifest once)`);
        } else if (expected.sha256 !== result.sha256 || expected.cases !== result.cases) {
          failures += 1;
          console.error(`${key}: HASH CHANGED ${expected.sha256.slice(0, 12)} -> ${result.sha256.slice(0, 12)}`);
        } else {
          console.log(`${key}: ${result.cases} cases, hash matches`);
        }
      }
    }
  }

  if (opts.set === 'committed' || opts.writeManifest) {
    fs.mkdirSync(COMMITTED_DIR, { recursive: true });
    fs.writeFileSync(MANIFEST, `${JSON.stringify(manifest, null, 2)}\n`);
  }
  process.exitCode = failures ? 1 : 0;
}

main();
