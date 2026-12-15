'use strict';
/** Every engine with golden vectors, loaded lazily (each requires Server modules under the guard). */
module.exports = {
  jsnumber: () => require('./jsnumber'),
  scoring: () => require('./scoring'),
  ranking: () => require('./ranking'),
  team: () => require('./team'),
  qualification: () => require('./qualification'),
  fees: () => require('./fees'),
  eligibility: () => require('./eligibility'),
  panel: () => require('./panel'),
  runningOrder: () => require('./running-order'),
  values: () => require('./values'),
  rooms: () => require('./rooms'),
  jssort: () => require('./jssort'),
};
