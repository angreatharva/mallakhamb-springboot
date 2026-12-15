'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const zlib = require('node:zlib');
const { Bindings, Comparer } = require('../twinrun/compare');
const { compareNetEffect, netEffect } = require('../twinrun/db-diff');
const { loadRules } = require('../twinrun/replay');
const { readZip } = require('../twinrun/zip');

const oid = (n) => ({ $oid: `6b0e8c90c95b7cecc36196${String(n).padStart(2, '0')}` });
const run = (a, b, bindings = new Bindings()) => {
  const cmp = new Comparer(bindings);
  compareNetEffect(cmp, a, b);
  return cmp.diffs;
};

test('DB: the net effect per document counts, not the order or split of the writes', () => {
  // finalize-all: two concurrent saves of one competition; which one carries updatedAt varies.
  const rec = [
    { op: 'update', coll: 'competitions', key: oid(1), set: { 'teams.2.a': 1 } },
    { op: 'update', coll: 'competitions', key: oid(1), set: { 'teams.2.b': 2, updatedAt: { $date: { $numberLong: '1' } } } },
  ];
  const rep = [
    { op: 'update', coll: 'competitions', key: oid(1), set: { 'teams.2.a': 1, updatedAt: { $date: { $numberLong: '7' } } } },
    { op: 'update', coll: 'competitions', key: oid(1), set: { 'teams.2.b': 2 } },
  ];
  assert.equal(run(rec, rep).length, 0);
  assert.match(run(rec, [rep[0]])[0].why, /keys differ/);
});

test('DB: fresh inserts pair by content, in any order; bound ids pair by identity', () => {
  const mail = (n, to) => ({ op: 'insert', coll: 'e2e_outbox', key: oid(n), doc: { _id: oid(n), to } });
  assert.equal(run([mail(1, 'a@x'), mail(2, 'b@x')], [mail(52, 'b@x'), mail(51, 'a@x')]).length, 0);
  assert.match(run([mail(1, 'a@x')], [mail(51, 'c@x')])[0].why, /text differs/);
  const bindings = new Bindings();
  bindings.pair(oid(3).$oid, oid(63).$oid);
  const upd = (n, v) => ({ op: 'update', coll: 'players', key: oid(n), set: { v } });
  assert.equal(run([upd(3, 1), upd(4, 2)], [upd(64, 2), upd(63, 1)], bindings).length, 0);
  assert.match(run([upd(3, 1)], [upd(63, 1), upd(64, 1)], bindings)[0].why, /extra change/);
});

test('DB: an insert then updates folds into one document; insert then delete is nothing', () => {
  const net = netEffect([
    { op: 'insert', coll: 'scores', key: oid(1), doc: { _id: oid(1), a: { b: 1 } } },
    { op: 'update', coll: 'scores', key: oid(1), set: { 'a.c': 2 }, unset: ['a.b'] },
    { op: 'insert', coll: 'scores', key: oid(2), doc: { _id: oid(2) } },
    { op: 'delete', coll: 'scores', key: oid(2) },
  ]);
  assert.deepEqual(net.get('scores'), [{ op: 'insert', key: oid(1), doc: { _id: oid(1), a: { c: 2 } } }]);
});

test('rules: each names a finding; multiset and key-order relax only their place', () => {
  const rules = loadRules();
  assert.ok(rules.length >= 2 && rules.every((r) => /^F\d+/.test(r.finding)));
  const multiset = [{ compare: 'multiset', whereRe: /^body\.data$/ }];
  const keyOrder = [{ compare: 'key-order', whereRe: /^body\.data$/ }];
  const cmp = (rules, a, b) => { const c = new Comparer(new Bindings(), rules); c.json('body', a, b); return c.diffs; };
  assert.equal(cmp(multiset, { data: [1, 2, 3] }, { data: [3, 1, 2] }).length, 0);
  assert.match(cmp(multiset, { data: [1, 2, 3] }, { data: [3, 1, 4] })[0].why, /no matching element/);
  assert.match(cmp([], { data: [1, 2] }, { data: [2, 1] })[0].why, /value differs/);
  assert.equal(cmp(keyOrder, { data: { a: 1, b: 2 } }, { data: { b: 2, a: 1 } }).length, 0);
  assert.match(cmp([], { data: { a: 1, b: 2 } }, { data: { b: 2, a: 1 } })[0].why, /key order differs/);
  assert.match(cmp(keyOrder, { data: { a: 1, b: 2 } }, { data: { b: 3, a: 1 } })[0].why, /value differs/);
});

/** A one-file stored zip, built by hand. */
function storedZip(name, text) {
  const data = Buffer.from(text);
  const n = Buffer.from(name);
  const local = Buffer.alloc(30);
  local.writeUInt32LE(0x04034b50, 0);
  local.writeUInt32LE(data.length, 18);
  local.writeUInt32LE(data.length, 22);
  local.writeUInt16LE(n.length, 26);
  const central = Buffer.alloc(46);
  central.writeUInt32LE(0x02014b50, 0);
  central.writeUInt32LE(data.length, 20);
  central.writeUInt32LE(data.length, 24);
  central.writeUInt16LE(n.length, 28);
  const cdOffset = 30 + n.length + data.length;
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(1, 8);
  end.writeUInt16LE(1, 10);
  end.writeUInt32LE(46 + n.length, 12);
  end.writeUInt32LE(cdOffset, 16);
  return Buffer.concat([local, n, data, central, n, end]);
}

test('zip bodies compare file by file, times inside free', () => {
  const a = storedZip('docProps/core.xml', '<created>2026-09-19T09:00:00Z</created>');
  const b = storedZip('docProps/core.xml', '<created>2026-09-19T09:41:07Z</created>');
  const c = storedZip('docProps/core.xml', '<creator>someone else</creator>');
  assert.equal(readZip(a)[0].name, 'docProps/core.xml');
  const body = (buf) => ({ base64: buf.toString('base64') });
  const cmp = (x, y) => { const k = new Comparer(new Bindings()); k.body('', body(x), body(y)); return k.diffs; };
  assert.equal(cmp(a, b).length, 0);
  assert.match(cmp(a, c)[0].why, /text differs/);
  assert.equal(zlib.inflateRawSync(zlib.deflateRawSync('x')).toString(), 'x');
});
