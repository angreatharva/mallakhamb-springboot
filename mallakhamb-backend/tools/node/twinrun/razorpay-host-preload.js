'use strict';
/**
 * Preloaded (`NODE_OPTIONS=--require ...`) into a Node server under test when TWINRUN_RAZORPAY_HOST is set: every
 * `new Razorpay(...)` talks to that host (a local fake, contract/razorpay-fake.js) instead of api.razorpay.com. The
 * twin-run guard refuses anything but loopback anyway; this only says where on loopback.
 */
const Module = require('node:module');

const HOST = process.env.TWINRUN_RAZORPAY_HOST;
const wrapped = new WeakMap();
const originalLoad = Module._load;
Module._load = function razorpayHostLoad(request) {
  const out = originalLoad.apply(this, arguments);
  if (request !== 'razorpay' || !HOST || typeof out !== 'function') return out;
  if (!wrapped.has(out)) {
    class TwinRazorpay extends out {
      constructor(options) {
        super(options);
        this.api.rq.defaults.baseURL = HOST;
      }
    }
    wrapped.set(out, TwinRazorpay);
  }
  return wrapped.get(out);
};
