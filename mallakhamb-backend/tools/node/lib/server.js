'use strict';
/**
 * Loads modules from the Node reference (Server/) for the port kit.
 *
 * Guard: the kit may only load pure code. While a Server module is being
 * required, any attempt to load the config manager, dotenv or mongoose is
 * refused BEFORE it runs: Server/.env points at real Atlas data, and tools
 * must never read it (CLAUDE.md).
 */
const path = require('node:path');
const Module = require('node:module');

const SERVER = path.resolve(__dirname, '..', '..', '..', '..', 'Server');
const FORBIDDEN = [/[\\/]src[\\/]config[\\/]config-manager\.js$/, /[\\/]node_modules[\\/]dotenv[\\/]/, /[\\/]node_modules[\\/]mongoose[\\/]/];

function requireServer(relative) {
  const originalLoad = Module._load;
  Module._load = function guardedLoad(request, parent, isMain) {
    const file = Module._resolveFilename(request, parent, isMain);
    if (FORBIDDEN.some((re) => re.test(file))) {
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

module.exports = { SERVER, requireServer, silentLogger };
