'use strict';
/**
 * The engineering standards are the single source for how code is written
 * here. These tests keep them that way: no rule written in two places (across
 * the standards, recipes, skills, agents and AGENTS.md), every standards file
 * listed in the README and declaring what it owns, and every relative link
 * resolving.
 */
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const REPO = path.resolve(__dirname, '..', '..', '..', '..');
const BACKEND = path.join(REPO, 'mallakhamb-backend');
const ENGINEERING = path.join(BACKEND, 'engineering');

function mdFiles(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const p = path.join(dir, e.name);
    return e.isDirectory() ? mdFiles(p) : e.name.endsWith('.md') ? [p] : [];
  });
}

const sources = () => [
  ...mdFiles(ENGINEERING),
  ...mdFiles(path.join(REPO, '.claude', 'skills')),
  ...mdFiles(path.join(REPO, '.claude', 'agents')),
  path.join(BACKEND, 'AGENTS.md'),
];

/** Rule-like units: bullets, numbered items, table rows and prose sentences, outside code fences. */
function units(file) {
  const out = [];
  let fenced = false;
  fs.readFileSync(file, 'utf8').split(/\r?\n/).forEach((raw, i) => {
    if (/^\s*```/.test(raw)) { fenced = !fenced; return; }
    if (fenced || /^\s*(#|---|\|\s*-)/.test(raw) || /^\s*>/.test(raw)) return;
    const pieces = /^\s*\|/.test(raw) ? [raw] : raw.split(/(?<=[.!?])\s+(?=[A-Z])/);
    for (const piece of pieces) {
      const norm = piece.toLowerCase().replace(/`[^`]*`/g, ' x ').replace(/\[[^\]]*\]\([^)]*\)/g, ' x ').replace(/[^a-z0-9 ]+/g, ' ').replace(/\s+/g, ' ').trim();
      if (norm.split(' ').length >= 8) out.push({ norm, where: `${path.relative(REPO, file).replace(/\\/g, '/')}:${i + 1}`, text: piece.trim() });
    }
  });
  return out;
}

test('no rule is written in two places', () => {
  const seen = new Map();
  const dupes = [];
  for (const file of sources()) {
    for (const u of units(file)) {
      if (seen.has(u.norm)) dupes.push(`${u.where} repeats ${seen.get(u.norm)}: ${u.text.slice(0, 90)}`);
      else seen.set(u.norm, u.where);
    }
  }
  assert.deepEqual(dupes, [], `duplicated rules:\n${dupes.join('\n')}`);
});

test('every standards file is listed in the README and says what it owns', () => {
  const readme = fs.readFileSync(path.join(ENGINEERING, 'README.md'), 'utf8');
  const files = fs.readdirSync(path.join(ENGINEERING, 'standards')).filter((f) => f.endsWith('.md'));
  assert.equal(files.length, 10);
  for (const f of files) {
    assert.ok(readme.includes(`standards/${f}`), `${f} missing from engineering/README.md`);
    assert.match(fs.readFileSync(path.join(ENGINEERING, 'standards', f), 'utf8'), /^Owns: /m, `${f} has no "Owns:" line`);
  }
});

test('relative links in the standards, skills and agents resolve', () => {
  const broken = [];
  for (const file of sources()) {
    for (const m of fs.readFileSync(file, 'utf8').matchAll(/\]\(([^)#:]+)(#[^)]*)?\)/g)) {
      if (!fs.existsSync(path.resolve(path.dirname(file), m[1]))) broken.push(`${path.relative(REPO, file)} -> ${m[1]}`);
    }
  }
  assert.deepEqual(broken, []);
});
