'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const zlib = require('node:zlib');
const { startProxy } = require('../twinrun/proxy');

test('the proxy forwards faithfully and records each exchange in order', async () => {
  const echo = http.createServer((req, res) => {
    let body = '';
    req.on('data', (c) => { body += c; });
    req.on('end', () => {
      const out = JSON.stringify({ method: req.method, host: req.headers.host, length: req.headers['content-length'], chunked: req.headers['transfer-encoding'], body });
      res.setHeader('Set-Cookie', ['a=1; Path=/', 'b=2; Path=/']);
      res.setHeader('Content-Type', 'application/json');
      if (req.url === '/gz') {
        res.setHeader('Content-Encoding', 'gzip');
        res.end(zlib.gzipSync(out));
      } else res.end(out);
    });
  });
  await new Promise((r) => echo.listen(0, '127.0.0.1', r));
  const seen = [];
  const proxy = await startProxy({ port: 0, target: `http://127.0.0.1:${echo.address().port}`, onExchange: async (x) => seen.push(x) });
  const base = proxy.url;
  try {
    const del = await fetch(`${base}/d`, { method: 'DELETE', headers: { 'Content-Type': 'application/json' }, body: '{"k":2}' });
    assert.deepEqual(await del.json(), { method: 'DELETE', host: `127.0.0.1:${echo.address().port}`, length: '7', body: '{"k":2}' });
    assert.deepEqual(del.headers.getSetCookie(), ['a=1; Path=/', 'b=2; Path=/']);
    const post = await fetch(`${base}/p`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{"a":1}' });
    assert.equal((await post.json()).length, '7');
    const gz = await fetch(`${base}/gz`);
    assert.equal((await gz.json()).method, 'GET');
    assert.deepEqual(seen.map((x) => `${x.request.method} ${x.request.path} ${x.response.status}`), ['DELETE /d 200', 'POST /p 200', 'GET /gz 200']);
    assert.ok(!seen[0].request.headers.some(([k]) => /^(host|content-length)$/i.test(k)), 'connection headers are not recorded');
  } finally {
    await proxy.close();
    echo.close();
  }
});
