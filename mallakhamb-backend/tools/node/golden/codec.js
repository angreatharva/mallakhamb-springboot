'use strict';
/**
 * JSON encoding for golden vectors.
 *
 * Plain JSON loses things the engines depend on. Encoded as:
 *   -0, NaN, Infinity, -Infinity  ->  { "$n": "-0" | "NaN" | "Infinity" | "-Infinity" }
 *   Date                          ->  { "$d": "<ISO-8601>" }   (an invalid Date -> { "$d": null })
 *   Set                           ->  { "$set": [ ... ] }       (insertion order)
 *   undefined in an argument list  ->  { "$u": 1 }   (default parameters behave differently)
 *   undefined object properties    ->  omitted, as on the wire (JSON.stringify drops them)
 *   a thrown error                 ->  "throws": { "type": "ValidationError", "message": "..." }
 *
 * Finite numbers are written by JSON.stringify, which is JS's shortest
 * round-trip rendering: the Java side compares its rendered double to this
 * text exactly (04 §3).
 */

const isMarker = (value, key) => Object.keys(value).length === 1 && key in value;

function encode(value) {
  if (typeof value === 'number') {
    if (Object.is(value, -0)) return { $n: '-0' };
    if (!Number.isFinite(value)) return { $n: String(value) };
    return value;
  }
  if (value === undefined) return { $u: 1 };
  // Brand check, not instanceof: env.js swaps the global Date for a frozen-clock subclass.
  if (Object.prototype.toString.call(value) === '[object Date]') {
    return { $d: Number.isNaN(value.getTime()) ? null : value.toISOString() };
  }
  if (value instanceof Set) return { $set: [...value].map(encode) };
  if (Array.isArray(value)) return value.map(encode);
  if (value && typeof value === 'object') {
    const out = {};
    for (const [k, v] of Object.entries(value)) if (v !== undefined) out[k] = encode(v);
    return out;
  }
  return value;
}

function decode(value) {
  if (Array.isArray(value)) return value.map(decode);
  if (value && typeof value === 'object') {
    if (isMarker(value, '$n')) return value.$n === '-0' ? -0 : Number(value.$n);
    if (isMarker(value, '$u')) return undefined;
    if (isMarker(value, '$d')) return new Date(value.$d === null ? NaN : value.$d);
    if (isMarker(value, '$set')) return new Set(value.$set.map(decode));
    const out = {};
    for (const [k, v] of Object.entries(value)) out[k] = decode(v);
    return out;
  }
  return value;
}

/** One JSONL line: {"op", "args", "out"} or {"op", "args", "throws"}. */
function line(op, args, run) {
  // Encode first (an engine that mutates its input must not rewrite the record), then run on the decoded copy,
  // so Node computes from exactly what is stored (e.g. an `undefined` property is absent in both).
  const encodedArgs = encode(args);
  let record;
  try {
    record = { op, args: encodedArgs, out: encode(run(...decode(encodedArgs))) };
  } catch (e) {
    record = { op, args: encodedArgs, throws: { type: (e && e.name) || 'Error', message: String(e && e.message) } };
  }
  return JSON.stringify(record);
}

module.exports = { encode, decode, line };
