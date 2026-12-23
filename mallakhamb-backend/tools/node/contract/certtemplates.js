#!/usr/bin/env node
'use strict';
/**
 * Certificate template library oracle (sync decb4c0, certificates part 3a): Node's real server in production
 * (contract/login.js's settings) answering the Super Admin's /api/superadmin/certificates/catalogue and /templates
 * routes: the editor's catalogue, the list, an upload (a PDF, a PNG or a JPEG, sniffed; an image becomes an A4-wide page;
 * the text layer proposes the fields), get, the stored PDF, saving the fields (checked against the catalogue and the page),
 * rename, the sample certificates (preview, with the boxes drawn or the editor's unsaved fields), verify (draft -> verified,
 * locked, one History row), duplicate and archive; who may reach them, the validators and the refusals:
 * contract/certtemplates.json. The PDFs a reply carries are recorded as bytes; the replay compares what they show
 * (page size, text with its place and colour, lines, images), not the bytes. A stored `pdf` is shown as the upload's
 * sha256 when it is the very file, else `<generated pdf>`.
 *
 * Seeded templates carry contract/certs/blank-a4.pdf (580 bytes); the real template (encouragement.pdf, Node's own test
 * fixture) is uploaded.
 *
 *   node contract/certtemplates.js [--check]
 */
const path = require('node:path');
const fs = require('node:fs');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certtemplates.json');
const BLANK = fs.readFileSync(path.join(__dirname, '..', '..', '..', 'contract', 'certs', 'blank-a4.pdf'));
const BLANK_SHA = crypto.createHash('sha256').update(BLANK).digest('hex');
const DAY = 864e5;
const tid = (n) => `64d00000000000000000000${n}`;
const MISSING = '64d0000000000000000000ff';
const mid = (n) => `64e00000000000000000000${n}`;

const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms) });
const rect = (x, y, w, h) => ({ x, y, w, h });
/** A text field as Mongoose stores it: every default filled. */
const textField = (key, bind, label, r, extra = {}) => ({ key, type: 'text', bind, label, rect: r, font: 'poppins-600', size: 28, minSize: 12, align: 'left', case: 'title', color: '#2E2A7A', mode: 'strike', multi: false, whenNoMatch: 'strike-all', thickness: 2, ...extra });
const choiceField = (key, bind, label, options, extra = {}) => ({ key, type: 'choice', bind, label, font: 'poppins-600', size: 28, minSize: 12, align: 'left', case: 'title', color: '#2E2A7A', mode: 'strike', multi: false, whenNoMatch: 'strike-all', thickness: 2, options, ...extra });
const GENDER = (extra) => choiceField('gender', 'entry.gender', 'Gender', [{ label: "Men's", value: 'Male', rect: rect(100, 600, 50, 20) }, { label: "Women's", value: 'Female', rect: rect(160, 600, 70, 20) }], extra);
const APPARATUS = (extra) => choiceField('apparatus', 'entry.apparatus', 'Apparatus', [
  { label: 'Pole', value: 'Pole Mallakhamb', rect: rect(100, 560, 40, 20) }, { label: 'Rope', value: 'Rope Mallakhamb', rect: rect(150, 560, 40, 20) }, { label: 'Hanging', value: 'Hanging Mallakhamb', rect: rect(200, 560, 60, 20) }], { multi: true, ...extra });

function template(n, name, status, extra = {}) {
  return {
    _id: L.oid(tid(n)), name, version: 1, parent: null, status,
    source: { kind: 'pdf', fileName: 'blank.pdf', contentType: 'application/pdf', sha256: BLANK_SHA, size: BLANK.length },
    pdf: { $binary: { base64: BLANK.toString('base64'), subType: '00' } },
    page: { width: 595.28, height: 841.89 }, detectedBy: 'manual', fields: [], createdBy: null, verifiedBy: null, verifiedAt: null,
    ...at((10 - n) * DAY), __v: 0, ...extra,
  };
}

function seed() {
  const s = L.accounts();
  const verified = { verifiedBy: L.oid('64a0000000000000000000a2'), verifiedAt: L.date(L.NOW - 5 * DAY) };
  s.certificatetemplates = [
    template(1, 'Draft sample', 'draft'),
    template(2, 'Verified sample', 'verified', { fields: [textField('name', 'player.fullName', 'Player name', rect(100, 700, 400, 40)), GENDER(), APPARATUS()], detectedBy: 'text-layer', ...verified }),
    template(3, 'Old template', 'archived', verified),
    template(4, 'Verified, never used', 'verified', { fields: [textField('name', 'player.fullName', 'Player name', rect(100, 700, 400, 40))], ...verified }),
    template(5, 'Verified, off in its meet', 'verified', { fields: [textField('name', 'player.fullName', 'Player name', rect(100, 700, 400, 40))], ...verified }),
    template(6, 'Draft (v2)', 'draft', { version: 2, parent: L.oid(tid(4)) }),
  ];
  const meet = (n, template, enabled, code) => ({ _id: L.oid(mid(n)), competition: L.oid(`64c0000000000000000000a${n}`), enabled, template: L.oid(tid(template)), publicCode: code, paused: false, nextNumber: 1, enabledAt: null, updatedBy: null, reconciledAt: null, ...at(DAY), __v: 0 });
  s.certificatemeets = [meet(1, 2, true, 'meet-one'), meet(2, 5, false, 'meet-two'), meet(3, 5, false, 'meet-three')];
  return s;
}

const sa = (name, method, p, extra = {}) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...extra });
const ad = (name, method, p, extra = {}) => ({ name, actor: 'ada', method, path: p, userType: 'admin', ...extra });
const anon = (name, method, p, extra = {}) => ({ name, actor: 'anon', method, path: p, ...extra });
const BASE = '/api/superadmin/certificates';
const TPL = `${BASE}/templates`;
const one = (n, rest = '') => `${TPL}/${tid(n)}${rest}`;
const file = (name, type, extra = {}) => ({ raw: { type, file: `certs/${name}`, ...extra } });
const PDF = 'application/pdf';
const PDF_HEADERS = { binary: true, keepHeaders: ['content-disposition', 'cache-control', 'x-robots-tag', 'x-certificate-warnings'] };
const json = (body) => ({ body });

const text = (extra = {}) => ({ key: 'name', bind: 'player.fullName', label: 'Player name', rect: rect(100, 500, 300, 40), ...extra });
const gender = (extra = {}) => ({ key: 'gender', bind: 'entry.gender', label: 'Gender', options: [{ label: "Men's", value: 'Male', rect: rect(100, 450, 50, 20) }, { label: "Women's", value: 'Female', rect: rect(160, 450, 70, 20) }], ...extra });
const apparatus = (extra = {}) => ({ key: 'apparatus', bind: 'entry.apparatus', label: 'Apparatus', options: [{ label: 'Pole', value: 'Pole Mallakhamb', rect: rect(100, 400, 40, 20) }, { label: 'Rope', value: 'Rope Mallakhamb', rect: rect(150, 400, 40, 20) }, { label: 'Hanging', value: 'Hanging Mallakhamb', rect: rect(200, 400, 60, 20) }], ...extra });
const everything = [
  text({ font: 'poppins-700', size: 30, minSize: 14, align: 'center', case: 'upper', color: '#112233' }),
  { key: 'team', bind: 'team.name', label: 'Team', rect: rect(100, 450, 120, 30), font: 'noto-400', size: 24, align: 'right', case: 'as-is', color: '#AA0000' },
  { key: 'comp', bind: 'competition.name', rect: rect(100, 300, 400, 30), font: 'poppins-400', size: 18, case: 'title' },
  { key: 'dates', bind: 'competition.dates', label: 'Dates', rect: rect(100, 250, 400, 30), size: 16, align: 'center' },
  { key: 'place', bind: 'competition.place', rect: rect(100, 200, 200, 30), font: 'noto-700', size: 16, color: '#00AA00' },
  { key: 'age', bind: 'entry.ageGroup', rect: rect(310, 200, 100, 30), font: 'poppins-500' },
  { key: 'coach', bind: 'coach.fullName', rect: rect(100, 150, 300, 30), case: 'upper', align: 'center' },
  { key: 'first', bind: 'player.firstName', rect: rect(100, 100, 100, 30) },
  { key: 'last', bind: 'player.lastName', rect: rect(210, 100, 100, 30), case: 'upper' },
  { key: 'num', bind: 'certificate.number', rect: rect(320, 100, 100, 30) },
  { key: 'issued', bind: 'issue.date', rect: rect(430, 100, 150, 30), size: 12 },
  gender({ mode: 'circle', color: '#0000AA' }),
  apparatus({ mode: 'tick', thickness: 1.5 }),
];

const STEPS = [
  { name: 'super admin: signs in', actor: 'sam', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'ada', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  // ---- who may reach the library
  ad('admin: the catalogue refused', 'GET', `${BASE}/catalogue`),
  ad('admin: the list refused', 'GET', TPL),
  ad('admin: an upload refused', 'POST', TPL, file('blank-a4.pdf', PDF)),
  ad('admin: a template refused', 'GET', one(1)),
  ad('admin: its PDF refused', 'GET', one(1, '/pdf')),
  ad('admin: a save refused', 'PUT', one(1), json({ name: 'x' })),
  ad('admin: a rename refused', 'POST', one(1, '/rename'), json({ name: 'x' })),
  ad('admin: a preview refused', 'POST', one(1, '/preview'), json({})),
  ad('admin: verify refused', 'POST', one(1, '/verify'), json({})),
  ad('admin: duplicate refused', 'POST', one(1, '/duplicate'), json({})),
  ad('admin: delete refused', 'DELETE', one(1)),
  anon('signed out: the catalogue refused', 'GET', `${BASE}/catalogue`),
  anon('signed out: the list refused', 'GET', TPL),
  anon('signed out: an upload refused', 'POST', TPL, file('blank-a4.pdf', PDF)),
  anon('signed out: delete refused', 'DELETE', one(1)),
  { name: 'coach: the list refused', actor: 'anon', method: 'GET', path: TPL, userType: 'coach' },
  // ---- the catalogue and the list
  sa('catalogue', 'GET', `${BASE}/catalogue`),
  sa('list', 'GET', TPL),
  // ---- reading one
  sa('get: not an id', 'GET', `${TPL}/nope`),
  sa('get: an id that is not hex', 'GET', `${TPL}/${'z'.repeat(24)}`),
  sa('get: no such template', 'GET', `${TPL}/${MISSING}`),
  sa('get: a draft', 'GET', one(1)),
  sa('get: a verified one with its fields', 'GET', one(2)),
  sa('get: an archived one', 'GET', one(3)),
  sa('pdf: not an id', 'GET', `${TPL}/nope/pdf`),
  sa('pdf: no such template', 'GET', `${TPL}/${MISSING}/pdf`),
  sa('pdf: the stored page', 'GET', one(2, '/pdf'), PDF_HEADERS),
  // ---- uploading
  sa('upload: no file', 'POST', TPL, { raw: { type: PDF, base64: '' } }),
  sa('upload: JSON is not a file', 'POST', TPL, json({ file: 'x' })),
  sa('upload: a type that is not read', 'POST', TPL, { raw: { type: 'text/plain', base64: Buffer.from('%PDF-1.4 not read').toString('base64') } }),
  sa('upload: a text file', 'POST', TPL, { raw: { type: 'application/octet-stream', base64: Buffer.from('hello, this is not a certificate').toString('base64') } }),
  sa('upload: too short to be anything', 'POST', TPL, { raw: { type: PDF, base64: Buffer.from('%PDF').toString('base64') } }),
  sa('upload: just over 8 MB', 'POST', `${TPL}?name=Big`, file('encouragement.pdf', PDF, { pad: 8 * 1024 * 1024 - 594749 + 1000 })),
  sa('upload: far over 8 MB', 'POST', TPL, file('encouragement.pdf', PDF, { pad: 8 * 1024 * 1024 + 4096 })),
  sa('upload: a name that is too long', 'POST', `${TPL}?name=${'n'.repeat(121)}`, file('blank-a4.pdf', PDF)),
  sa('upload: a file name that is too long', 'POST', `${TPL}?fileName=${'f'.repeat(201)}`, file('blank-a4.pdf', PDF)),
  sa('upload: a name given twice', 'POST', `${TPL}?name=a&name=b`, file('blank-a4.pdf', PDF)),
  sa('upload: the real template (the text layer proposes fields)', 'POST', `${TPL}?name=Encouragement%20EN&fileName=encouragement-en-a4.pdf`, file('encouragement.pdf', PDF)),
  sa('upload: a PDF with no text', 'POST', `${TPL}?fileName=Plain%20page.PDF`, file('blank-a4.pdf', 'application/octet-stream')),
  sa('upload: two pages (the first is kept)', 'POST', `${TPL}?fileName=two.pdf`, file('two-pages.pdf', PDF)),
  sa('upload: a PNG (an A4-wide page)', 'POST', `${TPL}?name=Card&fileName=card.png`, file('card.png', 'image/png')),
  sa('upload: a JPEG', 'POST', `${TPL}?fileName=photo.jpeg`, file('photo.jpg', 'image/jpeg')),
  sa('upload: a PNG that is not one', 'POST', TPL, { raw: { type: 'image/png', base64: Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from('not a picture at all')]).toString('base64') } }),
  sa('upload: a JPEG that is not one', 'POST', TPL, { raw: { type: 'image/jpeg', base64: Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.from('not a picture at all')]).toString('base64') } }),
  sa('upload: a PDF that is not one', 'POST', TPL, { raw: { type: PDF, base64: Buffer.from('%PDF-1.4 this is only a line of text').toString('base64') } }),
  sa('upload: no name and no file name', 'POST', TPL, file('blank-a4.pdf', PDF)),
  sa('upload: a name with the extension', 'POST', `${TPL}?name=%20%20Winter%20Cert.jpg%20`, file('blank-a4.pdf', PDF)),
  sa('upload: over 2 MB (a note)', 'POST', `${TPL}?name=Heavy`, file('encouragement.pdf', PDF, { pad: 2 * 1024 * 1024 })),
  sa('list: the uploads, newest first', 'GET', TPL),
  sa('pdf: the uploaded file as it was', 'GET', `${TPL}/<body:upload: the real template (the text layer proposes fields)|data.template._id>/pdf`, { ...PDF_HEADERS, binary: false, digest: true }),
  sa('pdf: the page made from a PNG', 'GET', `${TPL}/<body:upload: a PNG (an A4-wide page)|data.template._id>/pdf`, PDF_HEADERS),
  sa('pdf: the first of two pages', 'GET', `${TPL}/<body:upload: two pages (the first is kept)|data.template._id>/pdf`, PDF_HEADERS),
  sa('pdf: the page made from a JPEG', 'GET', `${TPL}/<body:upload: a JPEG|data.template._id>/pdf`, PDF_HEADERS),
  // ---- saving
  sa('save: not an id', 'PUT', `${TPL}/nope`, json({ name: 'x' })),
  sa('save: a name that is too long', 'PUT', one(1), json({ name: 'n'.repeat(121) })),
  sa('save: a name that is not text', 'PUT', one(1), json({ name: 5 })),
  sa('save: fields that are not a list', 'PUT', one(1), json({ fields: 'many' })),
  sa('save: fields that are an object', 'PUT', one(1), json({ fields: {} })),
  sa('save: more than 30 fields', 'PUT', one(1), json({ fields: Array.from({ length: 31 }, () => text()) })),
  sa('save: no such template', 'PUT', `${TPL}/${MISSING}`, json({ name: 'x' })),
  sa('save: a verified one is locked', 'PUT', one(2), json({ name: 'x' })),
  sa('save: an archived one is locked', 'PUT', one(3), json({ fields: [] })),
  sa('save: nothing to change', 'PUT', one(1), json({})),
  sa('save: a blank name', 'PUT', one(1), json({ name: '   ' })),
  sa('save: a field with an unknown value', 'PUT', one(1), json({ fields: [text({ bind: 'player.age' })] })),
  sa('save: a field with no value named', 'PUT', one(1), json({ fields: [{ key: 'x', rect: rect(1, 1, 10, 10) }] })),
  sa('save: a box that is missing', 'PUT', one(1), json({ fields: [text({ rect: undefined })] })),
  sa('save: a box with a missing side', 'PUT', one(1), json({ fields: [text({ rect: { x: 10, y: 10, w: 50 } })] })),
  sa('save: a box that is too small', 'PUT', one(1), json({ fields: [text({ rect: rect(10, 10, 0.5, 20) })] })),
  sa('save: a box outside the page', 'PUT', one(1), json({ fields: [text({ rect: rect(500, 10, 200, 20) })] })),
  sa('save: a box above the page', 'PUT', one(1), json({ fields: [text({ rect: rect(10, 830, 20, 20) })] })),
  sa('save: a box that is not a number', 'PUT', one(1), json({ fields: [text({ rect: rect('a', 10, 20, 20) })] })),
  sa('save: a choice option that is not allowed', 'PUT', one(1), json({ fields: [gender({ options: [{ label: 'Boys', value: 'Boys', rect: rect(10, 10, 20, 20) }] })] })),
  sa('save: a choice with no options', 'PUT', one(1), json({ fields: [gender({ options: [] })] })),
  sa('save: a choice with options left out', 'PUT', one(1), json({ fields: [gender({ options: undefined })] })),
  sa('save: an option with its box outside the page', 'PUT', one(1), json({ fields: [gender({ options: [{ value: 'Male', rect: rect(-5, 10, 20, 20) }] })] })),
  sa('save: a field that is not an object', 'PUT', one(1), json({ fields: [null] })),
  sa('save: every kind of field', 'PUT', one(1), json({ name: '  Everything  ', fields: everything })),
  sa('save: the same again (nothing changes)', 'PUT', one(1), json({ fields: everything })),
  sa('save: keys made unique, clamped sizes, odd values mended', 'PUT', one(6), json({ fields: [
    text({ key: 'a b/c!', size: 500, minSize: 900, font: 'comic', align: 'middle', case: 'shout', color: 'red', label: 'L'.repeat(80) }),
    text({ key: 'a b/c!', size: 2, rect: rect(10.04, 10.05, 100.06, 20.949), minSize: 'x' }),
    text({ key: '', bind: 'team.name', size: '40', color: '#abcdef' }),
    text({ key: 'k'.repeat(60), bind: 'coach.fullName' }),
    gender({ mode: 'sideways', whenNoMatch: 'leave', thickness: 99, multi: true, options: [{ value: 'Male', rect: rect(100, 450, 50, 20) }, { label: 'W'.repeat(60), value: 'Female', rect: rect(160, 450, 70, 20) }] }),
    apparatus({ thickness: 0.1, key: 'gender', multi: false }),
  ] })),
  sa('get: after the saves', 'GET', one(1)),
  sa('get: the one with its keys mended', 'GET', one(6)),
  sa('save: a field list emptied again', 'PUT', one(6), json({ fields: [] })),
  // ---- renaming
  sa('rename: not an id', 'POST', `${TPL}/nope/rename`, json({ name: 'x' })),
  sa('rename: no name', 'POST', one(1, '/rename'), json({})),
  sa('rename: a name that is not text', 'POST', one(1, '/rename'), json({ name: ['a'] })),
  sa('rename: an empty name', 'POST', one(1, '/rename'), json({ name: '' })),
  sa('rename: a name that is too long', 'POST', one(1, '/rename'), json({ name: 'n'.repeat(121) })),
  sa('rename: only spaces', 'POST', one(1, '/rename'), json({ name: '    ' })),
  sa('rename: no such template', 'POST', `${TPL}/${MISSING}/rename`, json({ name: 'x' })),
  sa('rename: a draft', 'POST', one(1, '/rename'), json({ name: '  Renamed draft  ' })),
  sa('rename: a verified one (allowed)', 'POST', one(4, '/rename'), json({ name: 'Renamed verified' })),
  sa('rename: letters, quotes and a tick', 'POST', one(2, '/rename'), json({ name: 'Élan "Gold" ✓ 日本 Nair' })),
  sa('pdf: its download name', 'GET', one(2, '/pdf'), PDF_HEADERS),
  sa('rename: an archived one (allowed)', 'POST', one(3, '/rename'), json({ name: 'Renamed archived' })),
  // ---- the sample certificates
  sa('preview: not an id', 'POST', `${TPL}/nope/preview`, json({})),
  sa('preview: fields that are not a list', 'POST', one(1, '/preview'), json({ fields: 5 })),
  sa('preview: more than 30 fields', 'POST', one(1, '/preview'), json({ fields: Array.from({ length: 31 }, () => text()) })),
  sa('preview: outline that is not a boolean', 'POST', one(1, '/preview'), json({ outline: 'maybe' })),
  sa('preview: a longest name that is too long', 'POST', one(1, '/preview'), json({ longestName: 'n'.repeat(121) })),
  sa('preview: a longest name that is not text', 'POST', one(1, '/preview'), json({ longestName: 7 })),
  sa('preview: no such template', 'POST', `${TPL}/${MISSING}/preview`, json({})),
  sa('preview: unsaved fields that are wrong', 'POST', one(1, '/preview'), json({ fields: [text({ bind: 'nope' })] })),
  sa('preview: a template with no fields', 'POST', one(6, '/preview'), { ...json({}), ...PDF_HEADERS }),
  sa('preview: the stored fields of a verified one', 'POST', one(2, '/preview'), { ...json({}), ...PDF_HEADERS }),
  sa('preview: every kind of field, boxes drawn', 'POST', one(1, '/preview'), { ...json({ fields: everything, outline: true }), ...PDF_HEADERS }),
  sa('preview: outline as the text false (it is truthy)', 'POST', one(2, '/preview'), { ...json({ outline: 'false' }), ...PDF_HEADERS }),
  sa('preview: boxes as a number (truthy)', 'POST', one(2, '/preview'), { ...json({ outline: 1 }), ...PDF_HEADERS }),
  sa('preview: outline false', 'POST', one(2, '/preview'), { ...json({ outline: false }), ...PDF_HEADERS }),
  sa('preview: the longest name', 'POST', one(2, '/preview'), { ...json({ longestName: 'Bhaskaracharya Venkatasubramanian Raghunathan-Iyer' }), ...PDF_HEADERS }),
  sa('preview: a name too long for its box (warnings)', 'POST', one(1, '/preview'), { ...json({ fields: [text({ rect: rect(100, 500, 60, 40), size: 40, minSize: 30 })], longestName: 'Bhaskaracharya Venkatasubramanian Raghunathan-Iyer' }), ...PDF_HEADERS }),
  sa('preview: leave the options alone when nothing matches', 'POST', one(1, '/preview'), { ...json({ fields: [gender({ whenNoMatch: 'leave' }), apparatus({ whenNoMatch: 'leave', mode: 'circle' })] }), ...PDF_HEADERS }),
  sa('preview: a name with letters the font lacks', 'POST', one(1, '/preview'), { ...json({ fields: [text({ case: 'as-is', size: 24 })], longestName: 'Åsa Ünal Ωmega 名前 Nair' }), ...PDF_HEADERS }),
  sa('preview: a template made from a PNG', 'POST', `${TPL}/<body:upload: a PNG (an A4-wide page)|data.template._id>/preview`, { ...json({ fields: [text({ rect: rect(20, 100, 250, 30) })] }), ...PDF_HEADERS }),
  // ---- verifying
  sa('verify: not an id', 'POST', `${TPL}/nope/verify`, json({})),
  sa('verify: no such template', 'POST', `${TPL}/${MISSING}/verify`, json({})),
  sa('verify: a draft with no player name', 'POST', one(6, '/verify'), json({})),
  sa('verify: already verified', 'POST', one(2, '/verify'), json({})),
  sa('verify: an archived one', 'POST', one(3, '/verify'), json({})),
  sa('verify: a draft with a player name', 'POST', one(1, '/verify'), json({})),
  sa('verify: the same one again (locked)', 'POST', one(1, '/verify'), json({})),
  sa('save: the verified one is locked now', 'PUT', one(1), json({ name: 'again' })),
  sa('verify: the real template, after its fields are checked', 'POST', `${TPL}/<body:upload: the real template (the text layer proposes fields)|data.template._id>/verify`, json({})),
  // ---- duplicating
  sa('duplicate: not an id', 'POST', `${TPL}/nope/duplicate`, json({})),
  sa('duplicate: no such template', 'POST', `${TPL}/${MISSING}/duplicate`, json({})),
  sa('duplicate: a verified one (a new draft, version 2)', 'POST', one(2, '/duplicate'), json({})),
  sa('duplicate: a draft with (v2) in its name', 'POST', one(6, '/duplicate'), json({})),
  sa('duplicate: the copy of a copy', 'POST', `${TPL}/<body:duplicate: a verified one (a new draft, version 2)|data._id>/duplicate`, json({})),
  sa('duplicate: an archived one', 'POST', one(3, '/duplicate'), json({})),
  sa('duplicate: one made from an image', 'POST', `${TPL}/<body:upload: a PNG (an A4-wide page)|data.template._id>/duplicate`, json({})),
  sa('pdf: the copy keeps the page', 'GET', `${TPL}/<body:duplicate: one made from an image|data._id>/pdf`, PDF_HEADERS),
  sa('save: the copy is editable', 'PUT', `${TPL}/<body:duplicate: a verified one (a new draft, version 2)|data._id>`, json({ name: 'Edited copy' })),
  // ---- archiving
  sa('delete: not an id', 'DELETE', `${TPL}/nope`),
  sa('delete: no such template', 'DELETE', `${TPL}/${MISSING}`),
  sa('delete: used by a meet with certificates on', 'DELETE', one(2)),
  sa('delete: used by meets that are off', 'DELETE', one(5)),
  sa('delete: a verified one nobody uses', 'DELETE', one(4)),
  sa('delete: an archived one again', 'DELETE', one(4)),
  sa('delete: a draft', 'DELETE', one(6)),
  sa('get: the archived draft', 'GET', one(6)),
  sa('list: the archived ones are gone, meets counted', 'GET', TPL),
  sa('verify: the archived draft is refused', 'POST', one(6, '/verify'), json({})),
];

recordSteps({
  label: 'certtemplates',
  script: 'certtemplates.js',
  out: OUT,
  mongoPort: 27230,
  nodePort: 5205,
  db: 'twin_test_certtemplates_e2e',
  collections: ['certificatetemplates', 'certificatemeets', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
  maskPdfs: true,
  unorderedDocs: ['auditlogs'],
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
