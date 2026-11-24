'use strict';
/**
 * Golden vectors for JS number semantics, the base every engine and the JSON
 * output stand on (04 §3): Number#toString (shortest round-trip rendering),
 * Number#toFixed, Math.round, and Number(string). The Java `JsNumber` must
 * match each exactly. No Server code is involved: this is the JS language.
 */
const { fc } = require('./arb');

/** Doubles that break naive ports: ties for toFixed, float noise, huge and tiny magnitudes, -0, NaN, ±Infinity. */
const double = fc.oneof(
  { weight: 4, arbitrary: fc.integer({ min: -100000, max: 100000 }).map((i) => i / 1000) },
  { weight: 3, arbitrary: fc.tuple(fc.integer({ min: -2000, max: 2000 }), fc.constantFrom(5, 15, 25, 35, 45, 55, 65, 75, 85, 95)).map(([i, t]) => i / 100 + t / 10000) },
  { weight: 2, arbitrary: fc.tuple(fc.integer({ min: 0, max: 200 }), fc.integer({ min: 0, max: 200 })).map(([a, b]) => a * 0.05 + b * 0.1) },
  { weight: 2, arbitrary: fc.double({ noNaN: false }) },
  { weight: 1, arbitrary: fc.double({ min: -1e-6, max: 1e-6 }) },
  { weight: 1, arbitrary: fc.integer({ min: -30, max: 30 }).chain((e) => fc.integer({ min: 1, max: 9999 }).map((m) => m * 10 ** e)) },
  { weight: 1, arbitrary: fc.constantFrom(-0, 0, NaN, Infinity, -Infinity, 1e21, 999999999999999900000, 1e-7, 0.000001, 123e-20, 5e-324, Number.MAX_VALUE, 0.1 + 0.2, 1.005, 8.1255, 9.225, -0.5, 0.49999999999999994, -2.5, 2.5) },
);

const numberString = fc.oneof(
  { weight: 4, arbitrary: double.map(String) },
  { weight: 3, arbitrary: fc.constantFrom('', ' ', ' 7 ', '\t8.5\n', ' 8 ', '　8', '8,5', '1e3', '1E-3', '.5', '5.', '+5', '-.5', '0x1F', '0X1f', '0o17', '0b101', '-0x10', 'Infinity', '-Infinity', '+Infinity', 'infinity', 'NaN', '1_000', '08', '00.5', 'abc', '12abc', '1.2.3', '--1', '1e', 'e3', '0.1e-2', '﻿5') },
  { weight: 1, arbitrary: fc.string({ maxLength: 6 }) },
);

const operations = {
  toString: { run: (x) => String(x), args: fc.tuple(double) },
  toFixed: { run: (x, d) => x.toFixed(d), args: fc.tuple(double, fc.integer({ min: 0, max: 6 })) },
  round: { run: (x) => Math.round(x), args: fc.tuple(double) },
  numberOf: { run: (s) => Number(s), args: fc.tuple(numberString) },
  jsonNumber: { run: (x) => JSON.stringify(x), args: fc.tuple(double) },
  dateToJson: {
    run: (ms) => new Date(ms).toJSON(),
    args: fc.tuple(fc.oneof(
      { weight: 6, arbitrary: fc.integer({ min: Date.UTC(1900, 0, 1), max: Date.UTC(2100, 0, 1) }) },
      { weight: 2, arbitrary: fc.integer({ min: -8.64e15, max: 8.64e15 }) },
      { weight: 1, arbitrary: fc.constantFrom(0, -1, 1, 8.64e15, -8.64e15, Date.UTC(10000, 0, 1), Date.UTC(-1, 0, 1), Date.UTC(0, 0, 1) - 1, 1700000000120) },
    )),
  },
  dateParse: {
    run: (s) => new Date(s).getTime(),
    args: fc.tuple(fc.oneof(
      { weight: 4, arbitrary: fc.tuple(fc.integer({ min: 1900, max: 2100 }), fc.integer({ min: 1, max: 12 }), fc.integer({ min: 1, max: 31 })).map(([y, m, d]) => `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`) },
      { weight: 3, arbitrary: fc.tuple(fc.integer({ min: 1900, max: 2100 }), fc.integer({ min: 1, max: 12 }), fc.integer({ min: 1, max: 28 }), fc.integer({ min: 0, max: 24 }), fc.integer({ min: 0, max: 60 }), fc.integer({ min: 0, max: 60 }), fc.integer({ min: 0, max: 999 }), fc.constantFrom('', 'Z', '+05:30', '-08:00', '+00:00', 'z')).map(([y, mo, d, h, mi, s, ms, z]) => `${y}-${String(mo).padStart(2, '0')}-${String(d).padStart(2, '0')}T${String(h).padStart(2, '0')}:${String(mi).padStart(2, '0')}:${String(s).padStart(2, '0')}.${String(ms).padStart(3, '0')}${z}`) },
      { weight: 2, arbitrary: fc.constantFrom('2014', '2014-05', '2014-05-01T10:00', '2014-05-01T10:00Z', '2014-05-01T10:00:30', '2014-05-01T24:00:00Z', '2014-05-01T24:00:01Z', '2000-02-29', '2001-02-29', '2014-04-31', '2014-13-01', '2014-00-10', '2014-05-00', '+002014-05-01', '-000001-01-01T00:00:00Z', '-000000-01-01', '2014-5-1', '2014/05/01', '01/05/2014', '31/12/2014', '', ' ', 'x', '2014-05-01 10:00', '2014-05-01T10:00:00.1Z', '2014-05-01T10:00:00.12345Z', '2014-05-01T10:00:00,5Z', '2014-05-01t10:00:00z', ' 2014-05-01', '2014-05-01 ') },
    )),
  },
  parseIntAuto: { run: (s) => parseInt(s), args: fc.tuple(fc.oneof(numberString, fc.constantFrom('0x10', '0X1f', '-0x10', '+0x1F', '0x', '0xg', ' 0x1A ', '010', '0b11', '0o7', '12abc', '0x1fffffffffffff'))) },
  parseInt10: { run: (s) => parseInt(s, 10), args: fc.tuple(fc.oneof(numberString, fc.constantFrom('12abc', '  42px', '-0', '+7', '0x1A', '1e3', '3.99', '', '-', '+-1', '９', '12345678901234567890123', '0012'))) },
};

function curated() {
  return {
    toFixed: [[1.005, 2], [8.1255, 3], [9.2255, 3], [1.0005, 3], [2.5, 0], [-2.5, 0], [-0, 2], [-0.0004, 3], [1e21, 2], [1.45, 1], [0.000001, 7], [NaN, 2], [-Infinity, 3]],
    round: [[0.5], [-0.5], [1.5], [-1.5], [0.49999999999999994], [-0.49999999999999994], [-0], [2 ** 53], [4503599627370495.5]],
    toString: [[9], [9.0], [8.1], [1e21], [1e-7], [0.000001], [123456789012345680000], [-0], [5e-324], [0.1 + 0.2]],
  };
}

module.exports = { name: 'jsnumber', operations, curated };
