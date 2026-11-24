'use strict';
/**
 * Preloaded (`node --require`) into the sandbox child before any Server code. See sandbox.js.
 */
const Module = require('node:module');
const net = require('node:net');
const tls = require('node:tls');
const dns = require('node:dns');

const refuse = (what) => () => {
  throw new Error(`sandbox: ${what} is blocked (the port kit never talks to the network)`);
};

// No .env file is ever read.
const originalLoad = Module._load;
Module._load = function sandboxLoad(request, parent, isMain) {
  if (request === 'dotenv' || request === 'dotenv/config') {
    return { config: () => ({ parsed: {} }), parse: () => ({}) };
  }
  return originalLoad.apply(this, arguments);
};

// No outbound connections.
net.Socket.prototype.connect = refuse('net.Socket#connect');
net.connect = refuse('net.connect');
net.createConnection = refuse('net.createConnection');
tls.connect = refuse('tls.connect');
dns.lookup = refuse('dns.lookup');
dns.resolve = refuse('dns.resolve');

/** Called by sandbox scripts to hand back their result and exit (timers started by Server code don't matter). */
global.sandboxEmit = (value) => {
  process.stdout.write(`\u0001SANDBOX-JSON\u0001${JSON.stringify(value)}`, () => process.exit(0));
};
