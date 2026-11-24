'use strict';
// Runs inside the sandbox (test/sandbox.test.js): reports what the sandbox allows.
const net = require('node:net');
const dns = require('node:dns');
const result = {};
result.dotenv = require('dotenv').config(); // would read Server/.env without the stub
result.envKeys = Object.keys(process.env).sort();
const attempt = (name, fn) => {
  try {
    fn();
    result[name] = 'allowed';
  } catch (e) {
    result[name] = String(e.message);
  }
};
attempt('netConnect', () => net.connect(27017, '127.0.0.1'));
attempt('socketConnect', () => new net.Socket().connect(443, 'example.com'));
attempt('dnsLookup', () => dns.lookup('example.com', () => {}));
global.sandboxEmit(result);
