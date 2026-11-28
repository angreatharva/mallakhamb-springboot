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
const R = { coach: '/api/coaches/register', judge: '/api/judge/register', admin: '/api/admin/register' };
const post = (name, actor, p, body, userType) => ({ name, actor, method: 'POST', path: p, body, ...(userType ? { userType } : {}) });

const COACH = { firstName: 'New', lastName: 'Coach', email: 'New.Coach@X.io', phone: '+91 (900) 000-0001', password: 'Coach-Pass-9' };
const JUDGE = { firstName: 'Nina', lastName: 'Judge', email: 'nina.judge@x.io', phone: '9000000077', password: 'Judge-Pass-9', stateUnit: ' MH ', registrationNumber: ' R-1 ', certificationLevel: 'State' };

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
];

recordSteps({
  label: 'register',
  script: 'register.js',
  out: OUT,
  mongoPort: 27132,
  nodePort: 5122,
  db: 'twin_test_register_e2e',
  collections: ['admins', 'coaches', 'judges', 'refreshtokens'],
  seed: L.accounts(),
  steps: STEPS,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
