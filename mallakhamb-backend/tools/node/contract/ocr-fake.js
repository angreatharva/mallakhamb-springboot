'use strict';
/**
 * A fake OCR sidecar (ocr/) for the contract oracles: `GET /health` answers contract/ocr-fake.json's `health` in turn,
 * `POST /v1/read` its `reads` in turn. An answer may
 * also carry `location` (a redirect), `raw` (a body that is not JSON), or `delayMs` (a slow answer). Each request is written to `e2e_ocr` ({ method, path, auth, body }, the image
 * replaced by its length, the layout by the sha256 of its text) so a recording shows what the server sent. The Java replay runs the same fake (OcrFake.java)
 * on the same file.
 */
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const { MongoClient } = require('mongodb');

const CANNED = path.join(__dirname, '..', '..', '..', 'contract', 'ocr-fake.json');

async function startOcrFake({ port, mongoUri }) {
  const canned = JSON.parse(fs.readFileSync(CANNED, 'utf8'));
  // connected on the first request: the oracle starts its MongoDB after this fake
  const client = new MongoClient(mongoUri, { directConnection: true });
  const log = () => client.db().collection('e2e_ocr');
  const next = { health: 0, reads: 0 };
  const take = (kind) => {
    const list = canned[kind];
    const answer = list[next[kind] % list.length];
    next[kind] += 1;
    return answer;
  };
  const server = http.createServer((req, res) => {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', async () => {
      const body = raw ? JSON.parse(raw) : null;
      if (body && typeof body.image === 'string') {
        // the layout is sent whole with every photo: kept as the sha256 of the exact text the server sent
        const from = raw.indexOf('"pages":') + 8;
        const to = raw.lastIndexOf(',"pageHint":');
        const pagesSha = require('node:crypto').createHash('sha256').update(raw.slice(from, to)).digest('hex');
        body.image = body.image.length;
        delete body.pages;
        body.pagesSha = pagesSha;
      }
      await log().insertOne({ method: req.method, path: req.url, auth: req.headers.authorization || null, body });
      const kind = req.method === 'GET' && req.url === '/health' ? 'health' : req.method === 'POST' && req.url === '/v1/read' ? 'reads' : null;
      const answer = kind && canned[kind].length ? take(kind) : { status: 404, body: { error: 'not found' } };
      if (answer.delayMs) await new Promise((resolve) => setTimeout(resolve, answer.delayMs));
      res.writeHead(answer.status, { 'Content-Type': 'application/json', ...(answer.location ? { Location: answer.location } : {}) });
      res.end(answer.raw ?? JSON.stringify(answer.body));
    });
  });
  await new Promise((resolve) => server.listen(port, '127.0.0.1', resolve));
  return {
    url: `http://127.0.0.1:${port}`,
    stop: async () => { await new Promise((resolve) => server.close(resolve)); await client.close(); },
  };
}

module.exports = { startOcrFake };
