#!/usr/bin/env node
'use strict';
/**
 * Identity oracle (I2, K62): what Node's own password check and account lockout decide, for Java's identity module:
 * contract/identity.json.
 *
 * - bcrypt: `verifyPassword`'s fallback, `bcrypt.compare(password, user.password)` from bcryptjs (lean documents have
 *   no comparePassword), any error counted as false as authentication.service.js does. Hashes are made with fixed
 *   salts so the file is stable. Passwords with an unpaired surrogate, on which bcryptjs 2.4.3 loops until memory runs
 *   out (the NUL it appends means the surrogate is never last; F39 in MIGRATION-STATUS), are proven so
 *   in a child with a small heap and recorded as `node: "never returns"`.
 * - lockout: `getLockoutState`, `registerFailedAttempt` and `lockoutMessage` (utils/security/account-lockout.util.js)
 *   on stored counters as they come off a lean read, with `now` pinned.
 *
 *   node contract/identity.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { requireServer, SERVER } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'identity.json');
const bcrypt = requireServer('node_modules/bcryptjs');
const lockout = requireServer('src/utils/security/account-lockout.util.js');
const { DUMMY_PASSWORD_HASH } = requireServer('src/utils/security/login-security.util.js');

const SALT = '$2a$04$abcdefghijklmnopqrstuu';
const SALT_B = '$2b$05$ZYXWVUTSRQPONMLKJIHGFe';

async function verify(password, hash) {
  try {
    return await bcrypt.compare(password, hash);
  } catch {
    return false;
  }
}

/** bcryptjs.hashSync in a child with a 32 MB heap: true when it dies instead of returning. */
function neverReturns(password) {
  const lib = require.resolve('bcryptjs', { paths: [SERVER] });
  const code = `require(${JSON.stringify(lib)}).hashSync(${JSON.stringify(password)}, ${JSON.stringify(SALT)}); console.log('returned')`;
  const child = spawnSync(process.execPath, ['--max-old-space-size=32', '-e', code], { encoding: 'utf8', timeout: 120000 });
  return child.status !== 0 && !String(child.stdout).includes('returned');
}

async function bcryptCases() {
  const passwords = ['', 'secret', 'Secret', 'pässwörd', '😀x', 'a\u0000b', '\ud800𐀀', '\udc00\udc01', '􏿿', 'a'.repeat(71), 'a'.repeat(72), 'a'.repeat(73), 'é'.repeat(36), 'é'.repeat(37), `${'a'.repeat(71)}é`, ' secret '];
  const hashes = new Map();
  for (const p of passwords) hashes.set(p, bcrypt.hashSync(p, SALT));
  const out = [];
  const add = async (password, hash, note) => out.push({ note, password, hash, result: await verify(password, hash) });
  for (const p of passwords) await add(p, hashes.get(p), 'own hash');
  await add('secret', hashes.get('Secret'), 'case matters');
  await add('secret', hashes.get(' secret '), 'no trimming');
  await add('a', hashes.get('a\u0000b'), 'NUL does not end the password');
  await add('a'.repeat(73), hashes.get('a'.repeat(72)), 'only 72 bytes count');
  await add('a'.repeat(100), hashes.get('a'.repeat(72)), 'only 72 bytes count');
  await add('a'.repeat(72), hashes.get('a'.repeat(71)), 'the 72nd byte counts');
  await add('é'.repeat(37), hashes.get('é'.repeat(36)), '72 bytes, not 72 characters');
  await add('\udc01\udc00', hashes.get('\udc00\udc01'), 'two low surrogates pair up (into another code point)');
  const secret = hashes.get('secret');
  await add('secret', `$2b${secret.slice(3)}`, '$2b$ is $2a$');
  await add('secret', `$2y${secret.slice(3)}`, '$2y$ is $2a$');
  await add('secret', `$2x${secret.slice(3)}`, '$2x$ refused');
  await add('secret', `$2${secret.slice(3)}`, 'no minor: wrong length');
  await add('secret', `$3a${secret.slice(3)}`, 'not bcrypt');
  await add('secret', secret.slice(0, 59), 'short');
  await add('secret', `${secret}x`, 'long');
  await add('secret', `${secret.slice(0, 59)}${secret[59] === '.' ? '/' : '.'}`, 'last character differs');
  await add('secret', `${secret.slice(0, 4)}03${secret.slice(6)}`, 'cost 3 refused');
  await add('secret', `${secret.slice(0, 4)}32${secret.slice(6)}`, 'cost 32 refused');
  await add('secret', `${secret.slice(0, 7)}!${secret.slice(8)}`, 'salt character outside the alphabet');
  await add('secret', '', 'empty hash');
  await add('secret', 'x'.repeat(60), 'sixty junk characters');
  const b = bcrypt.hashSync('secret', SALT_B);
  await add('secret', b, '$2b$ cost 5 own hash');
  await add('Secret', b, '$2b$ cost 5 other password');
  await add('', DUMMY_PASSWORD_HASH, 'the timing equaliser hash (cost 12)');
  for (const p of ['\ud800', 'a\ud83d', 'x\udc00y', '\ud800a', '\udfff\u0000']) {
    if (!neverReturns(p)) throw new Error(`bcryptjs returned for ${JSON.stringify(p)}`);
    out.push({ note: 'bcryptjs loops on an unpaired surrogate: Node blocks for seconds, then throws (verifyPassword: false) or dies at the heap limit', password: p, hash: secret, node: 'never returns' });
  }
  // verifyPassword on a document without a password: bcryptjs throws, Node says false
  out.push({ note: 'no stored password', password: 'secret', hash: null, result: await verify('secret', undefined) });
  return out;
}

const NOW = 1798000000000;
/** A stored value as JSON can carry it: a Date as { $date: ms }. */
const enc = (v) => (v instanceof Date ? { $date: v.getTime() } : v);
const dec = (v) => (v && typeof v === 'object' && '$date' in v ? new Date(v.$date) : v);

function lockoutCases() {
  const stored = [
    {},
    { loginAttempts: 0, lockUntil: null },
    { loginAttempts: 2, lockUntil: null },
    { loginAttempts: 4 },
    { loginAttempts: '3' },
    { loginAttempts: 'many' },
    { loginAttempts: 2.5 },
    { loginAttempts: null },
    { loginAttempts: 5, lockUntil: { $date: NOW + 60000 } },
    { loginAttempts: 5, lockUntil: { $date: NOW + 1 } },
    { loginAttempts: 5, lockUntil: { $date: NOW + 60001 } },
    { loginAttempts: 5, lockUntil: { $date: NOW + 14 * 60000 + 59999 } },
    { loginAttempts: 5, lockUntil: { $date: NOW } },
    { loginAttempts: 5, lockUntil: { $date: NOW - 1 } },
    { loginAttempts: 3, lockUntil: { $date: NOW - 86400000 } },
  ];
  const policies = [{ maxAttempts: 5, lockoutMinutes: 15 }, { maxAttempts: 1, lockoutMinutes: 1 }, { maxAttempts: 3, lockoutMinutes: 0.5 }];
  const out = [];
  for (const s of stored) {
    const user = Object.fromEntries(Object.entries(s).map(([k, v]) => [k, dec(v)]));
    const state = lockout.getLockoutState(user, NOW);
    const failed = policies.map((policy) => {
      const r = lockout.registerFailedAttempt(user, policy, NOW);
      return { policy, loginAttempts: r.loginAttempts, lockUntil: enc(r.lockUntil), isLocked: r.isLocked, remainingMinutes: r.remainingMinutes };
    });
    out.push({ stored: s, state: { isLocked: state.isLocked, remainingMinutes: state.remainingMinutes, lockUntil: enc(state.lockUntil) }, failed });
  }
  return out;
}

/**
 * The schemas' email validators as Node runs them (the Coach model's: the same function as JudgeAccount's, and
 * Player's but for null), on inputs short enough for its backtracking (F41), for Java's linear port
 * (MongooseValidators.wordEmail). Handwritten edges, then 400 strings drawn from a seeded generator.
 */
function emailCases() {
  const Coach = requireServer('src/models/Coach.js', { allowMongoose: true });
  const validate = Coach.schema.path('email').validators.find((v) => v.type === 'user defined').validator;
  const inputs = ['a@b.co', 'a@b.com', 'a@b.comm', 'a@b.c', 'a.b@c.de', 'a..b@c.de', '.a@b.co', 'a.@b.co', 'a-b@c-d.ef', 'a_b@c.de',
    'a@b-.co', 'a@-b.co', 'a@b.c.de', 'a@b.co.uk', 'a@b.co-uk', 'a@b_c.de', 'a@b..de', 'a@@b.co', '@b.co', 'a@.co', 'a@b.', 'a@b.12',
    'A@B.CO', 'a+b@c.de', 'a b@c.de', 'é@b.co', 'a@b.cö', 'a@b.co ', ' a@b.co', 'a@b.c_d'];
  let seed = 20261128;
  const next = () => {
    seed = (seed * 1103515245 + 12345) % 2147483648;
    return seed / 2147483648;
  };
  const alphabet = 'ab_9.-@+';
  for (let i = 0; i < 400; i++) {
    const n = 3 + Math.floor(next() * 12);
    let t = '';
    for (let k = 0; k < n; k++) t += alphabet[Math.floor(next() * alphabet.length)];
    inputs.push(t);
  }
  return inputs.map((input) => ({ input, result: validate(input) }));
}

function messageCases() {
  return [0, 1, 2, 15, -3, 1.5, 0.5, null].map((m) => ({ remainingMinutes: m, message: lockout.lockoutMessage(m) }));
}

async function main() {
  const check = process.argv.includes('--check');
  const json = `${JSON.stringify({
    about: 'Generated by tools/node/contract/identity.js from Node\'s bcryptjs and account-lockout.util; do not edit.',
    now: NOW,
    cleared: lockout.clearedLockoutState(),
    bcrypt: await bcryptCases(),
    lockout: lockoutCases(),
    messages: messageCases(),
    emails: emailCases(),
  }, null, 1)}\n`;
  if (check) {
    const current = fs.existsSync(OUT) ? fs.readFileSync(OUT, 'utf8') : null;
    if (current !== json) {
      console.error('contract/identity.json differs from what Node decides now');
      process.exitCode = 1;
    } else console.log('identity: up to date');
  } else {
    fs.writeFileSync(OUT, json);
    const j = JSON.parse(json);
    console.log(`identity: ${j.bcrypt.length} bcrypt, ${j.lockout.length} lockout, ${j.messages.length} message cases`);
  }
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
