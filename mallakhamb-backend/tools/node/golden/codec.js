'use strict';
/**
 * JSON encoding for golden vectors.
 *
 * Plain JSON loses things the engines depend on. Encoded as:
 *   -0, NaN, Infinity, -Infinity  ->  { "$n": "-0" | "NaN" | "Infinity" | "-Infinity" }
 *   undefined in an argument list  ->  { "$u": 1 }   (default parameters behave differently)
 *   undefined object properties    ->  omitted, as on the wire (JSON.stringify drops them)
 *
 * Finite numbers are written by JSON.stringify, which is JS's shortest
 * round-trip rendering: the Java side compares its rendered double to this
 * text exactly (04 §3).
 */

function encode(value) {
  if (typeof value === 'number') {
    if (Object.is(value, -0)) return { $n: '-0' };
    if (!Number.isFinite(value)) return { $n: String(value) };
    return value;
  }
  if (value === undefined) return { $u: 1 };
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
    if ('$n' in value && Object.keys(value).length === 1) return value.$n === '-0' ? -0 : Number(value.$n);
    if ('$u' in value && Object.keys(value).length === 1) return undefined;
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
    record = { op, args: encodedArgs, throws: String(e && e.message) };
  }
  return JSON.stringify(record);
}

module.exports = { encode, decode, line };
