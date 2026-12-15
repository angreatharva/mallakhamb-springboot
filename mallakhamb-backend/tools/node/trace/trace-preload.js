'use strict';
/**
 * The call tracer (07 §2, K40), loaded into the Node server with `--require` when TWINRUN_TRACE names an output
 * file; `Server/` is not changed. Every service and repository the DI container hands out is wrapped in a Proxy, so a
 * call through `this.scoringService.x` is seen as it happens (static analysis cannot follow the container). Each HTTP
 * request and each Socket.IO event runs in its own AsyncLocalStorage context; when it ends, one JSON line is appended:
 *
 *   { kind: 'http', method, route: '<baseUrl + Express route path>', status, calls: [[from, to, count], ...] }
 *   { kind: 'socket', event, calls: [...] }
 *
 * `from` is the traced function the call came from (`entry` for the route handler or socket listener itself), `to`
 * is `<containerName>.<method>`; edges are in first-seen order. Calls with no context (startup, timers) are not
 * recorded. Only names ending in Service or Repository are wrapped.
 */
const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const { AsyncLocalStorage } = require('node:async_hooks');

const OUT = process.env.TWINRUN_TRACE;
if (OUT) install(OUT);

function install(out) {
  const SERVER = process.cwd();
  const als = new AsyncLocalStorage();
  const fd = fs.openSync(out, 'a');
  const write = (line) => fs.writeSync(fd, `${JSON.stringify(line)}\n`);
  const WRAPPED = /(Service|Repository)$/;

  const newContext = (head) => ({ head, edges: new Map() });
  const edgeList = (ctx) => [...ctx.edges.values()];
  const record = (store, to) => {
    const key = `${store.from}\u0000${to}`;
    const e = store.ctx.edges.get(key);
    if (e) e[2]++;
    else store.ctx.edges.set(key, [store.from, to, 1]);
  };

  // -- services and repositories --------------------------------------------------------------------------------
  const isMethod = (target, prop) => {
    if (Object.prototype.hasOwnProperty.call(target, prop)) return false;
    for (let p = Object.getPrototypeOf(target); p && p !== Object.prototype && p !== Function.prototype; p = Object.getPrototypeOf(p)) {
      if (Object.prototype.hasOwnProperty.call(p, prop)) return true;
    }
    return false;
  };
  const proxies = new WeakMap();
  function wrap(name, instance) {
    if (!instance || (typeof instance !== 'object' && typeof instance !== 'function')) return instance;
    if (proxies.has(instance)) return proxies.get(instance);
    const methods = new Map();
    const proxy = new Proxy(instance, {
      get(target, prop, receiver) {
        const value = Reflect.get(target, prop, receiver);
        if (typeof value !== 'function' || typeof prop !== 'string' || prop === 'constructor') return value;
        // Class methods only: a function-valued field (`this.model`, a Mongoose model) is handed out as it is.
        if (!isMethod(target, prop)) return value;
        let traced = methods.get(prop);
        if (!traced || traced.original !== value) {
          const to = `${name}.${prop}`;
          const fn = function traced(...args) {
            const store = als.getStore();
            if (!store) return value.apply(this, args);
            record(store, to);
            return als.run({ ctx: store.ctx, from: to }, () => value.apply(this, args));
          };
          traced = { original: value, fn };
          methods.set(prop, traced);
        }
        return traced.fn;
      },
    });
    proxies.set(instance, proxy);
    return proxy;
  }

  const container = require(path.join(SERVER, 'src', 'infrastructure', 'di-container.js'));
  const proto = Object.getPrototypeOf(container);
  const resolve = proto.resolve;
  proto.resolve = function tracedResolve(name) {
    const instance = resolve.call(this, name);
    return WRAPPED.test(name) ? wrap(name, instance) : instance;
  };

  // -- HTTP requests ----------------------------------------------------------------------------------------------
  // The matched route, taken when Express dispatches it: by `finish` the routers have restored req.baseUrl.
  const ROUTE = Symbol('twinrunRoute');
  try {
    const Route = require(require.resolve('express/lib/router/route', { paths: [SERVER] }));
    const dispatch = Route.prototype.dispatch;
    Route.prototype.dispatch = function tracedDispatch(req, res, done) {
      req[ROUTE] = `${req.baseUrl || ''}${this.path}`;
      return dispatch.call(this, req, res, done);
    };
  } catch {
    /* another Express: the route falls back to the URL */
  }
  const emit = http.Server.prototype.emit;
  http.Server.prototype.emit = function tracedEmit(event, req, res) {
    if (event !== 'request') return emit.apply(this, arguments);
    const ctx = newContext({ kind: 'http', method: req.method });
    res.once('finish', () => {
      const route = req[ROUTE] ?? null;
      write({ ...ctx.head, route, url: route ? undefined : req.originalUrl?.split('?')[0], status: res.statusCode, calls: edgeList(ctx) });
    });
    return als.run({ ctx, from: 'entry' }, () => emit.apply(this, arguments));
  };

  // -- Socket.IO events -------------------------------------------------------------------------------------------
  let Socket;
  try {
    // socket.io's `exports` hide dist/socket; it is the same file Node's own copy loads, next to the main entry.
    const main = require.resolve('socket.io', { paths: [SERVER] });
    ({ Socket } = require(path.join(path.dirname(main), 'socket.js')));
  } catch {
    Socket = null;
  }
  if (Socket) {
    const on = Socket.prototype.on;
    Socket.prototype.on = function tracedOn(event, listener) {
      if (typeof listener !== 'function') return on.call(this, event, listener);
      const tracedListener = function (...args) {
        const ctx = newContext({ kind: 'socket', event });
        const done = () => write({ ...ctx.head, calls: edgeList(ctx) });
        let result;
        try {
          result = als.run({ ctx, from: 'entry' }, () => listener.apply(this, args));
        } catch (error) {
          done();
          throw error;
        }
        if (result && typeof result.then === 'function') result.then(done, done);
        else done();
        return result;
      };
      return on.call(this, event, tracedListener);
    };
  }
}

module.exports = { install };
