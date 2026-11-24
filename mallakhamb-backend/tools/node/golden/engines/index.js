'use strict';
/** Every engine with golden vectors, loaded lazily (each requires Server modules under the guard). */
module.exports = {
  scoring: () => require('./scoring'),
  ranking: () => require('./ranking'),
  team: () => require('./team'),
  qualification: () => require('./qualification'),
  fees: () => require('./fees'),
  eligibility: () => require('./eligibility'),
  panel: () => require('./panel'),
  runningOrder: () => require('./running-order'),
};
