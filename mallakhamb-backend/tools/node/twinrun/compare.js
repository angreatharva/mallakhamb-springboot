'use strict';
/**
 * How a replayed exchange is compared with the recorded one (04 §2, "normalise, then compare").
 *
 * Every string is cut into fixed text and volatile tokens (the classes below). The fixed text must match byte for
 * byte. Volatile tokens of an *identity* class (ObjectIds, tokens, uuids) must pair up consistently: the first time a
 * recorded value meets a replayed one they are bound, both ways, and every later sighting must agree - that is what
 * proves "the same id in the same places". Volatile tokens of a *time* or *noise* class (timestamps, hashes with a
 * random salt, correlation ids) may differ. JWTs are opened: header and claims are compared like JSON, with the time
 * claims treated as times, and only the signature may differ.
 *
 * JSON bodies are compared as trees, key order included (the wire is byte-identical, D-rule). EJSON `$date` values
 * are times.
 */

/**
 * Volatile token classes, most specific first. `bind`: an identity that must pair up consistently. `rebind`: an
 * identity that may be re-paired - a JWT is a function of its claims and the second it was issued, so two logins in one
 * second give one token on one side and two on the other; its claims are compared instead.
 */
const CLASSES = [
  { name: 'jwt', bind: true, rebind: true, re: String.raw`eyJ[\w-]+\.eyJ[\w-]+\.[\w-]+` },
  // data-encryption.util: v1:<iv>:<tag>:<ciphertext>, random IV each time.
  { name: 'sealed', bind: false, re: String.raw`\bv1:[A-Za-z0-9+/]{16}:[A-Za-z0-9+/]{22}==:[A-Za-z0-9+/]+={0,2}` },
  { name: 'csrf', bind: true, re: String.raw`\b[0-9a-f]{64}\.[0-9a-z]+\.[\w-]{43}(?![\w-])` },
  { name: 'bcrypt', bind: false, re: String.raw`\$2[aby]\$\d\d\$[./A-Za-z0-9]{53}` },
  { name: 'uuid', bind: true, re: String.raw`\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b` },
  { name: 'correlation', bind: false, re: String.raw`\b\d{13}-[0-9a-f]{16}\b` },
  { name: 'hex', bind: true, re: String.raw`\b(?:[0-9a-f]{80}|[0-9a-f]{64}|[0-9a-f]{40}|[0-9a-f]{32})\b` },
  // After a word boundary, or after `_` (a room id, `competition_<id>`).
  { name: 'oid', bind: true, re: String.raw`(?:\b|(?<=_))[0-9a-f]{24}\b` },
  { name: 'iso', bind: false, re: String.raw`\b\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,3})?Z` },
  { name: 'httpdate', bind: false, re: String.raw`\b(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), \d\d (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) \d{4} \d\d:\d\d:\d\d GMT` },
  // Express's weak ETag, length and hash of the body. The body itself is compared (zips file by file, and a zip's
  // compressed length moves with the times inside it), so the ETag adds nothing and is noise as a whole.
  { name: 'etag', bind: false, re: String.raw`(?<=W/")[0-9a-f]+-[A-Za-z0-9+/]{27}(?=")` },
];
const TOKEN = new RegExp(CLASSES.map((c) => `(${c.re})`).join('|'), 'g');
const TIME_CLAIMS = new Set(['iat', 'exp', 'nbf', 'auth_time']);
/**
 * Content-Type is compared with the whitespace around its `;` ignored: Tomcat writes `application/json;charset=utf-8`
 * where Express writes `application/json; charset=utf-8` (MIGRATION-STATUS drift, K52), the same media type.
 */
const mediaType = (v) => v.replace(/[ \t]*;[ \t]*/g, ';');
/** Headers whose value is a time (seconds left in a rate-limit window): any number on both sides. */
const TIME_HEADERS = new Set(['ratelimit-reset', 'x-ratelimit-reset']);

/** Cut `s` into fixed text and volatile tokens. */
function tokenize(s) {
  const fixed = [];
  const tokens = [];
  let last = 0;
  for (const m of s.matchAll(TOKEN)) {
    const cls = CLASSES[m.slice(1).findIndex((g) => g !== undefined)];
    fixed.push(s.slice(last, m.index));
    tokens.push({ cls, value: m[0] });
    last = m.index + m[0].length;
  }
  fixed.push(s.slice(last));
  return { fixed, tokens };
}

/**
 * The recorded -> replayed bindings of identity tokens, checked both ways. A fork sees its parent's bindings and keeps
 * its own on top, so a trial comparison can be thrown away or committed.
 */
class Bindings {
  constructor(parent = null) {
    this.parent = parent;
    this.forward = new Map();
    this.backward = new Map();
  }

  /** The replay value bound to a recorded one, if any. */
  lookup(recorded) {
    return this.forward.has(recorded) ? this.forward.get(recorded) : this.parent?.lookup(recorded);
  }

  reverse(replayed) {
    return this.backward.has(replayed) ? this.backward.get(replayed) : this.parent?.reverse(replayed);
  }

  /** Bind or check; returns null when consistent, else a description of the conflict. */
  pair(recorded, replayed, rebind = false) {
    if (rebind) {
      this.forward.set(recorded, replayed);
      return null;
    }
    const f = this.lookup(recorded);
    const b = this.reverse(replayed);
    if (f === undefined && b === undefined) {
      this.forward.set(recorded, replayed);
      this.backward.set(replayed, recorded);
      return null;
    }
    if (f === replayed) return null;
    return f !== undefined ? `already bound to ${f}` : `replayed value already stands for ${b}`;
  }

  /** `s` (from the corpus) with every bound identity token replaced by its replay counterpart. */
  translate(s) {
    return s.replace(TOKEN, (token) => this.lookup(token) ?? token);
  }

  fork() {
    return new Bindings(this);
  }

  /** Move a fork's bindings into its parent. */
  commit() {
    for (const [k, v] of this.forward) this.parent.forward.set(k, v);
    for (const [k, v] of this.backward) this.parent.backward.set(k, v);
  }
}

const { readZip, isZip } = require('./zip');

const decodeJwtPart = (part) => JSON.parse(Buffer.from(part, 'base64url').toString('utf8'));

/**
 * Compares recorded and replayed values, collecting differences as { where, recorded, replayed, why }.
 *
 * `rules` (from twinrun/compare-rules.json, already narrowed to the request's route) relax one place each, and each
 * names the finding that justifies it: `multiset` compares an array without element order, `key-order` compares an
 * object without key order, `first-line` compares a string by its first line only.
 */
class Comparer {
  constructor(bindings, rules = []) {
    this.bindings = bindings;
    this.rules = rules;
    this.diffs = [];
  }

  diff(where, recorded, replayed, why) {
    this.diffs.push({ where, recorded, replayed, why });
  }

  ruleAt(where, kind) {
    return this.rules.some((r) => r.compare === kind && r.whereRe.test(where));
  }

  /** Run `fn` on a throwaway comparer over forked bindings; keep its bindings only when it found no difference. */
  trial(fn) {
    const fork = this.bindings.fork();
    const t = new Comparer(fork, this.rules);
    fn(t);
    if (t.diffs.length) return false;
    fork.commit();
    return true;
  }

  string(where, recorded, replayed) {
    if (this.ruleAt(where, 'first-line')) {
      recorded = recorded.split('\n', 1)[0];
      replayed = replayed.split('\n', 1)[0];
    }
    if (recorded === replayed) {
      // Identical, but identity tokens inside still bind (a value both sides happen to share).
      for (const t of tokenize(recorded).tokens) {
        const conflict = t.cls.bind ? this.bindings.pair(t.value, t.value, t.cls.rebind) : null;
        if (conflict) this.diff(where, t.value, t.value, `${t.cls.name} ${conflict}`);
      }
      return;
    }
    const a = tokenize(recorded);
    const b = tokenize(replayed);
    if (a.tokens.length !== b.tokens.length || a.fixed.some((f, i) => f !== b.fixed[i])
        || a.tokens.some((t, i) => t.cls !== b.tokens[i].cls)) {
      this.diff(where, recorded, replayed, 'text differs');
      return;
    }
    a.tokens.forEach((t, i) => {
      const r = b.tokens[i].value;
      if (t.cls.name === 'jwt') this.jwt(`${where}<jwt>`, t.value, r);
      if (t.cls.bind && t.value !== r) {
        const conflict = this.bindings.pair(t.value, r, t.cls.rebind);
        if (conflict) this.diff(where, t.value, r, `${t.cls.name} ${conflict}`);
      }
    });
  }

  jwt(where, recorded, replayed) {
    const [h1, p1] = recorded.split('.');
    const [h2, p2] = replayed.split('.');
    let a;
    let b;
    try {
      a = { header: decodeJwtPart(h1), claims: decodeJwtPart(p1) };
      b = { header: decodeJwtPart(h2), claims: decodeJwtPart(p2) };
    } catch {
      this.diff(where, recorded, replayed, 'JWT does not decode');
      return;
    }
    this.json(`${where}.header`, a.header, b.header);
    const keysA = Object.keys(a.claims);
    const keysB = Object.keys(b.claims);
    if (keysA.join() !== keysB.join()) this.diff(`${where}.claims`, keysA, keysB, 'claim names differ');
    for (const k of keysA) {
      if (TIME_CLAIMS.has(k)) {
        if (typeof a.claims[k] !== typeof b.claims[k]) this.diff(`${where}.${k}`, a.claims[k], b.claims[k], 'time claim type');
      } else if (k in b.claims) this.json(`${where}.${k}`, a.claims[k], b.claims[k]);
    }
  }

  /**
   * Two parsed JSON (or EJSON) values. `unordered`: key order is not compared (stored documents: Node writes some
   * through racing upserts, and a client sees a stored document's key order only through a response, which is
   * compared strictly).
   */
  json(where, a, b, unordered = false) {
    if (typeof a === 'string' && typeof b === 'string') return this.string(where, a, b);
    if (a === null || b === null || typeof a !== 'object' || typeof b !== 'object') {
      if (!Object.is(a, b)) this.diff(where, a, b, 'value differs');
      return;
    }
    if (Array.isArray(a) !== Array.isArray(b)) return this.diff(where, a, b, 'array vs object');
    if (Array.isArray(a)) {
      if (a.length !== b.length) return this.diff(where, a.length, b.length, 'array length');
      if (this.ruleAt(where, 'multiset')) return this.multiset(where, a, b, unordered);
      a.forEach((x, i) => this.json(`${where}[${i}]`, x, b[i], unordered));
      return;
    }
    const ka = Object.keys(a);
    const kb = Object.keys(b);
    if (ka.length === 1 && ka[0] === '$date' && kb.length === 1 && kb[0] === '$date') return; // a time
    const sa = [...ka].sort().join('\u0000');
    if (sa !== [...kb].sort().join('\u0000')) return this.diff(where, ka, kb, 'keys differ');
    // Same keys: the order is a difference of its own, and the values are still compared.
    if (!unordered && ka.join('\u0000') !== kb.join('\u0000') && !this.ruleAt(where, 'key-order')) this.diff(where, ka, kb, 'key order differs');
    for (const k of ka) this.json(`${where}.${k}`, a[k], b[k], unordered);
  }

  /** An array compared without element order: each recorded element pairs with the first replayed one that matches. */
  multiset(where, a, b, unordered) {
    const left = b.map((x, i) => i);
    a.forEach((x, i) => {
      const j = left.findIndex((k) => this.trial((t) => t.json(`${where}[${i}]`, x, b[k], unordered)));
      if (j >= 0) left.splice(j, 1);
      else this.diff(`${where}[${i}]`, x, null, 'no matching element on replay (multiset)');
    });
  }

  /** A body as stored by the proxy ({text} | {base64} | null). */
  body(where, a, b) {
    if (!a || !b) {
      if (a || b) this.diff(where, a, b, 'body present on one side');
      return;
    }
    if (a.encoding !== b.encoding) this.diff(`${where}.encoding`, a.encoding, b.encoding, 'content encoding differs');
    if (a.base64 !== undefined || b.base64 !== undefined) {
      const ba = Buffer.from(a.base64 ?? '', 'base64');
      const bb = Buffer.from(b.base64 ?? '', 'base64');
      if (isZip(ba) && isZip(bb)) this.zip(where, ba, bb);
      else if (!ba.equals(bb)) this.diff(where, '<binary>', '<binary>', 'binary body differs');
      return;
    }
    let ja;
    let jb;
    try {
      ja = JSON.parse(a.text);
      jb = JSON.parse(b.text);
    } catch {
      return this.string(where, a.text, b.text);
    }
    this.json(where, ja, jb);
  }

  /** A zip (an .xlsx): the same files in the same order, each compared as text (XML carries times) or as bytes. */
  zip(where, a, b) {
    let ea;
    let eb;
    try {
      ea = readZip(a);
      eb = readZip(b);
    } catch (error) {
      this.diff(where, '<zip>', '<zip>', `zip does not read: ${error.message}`);
      return;
    }
    const names = (es) => es.map((e) => e.name);
    if (names(ea).join() !== names(eb).join()) return this.diff(where, names(ea), names(eb), 'zip entries differ');
    ea.forEach((e, i) => {
      if (/\.(xml|rels|txt|json|csv)$/i.test(e.name)) this.string(`${where}<${e.name}>`, e.data.toString('utf8'), eb[i].data.toString('utf8'));
      else if (!e.data.equals(eb[i].data)) this.diff(`${where}<${e.name}>`, '<bytes>', '<bytes>', 'zip entry differs');
    });
  }

  headers(where, a, b) {
    // Content-Type is compared by value, not by place: Tomcat writes it after every header the application set,
    // Express where res.send set it (MIGRATION-STATUS drift, K53).
    const isType = ([k]) => k.toLowerCase() === 'content-type';
    const typeOf = (h) => h.filter(isType).map(([, v]) => mediaType(v));
    if (typeOf(a).join('\n') !== typeOf(b).join('\n')) this.diff(`${where}.Content-Type`, typeOf(a), typeOf(b), 'content-type differs');
    a = a.filter((h) => !isType(h));
    b = b.filter((h) => !isType(h));
    const names = (h) => h.map(([k]) => k.toLowerCase());
    if (names(a).join() !== names(b).join()) return this.diff(where, names(a), names(b), 'header names or order differ');
    a.forEach(([k, v], i) => {
      if (TIME_HEADERS.has(k.toLowerCase())) {
        if (!/^\d+$/.test(v) || !/^\d+$/.test(b[i][1])) this.diff(`${where}.${k}`, v, b[i][1], 'not a number of seconds');
      } else this.string(`${where}.${k}`, v, b[i][1]);
    });
  }
}

module.exports = { Bindings, Comparer, tokenize, CLASSES };
