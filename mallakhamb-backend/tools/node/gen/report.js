#!/usr/bin/env node
'use strict';
/**
 * npm run gen: generators 1-2 in REPORT mode (07 §1, 08 §16). Writes
 *   mallakhamb-backend/generated/enums.json
 *   mallakhamb-backend/generated/catalogues.json
 *   mallakhamb-backend/generated/VOCABULARY-DRIFT.md
 * and no Java. Every drift row needs a decision before Stage 2's milestone 2a:
 * how the one Java definition represents it without changing stored or wire values.
 */
const fs = require('node:fs');
const path = require('node:path');
const enums = require('./enums');
const catalogues = require('./catalogues');

const OUT = path.resolve(__dirname, '..', '..', '..', 'generated');

/** Field leaf name -> concept. Fields with the same concept should share one definition. */
const ALIASES = { sex: 'gender', sourceAgeGroup: 'ageGroup', writtenAgeGroup: 'ageGroup', lockedAgeGroup: 'ageGroup', adminType: 'userType', competitionTypes: 'competitionType' };
/** Leaf names that several unrelated concepts share: listed apart, not counted as drift. */
const GENERIC = new Set(['status', 'kind', 'source', 'type', 'reason']);
const concept = (p) => {
  if (/^apparatus(Config|ByGender)\./.test(p)) return 'apparatus'; // map values keyed by apparatus / gender
  const leaf = p.replace(/\[\]/g, '').split('.').pop();
  return ALIASES[leaf] || leaf;
};
const defOf = (f) => (f.values ? `values: ${f.values.map((v) => `\`${v}\``).join(', ')}` : `pattern: \`${f.pattern}\``);
const esc = (s) => String(s).replace(/\|/g, '\\|');

function enumSection(e) {
  const groups = new Map();
  for (const f of e.fields) {
    const c = concept(f.path);
    if (!groups.has(c)) groups.set(c, []);
    groups.get(c).push(f);
  }
  const drift = [];
  const consistent = [];
  const generic = [];
  for (const [c, fields] of [...groups].sort(([a], [b]) => a.localeCompare(b))) {
    const defs = new Map();
    for (const f of fields) {
      const key = defOf(f);
      if (!defs.has(key)) defs.set(key, []);
      defs.get(key).push(f);
    }
    if (GENERIC.has(c) && defs.size > 1) generic.push({ concept: c, defs });
    else (defs.size > 1 ? drift : consistent).push({ concept: c, defs });
  }
  const lines = ['## 1. Enum fields (gen-enums)', '', `${e.fields.length} enum or pattern fields across the Mongoose models. Fields are grouped by concept (leaf name, with aliases: ${Object.entries(ALIASES).map(([a, b]) => `\`${a}\`→\`${b}\``).join(', ')}).`, ''];
  lines.push('### 1.1 Drift: one concept, more than one definition', '', '| # | Concept | Definition | Fields | Same as config | Decision |', '|---|---|---|---|---|---|');
  let n = 0;
  for (const { concept: c, defs } of drift) {
    n += 1;
    let first = true;
    for (const [def, fields] of defs) {
      const where = fields.map((f) => `${f.model}.${f.path}`).join(', ');
      const same = [...new Set(fields.flatMap((f) => f.equals))].join(', ') || '—';
      lines.push(`| ${first ? `E${n}` : ''} | ${first ? `**${c}**` : ''} | ${esc(def)} | ${esc(where)} | ${same} | ${first ? '_open_' : ''} |`);
      first = false;
    }
  }
  lines.push('', '### 1.2 Same field name, separate concepts (each gets its own Java enum; not drift)', '', '| Name | Definition | Fields |', '|---|---|---|');
  for (const { concept: c, defs } of generic) {
    for (const [def, fields] of defs) lines.push(`| ${c} | ${esc(def)} | ${esc(fields.map((f) => `${f.model}.${f.path}`).join(', '))} |`);
  }
  lines.push('', '### 1.3 Consistent concepts', '', '| Concept | Definition | Fields | Same as config |', '|---|---|---|---|');
  for (const { concept: c, defs } of consistent) {
    for (const [def, fields] of defs) {
      lines.push(`| ${c} | ${esc(def)} | ${esc(fields.map((f) => `${f.model}.${f.path}`).join(', '))} | ${[...new Set(fields.flatMap((f) => f.equals))].join(', ') || '—'} |`);
    }
  }
  return { text: lines.join('\n'), driftCount: drift.length };
}

function catalogueSection(c) {
  const e = c.errorCodes;
  const s = c.socketEvents;
  const lines = ['## 2. Error codes (gen-catalogues)', '', `\`errors/error-codes.js\` defines ${e.defined.length}. The code answers with **${e.literalNotDefined.length} more** written inline. ${e.definedNeverReferenced.length} registry codes are never used. The Java \`ErrorCode\` catalogue must hold the union (wire values unchanged).`, ''];
  lines.push('| # | Inline code, not in the registry | Where | Decision |', '|---|---|---|---|');
  e.literalNotDefined.forEach((r, i) => lines.push(`| C${i + 1} | \`${r.code}\` | ${r.where.join(', ')} | _open_ |`));
  lines.push('', `Registry codes never referenced: ${e.definedNeverReferenced.map((x) => `\`${x}\``).join(', ') || 'none'}.`, '');
  lines.push('## 3. Socket.IO events (gen-catalogues)', '', `\`socket/events/event-types.js\` defines ${s.defined.length} event names. Literals used outside it, and what the Web app listens for:`, '');
  lines.push('| # | Finding | Event | Where | Decision |', '|---|---|---|---|---|');
  let n = 0;
  for (const r of s.serverLiteralNotInRegistry) lines.push(`| S${(n += 1)} | Server emits a name that isn't in the registry | \`${r.event}\` | ${r.where.join(', ')} | _open_ |`);
  for (const r of s.webEventsNotInRegistry) {
    const emitted = s.serverLiteralNotInRegistry.some((x) => x.event === r.event);
    lines.push(`| S${(n += 1)} | Web uses a name that isn't in the registry${emitted ? '' : ' **and the server never emits it**'} | \`${r.event}\` | Web/${r.where.join(', Web/')} | _open_ |`);
  }
  for (const ev of s.registryNeverReferenced) lines.push(`| S${(n += 1)} | Registry name never used by the server | \`${ev}\` | event-types.js | _open_ |`);
  for (const a of s.aliases) lines.push(`| S${(n += 1)} | One event name under several constants | \`${a.event}\` | event-types.js: ${a.constants.join(', ')} | _open_ |`);
  lines.push('', `Events the Web app uses: ${s.webEvents.map((x) => `\`${x}\``).join(', ')}.`);
  return lines.join('\n');
}

function main() {
  const e = enums.report();
  const c = catalogues.report();
  fs.mkdirSync(OUT, { recursive: true });
  fs.writeFileSync(path.join(OUT, 'enums.json'), `${JSON.stringify(e, null, 2)}\n`);
  fs.writeFileSync(path.join(OUT, 'catalogues.json'), `${JSON.stringify(c, null, 2)}\n`);
  const enumPart = enumSection(e);
  const md = [
    '# Vocabulary drift report (generated)',
    '',
    '> Generated by `mallakhamb-backend/tools/node` (`npm run gen`) from the Node reference in `Server/`. Do not edit by hand; record decisions in the **Decision** column of a copy in `docs/` or in MIGRATION-STATUS, then re-run.',
    '> Report mode only: nothing here writes Java. Each row needs a decision before milestone 2a: how the one Java definition represents it **without changing stored or wire values** (08 §16).',
    '',
    `Summary: ${enumPart.driftCount} enum concepts with more than one definition, ${c.errorCodes.literalNotDefined.length} inline error codes outside the registry, ${c.socketEvents.serverLiteralNotInRegistry.length + c.socketEvents.webEventsNotInRegistry.length + c.socketEvents.registryNeverReferenced.length} socket event mismatches.`,
    '',
    enumPart.text,
    '',
    catalogueSection(c),
    '',
  ].join('\n');
  fs.writeFileSync(path.join(OUT, 'VOCABULARY-DRIFT.md'), md);
  console.log(`generated/: enums.json, catalogues.json, VOCABULARY-DRIFT.md (${enumPart.driftCount} enum drift rows)`);
}

main();
