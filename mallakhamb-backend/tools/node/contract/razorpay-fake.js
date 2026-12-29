'use strict';
/**
 * A fake Razorpay for the contract oracles: `POST /v1/orders` (refused for the team named in `refuseTeamName`, else an
 * order `order_fake_<n>`), `GET /v1/payments/:id` and `GET /v1/orders/:id` from contract/razorpay-fake.json (an unknown
 * id is Razorpay's 400), `POST /v1/payments/:id/capture` (`capture` in the file: 'taken', or 'taken already': refused, and
 * captured from then on; else refused). Each request is written to the `e2e_razorpay` collection ({ method, path, keyId, body }) so a
 * recording shows what the server sent; the key secret is never kept. The Java replay runs the same fake
 * (RazorpayFake.java) on the same file.
 */
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const { MongoClient } = require('mongodb');

const CANNED = path.join(__dirname, '..', '..', '..', 'contract', 'razorpay-fake.json');

async function startRazorpayFake({ port, mongoUri }) {
  const canned = JSON.parse(fs.readFileSync(CANNED, 'utf8'));
  // connected on the first request: the oracle starts its MongoDB after this fake
  const client = new MongoClient(mongoUri, { directConnection: true });
  const log = () => client.db().collection('e2e_razorpay');
  let orders = 0;
  const captured = new Set();
  const send = (res, status, body) => {
    res.writeHead(status, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(body));
  };
  const missing = { error: { code: 'BAD_REQUEST_ERROR', description: 'The id provided does not exist' } };
  const server = http.createServer((req, res) => {
    let raw = '';
    req.on('data', (c) => { raw += c; });
    req.on('end', async () => {
      const auth = String(req.headers.authorization || '');
      const keyId = auth.startsWith('Basic ') ? Buffer.from(auth.slice(6), 'base64').toString('utf8').split(':')[0] : null;
      const body = raw ? JSON.parse(raw) : null;
      await log().insertOne({ method: req.method, path: req.url, keyId, body });
      const [, v1, kind, id, action] = req.url.split('?')[0].split('/');
      if (v1 !== 'v1') return send(res, 404, missing);
      if (req.method === 'POST' && kind === 'orders' && !id) {
        if (body?.notes?.teamName === canned.refuseTeamName) return send(res, 400, canned.refusal);
        orders += 1;
        return send(res, 200, { id: `order_fake_${orders}`, entity: 'order', amount: body.amount, currency: body.currency, receipt: body.receipt, status: 'created', notes: body.notes });
      }
      const entity = (p) => p && { ...p, ...(captured.has(p.id) && { status: 'captured' }) };
      if (req.method === 'POST' && kind === 'payments' && action === 'capture') {
        if (canned.capture[id]) captured.add(id);
        return canned.capture[id] === 'taken' ? send(res, 200, entity(canned.payments[id])) : send(res, 400, missing);
      }
      const found = req.method === 'GET' && (kind === 'payments' || kind === 'orders') ? canned[kind][id] : undefined;
      return found ? send(res, 200, entity(found)) : send(res, 400, missing);
    });
  });
  await new Promise((resolve) => server.listen(port, '127.0.0.1', resolve));
  return {
    url: `http://127.0.0.1:${port}`,
    stop: async () => { await new Promise((resolve) => server.close(resolve)); await client.close(); },
  };
}

module.exports = { startRazorpayFake };
