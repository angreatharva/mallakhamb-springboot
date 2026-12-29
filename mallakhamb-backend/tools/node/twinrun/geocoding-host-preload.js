'use strict';
/**
 * Preloaded into a Node server under test: with TWINRUN_GEOCODING_HOST set, every fetch() of maps.googleapis.com goes
 * to that host (a local fake, contract/geocoding-fake.js) instead. The twin-run guard refuses anything but loopback
 * anyway; this only says where on loopback.
 */
const HOST = process.env.TWINRUN_GEOCODING_HOST;
if (HOST) {
  const original = globalThis.fetch;
  globalThis.fetch = (url, options) => original(typeof url === 'string' ? url.replace('https://maps.googleapis.com', HOST) : url, options);
}
