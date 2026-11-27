#!/usr/bin/env node
'use strict';
/**
 * Competition scope and lock oracle (K57): Node's validateCompetitionContext, requireCompetitionAccess and
 * requireUnlockedCompetition, run on fake requests with stub repositories (ids cast as Mongoose casts them, so a bad
 * one is a real CastError) and a pinned clock, errors through Node's errorHandler in production:
 * contract/competition.json.
 *
 *   node contract/competition.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { requireServer } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'competition.json');
const NOW = Date.UTC(2026, 11, 13, 18, 30, 0); // 2026-12-13T18:30:00Z, the second day of the December meet

const RealDate = Date;
class PinnedDate extends RealDate {
  constructor(...args) { if (args.length === 0) super(NOW); else super(...args); }
  static now() { return NOW; }
}
global.Date = PinnedDate;
process.env.NODE_ENV = 'production';

const mongoose = requireServer('node_modules/mongoose', { allowMongoose: true });
const scope = requireServer('src/middleware/competition-context.middleware.js', { allowMongoose: true });
const lockModule = requireServer('src/middleware/competition-lock.middleware.js', { allowMongoose: true });
const { errorHandler } = requireServer('src/middleware/error.middleware.js');

const C = {
  open: '64c000000000000000000001', closed: '64c000000000000000000002', today: '64c000000000000000000003', noEnd: '64c000000000000000000004',
  stringEnd: '64c000000000000000000005', yesterday: '64c000000000000000000006', unnamed: '64c000000000000000000007', missing: '64c0000000000000000000ff',
};
const COMPETITIONS = {
  [C.open]: { _id: C.open, name: 'State Open', endDate: new RealDate(Date.UTC(2026, 11, 20)), status: 'ongoing' },
  [C.closed]: { _id: C.closed, name: 'District Meet', endDate: new RealDate(Date.UTC(2026, 10, 1)), status: 'completed' },
  [C.today]: { _id: C.today, name: 'Today Cup', endDate: new RealDate(Date.UTC(2026, 11, 13, 5)), status: 'ongoing' },
  [C.noEnd]: { _id: C.noEnd, name: 'Open Ended', status: 'upcoming' },
  [C.stringEnd]: { _id: C.stringEnd, name: 'String Date', endDate: '2026-12-01', status: 'completed' },
  [C.yesterday]: { _id: C.yesterday, name: 'Yesterday "Quoted"', endDate: new RealDate(Date.UTC(2026, 11, 12, 23, 59, 59)), status: 'completed' },
  [C.unnamed]: { _id: C.unnamed, endDate: new RealDate(Date.UTC(2026, 0, 1)) },
};
/** Mongoose's findById: cast to ObjectId first. */
function findById(docs) {
  return async (id) => {
    const value = id && id._id !== undefined ? id._id : id;
    if (value == null) return null;
    if (!mongoose.isValidObjectId(value) || (typeof value === 'string' && !/^[0-9a-fA-F]{24}$/.test(value))) {
      throw new mongoose.Error.CastError('ObjectId', value, '_id');
    }
    return docs[String(value)] || null;
  };
}
const container = { resolve(name) {
  if (name === 'competitionRepository') return { findById: findById(COMPETITIONS) };
  if (name === 'scoreRepository') return { findById: findById({}) };
  if (name === 'logger') return { debug() {}, info() {}, warn() {}, error() {} };
  throw new Error(name);
} };
const requireUnlocked = lockModule.createCompetitionLockGuard(container);

async function run(mw, input) {
  const req = { method: 'POST', headers: {}, params: {}, query: {}, path: '/x', originalUrl: '/x', ip: '1', get: () => undefined, ...JSON.parse(JSON.stringify(input)) };
  return new Promise((resolve) => {
    const res = {
      headersSent: false, statusCode: 200,
      status(c) { this.statusCode = c; return this; },
      json(b) { resolve({ status: this.statusCode, body: JSON.stringify(b) }); },
    };
    Promise.resolve(mw(req, res, (err) => {
      if (err) return errorHandler(err, req, res, () => {});
      resolve({ next: true, competitionId: req.competitionId === undefined ? null : req.competitionId });
    })).catch((e) => resolve({ threw: e.message }));
  });
}

const admin = (competitions, extra = {}) => ({ user: { _id: 'a1', competitions, ...extra }, userType: 'admin' });
const superadmin = { user: { _id: 's1', role: 'superadmin' }, userType: 'superadmin' };
const judge = (assignments) => ({ user: { _id: 'j1' }, userType: 'judge', judgeAssignments: assignments });
const coach = { user: { _id: 'c1' }, userType: 'coach' };

function contextCases() {
  return [
    ['admin-no-context', admin([C.open])], ['admin-current', admin([C.open], { currentCompetition: C.open })],
    ['admin-header', { ...admin([C.open]), headers: { 'x-competition-id': C.open } }], ['admin-body', { ...admin([C.open]), body: { competitionId: C.open } }],
    ['admin-query', { ...admin([C.open]), query: { competitionId: C.open } }], ['admin-not-assigned', { ...admin([C.closed]), headers: { 'x-competition-id': C.open } }],
    ['current-beats-header', { ...admin([C.open], { currentCompetition: C.open }), headers: { 'x-competition-id': C.closed } }],
    ['header-beats-body', { ...admin([C.open]), headers: { 'x-competition-id': C.open }, body: { competitionId: C.closed } }],
    ['admin-role-super_admin', { user: { _id: 'a', role: 'super_admin' }, userType: 'admin', headers: { 'x-competition-id': C.open } }],
    ['superadmin-any', { ...superadmin, headers: { 'x-competition-id': 'whatever' } }], ['coach-any', { ...coach, headers: { 'x-competition-id': 'anything' } }],
    ['judge-seat', { ...judge([{ competition: C.open, judgeType: 'Judge 1' }]), headers: { 'x-competition-id': C.open } }],
    ['judge-seat-object', { ...judge([{ competition: { _id: C.open }, judgeType: 'Scorer' }]), headers: { 'x-competition-id': C.open } }],
    ['judge-no-seat', { ...judge([{ competition: C.closed, judgeType: 'Judge 1' }]), headers: { 'x-competition-id': C.open } }],
    ['judge-no-assignments', { ...judge(undefined), headers: { 'x-competition-id': C.open } }],
    ['empty-header', { ...admin([C.open]), headers: { 'x-competition-id': '' }, query: { competitionId: C.open } }],
    ['query-array', { ...admin([C.open]), query: { competitionId: [C.open, C.closed] } }], ['body-array', { ...admin([C.open]), body: [C.open] }],
    ['admin-no-competitions', { user: { _id: 'a' }, userType: 'admin', headers: { 'x-competition-id': C.open } }],
    ['admin-uppercase-type', { user: { _id: 'a', competitions: [] }, userType: 'ADMIN', headers: { 'x-competition-id': C.open } }],
    ['no-user', { headers: { 'x-competition-id': C.open } }],
  ].map(([name, input]) => ({ name, input }));
}

function accessCases() {
  return [
    ['param-assigned', { param: 'competitionId' }, { ...admin([C.open]), params: { competitionId: C.open } }],
    ['param-not-assigned', { param: 'competitionId' }, { ...admin([C.closed]), params: { competitionId: C.open } }],
    ['param-missing', { param: 'competitionId' }, admin([C.closed])], ['query-assigned', { query: 'competition' }, { ...admin([C.open]), query: { competition: C.open } }],
    ['query-not-assigned', { query: 'competition' }, { ...admin([]), query: { competition: C.open } }], ['superadmin', { param: 'competitionId' }, { ...superadmin, params: { competitionId: C.open } }],
    ['coach', { query: 'competition' }, { ...coach, query: { competition: C.open } }],
  ].map(([name, options, input]) => ({ name, options, input }));
}

function lockCases() {
  const w = (id, extra = {}) => ({ ...admin([id]), competitionId: id, ...extra });
  return [
    ['open', {}, w(C.open)], ['closed', {}, w(C.closed)], ['today', {}, w(C.today)], ['yesterday', {}, w(C.yesterday)], ['no-end-date', {}, w(C.noEnd)],
    ['string-end-date', {}, w(C.stringEnd)], ['unnamed', {}, w(C.unnamed)], ['missing', {}, w(C.missing)], ['get-closed', {}, w(C.closed, { method: 'GET' })],
    ['head-closed', {}, w(C.closed, { method: 'HEAD' })], ['options-closed', {}, w(C.closed, { method: 'OPTIONS' })], ['delete-closed', {}, w(C.closed, { method: 'DELETE' })],
    ['superadmin-closed', {}, { ...superadmin, competitionId: C.closed }], ['admin-role-superadmin', {}, { user: { role: 'superadmin' }, userType: 'admin', competitionId: C.closed }],
    ['no-competition', {}, { ...admin([]) }], ['bad-id', {}, w('not-an-id')], ['numeric-id', {}, { ...admin([]), body: { competitionId: 12345 } }],
    ['param', { param: 'id' }, { ...admin([]), params: { id: C.closed } }], ['param-empty-falls-back', { param: 'id' }, { ...admin([]), params: {}, query: { competition: C.closed } }],
    ['query-competition', {}, { ...admin([]), query: { competition: C.closed } }], ['query-competitionId', {}, { ...admin([]), query: { competitionId: C.closed } }],
    ['body-competition', {}, { ...admin([]), body: { competition: C.closed } }], ['user-competition-object', {}, { user: { competition: { _id: C.closed } }, userType: 'coach' }],
    ['user-competition', {}, { user: { competition: C.closed }, userType: 'player' }], ['user-current', {}, { user: { currentCompetition: C.closed }, userType: 'coach' }],
    ['judge-assignment', {}, { ...judge([{ competition: C.closed }]) }], ['req-beats-query', {}, { ...w(C.open), query: { competition: C.closed } }],
    ['query-array', {}, { ...admin([]), query: { competition: [C.closed, C.open] } }],
  ].map(([name, options, input]) => ({ name, options, input }));
}

async function build() {
  console.warn = console.error = console.info = () => {}; // errorHandler logs to the console when req.logger is unset
  const out = { about: 'Generated by tools/node/contract/competition.js from Node (competition-context and competition-lock middleware) with a pinned clock; do not edit.', now: NOW, competitions: COMPETITIONS, context: [], access: [], lock: [] };
  for (const c of contextCases()) out.context.push({ ...c, outcome: await run(scope.validateCompetitionContext, c.input) });
  for (const c of accessCases()) out.access.push({ ...c, outcome: await run(scope.requireCompetitionAccess(c.options), c.input) });
  for (const c of lockCases()) out.lock.push({ ...c, outcome: await run(requireUnlocked(c.options), c.input) });
  return out;
}

if (require.main === module) {
  build().then((json) => {
    const text = `${JSON.stringify(json, null, 1)}\n`;
    if (process.argv.includes('--check')) {
      if (fs.readFileSync(OUT, 'utf8') !== text) { console.error('contract/competition.json differs from what Node answers now'); process.exitCode = 1; } else console.log('competition: up to date');
    } else {
      fs.writeFileSync(OUT, text);
      console.log(`competition: ${json.context.length} context, ${json.access.length} access, ${json.lock.length} lock vectors`);
    }
    setTimeout(() => process.exit(process.exitCode || 0), 10);
  }).catch((e) => { console.error(e); process.exit(1); });
}
module.exports = { build };
