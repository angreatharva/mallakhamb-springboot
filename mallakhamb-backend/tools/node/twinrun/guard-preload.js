'use strict';
/**
 * Preloaded (`node --require`) into every Node process the twin-run starts (the server and its client scripts).
 *
 * - `dotenv` is a stub: Server/.env (real Atlas data) is never read, even by scripts that ask for it by path.
 * - Outbound connections may go to the loopback interface only, and never to port 27017 (a MongoDB the owner may
 *   run locally). The twin-run's own MongoDB listens elsewhere (TWINRUN_MONGO_PORT).
 * - DNS resolves nothing but `localhost`.
 */
const Module = require('node:module');
const net = require('node:net');
const dns = require('node:dns');

const FORBIDDEN_PORT = 27017;
const LOOPBACK = new Set(['127.0.0.1', '::1', 'localhost', '::ffff:127.0.0.1']);

const originalLoad = Module._load;
Module._load = function twinrunLoad(request, parent, isMain) {
  if (request === 'dotenv' || request === 'dotenv/config') {
    return { config: () => ({ parsed: {} }), parse: () => ({}) };
  }
  return originalLoad.apply(this, arguments);
};

function target(args) {
  const [first, second] = args;
  if (first && typeof first === 'object' && !Array.isArray(first)) {
    if (first.path) return { local: true }; // IPC / named pipe
    return { host: first.host || 'localhost', port: Number(first.port) };
  }
  if (typeof first === 'string' && !/^\d+$/.test(first)) return { local: true }; // a socket path
  return { host: typeof second === 'string' ? second : 'localhost', port: Number(first) };
}

const originalConnect = net.Socket.prototype.connect;
net.Socket.prototype.connect = function guardedConnect(...args) {
  const flat = Array.isArray(args[0]) ? args[0] : args;
  const t = target(flat);
  if (!t.local && (!LOOPBACK.has(String(t.host)) || t.port === FORBIDDEN_PORT)) {
    const error = new Error(`twinrun guard: connection to ${t.host}:${t.port} refused (loopback only, never 27017)`);
    process.nextTick(() => this.destroy(error));
    return this;
  }
  return originalConnect.apply(this, args);
};

const originalLookup = dns.lookup;
dns.lookup = function guardedLookup(hostname, ...rest) {
  if (hostname === 'localhost' || LOOPBACK.has(hostname)) return originalLookup.call(this, hostname, ...rest);
  const callback = rest[rest.length - 1];
  const error = Object.assign(new Error(`twinrun guard: DNS lookup of ${hostname} refused`), { code: 'ENOTFOUND' });
  if (typeof callback === 'function') process.nextTick(() => callback(error));
  return undefined;
};
