'use strict';
/**
 * gen-catalogues, report mode (07 §1 generator 2), first slice: error codes
 * and Socket.IO event names. It compares what the registries define
 * (`errors/error-codes.js`, `socket/events/event-types.js`) with the literals
 * the code actually uses, in Server/src and (for events) Web/src.
 *
 * Text scan, not an AST: it reports with file:line so every row can be
 * checked by eye. The full generator (Stage 2) moves to Babel.
 */
const fs = require('node:fs');
const path = require('node:path');
const { SERVER, requireServer } = require('../lib/server');

const WEB = path.resolve(SERVER, '..', 'Web');

function files(dir, exts) {
  const out = [];
  const stack = [dir];
  while (stack.length) {
    const d = stack.pop();
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      if (e.name === 'node_modules' || e.name === 'dist' || e.name.startsWith('.')) continue;
      const p = path.join(d, e.name);
      if (e.isDirectory()) stack.push(p);
      else if (exts.some((x) => e.name.endsWith(x)) && !/\.(test|spec)\./.test(e.name)) out.push(p);
    }
  }
  return out.sort();
}

function scan(fileList, regexes, base) {
  const hits = new Map(); // value -> [file:line]
  for (const file of fileList) {
    const lines = fs.readFileSync(file, 'utf8').split('\n');
    lines.forEach((text, i) => {
      if (/^\s*(\/\/|\*)/.test(text)) return; // comments
      for (const re of regexes) {
        for (const m of text.matchAll(re)) {
          const where = `${path.relative(base, file).replace(/\\/g, '/')}:${i + 1}`;
          if (!hits.has(m[1])) hits.set(m[1], []);
          hits.get(m[1]).push(where);
        }
      }
    });
  }
  return hits;
}

function errorCodes() {
  const registry = requireServer('src/errors/error-codes');
  const defined = new Set(Object.values(registry.ERROR_CODES || registry));
  const used = scan(
    files(path.join(SERVER, 'src'), ['.js']).filter((f) => !f.endsWith(path.join('errors', 'error-codes.js'))),
    [/\b(?:code|errorCode)\s*:\s*['"]([A-Z][A-Z0-9_]{2,})['"]/g, /new \w*Error\([^)]*?['"]([A-Z][A-Z0-9_]{3,})['"]/g],
    SERVER,
  );
  const viaRegistry = scan(files(path.join(SERVER, 'src'), ['.js']), [/ERROR_CODES\.([A-Z][A-Z0-9_]+)/g], SERVER);
  return {
    defined: [...defined].sort(),
    literalNotDefined: [...used].filter(([c]) => !defined.has(c)).sort(([a], [b]) => a.localeCompare(b)).map(([code, where]) => ({ code, where })),
    literalAlsoDefined: [...used].filter(([c]) => defined.has(c)).map(([code, where]) => ({ code, uses: where.length })),
    definedNeverReferenced: [...defined].filter((c) => !used.has(c) && !viaRegistry.has(c)).sort(),
  };
}

function socketEvents() {
  const registry = requireServer('src/socket/events/event-types');
  // value -> every constant name for it (the registry has aliases, e.g. SCORE_SAVED and SCORE_SAVED_REST)
  const byName = new Map();
  for (const [k, v] of Object.entries(registry)) {
    if (typeof v !== 'string') continue;
    if (!byName.has(v)) byName.set(v, []);
    byName.get(v).push(k);
  }
  const literal = [
    /\.(?:emit|on|once|off)\(\s*['"]([a-z][a-z0-9_:]*)['"]/g,
    // socketManager.emitToRoom(room, 'name', …) / emitToRooms / emitToUser
    /\.emitTo\w*\(\s*[^,'"()]+,\s*['"]([a-z][a-z0-9_:]*)['"]/g,
  ];
  const serverFiles = files(path.join(SERVER, 'src'), ['.js']).filter((f) => !f.endsWith('event-types.js'));
  const server = scan(serverFiles, literal, SERVER);
  const web = scan(files(path.join(WEB, 'src'), ['.js', '.jsx']), literal, WEB);
  const constantsUsed = scan(serverFiles, [/\b(?:EventTypes|EVENTS|EVENT_TYPES)\.([A-Z][A-Z0-9_]+)/g], SERVER);
  const usedConstNames = new Set(constantsUsed.keys());
  const builtin = new Set([
    // Socket.IO / Engine.IO lifecycle
    'connect', 'connection', 'disconnect', 'connect_error', 'error', 'reconnect', 'reconnect_attempt', 'ping', 'close', 'open', 'upgrade',
    // streams, processes and the MongoDB driver's connection events (not Socket.IO)
    'data', 'end', 'finish', 'message', 'exit', 'change', 'connected', 'disconnected', 'reconnected', 'reconnecting', 'fullsetup',
  ]);
  return {
    defined: [...byName.keys()].sort(),
    serverLiteralNotInRegistry: [...server].filter(([e]) => !byName.has(e) && !builtin.has(e)).map(([event, where]) => ({ event, where })),
    webEventsNotInRegistry: [...web].filter(([e]) => !byName.has(e) && !builtin.has(e)).map(([event, where]) => ({ event, where })),
    webEvents: [...web.keys()].filter((e) => !builtin.has(e)).sort(),
    registryNeverReferenced: [...byName].filter(([v, keys]) => !keys.some((k) => usedConstNames.has(k)) && !server.has(v)).map(([v]) => v).sort(),
    aliases: [...byName].filter(([, keys]) => keys.length > 1).map(([event, keys]) => ({ event, constants: keys })),
  };
}

function report() {
  return { errorCodes: errorCodes(), socketEvents: socketEvents() };
}

module.exports = { report };
