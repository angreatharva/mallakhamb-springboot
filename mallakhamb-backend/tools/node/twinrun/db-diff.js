'use strict';
/**
 * The database side of a comparison: the **net effect** of one exchange, per collection and document, compared with
 * documents paired by identity (04 §2, D1).
 *
 * Why not the change events in order: Node writes concurrently inside one request (finalize-all saves several
 * players of one competition at once, and which save carries `updatedAt` varies; mails go out in any order), and the
 * Java side may batch or order its writes differently. What must match is what the request did to each document:
 * inserted (with its later updates folded in), updated (the union of the paths it set and unset, last value wins),
 * replaced, or deleted.
 *
 * Pairing: a document whose id is already bound pairs with its replay counterpart. A new one (an insert's fresh id)
 * pairs with the first replayed candidate that compares clean on a trial binding; failing that, the first left over.
 */

/** Set `value` at a dotted path inside `doc` (creating objects on the way; numeric segments index arrays). */
function setPath(doc, dotted, value) {
  const parts = dotted.split('.');
  let node = doc;
  for (let i = 0; i < parts.length - 1; i++) {
    if (node[parts[i]] === undefined || node[parts[i]] === null || typeof node[parts[i]] !== 'object') {
      node[parts[i]] = /^\d+$/.test(parts[i + 1]) ? [] : {};
    }
    node = node[parts[i]];
  }
  node[parts[parts.length - 1]] = value;
}

function unsetPath(doc, dotted) {
  const parts = dotted.split('.');
  let node = doc;
  for (let i = 0; i < parts.length - 1; i++) {
    node = node?.[parts[i]];
    if (node === undefined || node === null) return;
  }
  delete node[parts[parts.length - 1]];
}

const keyOf = (key) => JSON.stringify(key);

/** The net effect of a list of change records (as changes.js stores them): Map coll -> [{ op, key, doc | set/unset }]. */
function netEffect(changes) {
  const byColl = new Map();
  for (const c of changes) {
    if (!byColl.has(c.coll)) byColl.set(c.coll, new Map());
    const docs = byColl.get(c.coll);
    const k = keyOf(c.key);
    const prev = docs.get(k);
    if (c.op === 'insert' || c.op === 'replace') {
      docs.set(k, { op: prev?.op === 'insert' || c.op === 'insert' ? 'insert' : 'replace', key: c.key, doc: structuredClone(c.doc) });
    } else if (c.op === 'update') {
      if (prev && prev.doc) {
        for (const [p, v] of Object.entries(c.set || {})) setPath(prev.doc, p, v);
        for (const p of c.unset || []) unsetPath(prev.doc, p);
      } else {
        const net = prev || { op: 'update', key: c.key, set: {}, unset: [] };
        for (const [p, v] of Object.entries(c.set || {})) {
          net.set[p] = v;
          net.unset = net.unset.filter((u) => u !== p);
        }
        for (const p of c.unset || []) {
          delete net.set[p];
          if (!net.unset.includes(p)) net.unset.push(p);
        }
        docs.set(k, net);
      }
    } else if (c.op === 'delete') {
      if (prev?.op === 'insert') docs.delete(k); // created and removed within the exchange: no net effect
      else docs.set(k, { op: 'delete', key: c.key });
    } else {
      docs.set(k, { op: c.op, key: c.key });
    }
  }
  const out = new Map();
  for (const [coll, docs] of byColl) {
    const list = [...docs.values()].map((n) => (n.unset ? { ...n, unset: [...n.unset].sort() } : n));
    if (list.length) out.set(coll, list);
  }
  return out;
}

/**
 * Compare the net effects of recorded and replayed changes, collection by collection, with `cmp` (a Comparer).
 * Stored documents compare without key order (Comparer.json `unordered`).
 */
function compareNetEffect(cmp, recorded, replayed) {
  const a = netEffect(recorded);
  const b = netEffect(replayed);
  const names = (m) => [...m.keys()].sort();
  if (names(a).join() !== names(b).join()) {
    cmp.diff('db', names(a), names(b), 'changes to different collections');
    return;
  }
  for (const coll of names(a)) {
    const left = [...b.get(coll)];
    for (const r of a.get(coll)) {
      const where = `db.${coll}`;
      const oid = r.key?.$oid;
      const bound = oid ? cmp.bindings.lookup(oid) : undefined;
      let i = bound ? left.findIndex((p) => p.key?.$oid === bound) : -1;
      if (i < 0) {
        // A fresh id, or a key that is not an ObjectId: the first candidate of the same kind that compares clean.
        i = left.findIndex((p) => p.op === r.op && cmp.trial((t) => t.json(where, r, p, true)));
      }
      if (i < 0) i = left.findIndex((p) => p.op === r.op);
      if (i < 0) {
        cmp.diff(where, `${r.op} ${JSON.stringify(r.key)}`, null, 'change missing on replay');
        continue;
      }
      const [p] = left.splice(i, 1);
      cmp.json(where, r, p, true);
    }
    for (const p of left) cmp.diff(`db.${coll}`, null, `${p.op} ${JSON.stringify(p.key)}`, 'extra change on replay');
  }
}

module.exports = { netEffect, compareNetEffect, setPath };
