#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, teams from one Excel sheet (sync decb4c0, docs/walk-in-excel-bulk-import/PLAN.md): Node's real server
 * in production (contract/login.js's settings) answering an Admin or Super Admin at POST /api/desk/excel/preview, /start
 * and /report on walkinsave.js's seed plus a few more coaches: what a sheet of several teams would do (and that the
 * preview writes nothing), the admin's answers, the preview fingerprint (409 PREVIEW_CHANGED), the import (a coach, a
 * team, a meet entry and a form per team, one team failing or waiting never stopping the others) and the report
 * workbook: contract/deskexcel.json. Sheets are committed files (contract/excel/, contract/excel-flat-fixtures.js).
 *
 *   node contract/deskexcel.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { seed: saveSeed } = require('./walkinsave');
const { requireServer } = require('../lib/server');
const { TWIN_SETTINGS } = require('../twinrun/node-server');

const { encrypt } = requireServer('src/utils/security/data-encryption.util');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'deskexcel.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const COMP_N = '64c0000000000000000000d9'; // not taking entries yet
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const XLSX = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
const DAY = 864e5;

/** Node's own encrypt under the twin-run secret, the IV pinned, so the seed is the same on every run. */
function seededCipher(text) {
  const crypto = require('node:crypto');
  const config = { get: (k) => (k === 'jwt.secret' ? TWIN_SETTINGS.JWT_SECRET : undefined) };
  const random = crypto.randomBytes;
  crypto.randomBytes = (n) => Buffer.alloc(n, 7);
  try {
    return encrypt(text, config);
  } finally {
    crypto.randomBytes = random;
  }
}

function seed() {
  const s = saveSeed();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0].competitions.push(L.oid(COMP_N));
  // coach 4 has no team and no phone; coach 5 can already be read his Player Password; coach 6 is deactivated
  const c4 = s.coaches.find((c) => c._id.$oid === C(4));
  delete c4.phone;
  const c3 = s.coaches.find((c) => c._id.$oid === C(3));
  c3.playerDefaultPassword = seededCipher('Team-Default-1');
  c3.playerDefaultPasswordSetAt = L.date(L.NOW - 5e5);
  const c5 = s.coaches.find((c) => c._id.$oid === C(5));
  c5.playerDefaultPassword = seededCipher('Team-Default-1');
  c5.playerDefaultPasswordSetAt = L.date(L.NOW - 5e5);
  s.coaches.push({ _id: L.oid(C(6)), firstName: 'Ina', lastName: 'Idle', email: 'inactive.coach@x.test', phone: '9333333333', password: L.hash('Coach-Pass-1'), isActive: false, ...base });
  s.competitions.push({
    _id: L.oid(COMP_N), name: 'Next Year', level: 'national', place: 'Delhi', status: 'upcoming', startDate: L.date(L.NOW + 60 * DAY), endDate: L.date(L.NOW + 61 * DAY),
    registrationOpenDate: L.date(L.NOW + 20 * DAY), isDeleted: false, registeredTeams: [], ...base,
  });
  // a squad that is already entered (and paid), for a sheet to map its athletes
  const meet = s.competitions.find((c) => c._id.$oid === COMP);
  meet.registeredTeams[1].players = [{ player: L.oid(P(4)), gender: 'Male', ageGroup: 'Under10' }];
  return s;
}

const ad = (name, method, p, extra = {}) => ({ name, actor: 'ada', method, path: p, userType: 'admin', ...extra });
const su = (name, method, p, extra = {}) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...extra });
const cy = (name, method, p, extra = {}) => ({ name, actor: 'cy', method, path: p, userType: 'coach', ...extra });
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const file = (name, type = XLSX) => ({ raw: { type, file: `excel/${name}` } });
const csv = (text, type = 'text/csv') => ({ raw: { type, base64: Buffer.from(text, 'utf8').toString('base64') } });
const BIN = { binary: true, keepHeaders: ['content-disposition', 'cache-control'] };
const NO_STORE = { keepHeaders: ['cache-control'] };
const q = (rest = '', comp = COMP) => `?competitionId=${comp}${rest ? `&${rest}` : ''}`;
const PREVIEW = '/api/desk/excel/preview';
const START = '/api/desk/excel/start';
const REPORT = '/api/desk/excel/report';
const enc = (o) => `choices=${encodeURIComponent(JSON.stringify(o))}`;
const HEAD = '#,Team Name,Coach Name,Coach Email,Coach Phone,Coach Password,Player Password,Player Name,Date of Birth,Gender,Age Group,Apparatus';
const rowsCsv = (n) => `${HEAD}\n${Array.from({ length: n }, (_, i) => `${i + 1},Team,Coach,c@x.test,9000000000,,,Kid Name${String.fromCharCode(97 + (i % 26))}${String.fromCharCode(97 + Math.floor(i / 26))},2015-01-01,Male,,Pole`).join('\n')}\n`;

// the answers the admin gives to the first preview: the look-alike coach is a new one, Neha Shah is the player on file
const Q = (n) => `64a00000000000000000002${n}`;
const ANSWERS = { c: { 'cyra.new@x.io': 'new' }, m: { 5: Q(0), 6: 'new' }, d: [18] };
const choices = enc(ANSWERS);

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  // ---- the request
  ad('preview: no competition', 'POST', PREVIEW, { ...file('bulk-teams.xlsx'), ...NO_STORE }),
  ad('preview: not an id', 'POST', `${PREVIEW}?competitionId=nope`, file('bulk-teams.xlsx')),
  ad('preview: answers that are not JSON', 'POST', `${PREVIEW}${q('choices=%7Bnot')}`, file('bulk-teams.xlsx')),
  ad('preview: answers that are too long', 'POST', `${PREVIEW}${q(`choices=${encodeURIComponent(JSON.stringify({ c: { x: 'y'.repeat(7000) } }))}`)}`, file('bulk-teams.xlsx')),
  ad('preview: a fingerprint that is not hex', 'POST', `${START}${q('expect=xyz')}`, file('bulk-teams.xlsx')),
  ad('preview: other fields too long', 'POST', `${START}${q(`team=${'a'.repeat(255)}&fileName=${'b'.repeat(201)}`)}`, file('bulk-teams.xlsx')),
  ad('preview: no file', 'POST', `${PREVIEW}${q()}`, { raw: { type: XLSX, base64: '' } }),
  ad('preview: JSON is not a file', 'POST', `${PREVIEW}${q()}`, { body: { file: 'x' } }),
  cy('preview: a coach may not', 'POST', `${PREVIEW}${q()}`, file('bulk-teams.xlsx')),
  { name: 'preview: signed out', actor: 'anon', method: 'POST', path: `${PREVIEW}${q()}`, ...file('bulk-teams.xlsx') },
  ad('preview: a meet that is not hers', 'POST', `${PREVIEW}${q('', COMP_B)}`, file('bulk-teams.xlsx')),
  ad('preview: a meet that has ended', 'POST', `${PREVIEW}${q('', COMP_C)}`, file('bulk-teams.xlsx')),
  ad('preview: a meet not taking entries yet', 'POST', `${PREVIEW}${q('', COMP_N)}`, file('bulk-teams.xlsx')),
  ad('preview: a meet that does not exist', 'POST', `${PREVIEW}${q('', '64c00000000000000000ee09')}`, file('bulk-teams.xlsx')),
  su('preview: the Super Admin on an ended meet is still told it takes no entries', 'POST', `${PREVIEW}${q('', COMP_C)}`, file('bulk-teams.xlsx')),
  // ---- the file
  ad('preview: headings only', 'POST', `${PREVIEW}${q()}`, file('flat-empty.xlsx')),
  ad('preview: a column missing', 'POST', `${PREVIEW}${q()}`, file('flat-missing-phone.xlsx')),
  ad('preview: more than 20 teams', 'POST', `${PREVIEW}${q()}`, file('bulk-21-teams.xlsx')),
  ad('preview: more than 200 rows', 'POST', `${PREVIEW}${q()}`, csv(rowsCsv(201))),
  ad('preview: 200 rows is the limit', 'POST', `${PREVIEW}${q()}`, csv(rowsCsv(200))),
  ad('preview: a CSV', 'POST', `${PREVIEW}${q()}`, csv(`${HEAD}\n1,Tigers,Cy Coach,coach@x.test,9000000001,,,"Zed, Jr One",2015-03-03,Male,,Pole\n`)),
  ad('preview: the old two-sheet template', 'POST', `${PREVIEW}${q()}`, file('good.xlsx')),
  ad('preview: the old template again', 'POST', `${PREVIEW}${q()}`, file('again.xlsx')),
  // ---- a sheet of teams
  ad('preview: the sheet (writes nothing)', 'POST', `${PREVIEW}${q()}`, { ...file('bulk-teams.xlsx'), ...NO_STORE }),
  ad('preview: with the admin\'s answers', 'POST', `${PREVIEW}${q(choices)}`, file('bulk-teams.xlsx')),
  ad('preview: answers that are nonsense are dropped', 'POST', `${PREVIEW}${q(enc({ c: { 'X@Y.COM': 'nope', 'CYRA.NEW@X.IO': C(3) }, m: { a: 'b', 5: 'zzz', 6: P(6) }, d: ['1', 'x', 2.5, 18] }))}`, file('bulk-teams.xlsx')),
  su('preview: the Super Admin', 'POST', `${PREVIEW}${q(choices)}`, file('bulk-teams.xlsx')),
  ad('report: the sheet as a workbook, no passwords', 'POST', `${REPORT}${q(choices)}`, { ...file('bulk-teams.xlsx'), ...BIN }),
  ad('report: no file', 'POST', `${REPORT}${q()}`, { raw: { type: XLSX, base64: '' } }),
  cy('report: a coach may not', 'POST', `${REPORT}${q()}`, file('bulk-teams.xlsx')),
  // ---- the import
  ad('start: a fingerprint that is no longer true', 'POST', `${START}${q(`${choices}&expect=0123456789abcdef0123456789abcdef`)}`, file('bulk-teams.xlsx')),
  ad('start: a team that is not in the sheet', 'POST', `${START}${q(`${choices}&team=nobody@x.test`)}`, file('bulk-teams.xlsx')),
  cy('start: a coach may not', 'POST', `${START}${q()}`, file('bulk-teams.xlsx')),
  ad('start: a team waiting for the admin\'s answer', 'POST', `${START}${q('team=cyra.new@x.io')}`, file('bulk-teams.xlsx')),
  ad('start: not an id', 'POST', `${START}?competitionId=nope`, file('bulk-teams.xlsx')),
  ad('start: no file', 'POST', `${START}${q()}`, { raw: { type: XLSX, base64: '' } }),
  ad('start: the preview the admin confirms', 'POST', `${PREVIEW}${q(choices)}`, file('bulk-teams.xlsx')),
  ad('start: confirm it (coaches, teams, entries and forms)', 'POST', `${START}${q(`${choices}&expect=<body:start: the preview the admin confirms|data.fingerprint>&fileName=Teams%20%3Cmay%3E.xlsx`)}`, { ...file('bulk-teams.xlsx'), ...NO_STORE }),
  ad('start: confirm it again (nobody is added twice)', 'POST', `${START}${q(choices)}`, file('bulk-teams.xlsx')),
  // a created coach's id is in the fingerprint, and it differs from run to run
  ad('preview: after the import', 'POST', `${PREVIEW}${q(choices)}`, { ...file('bulk-teams.xlsx'), maskNumbers: ['fingerprint'] }),
  ad('preview: the same athlete, written differently', 'POST', `${PREVIEW}${q()}`, file('bulk-again.xlsx')),
  ad('start: nothing to add', 'POST', `${START}${q()}`, file('bulk-again.xlsx')),
  // the submitted team is unlocked, then its sheet team is imported alone
  ad('unlock: Hawks', 'POST', '/api/desk/teams/unlock', { body: { competitionId: COMP, coachId: C(3), reason: 'Two more players came' } }),
  ad('start: one team, after its unlock', 'POST', `${START}${q(`${choices}&team=C3@X.TEST`)}`, file('bulk-teams.xlsx')),
  su('start: the Super Admin imports the sheet again', 'POST', `${START}${q(choices)}`, file('bulk-teams.xlsx')),
  ad('report: after the import', 'POST', `${REPORT}${q(choices)}`, { ...file('bulk-teams.xlsx'), ...BIN }),
];

recordSteps({
  label: 'deskexcel',
  script: 'deskexcel.js',
  out: OUT,
  mongoPort: 27222,
  nodePort: 5195,
  db: 'twin_test_deskexcel_e2e',
  collections: ['coaches', 'teams', 'competitions', 'walkinregistrations', 'players', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
  unorderedDocs: ['auditlogs'],
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
