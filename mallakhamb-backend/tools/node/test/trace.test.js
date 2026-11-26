'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { SERVER } = require('../lib/server');
const { aggregate, renderMarkdown } = require('../trace/report');

const PRELOAD = path.join(__dirname, '..', 'trace', 'trace-preload.js');

test('the preload traces container services by Express route, and leaves fields and other names alone', () => {
  const out = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'trace-')), 'trace.jsonl');
  const script = `
    const c = require('./src/infrastructure/di-container.js');
    const express = require('express');
    class Repo { constructor() { this.model = Object.assign(() => 0, { schema: { paths: {} } }); } find() { return this.model.schema.paths; } }
    class Svc { constructor(r) { this.r = r; } get(id) { this.r.find(); return this.helper(id); } helper(id) { return { id }; } }
    c.register('thingRepository', () => new Repo());
    c.register('thingService', (k) => new Svc(k.resolve('thingRepository')));
    c.register('thingController', () => ({ ping() { return 1; } }));
    const svc = c.resolve('thingService');
    c.resolve('thingController').ping();
    const app = express();
    const r = express.Router();
    r.get('/things/:id', async (req, res) => { await null; res.json(svc.get(req.params.id)); });
    app.use('/api/v1', r);
    const server = app.listen(0, '127.0.0.1', async () => {
      const res = await fetch('http://127.0.0.1:' + server.address().port + '/api/v1/things/7');
      if ((await res.json()).id !== '7') process.exitCode = 3;
      server.close();
    });`;
  const run = spawnSync(process.execPath, ['--require', PRELOAD, '-e', script], { cwd: SERVER, env: { ...process.env, TWINRUN_TRACE: out }, encoding: 'utf8' });
  assert.equal(run.status, 0, run.stderr);
  const lines = fs.readFileSync(out, 'utf8').trim().split('\n').map((l) => JSON.parse(l));
  assert.equal(lines.length, 1);
  assert.deepEqual(lines[0], {
    kind: 'http',
    method: 'GET',
    route: '/api/v1/things/:id',
    status: 200,
    calls: [['entry', 'thingService.get', 1], ['thingService.get', 'thingRepository.find', 1], ['thingService.get', 'thingService.helper', 1]],
  });
});

test('aggregate matches routes to operationIds (v1 too), merges edges, lists the rest', () => {
  const operations = [{ operationId: 'getThing', method: 'GET', path: '/api/things/{thingId}' }, { operationId: 'other', method: 'POST', path: '/api/other' }];
  const lines = [
    { kind: 'http', method: 'GET', route: '/api/v1/things/:id', status: 200, calls: [['entry', 's.b', 1], ['entry', 's.a', 2]] },
    { kind: 'http', method: 'GET', route: '/api/things/:id', status: 404, calls: [['entry', 's.a', 1]] },
    { kind: 'http', method: 'GET', route: null, url: '/api/nope', status: 404, calls: [] },
    { kind: 'socket', event: 'score_update', calls: [['entry', 'scoringService.x', 1]] },
  ];
  const g = aggregate(lines, operations);
  assert.deepEqual(g.operations.getThing, { method: 'GET', path: '/api/things/{thingId}', requests: 2, statuses: { 200: 1, 404: 1 }, calls: [['entry', 's.a', 3], ['entry', 's.b', 1]] });
  assert.deepEqual(g.notReached, ['other']);
  assert.deepEqual(g.unmatched, { 'GET (no route) /api/nope': 1 });
  assert.equal(g.sockets.score_update.events, 1);
  const md = renderMarkdown(g, { name: 't', total: 2 });
  assert.match(md, /\*\*1 of 2 operations reached\*\*/);
  assert.match(md, /\| getThing \| `GET \/api\/things\/\{thingId\}` \| 2 \| 200×1 404×1 \| 2 \|/);
});
