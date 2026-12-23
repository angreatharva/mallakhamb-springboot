#!/usr/bin/env node
'use strict';
/**
 * PII contract over the recorded season corpus (04-TESTING §9).
 *
 * Every HTTP response is classed by its caller (the role in the access cookie or the bearer token's `userType`,
 * else anonymous) and searched for keys that caller must never receive. A response counts only when it is a 2xx
 * with a non-empty JSON body: an endpoint that fails would otherwise pass as "not leaking".
 *
 * The Java side answers every one of these exchanges byte-identically (season replay: 0 diffs, K159), so this
 * checks both stacks. Prints key names and routes only, never values.
 *
 *   node security/pii-scan.js [--corpus=season]    exit 1 on any finding not in ALLOWED
 */
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const readline = require('node:readline');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const name = (process.argv.find((a) => a.startsWith('--corpus=')) || '--corpus=season').slice(9);
const FILE = path.join(BACKEND, 'twinrun', 'corpus', name, 'exchanges.jsonl.gz');

// Server/src/utils/data/user-projection.util.js SENSITIVE_USER_FIELDS, plus secrets no response should carry.
const NEVER = ['password', 'resetPasswordToken', 'resetPasswordExpires', 'resetPasswordAttempts', 'loginAttempts',
  'lockUntil', 'playerDefaultPassword', 'tokenHash', 'otp', 'otpHash', 'refreshToken', 'passwordHash'];
// Personal contact data: not for the public results pages, and not for judges (the rosters include minors).
const CONTACT = ['email', 'phone', 'dateOfBirth', 'mobile'];
const FORBIDDEN = {
  anonymous: [...NEVER, ...CONTACT],
  judge: [...NEVER, ...CONTACT],
  player: NEVER,
  coach: NEVER,
  admin: NEVER,
  superadmin: NEVER,
};
// "<persona> <METHOD> <route> <key>" seen and accepted, with the reason. Keep empty unless a reason is written.
const ALLOWED = new Map([
  ['anonymous POST /api/admin/login data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/coaches/login data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/coaches/login data.user.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/coaches/register data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/coaches/register data.user.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/judge/login data.judge.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/judge/register data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/judge/register data.user.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/login data.user.dateOfBirth', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/login data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/login data.user.guardian.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/login data.user.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/register data.user.dateOfBirth', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/register data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/register data.user.guardian.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/players/register data.user.phone', 'own account: the response signs this caller in as the user it describes'],
  ['anonymous POST /api/superadmin/login data.user.email', 'own account: the response signs this caller in as the user it describes'],
  ['judge GET /api/judge/profile data.email', 'own profile'],
  ['judge GET /api/judge/profile data.phone', 'own profile'],
  ['judge PUT /api/judge/profile data.email', 'own profile'],
  ['judge PUT /api/judge/profile data.phone', 'own profile'],
  ['coach GET /api/coaches/player-default-password data.password', 'the route exists to show the coach default player password (decrypted on purpose)'],
  ['coach PUT /api/coaches/player-default-password data.password', 'the route exists to show the coach default player password (decrypted on purpose)'],
  ['admin GET /api/desk/coaches/:id/player-default-password data.password', 'the route exists to show the coach default player password (decrypted on purpose)'],
  ['judge GET /api/judge/judges data[].email', 'F55: Node leaks fellow judges sign-in emails; no Web screen reads them; Java keeps parity until the owner decides'],
  ['judge GET /api/judge/judges data[].account.email', 'F55: Node leaks fellow judges sign-in emails; no Web screen reads them; Java keeps parity until the owner decides'],
]);

const header = (headers, key) => (headers.find(([k]) => k.toLowerCase() === key) || [])[1];

function persona(headers) {
  const cookie = header(headers, 'cookie') || '';
  const m = /access_token_(admin|superadmin|coach|player|judge)=/.exec(cookie);
  if (m) return m[1];
  const auth = header(headers, 'authorization');
  if (auth && auth.includes('.')) {
    try {
      const claims = JSON.parse(Buffer.from(auth.split(' ').pop().split('.')[1], 'base64url').toString());
      if (FORBIDDEN[claims.userType]) return claims.userType;
    } catch { /* not a JWT: anonymous */ }
  }
  return 'anonymous';
}

/** Every key path in a JSON value, as "a.b[].c". */
function keys(value, at, out) {
  if (Array.isArray(value)) value.forEach((v) => keys(v, `${at}[]`, out));
  else if (value && typeof value === 'object') {
    for (const [k, v] of Object.entries(value)) {
      out.push([k, at ? `${at}.${k}` : k]);
      keys(v, at ? `${at}.${k}` : k, out);
    }
  }
  return out;
}

const route = (p) => p.split('?')[0].replace(/[0-9a-f]{24}/g, ':id').replace(/\/\d+(?=\/|$)/g, '/:n');

async function main() {
  if (!fs.existsSync(FILE)) throw new Error(`no corpus at ${FILE}; record it with npm run twin:record`);
  const lines = readline.createInterface({ input: fs.createReadStream(FILE).pipe(zlib.createGunzip()) });
  const counted = Object.fromEntries(Object.keys(FORBIDDEN).map((p) => [p, 0]));
  let skipped = 0;
  const findings = new Map();
  for await (const line of lines) {
    const x = JSON.parse(line);
    if (x.kind !== 'http') continue;
    const { status, body } = x.response;
    let json;
    try { json = body && body.text ? JSON.parse(body.text) : undefined; } catch { json = undefined; }
    const empty = json === undefined || json === null || (typeof json === 'object' && Object.keys(json).length === 0);
    if (status < 200 || status > 299 || empty) { skipped += 1; continue; }
    const who = persona(x.request.headers);
    counted[who] += 1;
    for (const [k, at] of keys(json, '', [])) {
      if (!FORBIDDEN[who].includes(k)) continue;
      const id = `${who} ${x.request.method} ${route(x.request.path)} ${at}`;
      if (!findings.has(id)) findings.set(id, 0);
      findings.set(id, findings.get(id) + 1);
    }
  }
  console.log(`pii-scan ${name}: 2xx non-empty responses per persona ${JSON.stringify(counted)}; ${skipped} skipped (non-2xx or empty)`);
  let bad = 0;
  for (const [id, n] of [...findings].sort()) {
    const why = ALLOWED.get(id);
    if (!why) bad += 1;
    console.log(`${why ? 'allowed ' : 'FINDING '} ${id} (${n}x)${why ? ` — ${why}` : ''}`);
  }
  console.log(`pii-scan: ${bad} finding(s), ${findings.size - bad} allowed`);
  process.exitCode = bad ? 1 : 0;
}

main().catch((e) => { console.error(e.message); process.exitCode = 2; });
