'use strict';
/**
 * Runs inside the sandbox (lib/sandbox.js): labels every access guard Node's routes can use, builds the real
 * Express app, and returns each route with its guard chain in order.
 *
 * Labels: a ready-made guard gets its export name (`requireCoach`); a guard built by a factory gets the call
 * (`authenticate`, `requireRole(admin,superadmin)`). Validation and handler functions carry no label: access is
 * what this reads; requests are generator 8's job.
 */
const path = require('node:path');

const SERVER = process.cwd();
const src = (...p) => path.join(SERVER, 'src', ...p);

function label(fn, name) {
  if (typeof fn === 'function') Object.defineProperty(fn, '__guard', { value: name, configurable: true });
  return fn;
}

/** Replace a module's exports with labelled versions, before any route file destructures them. */
function labelModule(file, { factories = {}, guards = [] }) {
  const resolved = require.resolve(file);
  const mod = require(resolved);
  const wrapFactory = (name, f) =>
    function labelledFactory(...args) {
      const shown = args.filter((a) => typeof a === 'string' || typeof a === 'number').join(',');
      return label(f.apply(this, args), args.some((a) => typeof a === 'string') ? `${name}(${shown})` : name);
    };
  let exported = mod;
  if (typeof mod === 'function' && factories.default) {
    exported = wrapFactory(factories.default, mod);
    Object.assign(exported, mod);
  }
  for (const [prop, name] of Object.entries(factories)) {
    if (prop !== 'default' && typeof mod[prop] === 'function') exported[prop] = wrapFactory(name, mod[prop]);
  }
  for (const prop of guards) {
    if (typeof mod[prop] !== 'function') throw new Error(`sandbox routes: ${file} has no guard ${prop}`);
    exported[prop] = label(mod[prop], prop);
  }
  require.cache[resolved].exports = exported;
}

labelModule(src('middleware', 'auth.middleware.js'), {
  factories: { default: 'authenticate', createAuthMiddleware: 'authenticate', authenticate: 'authenticate', requireRole: 'requireRole' },
  guards: ['requirePlayer', 'requireCoach', 'requireAdmin', 'requireSuperAdmin', 'requireJudge', 'requireAdminOrScorer', 'requireSequenceManager'],
});
labelModule(src('middleware', 'competition-context.middleware.js'), {
  factories: { requireCompetitionAccess: 'requireCompetitionAccess' },
  guards: ['validateCompetitionContext'],
});

// The competition lock is two factories deep: createCompetitionLockGuard(container) -> requireUnlockedCompetition(options).
{
  const file = require.resolve(src('middleware', 'competition-lock.middleware.js'));
  const lock = require(file);
  const original = lock.createCompetitionLockGuard;
  require.cache[file].exports = {
    ...lock,
    createCompetitionLockGuard(container) {
      const inner = original(container);
      return function requireUnlockedCompetition(options = {}) {
        const keys = Object.keys(options || {}).sort();
        return label(inner(options), keys.length ? `requireUnlockedCompetition(${keys.map((k) => `${k}=${JSON.stringify(options[k])}`).join(',')})` : 'requireUnlockedCompetition');
      };
    },
  };
}

const { bootstrap } = require(src('infrastructure', 'bootstrap'));
const { createApp } = require(src('infrastructure', 'createApp'));

function mountPathOf(regexp) {
  if (!regexp) return '';
  const source = regexp.source;
  if (source === '^\\/?$' || source === '^\\/?(?=\\/|$)') return '';
  return source
    .replace(/^\^/, '')
    .replace(/\\\/\?\(\?=\\\/\|\$\)$/, '')
    .replace(/\$$/, '')
    .replace(/\\\//g, '/')
    .replace(/\(\?:\(\[\^\\?\/]\+\?\)\)/g, ':param');
}

/** Same walk as Server/scripts/perf/extract-routes.js, keeping router-level guards (router.use(authenticate)). */
function walk(stack, prefix, inherited, out) {
  const guards = [...inherited];
  for (const layer of stack) {
    if (layer.route) {
      const own = layer.route.stack.map((s) => s.handle.__guard).filter(Boolean);
      const unlabelled = layer.route.stack.filter((s) => !s.handle.__guard).map((s) => s.name || '<anonymous>');
      // An inline access check would hide among unlabelled functions: flag any whose source looks like one.
      // The last function is the route handler (the controller); only middleware before it can gate access.
      const before = layer.route.stack.slice(0, -1).filter((s) => !s.handle.__guard);
      const suspects = before
        .filter((s) => /status\(\s*40[13]\s*\)|AuthorizationError|AuthenticationError|userType|\.role\b|isSuperAdmin/.test(String(s.handle)))
        .map((s) => `${s.name || '<anonymous>'}: ${String(s.handle).replace(/\s+/g, ' ').slice(0, 160)}`);
      for (const method of Object.keys(layer.route.methods).filter((m) => m !== '_all')) {
        out.push({ method: method.toUpperCase(), path: (prefix + layer.route.path).replace(/\/{2,}/g, '/'), guards: [...guards, ...own], other: unlabelled, suspects });
      }
    } else if (layer.handle?.stack) {
      walk(layer.handle.stack, prefix + mountPathOf(layer.regexp), guards, out);
    } else if (layer.handle?.__guard) {
      guards.push(layer.handle.__guard); // router.use(guard): applies to every later route on this router
    }
  }
}

const { container } = bootstrap();
const app = createApp(container);
const found = [];
walk(app._router.stack, '', [], found);
const seen = new Set();
global.sandboxEmit(found.filter((r) => {
  const key = `${r.method} ${r.path}`;
  if (seen.has(key)) return false;
  seen.add(key);
  return true;
}));
