'use strict';
/**
 * Golden vectors for the kernel value objects that copy a single Node rule: pagination (utils/data/pagination.util),
 * player login ids (utils/data/player-login-id.util), email normalisation (utils/validation/sanitization.util).
 */
const { fc, name } = require('./arb');
const { requireServer } = require('../../lib/server');

const pagination = requireServer('src/utils/data/pagination.util');
const login = requireServer('src/utils/data/player-login-id.util');
const sanitization = requireServer('src/utils/validation/sanitization.util');

const pageArg = fc.oneof(
  { weight: 4, arbitrary: fc.integer({ min: -5, max: 300 }) },
  { weight: 3, arbitrary: fc.integer({ min: -5, max: 300 }).map(String) },
  { weight: 1, arbitrary: fc.constantFrom(undefined, null, '', 'x', '2abc', ' 7', '1e2', '0x10', 2.7, '3.9', NaN, -0) },
);

const personName = fc.oneof(
  { weight: 4, arbitrary: name },
  { weight: 2, arbitrary: fc.constantFrom('Éva', 'José', 'Ñuñez', 'Zoë', 'D&#x27;Souza', 'O&#39;Brien', 'A&amp;B', '&lt;b&gt;', 'Mary-Jane', 'St. John', '  Raj  ', 'ABCDEFGHIJKLMNOPQRSTUVWXYZ', 'İlkay', 'ΣΟΦΙΑΣ', 'ﬁonn', 'Ø', 'Łukasz', 'Ǆemal') },
  { weight: 1, arbitrary: fc.constantFrom('', null, undefined, '123', '   ') },
);
const dob = fc.oneof(
  { weight: 4, arbitrary: fc.integer({ min: Date.UTC(1950, 0, 1), max: Date.UTC(2022, 11, 31) }).map((ms) => new Date(ms).toISOString().slice(0, 10)) },
  { weight: 2, arbitrary: fc.integer({ min: Date.UTC(1950, 0, 1), max: Date.UTC(2022, 11, 31) }).map((ms) => new Date(ms)) },
  { weight: 1, arbitrary: fc.constantFrom('', null, undefined, 'x', '2014-12-31T23:30:00+05:30', '2000-02-29', '1999-12-31T23:59:59.999Z') },
);
const loginIdRaw = fc.oneof(
  { weight: 3, arbitrary: fc.constantFrom('aarav.patil.010514', 'aarav.patil.010514.2', 'player.010514', 'a.b', 'a', 'a.b.c.d.e', 'A.B', 'aarav..patil', '.aarav', 'aarav.', 'ab.c1', 'zoe.d.311299.10') },
  { weight: 2, arbitrary: fc.constantFrom('  Aarav.Patil.010514  ', 'AARAV.PATIL', 'aarav@x.com', '', ' ', null, undefined, 42) },
  { weight: 1, arbitrary: fc.string({ maxLength: 16 }) },
);
const email = fc.oneof(
  { weight: 3, arbitrary: fc.constantFrom('a@b.com', '  A@B.COM ', 'Rohit.Patil@Gmail.com', 'İlkay@x.com', 'ΣΟΦΙΑΣ@x.gr', 'straße@x.de', ' x@y.z﻿', 'ﬁ@x.com') },
  { weight: 1, arbitrary: fc.constantFrom('', '   ', null, undefined, 12, 'no-at-sign') },
  { weight: 1, arbitrary: fc.string({ maxLength: 12 }) },
);

const operations = {
  paginationMeta: { run: (total, page, limit) => pagination.getPaginationMeta(total, page, limit), args: fc.tuple(fc.integer({ min: 0, max: 5000 }), pageArg, pageArg) },
  baseLoginId: { run: (f, l, d) => login.baseLoginId(f, l, d), args: fc.tuple(personName, personName, dob) },
  nextFreeLoginId: {
    run: (base, taken) => login.nextFreeLoginId(base, taken),
    args: fc.tuple(fc.constantFrom('aarav.patil.010514', 'player.311299'), fc.subarray(['aarav.patil.010514', 'aarav.patil.010514.2', 'aarav.patil.010514.3', 'aarav.patil.010514.5', 'player.311299', 'player.311299.2'])),
  },
  normalizeLoginId: { run: (raw) => login.normalizeLoginId(raw), args: fc.tuple(loginIdRaw) },
  loginIdPattern: { run: (raw) => login.LOGIN_ID_PATTERN.test(raw), args: fc.tuple(loginIdRaw.filter((v) => typeof v === 'string')) },
  normalizeEmail: { run: (e) => sanitization.normalizeEmail(e), args: fc.tuple(email) },
};

function curated() {
  return {
    paginationMeta: [[0, 1, 20], [101, 2, 50], [100, 1, 1000], [5, '0', '-3'], [5, undefined, undefined]],
    baseLoginId: [['Aarav', 'Patil', '2014-05-01'], ['', '', '2014-05-01'], ['Éva', 'D&#x27;Souza', '2010-12-31'], ['आरव', 'Patil', '2014-05-01'], ['Aarav', 'Patil', null]],
  };
}

const counts = { nextFreeLoginId: { committed: 300, full: 5000 } };

module.exports = { name: 'values', operations, curated, counts };
