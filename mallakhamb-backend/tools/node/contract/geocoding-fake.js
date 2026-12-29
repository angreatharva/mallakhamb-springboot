'use strict';
/**
 * A fake Google Geocoding for the contract oracles: every request is answered with contract/geocoding-fake.json's next
 * answer ({ status, body } or { status, raw }, a body that is not JSON) and written to `e2e_geocoding` ({ method, url })
 * so a recording shows what the server asked. The Java replay runs the same fake (GeocodingFake.java) on the same file.
 */
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const { MongoClient } = require('mongodb');

const CANNED = path.join(__dirname, '..', '..', '..', 'contract', 'geocoding-fake.json');

async function startGeocodingFake({ port, mongoUri }) {
  const answers = JSON.parse(fs.readFileSync(CANNED, 'utf8'));
  const client = new MongoClient(mongoUri, { directConnection: true }); // connected on the first request
  let next = 0;
  const server = http.createServer(async (req, res) => {
    await client.db().collection('e2e_geocoding').insertOne({ method: req.method, url: req.url });
    const answer = answers[next++ % answers.length];
    res.writeHead(answer.status, { 'Content-Type': 'application/json' });
    res.end(answer.raw ?? JSON.stringify(answer.body));
  });
  await new Promise((resolve) => server.listen(port, '127.0.0.1', resolve));
  return {
    url: `http://127.0.0.1:${port}`,
    stop: async () => { await new Promise((resolve) => server.close(resolve)); await client.close(); },
  };
}

module.exports = { startGeocodingFake };
