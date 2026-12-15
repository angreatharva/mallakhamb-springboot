'use strict';
/**
 * The contract cases, in run order. Each is { id, about, client, request(client) -> request, record? }: the request is
 * built when the case runs, so it can use what earlier cases left in the client's jar (the CSRF cookie, a session).
 * A browser on the SPA's origin is the model: it sends Origin, the CSRF header from the csrf-token cookie, and
 * X-User-Type for the screen's role (cookie.util requestRole).
 */

const ROLES = ['superadmin', 'admin', 'coach', 'judge', 'player'];
/** A GET each role is allowed, for "the session works" and "the session is gone". */
const OWN_ROUTE = {
  superadmin: '/api/superadmin/dashboard',
  admin: '/api/admin/judge-accounts',
  coach: '/api/coaches/profile',
  judge: '/api/judge/profile',
  player: '/api/players/profile',
};
const EVIL = 'https://evil.twinrun.test';
const LARGE = 1024 * 1024 + 64; // express.json limit is 1mb (createApp)

function buildCases({ logins, origin, newClient }) {
  const cases = [];
  const add = (client, id, about, request, record = true) => cases.push({ id, about, client, request, record });
  const browser = (extra = {}) => ({ Origin: origin, ...extra });
  const csrf = (c) => c.cookie('csrf-token');

  const anon = newClient();
  add(anon, 'health-live', 'Liveness, no session: the baseline header set (Helmet, CORS, compression)', () => ({ method: 'GET', path: '/api/health/live', headers: browser() }));
  add(anon, 'not-found', 'An unknown API route', () => ({ method: 'GET', path: '/api/does-not-exist', headers: browser() }));
  add(anon, 'http-redirect', 'Plain HTTP (no X-Forwarded-Proto: https): the production backstop redirects', () => ({ method: 'GET', path: '/api/health/live?x=1', headers: browser(), forwarded: false }));
  add(anon, 'bad-host', 'Plain HTTP with a Host that is not a host name: refused, not redirected', () => ({ method: 'GET', path: '/api/health/live', headers: browser(), forwarded: false, host: 'evil.twinrun.test/x' }));
  add(anon, 'cors-preflight', 'Preflight from the SPA origin for a CSRF-protected POST', () => ({ method: 'OPTIONS', path: '/api/coaches/login', headers: browser({ 'Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'content-type,x-csrf-token,x-user-type' }) }));
  add(anon, 'cors-preflight-denied', 'Preflight from an origin not in CORS_ORIGINS', () => ({ method: 'OPTIONS', path: '/api/coaches/login', headers: { Origin: EVIL, 'Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'content-type,x-csrf-token' } }));
  add(anon, 'cors-denied', 'A simple GET from an origin not in CORS_ORIGINS', () => ({ method: 'GET', path: '/api/health/live', headers: { Origin: EVIL } }));
  add(anon, 'csrf-token', 'Issue a CSRF token: the csrf-token cookie and the same token in the body', () => ({ method: 'GET', path: '/api/csrf-token', headers: browser() }));
  add(anon, 'csrf-missing', 'A POST with the csrf cookie but no X-CSRF-Token header', () => ({ method: 'POST', path: '/api/coaches/login', headers: browser(), body: {} }));
  add(anon, 'csrf-invalid', 'A POST whose header does not match the csrf cookie', () => ({ method: 'POST', path: '/api/coaches/login', headers: browser({ 'X-CSRF-Token': 'not-the-token' }), body: {} }));
  add(anon, 'validation', 'A login with no fields (CSRF passes)', (c) => ({ method: 'POST', path: '/api/coaches/login', headers: browser({ 'X-CSRF-Token': csrf(c) }), body: {} }));
  add(anon, 'bad-json', 'A body that is not JSON', (c) => ({ method: 'POST', path: '/api/coaches/login', headers: browser({ 'X-CSRF-Token': csrf(c), 'Content-Type': 'application/json' }), raw: '{"email":' }));
  add(anon, 'too-large', 'A JSON body over the 1 MB limit', (c) => ({ method: 'POST', path: '/api/coaches/login', headers: browser({ 'X-CSRF-Token': csrf(c), 'Content-Type': 'application/json' }), raw: JSON.stringify({ email: 'x'.repeat(LARGE) }) }));
  add(anon, 'wrong-password', 'A coach login with a wrong password', (c) => ({ method: 'POST', path: logins.coach.path, headers: browser({ 'X-CSRF-Token': csrf(c) }), body: { ...logins.coach.body, password: 'Wrong-Password-1' } }));
  add(anon, 'unauthenticated', 'A role route with no session', () => ({ method: 'GET', path: OWN_ROUTE.coach, headers: browser({ 'X-User-Type': 'coach' }) }));

  // The cookieless browser (every iPhone): no cookies at all, so a token the server signed is enough (csrf.middleware).
  const issuer = newClient();
  const iphone = newClient();
  add(issuer, 'csrf-token-for-iphone', 'A token fetched by a client whose cookies are then thrown away', () => ({ method: 'GET', path: '/api/csrf-token', headers: browser() }), false);
  add(iphone, 'csrf-signed-header-only', 'No cookies, a signed X-CSRF-Token header: CSRF passes, the login then validates', () => ({ method: 'POST', path: '/api/coaches/login', headers: browser({ 'X-CSRF-Token': csrf(issuer) }), body: {}, jar: false }));

  for (const role of ROLES) {
    const c = newClient();
    const me = { 'X-User-Type': role };
    add(c, `${role}-csrf`, `CSRF token for the ${role} screen`, () => ({ method: 'GET', path: '/api/csrf-token', headers: browser() }), false);
    add(c, `${role}-login`, `${role} login: the ${role} session cookies`, () => ({ method: 'POST', path: logins[role].path, headers: browser({ ...me, 'X-CSRF-Token': csrf(c) }), body: logins[role].body }));
    add(c, `${role}-session`, `An allowed GET on the ${role} cookie`, () => ({ method: 'GET', path: OWN_ROUTE[role], headers: browser(me) }));
    if (role === 'admin') add(c, 'no-competition', 'An admin route that needs a competition, with none chosen', () => ({ method: 'GET', path: '/api/admin/dashboard', headers: browser(me) }));
    if (role === 'coach') {
      add(c, 'forbidden', 'A coach Bearer token on an admin route', () => ({ method: 'GET', path: '/api/admin/dashboard', headers: browser({ Authorization: `Bearer ${c.cookie('access_token_coach')}` }), jar: false }));
      add(c, 'bearer-skips-csrf', 'A POST with a Bearer token and no CSRF header: the CSRF check is skipped', () => ({ method: 'POST', path: '/api/auth/refresh', headers: browser({ Authorization: `Bearer ${c.cookie('access_token_coach')}` }), body: {}, jar: false }));
    }
    add(c, `${role}-refresh`, `Refresh the ${role} session`, () => ({ method: 'POST', path: '/api/auth/refresh', headers: browser({ ...me, 'X-CSRF-Token': csrf(c) }), body: {} }));
    add(c, `${role}-logout`, `Log the ${role} out: the cookies are cleared`, () => ({ method: 'POST', path: '/api/auth/logout', headers: browser({ ...me, 'X-CSRF-Token': csrf(c) }), body: {} }));
    add(c, `${role}-after-logout`, `The ${role} route after logout`, () => ({ method: 'GET', path: OWN_ROUTE[role], headers: browser(me) }));
  }
  return cases;
}

module.exports = { buildCases, ROLES, OWN_ROUTE };
