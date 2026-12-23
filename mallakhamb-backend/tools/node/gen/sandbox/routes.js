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
      const fn = label(f.apply(this, args), args.some((a) => typeof a === 'string') ? `${name}(${shown})` : name);
      const options = args.find((a) => a && typeof a === 'object' && !Array.isArray(a) && typeof a.resolve !== 'function');
      if (typeof fn === 'function' && options) Object.defineProperty(fn, '__options', { value: options, configurable: true });
      return fn;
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

// Rate limiters (security.middleware.js), as createApp builds them: labelled as limiters, not guards.
{
  const file = require.resolve(src('middleware', 'security.middleware.js'));
  const sec = require(file);
  const mark = (fn, name) => {
    if (typeof fn === 'function') Object.defineProperty(fn, '__limiter', { value: name, configurable: true });
    return fn;
  };
  const wrapped = { ...sec };
  // Each call makes its own store: a limiter made anywhere but createApp (which gates them on RATE_LIMIT_ENABLED) is
  // named after the file that made it, so the chain tells the instances apart.
  const site = () => {
    const frame = new Error().stack.split('\n').slice(2).find((l) => /[\\/]src[\\/]/.test(l) && !/security\.middleware/.test(l)) || '';
    const m = /[\\/]src[\\/](?:.*[\\/])?([^\\/]+)\.js/.exec(frame);
    return m && m[1] !== 'createApp' ? `@${m[1]}` : '';
  };
  for (const [prop, name] of [['createAuthRateLimitMiddleware', 'auth'], ['createUserRateLimitMiddleware', 'user'], ['createJudgeLoginRateLimitMiddleware', 'judgeLogin']]) {
    wrapped[prop] = (...args) => mark(sec[prop](...args), name + site());
  }
  wrapped.createAccountGuessLimiters = (...args) => {
    const limiters = sec.createAccountGuessLimiters(...args);
    for (const k of Object.keys(limiters || {})) mark(limiters[k], `account.${k}`);
    return limiters;
  };
  require.cache[file].exports = wrapped;
}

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
        const fn = inner(options);
        Object.defineProperty(fn, '__options', { value: options || {}, configurable: true });
        return label(fn, keys.length ? `requireUnlockedCompetition(${keys.map((k) => `${k}=${JSON.stringify(options[k])}`).join(',')})` : 'requireUnlockedCompetition');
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

/** One middleware as a chain step: its guard label (with a factory's options), else its function name. */
function step(fn) {
  const out = fn.__guard ? { guard: fn.__guard } : fn.__limiter ? { limiter: fn.__limiter } : { name: fn.name || '<anonymous>' };
  if (fn.__options) out.options = fn.__options;
  if (!fn.__guard && typeof fn.builder === 'object') out.kind = 'validator'; // an express-validator chain
  // An inline feature gate (coach.routes.js paper-form): next() when config features.<name> is true, else 404.
  const gate = /get\('features\.(\w+)'\) === true\) return next\(\);\s*return res\.status\(404\)/.exec(String(fn));
  if (gate) out.feature = gate[1];
  return out;
}

/** Same walk as Server/scripts/perf/extract-routes.js, keeping router-level guards (router.use(authenticate)). */
function walk(stack, prefix, inherited, out, inheritedSteps = []) {
  const guards = [...inherited];
  const steps = [...inheritedSteps];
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
        out.push({
          method: method.toUpperCase(),
          path: (prefix + layer.route.path).replace(/\/{2,}/g, '/'),
          guards: [...guards, ...own],
          other: unlabelled,
          suspects,
          steps: [...steps, ...layer.route.stack.slice(0, -1).map((s) => step(s.handle))],
        });
      }
    } else if (layer.handle?.stack) {
      walk(layer.handle.stack, prefix + mountPathOf(layer.regexp), guards, out, steps);
    } else if (layer.handle?.__guard) {
      guards.push(layer.handle.__guard); // router.use(guard): applies to every later route on this router
      steps.push(step(layer.handle));
    } else if (prefix && layer.handle) {
      steps.push({ ...step(layer.handle), mount: prefix + mountPathOf(layer.regexp) }); // router.use(mw)
    }
  }
}

/**
 * The middleware a request for `method url` passes through below the app's own layers, as Express's router
 * dispatches it: every layer whose path matches (a router recursed into with the matched prefix removed, a route only
 * if it handles the method, each of its functions in order). The last one is the route's handler.
 */
function dispatch(stack, method, url, out, base = '') {
  for (const layer of stack) {
    if (!layer.match(url)) continue;
    if (layer.route) {
      if (!layer.route._handles_method(method)) continue;
      const fns = layer.route.stack.filter((s) => !s.method || s.method === method.toLowerCase()).map((s) => s.handle);
      for (const fn of fns) out.push({ ...step(fn), route: true });
      // A route that ends in a handler answers the request; one that only rate-limits (accounts.post(path, limiter))
      // calls next() and dispatch goes on to the real route.
      if (fns.length && !fns[fns.length - 1].__limiter) return true;
    } else if (layer.handle && layer.handle.stack) {
      const rest = url.slice(layer.path.length) || '/';
      if (dispatch(layer.handle.stack, method, rest.startsWith('/') ? rest : `/${rest}`, out, base + layer.path)) return true;
    } else if (layer.handle) {
      // the base Express assigns while this runs (gen/metrics-routes.js)
      out.push({ ...step(layer.handle), base: base + layer.path });
    }
  }
  return false;
}

const { container } = bootstrap();
const app = createApp(container);
const found = [];
walk(app._router.stack, '', [], found);
// The app's own layers (createApp: helmet ... audit) are the servlet filters; the chain starts at the API router.
const apiLayer = app._router.stack.find((l) => l.handle && l.handle.stack && l.match('/api/x') && l.path === '/api');
for (const r of found) {
  if (!r.path.startsWith('/api/') || r.path.startsWith('/api/v1/') || !apiLayer) continue;
  const url = r.path.replace(/:[A-Za-z0-9_]+/g, 'p1').replace(/^\/api/, '') || '/';
  const chain = [];
  dispatch(apiLayer.handle.stack, r.method, url, chain, '/api');
  r.chain = chain;
}
// Every prefix a router or a router.use middleware is mounted on: a request that ends inside one, with no route, is
// labelled `<prefix>/**` (infrastructure/prometheus/route-label.js).
const mounts = new Set();
function collectMounts(stack, prefix) {
  for (const layer of stack) {
    if (layer.route) continue;
    const at = prefix + mountPathOf(layer.regexp);
    if (at) mounts.add(at);
    if (layer.handle?.stack) collectMounts(layer.handle.stack, at);
  }
}
collectMounts(app._router.stack, '');
const seen = new Set();
const routes = found.filter((r) => {
  const key = `${r.method} ${r.path}`;
  if (seen.has(key)) return false;
  seen.add(key);
  return true;
});
global.sandboxEmit(process.env.SANDBOX_MOUNTS ? { routes, mounts: [...mounts] } : routes);
