#!/usr/bin/env node
'use strict';
/**
 * Registration oracle (identity I6a-1, K69): Node's real server in production (contract/login.js's settings) answering
 * POST /api/coaches/register, /api/judge/register and /api/admin/register: contract/register.json.
 *
 * The route validators, the schema validation behind them (Mongoose's ValidationError), duplicate addresses, what a
 * registration stores (the password hashed by the model's save hook: masked <bcrypt12>, random salt) and answers
 * (the new account's cookies, 201), and a login with each new account afterwards: that proves the hash is right.
 *
 *   node contract/register.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'register.json');
const R = { coach: '/api/coaches/register', judge: '/api/judge/register', admin: '/api/admin/register', player: '/api/players/register' };
const post = (name, actor, p, body, userType) => ({ name, actor, method: 'POST', path: p, body, ...(userType ? { userType } : {}) });

const COACH = { firstName: 'New', lastName: 'Coach', email: 'New.Coach@X.io', phone: '+91 (900) 000-0001', password: 'Coach-Pass-9' };
const JUDGE = { firstName: 'Nina', lastName: 'Judge', email: 'nina.judge@x.io', phone: '9000000077', password: 'Judge-Pass-9', stateUnit: ' MH ', registrationNumber: ' R-1 ', certificationLevel: 'State' };

const PLAYER = { firstName: 'Ravi', lastName: 'Kumar', email: 'ravi@x.io', phone: '9000000101', password: 'Player-Pass-9', gender: 'Male', dateOfBirth: '2000-05-06', guardianConsent: false };
const GUARDIAN = { name: 'Meera Kumar', relation: 'Mother', phone: '9000000202' };

const STEPS = [
  // coaches
  post('coach: registered', 'coach', R.coach, COACH),
  post('coach: the new coach signs in', 'coach2', L.P.coach, { email: 'new.coach@x.io', password: 'Coach-Pass-9' }),
  post('coach: the address is taken', 'anon', R.coach, { ...COACH, email: 'coach@x.test' }),
  post('coach: spaces around the address fail isEmail', 'anon', R.coach, { ...COACH, email: '  spaced@x.io ' }),
  post('coach: no fields', 'anon', R.coach, {}),
  post('coach: every route check fails', 'anon', R.coach, { firstName: ' ', lastName: '', email: 'nope', phone: '12ab', password: 'short' }),
  post('coach: phone too long', 'anon', R.coach, { ...COACH, email: 'p@x.io', phone: '1'.repeat(16) }),
  post('coach: route accepts, schema refuses (+)', 'anon', R.coach, { ...COACH, email: 'a+b@x.io' }),
  post('coach: route accepts, schema refuses (.test)', 'anon', R.coach, { ...COACH, email: 'four@x.test' }),
  post('coach: html in names, spaces collapsed', 'coach3', R.coach, { ...COACH, email: 'html@x.io', firstName: '<b>Bo</b>  Bo', lastName: ' Lee <i>x</i> ' }),
  post('coach: fields a client should not set', 'coach4', R.coach, { ...COACH, email: 'extra@x.io', isActive: false, role: 'admin', team: '64c000000000000000000009', loginAttempts: 9, playerDefaultPassword: 'x' }),
  post('coach: an inactive registration cannot sign in', 'anon', L.P.coach, { email: 'extra@x.io', password: 'Coach-Pass-9' }),
  post('coach: password not a string', 'anon', R.coach, { ...COACH, email: 'num@x.io', password: 12345678 }),
  // judges
  post('judge: registered', 'judge', R.judge, JUDGE),
  post('judge: the new judge signs in', 'judge2', L.P.judge, { email: 'nina.judge@x.io', password: 'Judge-Pass-9' }),
  post('judge: the address is taken', 'anon', R.judge, { ...JUDGE, email: 'judge@x.test' }),
  post('judge: no fields', 'anon', R.judge, {}),
  post('judge: weak password, bad level', 'anon', R.judge, { ...JUDGE, email: 'w@x.io', password: 'alllowercase1', certificationLevel: 'Gold' }),
  post('judge: optional fields empty', 'judge3', R.judge, { firstName: 'Opt', lastName: '', email: 'opt@x.io', phone: '9000000078', password: 'Judge-Pass-9', stateUnit: '', certificationLevel: '' }),
  post('judge: long state unit', 'anon', R.judge, { ...JUDGE, email: 'long@x.io', stateUnit: 'x'.repeat(101) }),
  post('judge: schema refuses the address', 'anon', R.judge, { ...JUDGE, email: 'a+b@x.io' }),
  // admins: only a super admin registers one
  post('admin: nobody signed in', 'anon', R.admin, { name: 'Ann', email: 'ann@x.io', password: 'Admin-Pass-9' }),
  post('admin: signed in as an admin', 'admin', L.P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }),
  post('admin: an admin cannot', 'admin', R.admin, { name: 'Ann', email: 'ann@x.io', password: 'Admin-Pass-9' }, 'admin'),
  post('admin: super admin signs in', 'super', L.P.superadmin, { email: 'super@x.test', password: 'Super-Pass-1' }),
  post('admin: registered by the super admin', 'super', R.admin, { name: ' Ann  <b>Lee</b> ', email: 'Ann@X.io', password: 'Admin-Pass-9', role: 'superadmin', competitions: ['64c000000000000000000009'] }, 'superadmin'),
  post('admin: the new admin signs in', 'ann', L.P.admin, { email: 'ann@x.io', password: 'Admin-Pass-9' }),
  post('admin: the address is taken', 'super', R.admin, { name: 'Ann', email: 'ann@x.io', password: 'Admin-Pass-9' }, 'superadmin'),
  post('admin: no route checks, the schema decides', 'super', R.admin, { email: 'bad', password: 'short' }, 'superadmin'),
  post('admin: nothing at all', 'super', R.admin, {}, 'superadmin'),
  // players (the SPA's form: own email, a guardian's, or none; consent under 18). The Player ID is the server's.
  post('player: an adult, own email', 'p1', R.player, { ...PLAYER, loginId: 'chosen.by.me' }),
  post('player: signs in by Player ID', 'p1b', L.P.player, { identifier: 'ravi.kumar.060500', password: 'Player-Pass-9' }),
  post('player: same name and birthday, next Player ID', 'p2', R.player, { ...PLAYER, email: 'ravi2@x.io' }),
  post('player: the second signs in by email', 'p2b', L.P.player, { identifier: 'ravi2@x.io', password: 'Player-Pass-9' }),
  post('player: own email taken', 'anon', R.player, { ...PLAYER, email: 'kid@x.test' }),
  // the age group at registration: their own bracket or a higher one, on 31 Dec this year (ownAgeGroupAllowed)
  post('player: their own age group', 'p3', R.player, { ...PLAYER, email: 'ravi3@x.io', ageGroup: 'Above18' }),
  post('player: an age group too young for them', 'anon', R.player, { ...PLAYER, email: 'ravi4@x.io', ageGroup: 'Under14' }),
  post('player: a bracket their gender does not run', 'anon', R.player, { ...PLAYER, email: 'ravi4@x.io', ageGroup: 'Above16' }),
  post('player: a custom group is judged at squad entry', 'p4', R.player, { ...PLAYER, email: 'ravi5@x.io', ageGroup: 'CustomOpen' }),
  post('player: a minor without consent', 'anon', R.player, { ...PLAYER, email: 'minor@x.io', dateOfBirth: '2015-03-04' }),
  post('player: a minor with consent', 'p3', R.player, { ...PLAYER, firstName: 'Tara', email: 'minor@x.io', dateOfBirth: '2015-03-04', guardianConsent: true }),
  post('player: a guardian address', 'p4', R.player, { ...PLAYER, firstName: 'Anu', email: 'family@x.io', emailType: 'guardian', phone: '', guardian: GUARDIAN, dateOfBirth: '2016-07-08', guardianConsent: 'true' }),
  post('player: a sibling, the same guardian address', 'p4b', R.player, { ...PLAYER, firstName: 'Ira', email: 'Family@X.io', emailType: 'guardian', guardian: GUARDIAN, dateOfBirth: '2018-09-10', guardianConsent: true }),
  post('player: a guardian address, guardian missing', 'anon', R.player, { ...PLAYER, firstName: 'Anu', email: 'g@x.io', emailType: 'guardian', dateOfBirth: '2016-07-08', guardianConsent: true }),
  post('player: a guardian address that is another player’s own', 'p4c', R.player, { ...PLAYER, firstName: 'Ila', email: 'ravi@x.io', emailType: 'guardian', guardian: GUARDIAN, dateOfBirth: '2017-01-02', guardianConsent: true }),
  post('player: no address at all', 'p5', R.player, { ...PLAYER, firstName: 'Noor', email: 'ignored@x.io', emailType: 'none', phone: '', guardian: { ...GUARDIAN, name: ' <b>Sam</b> ' }, dateOfBirth: '2014-02-02', guardianConsent: true }),
  post('player: html and accents in names', 'p6', R.player, { ...PLAYER, firstName: ' <b>Émile</b> ', lastName: "D'Souza & Co", email: 'emile@x.io' }),
  post('player: bad email type', 'anon', R.player, { ...PLAYER, email: 'e@x.io', emailType: 'parent' }),
  post('player: not a date', 'anon', R.player, { ...PLAYER, email: 'd@x.io', dateOfBirth: '31/12/2010' }),
  post('player: an ISO week date', 'anon', R.player, { ...PLAYER, email: 'w@x.io', dateOfBirth: '2010-W05' }),
  post('player: too young', 'anon', R.player, { ...PLAYER, email: 'y@x.io', dateOfBirth: '2024-01-01', guardianConsent: true }),
  post('player: bad gender, weak password', 'anon', R.player, { ...PLAYER, email: 'g2@x.io', gender: 'Other', password: 'weakpassword' }),
  post('player: no fields', 'anon', R.player, {}),
  post('player: a team id', 'p7', R.player, { ...PLAYER, firstName: 'Tej', email: 'team@x.io', team: '64c000000000000000000009' }),
  post('player: a team id that is not one', 'anon', R.player, { ...PLAYER, email: 'team2@x.io', team: 'zz' }),
  post('player: a schema-refused own email', 'anon', R.player, { ...PLAYER, email: 'a+b@x.io' }),
];

recordSteps({
  label: 'register',
  script: 'register.js',
  out: OUT,
  mongoPort: 27132,
  nodePort: 5122,
  db: 'twin_test_register_e2e',
  collections: ['admins', 'coaches', 'judges', 'players', 'refreshtokens'],
  seed: L.accounts(),
  steps: STEPS,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
