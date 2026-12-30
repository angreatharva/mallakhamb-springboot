'use strict';
/**
 * Loads modules from the Node reference (Server/) for the port kit.
 *
 * Guard: the kit may only load code that cannot reach real data. While a
 * Server module is being required, any attempt to load the config manager or
 * dotenv is refused BEFORE it runs: Server/.env points at real Atlas data, and
 * tools must never read it (CLAUDE.md). Mongoose is refused too unless the
 * caller asks for it (schema introspection only; the kit never connects).
 */
const fs = require('node:fs');
const path = require('node:path');
const Module = require('node:module');

const SERVER = path.resolve(__dirname, '..', '..', '..', '..', 'Server');
const ALWAYS_FORBIDDEN = [/[\\/]src[\\/]config[\\/]config-manager\.js$/, /[\\/]node_modules[\\/]dotenv[\\/]/];
const MONGOOSE = /[\\/]node_modules[\\/]mongoose[\\/]/;

function requireServer(relative, { allowMongoose = false } = {}) {
  const forbidden = allowMongoose ? ALWAYS_FORBIDDEN : [...ALWAYS_FORBIDDEN, MONGOOSE];
  const originalLoad = Module._load;
  Module._load = function guardedLoad(request, parent, isMain) {
    const file = Module._resolveFilename(request, parent, isMain);
    if (forbidden.some((re) => re.test(file))) {
      throw new Error(`port kit: ${relative} tried to load ${path.relative(SERVER, file)} (forbidden: it reads Server/.env or a database)`);
    }
    return originalLoad.apply(this, arguments);
  };
  try {
    return require(path.join(SERVER, relative));
  } finally {
    Module._load = originalLoad;
  }
}

/** A logger that discards everything (CalculationService takes one). */
const silentLogger = Object.freeze({ debug() {}, info() {}, warn() {}, error() {} });

/** A directory's entries in one order on every machine (Windows lists them so; Linux in no order). */
const listDir = (dir) => {
  const key = (e) => e.name.toUpperCase();
  return fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => (key(a) < key(b) ? -1 : 1));
};

module.exports = { SERVER, listDir, requireServer, silentLogger };
