#!/usr/bin/env node
'use strict';
/**
 * Walk-in Excel (Stage 4, walkin W7c): Node's real server in production (contract/login.js's settings) answering an
 * Admin at GET /api/desk/excel-template, POST /api/desk/excel/parse and POST /api/desk/drafts/:draftId/excel, on
 * walkinsave.js's seed: the template (a `binary` step), what the reader makes of every kind of cell, each refusal of
 * a file, and an import's rows, skips and refusals: contract/walkinexcel.json. The workbooks are committed files
 * (contract/excel/, contract/excel-fixtures.js); the size cases are "PK" and zeros (`pkZeros`).
 *
 *   node contract/walkinexcel.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { seed: saveSeed } = require('./walkinsave');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinexcel.json');
const W = (n) => `64b10000000000000000000${n}`;
const XLSX = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';

function seed() {
  const s = saveSeed();
  const full = s.walkinregistrations[0];
  // a form 40 rows short of the cap (120)
  s.walkinregistrations.push({
    ...full,
    _id: L.oid(W(7)),
    rows: Array.from({ length: 90 }, (_, i) => ({
      ...full.rows[5],
      _id: L.oid(`64b30000000000000000${String(i).padStart(4, '0')}`),
      firstName: `KID${i}`,
    })),
  });
  return s;
}

const NO_STORE = { keepHeaders: ['cache-control'] };
const file = (name, type = XLSX) => ({ raw: { type, file: `excel/${name}` }, ...NO_STORE });
const step = (actor, userType) => (name, method, p, extra = {}) => ({ name, actor, method, path: p, userType, ...extra });
const ad = step('ada', 'admin');
const cy = step('cy', 'coach');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const PARSE = '/api/desk/excel/parse';
const csv = (text, type = 'text/csv') => ({ raw: { type, base64: Buffer.from(text, 'utf8').toString('base64') } });
const HEAD = '#,Team Name,Coach Name,Coach Email,Coach Phone,Player Name,Date of Birth,Gender,Apparatus';
const TIGERS = 'Tigers,Cy Coach,coach@x.test,9000000001';
const imp = (n, q = '') => `/api/desk/drafts/${W(n)}/excel${q}`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ad('template', 'GET', '/api/desk/excel-template', { binary: true, keepHeaders: ['content-disposition'] }),
  ad('parse: every kind of cell', 'POST', PARSE, file('good.xlsx')),
  ad('parse: sent as octet-stream', 'POST', PARSE, file('good.xlsx', 'application/octet-stream')),
  ad('parse: an unknown coach', 'POST', PARSE, file('again.xlsx')),
  ad('parse: the blank template', 'POST', PARSE, file('blank.xlsx')),
  ad('parse: not the template', 'POST', PARSE, file('no-sheets.xlsx')),
  ad('parse: an older template', 'POST', PARSE, file('old-version.xlsx')),
  ad('parse: a column renamed', 'POST', PARSE, file('columns-changed.xlsx')),
  ad('parse: more than 200 players', 'POST', PARSE, file('too-many.xlsx')),
  ad('parse: boolean cells', 'POST', PARSE, file('booleans.xlsx')),
  ad('parse: a CSV', 'POST', PARSE, { raw: { type: XLSX, base64: Buffer.from('First name,Last name\nA,B\n').toString('base64') } }),
  ad('parse: starts with P, not PK', 'POST', PARSE, { raw: { type: XLSX, base64: Buffer.from('Players,Coach\n').toString('base64') } }),
  ad('parse: a broken zip', 'POST', PARSE, { raw: { type: XLSX, pkZeros: 64 } }),
  ad('parse: over 1 MB', 'POST', PARSE, { raw: { type: XLSX, pkZeros: 1024 * 1024 } }),
  ad('parse: over the 2 MB body limit', 'POST', PARSE, { raw: { type: XLSX, pkZeros: 2 * 1024 * 1024 } }),
  ad('parse: an empty body', 'POST', PARSE, { raw: { type: XLSX, base64: '' } }),
  ad('parse: another content type', 'POST', PARSE, file('good.xlsx', 'text/csv')),
  ad('parse: JSON', 'POST', PARSE, { body: { file: 'good.xlsx' } }),
  cy('parse: a coach may not', 'POST', PARSE, file('good.xlsx')),
  ad('import: into a form', 'POST', imp(1, '?fileName=Tigers%20<list>%20(v2).xlsx'), file('good.xlsx')),
  ad('import: rows already on the form are skipped', 'POST', imp(1), file('again.xlsx')),
  ad('import: the same file again adds nobody', 'POST', imp(1, '?fileName=again.xlsx'), file('again.xlsx')),
  ad('import: a submitted form', 'POST', imp(2), file('again.xlsx')),
  ad('import: the squad is submitted', 'POST', imp(4), file('again.xlsx')),
  ad('import: past 120 rows', 'POST', imp(7), file('forty.xlsx')),
  ad('import: a refused file', 'POST', imp(1), file('old-version.xlsx')),
  ad('import: a meet that has ended', 'POST', imp(6), file('again.xlsx')),
  ad('import: another meet', 'POST', imp(5), file('again.xlsx')),
  // ---- MKXL2: one flat sheet, many teams (the desk's own template), and CSV
  ad('parse flat: every kind of cell', 'POST', PARSE, file('flat-good.xlsx')),
  ad('parse flat: Yes/No columns, aliases, the headings on row 3', 'POST', PARSE, file('flat-yesno.xlsx')),
  ad('parse flat: a column missing', 'POST', PARSE, file('flat-missing-phone.xlsx')),
  ad('parse flat: headings only', 'POST', PARSE, file('flat-empty.xlsx')),
  ad('parse flat: the headings on the second sheet', 'POST', PARSE, file('flat-second-sheet.xlsx')),
  ad('parse csv: quotes, commas and doubled quotes', 'POST', PARSE, csv(`${HEAD}\r\n1,"Tigers, Pune",Cy Coach,coach@x.test,9000000001,"Zed ""Z"" One",03/03/2015,Male,"Pole, Rope"\r\n2,,,,,Zoe Two,2015-03-04,f,Rope\r\n`)),
  ad('parse csv: a BOM, a blank line, a line break inside quotes, short and long rows', 'POST', PARSE, csv(`\uFEFF${HEAD}\n\n1,${TIGERS},Zan Three,2015-03-05,m,Pole\n2,${TIGERS},"Zia\nFour",2015-03-06,Female,Rope,extra,cells\n3,${TIGERS},Zed\n`, 'application/octet-stream')),
  ad('parse csv: values as typed (no numbers, no dates)', 'POST', PARSE, csv(`${HEAD}\n007,${TIGERS},  Zed Seven ,2015-03-07,Male,Pole\n`)),
  ad('parse csv: a quote that never closes', 'POST', PARSE, csv(`${HEAD}\n1,${TIGERS},"Zed One,2015-03-03,Male,Pole\n`)),
  ad('parse csv: text after a closing quote', 'POST', PARSE, csv(`${HEAD}\n1,${TIGERS},"Zed"One,2015-03-03,Male,Pole\n`)),
  ad('parse csv: a quote in the middle of a value', 'POST', PARSE, csv(`${HEAD}\n1,${TIGERS},Zed "Z" One,2015-03-03,Male,Pole\n`)),
  ad('parse csv: semicolons are not commas', 'POST', PARSE, csv(HEAD.replace(/,/g, ';'))),
  ad('parse csv: headings only', 'POST', PARSE, csv(`${HEAD}\n`)),
  ad('parse csv: the Players sheet name does not matter', 'POST', PARSE, csv(`Title\n\n${HEAD}\n1,${TIGERS},Zed One,2015-03-03,Male,Pole`)),
  ad('import flat: the coach\'s rows, the others counted', 'POST', imp(1, '?fileName=flat.xlsx'), file('flat-good.xlsx')),
  ad('import flat: the same file again', 'POST', imp(1), file('flat-good.xlsx')),
  ad('import flat: Yes/No columns', 'POST', imp(1), file('flat-yesno.xlsx')),
  ad('import flat: nothing for this coach', 'POST', imp(1), file('bulk-again.xlsx')),
  ad('import flat: headings only', 'POST', imp(1), file('flat-empty.xlsx')),
  ad('import flat: a column missing', 'POST', imp(1), file('flat-missing-phone.xlsx')),
  ad('import csv: rows', 'POST', imp(1), csv(`${HEAD}\n1,${TIGERS},"Gus, Jr Gray",2015-03-07,Male,Pole\n2,${TIGERS},Gia Gray,2015-03-08,Female,Rope\n`)),
  ad('import: no such form', 'POST', imp('f'), file('again.xlsx')),
  ad('import: not an id', 'POST', '/api/desk/drafts/nope/excel', file('again.xlsx')),
];

recordSteps({
  label: 'walkinexcel',
  script: 'walkinexcel.js',
  out: OUT,
  mongoPort: 27189,
  nodePort: 5163,
  db: 'twin_test_walkinexcel_e2e',
  collections: ['walkinregistrations', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
