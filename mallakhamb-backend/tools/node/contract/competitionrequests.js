#!/usr/bin/env node
'use strict';
/**
 * Competition requests (re-sync 46781c7): Node's real server in production (contract/login.js's settings), mail
 * captured, two owners to alert: the public form (its checks in order, the hidden field, a taken name, too many waiting,
 * the owners' alert and its daily limit, the limiter that does not count a refused form), the Super Admin's list,
 * approvals (a new Admin account, an existing one, none, a half-finished approval) and rejections; and the nearby-place
 * lookup switched off: contract/competitionrequests.json.
 *
 *   node contract/competitionrequests.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const DAY = 864e5;
const HOUR = 36e5;
const FORM = '/api/public/competition-requests';
const SA = '/api/superadmin/competition-requests';
const rid = (n) => `64b0000000000000000000${n}`;
const aid = (n) => `64a0000000000000000000a${n}`;
const iso = (ms) => new Date(L.NOW + ms).toISOString();

/** A request as the form stores it. */
function stored(n, name, email, extra = {}, competition = {}, agoMs = Number(n) * HOUR) {
  return {
    _id: L.oid(rid(n)),
    requester: { name: 'Omkar Organiser', organisation: 'Nashik Mandal', email, phone: '+91 98200-00000', message: '' },
    competition: {
      name, level: 'district', place: 'Nashik', startDate: L.date(L.NOW + 40 * DAY), endDate: L.date(L.NOW + 41 * DAY), playerFee: 400,
      apparatusFees: { 'Pole Mallakhamb': 100 }, maxTeamSize: 6, competitionTypes: ['competition_1'],
      apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb', 'Rope Mallakhamb'], Female: ['Pole Mallakhamb'] } },
      ageGroups: [{ gender: 'Male', ageGroup: 'Under12' }], description: 'A meet', year: new Date(L.NOW + 40 * DAY).getUTCFullYear(),
      apparatusConfig: { competition_1: ['Pole Mallakhamb', 'Rope Mallakhamb'] }, ...competition,
    },
    status: 'pending', decidedBy: null, decidedAt: null, rejectReason: null,
    createdAt: L.date(L.NOW - 30 * DAY - agoMs), updatedAt: L.date(L.NOW - 30 * DAY - agoMs), __v: 0, ...extra,
  };
}

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins.push({ _id: L.oid(aid(6)), name: 'Bea Admin', email: 'bea@x.test', password: L.hash('Admin-Pass-4'), role: 'admin', isActive: true, competitions: [], ...at(DAY) });
  s.admins.push({ _id: L.oid(aid(7)), name: 'Off Admin', email: 'off@x.test', password: L.hash('Admin-Pass-5'), role: 'admin', isActive: false, competitions: [], ...at(DAY) });
  const meet = (id, name, extra = {}) => ({
    _id: L.oid(id), name, level: 'district', place: 'Nashik', year: new Date(L.NOW + 40 * DAY).getUTCFullYear(), startDate: L.date(L.NOW + 40 * DAY), endDate: L.date(L.NOW + 41 * DAY),
    status: 'upcoming', competitionTypes: ['competition_1'], admins: [L.oid(aid(1))], ageGroups: [], customAgeGroups: [], registeredTeams: [],
    playerFee: 500, maxTeamSize: 6, isDeleted: false, ...at(DAY), ...extra,
  });
  s.competitions = [
    meet('64e0000000000000000000e1', 'Taken Open'),
    meet('64e0000000000000000000e2', 'Deleted Open', { isDeleted: true }),
    meet(rid('13'), 'Half Done Open'),
  ];
  const decided = (n, status, extra) => stored(n, `Old ${n}`, 'old@x.test', { status, decidedBy: L.oid(aid(2)), decidedAt: L.date(L.NOW - Number(n) * HOUR), ...extra });
  s.competitionrequests = [
    stored('10', 'New Account Open', 'organiser@x.test'),
    stored('11', 'Known Admin Open', 'bea@x.test'),
    stored('12', 'No Access Open', 'nobody@x.test'),
    stored('13', 'Half Done Open', 'bea@x.test'),
    stored('14', 'Late Open', 'late@x.test', {}, { startDate: L.date(L.NOW - DAY) }),
    stored('15', 'Taken Open', 'taken@x.test'),
    stored('16', 'Switched Off Open', 'off@x.test'),
    stored('17', 'Refused Open', 'refused@x.test'),
    stored('18', 'Waiting 1', 'busy@x.test'),
    stored('19', 'Waiting 2', 'busy@x.test'),
    stored('20', 'Waiting 3', 'busy@x.test'),
    decided('21', 'approved'),
    decided('22', 'rejected', { rejectReason: 'Too soon' }),
    // sent in the last 24 h: with the three this run sends first, 20; the next one is one too many to mail about
    ...Array.from({ length: 17 }, (_, i) => stored(String(30 + i), `Today ${i}`, 'old@x.test', { status: 'rejected', decidedBy: L.oid(aid(2)), decidedAt: L.date(L.NOW - (i + 100) * HOUR), rejectReason: 'No', createdAt: L.date(L.NOW - HOUR - i) })),
  ];
  return s;
}

const requester = { name: '  Asha\n Organiser ', organisation: 'Pune  Mandal', email: ' Asha@X.test ', phone: '+91 (98200) 00-000x', message: '  Please\ncall me.  ' };
const competition = {
  name: 'Asha  Open', level: 'district', place: ' Pune ', startDate: iso(60 * DAY), endDate: iso(61 * DAY), playerFee: '450', maxTeamSize: '4',
  competitionTypes: ['competition_1', 'competition_1'], ageGroups: [{ gender: 'Male', ageGroup: 'Under12' }, { gender: 'Female', ageGroup: 'Under12' }],
  apparatusByGender: { competition_1: { Male: ['Rope Mallakhamb', 'Pole Mallakhamb'], Female: ['Rope Mallakhamb'] } },
  apparatusFees: { 'Rope Mallakhamb': '50.5', 'Pole Mallakhamb': '', 'Chair Mallakhamb': 9 },
};
const form = (name, body, ip = '10.0.0.1') => ({ name: `form: ${name}`, actor: 'visitor', method: 'POST', path: FORM, sendHeaders: { 'X-Forwarded-For': ip }, body });
const who = (name, change) => form(name, { requester: { ...requester, ...change }, competition });
const meet = (name, change, ip) => form(name, { requester, competition: { ...competition, ...change } }, ip);
const sa = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const approve = (name, n, body = {}) => sa(`approve: ${name}`, 'POST', `${SA}/${rid(n)}/approve`, body);
const reject = (name, n, body = {}) => sa(`reject: ${name}`, 'POST', `${SA}/${rid(n)}/reject`, body);

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'nearby place: no key', actor: 'admin', method: 'POST', path: '/api/auth/nearby-place', userType: 'admin', body: { latitude: 18.5, longitude: 73.8 } },
  // ---- the form: who asks
  form('empty', {}),
  who('a blank organisation', { organisation: ' \n ' }),
  who('a long name', { name: 'n'.repeat(101) }),
  who('no email', { email: 5 }),
  who('not an email', { email: 'asha@x' }),
  who('a short phone', { phone: '98200 0000' }),
  who('a long message', { message: 'm'.repeat(1001) }),
  form('requester is a text', { requester: 'Asha', competition }),
  // ---- the form: the meet
  form('no meet', { requester }),
  meet('no start', { startDate: 'soon' }),
  meet('a start that is a number', { startDate: 1893456000000 }),
  meet('no end', { endDate: null }),
  meet('already started', { startDate: iso(0) }),
  meet('no types', { competitionTypes: [] }),
  meet('no age groups', { ageGroups: 'Under12' }),
  meet('no fee', { playerFee: '' }),
  meet('a short name', { name: ' a b'.slice(0, 2) }),
  meet('no place', { place: undefined }),
  meet('a one-letter place', { place: 'P' }),
  meet('a long description', { description: 'd'.repeat(1001) }),
  meet('a negative apparatus fee', { apparatusFees: { 'Hanging Mallakhamb': -1 } }),
  meet('a negative fee', { playerFee: -1 }),
  meet('a team size of 5', { maxTeamSize: 5 }),
  meet('no apparatus chosen', { apparatusByGender: null }),
  meet('hanging for women', { apparatusByGender: { competition_1: { Female: ['Hanging Mallakhamb'] } } }),
  meet('an unknown type', { competitionTypes: ['competition_9'] }),
  meet('two unknown types (Mongoose, by element)', { competitionTypes: ['competition_9', 'competition_1', 'x'], level: undefined }),
  meet('an unknown gender', { ageGroups: [{ gender: 'Boys', ageGroup: 'Under12' }] }),
  meet('an unknown age group', { ageGroups: [{ gender: 'Male', ageGroup: 'Under99' }] }),
  meet('an age group that is a text', { ageGroups: ['Under12'] }),
  meet('a custom group with a long label', { customAgeGroups: [{ label: 'L'.repeat(41) }] }),
  meet('a custom group with a negative age', { customAgeGroups: [{ label: 'Masters', minAge: -1 }] }),
  meet('a custom group with an age that is not one', { customAgeGroups: [{ label: 'Masters', maxAge: 'old' }] }),
  meet('fees due after the start', { feeDueDate: iso(60 * DAY) }),
  meet('a late fee with no deadline', { lateFee: 50 }),
  meet('an unknown level (Mongoose)', { level: 'galactic' }),
  meet('no level (Mongoose)', { level: undefined }),
  meet('ends before it starts (Mongoose)', { endDate: iso(59 * DAY) }),
  meet('a taken name', { name: 'Taken Open', place: 'Nashik', startDate: iso(40 * DAY), endDate: iso(41 * DAY) }),
  meet('a deleted meet\'s name', { name: 'Deleted Open', place: 'Nashik', startDate: iso(40 * DAY), endDate: iso(41 * DAY) }),
  who('three waiting already', { email: 'BUSY@x.test' }),
  // ---- the form: sent
  form('sent, with fields a visitor may not set', { requester: { ...requester, role: 'superadmin' }, competition: { ...competition, status: 'completed', admins: [aid(1)], isDeleted: true, year: 1999 }, website: '' }),
  form('sent, everything given, in another order', {
    requester: { ...requester, message: undefined },
    competition: {
      description: ' Two\nlines ', customAgeGroups: [{ label: 'Masters', minAge: '40' }], ageGroups: [{ gender: 'Male', ageGroup: 'CustomMasters' }], lateFee: '75', feeDueDate: iso(50 * DAY), registrationOpenDate: iso(DAY),
      playerFee: 0, maxTeamSize: 6, name: 'Second Open', place: 'Pune', level: 'state', endDate: '2027-09-06', startDate: '2027-09-05', competitionTypes: ['competition_2', 'competition_1'],
      apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb'] }, competition_2: { Female: ['Pole Mallakhamb'] } }, apparatusFees: null,
    },
  }),
  meet('sent, no apparatus by gender', { name: 'Third Open', apparatusByGender: undefined, apparatusFees: undefined }, '10.0.0.2'),
  meet('sent, a third from one address', { name: 'Fourth Open' }),
  form('sent, the owners no longer mailed today', { requester: { ...requester, email: 'other@x.test' }, competition: { ...competition, name: 'Fifth Open' } }, '10.0.0.2'),
  form('sent, an empty type', { requester: { ...requester, email: 'other@x.test' }, competition: { ...competition, name: 'Sixth Open', competitionTypes: [null] } }, '10.0.0.4'),
  // ---- the limiter: 5 an hour per address, a refused form not counted
  ...[1, 2, 3, 4, 5].map((i) => form(`a bot, ${i}`, { website: 'http://spam.test', requester: {} }, '10.0.0.3')),
  form('a bot, one too many', { website: 'x' }, '10.0.0.3'),
  form('and again', {}, '10.0.0.3'),
  form('another address', {}, '10.0.0.4'),
  // ---- the Super Admin
  sa('list', 'GET', SA),
  { name: 'admin: the list refused', actor: 'admin', method: 'GET', path: SA, userType: 'admin' },
  { name: 'visitor: the list refused', actor: 'visitor', method: 'GET', path: SA },
  sa('approve: not an id, and bad fields', 'POST', `${SA}/nope/approve`, { giveRequesterAccess: 'true', adminIds: 'x' }),
  approve('an admin id that is not one', '10', { adminIds: [aid(1), 'nope'] }),
  approve('no such admin', '10', { adminIds: ['64a00000000000000000a0ff'] }),
  sa('approve: no such request', 'POST', `${SA}/64b000000000000000000fff/approve`, {}),
  approve('already approved', '21'),
  approve('already rejected', '22'),
  approve('the start has passed', '14'),
  approve('the name was taken since', '15'),
  approve('the organiser\'s account is switched off', '16'),
  approve('a new account', '10'),
  approve('again', '10'),
  approve('an organiser with an account, and another admin', '11', { giveRequesterAccess: true, adminIds: [aid(1), aid(6), aid(1)] }),
  approve('no access for the organiser', '12', { giveRequesterAccess: false }),
  reject('no reason', '13'),
  reject('a half-finished approval', '13', { reason: 'Not wanted' }),
  approve('finishing a half-finished approval', '13', { adminIds: [aid(6)] }),
  sa('reject: not an id', 'POST', `${SA}/nope/reject`, { reason: 'No' }),
  sa('reject: no such request', 'POST', `${SA}/64b000000000000000000fff/reject`, { reason: 'Not now' }),
  reject('a long reason', '17', { reason: 'r'.repeat(501) }),
  reject('done', '17', { reason: '  The dates <b>clash</b>.\nSorry ' }),
  reject('again', '17', { reason: 'Not now' }),
  { ...sa('list: at the end', 'GET', SA), settleTies: 'decidedAt' }, // the clock is frozen: every decision has one time
];

recordSteps({
  label: 'competitionrequests',
  script: 'competitionrequests.js',
  out: path.join(__dirname, '..', '..', '..', 'contract', 'competitionrequests.json'),
  mongoPort: 27272,
  nodePort: 5242,
  db: 'twin_test_competitionrequests_e2e',
  collections: ['competitionrequests', 'competitions', 'admins', 'e2e_outbox', 'emailsendlogs'],
  seed: seed(),
  steps: STEPS,
  // the mail and its log row are written after the reply
  settle: (s) => (/: (sent|a new|an organiser with|no access|finishing|done)/.test(s.name) ? 600 : 0),
  recordIndexes: true,
  unorderedDocs: ['e2e_outbox', 'emailsendlogs'],
  nodeEnv: { COMPETITION_REQUEST_EMAILS: 'owner1@x.test, owner2@x.test', FRONTEND_URL: `${L.ORIGIN}/` },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
