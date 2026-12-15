'use strict';
/**
 * The recording proxy: client scripts talk to it, it forwards to the server under test, and each exchange (request,
 * response, the database changes it caused) goes to `onExchange` before the client sees the response. Exchanges are
 * handled one at a time, so the recorded order is the order the server saw (the seed scripts are sequential anyway).
 */
const http = require('node:http');
const zlib = require('node:zlib');

/** Headers that belong to one TCP connection, not to the exchange. */
const HOP = new Set(['connection', 'keep-alive', 'transfer-encoding', 'content-length', 'host', 'proxy-connection', 'upgrade']);

const TEXTUAL = /^(application\/(json|javascript|xml|x-www-form-urlencoded)|text\/)/i;

const DECODERS = { gzip: zlib.gunzipSync, deflate: zlib.inflateSync, br: zlib.brotliDecompressSync };

/**
 * A body as stored in the corpus: text when it is text, base64 otherwise. A compressed body is stored decoded with
 * its `encoding` named: compressed bytes depend on the compressor, the content does not (the Content-Encoding header
 * is still compared).
 */
function encodeBody(buffer, contentType, contentEncoding) {
  if (!buffer.length) return null;
  const encoding = contentEncoding && contentEncoding !== 'identity' ? contentEncoding.toLowerCase() : undefined;
  let plain = buffer;
  if (encoding) {
    if (!DECODERS[encoding]) throw new Error(`twinrun: unknown Content-Encoding ${contentEncoding}`);
    plain = DECODERS[encoding](buffer);
  }
  const body = !contentType || TEXTUAL.test(contentType) ? { text: plain.toString('utf8') } : { base64: plain.toString('base64') };
  return encoding ? { ...body, encoding } : body;
}

/** The value of header `name` in raw [name, value] pairs. */
const headerOf = (headers, name) => headers.find(([k]) => k.toLowerCase() === name)?.[1];

/** A recorded request or response body, as the proxy stores it. */
const bodyOf = (buffer, headers) => encodeBody(buffer, headerOf(headers, 'content-type'), headerOf(headers, 'content-encoding'));

/** Request bodies only: what the client sent (the seed clients never compress a request). */
function decodeBody(body) {
  if (!body) return Buffer.alloc(0);
  if (body.encoding) throw new Error('twinrun: compressed request bodies are not replayed');
  return body.text !== undefined ? Buffer.from(body.text, 'utf8') : Buffer.from(body.base64, 'base64');
}

/** Raw header pairs minus hop-by-hop ones; repeated headers (Set-Cookie) stay as separate pairs, in order. */
function keepHeaders(raw) {
  const out = [];
  for (let i = 0; i < raw.length; i += 2) if (!HOP.has(raw[i].toLowerCase())) out.push([raw[i], raw[i + 1]]);
  return out;
}

const collect = (stream) =>
  new Promise((resolve, reject) => {
    const chunks = [];
    stream.on('data', (c) => chunks.push(c));
    stream.on('end', () => resolve(Buffer.concat(chunks)));
    stream.on('error', reject);
  });

const CONNECT_RETRIES = 3;
const NOT_CONNECTED = new Set(['ETIMEDOUT', 'ECONNREFUSED', 'ECONNRESET']);

/**
 * Send one request to `target` (http://host:port) and resolve { status, headers, body: Buffer }. A connection that
 * never opened is tried again (nothing reached the server): on Windows a fresh loopback connection now and then lands
 * on a port the server still holds in TIME_WAIT and times out after 21 s (K38).
 */
async function send(target, request) {
  for (let attempt = 1; ; attempt++) {
    try {
      return await sendOnce(target, request);
    } catch (error) {
      if (!error.twinNotConnected || attempt > CONNECT_RETRIES) throw error;
    }
  }
}

function sendOnce(target, { method, path, headers, body, host }) {
  const url = new URL(target);
  return new Promise((resolve, reject) => {
    // Host names the proxy in what the client sent, so it is not recorded; the target gets its own.
    // Content-Length is set from the body: Node's client would otherwise send a POST chunked and a DELETE's body
    // unframed (the server then answers a bare 400).
    const length = body.length ? [['Content-Length', String(body.length)]] : [];
    const raw = [['Host', host ?? url.host], ...headers, ...length].flat();
    const req = http.request({ host: url.hostname, port: url.port, method, path, headers: raw, agent: false }, async (res) => {
      try {
        resolve({ status: res.statusCode, headers: keepHeaders(res.rawHeaders), body: await collect(res) });
      } catch (error) {
        reject(error);
      }
    });
    let connected = false;
    req.on('socket', (s) => s.once('connect', () => { connected = true; }));
    req.on('error', (error) => {
      if (!connected && NOT_CONNECTED.has(error.code)) error.twinNotConnected = true;
      reject(error);
    });
    req.end(body.length ? body : undefined);
  });
}

/** Start the proxy on `port`; `onExchange(exchange)` may be async and is awaited before the client is answered. */
async function startProxy({ port, target, onExchange }) {
  let queue = Promise.resolve();
  const server = http.createServer((req, res) => {
    queue = queue.then(async () => {
      try {
        const body = await collect(req);
        const headers = keepHeaders(req.rawHeaders);
        const request = { method: req.method, path: req.url, headers, body };
        const response = await send(target, request);
        await onExchange({ request, response });
        const out = response.headers.flat();
        out.push('Content-Length', String(response.body.length));
        res.writeHead(response.status, out);
        res.end(response.body);
      } catch (error) {
        res.writeHead(599, { 'Content-Type': 'text/plain' });
        res.end(`twinrun proxy: ${error.message}`);
        throw error;
      }
    }).catch((error) => {
      server.failure = server.failure || error;
    });
  });
  await new Promise((resolve) => server.listen(port, '127.0.0.1', resolve));
  return {
    url: `http://127.0.0.1:${server.address().port}`,
    get failure() { return server.failure; },
    close: () => new Promise((resolve) => server.close(resolve)),
  };
}

module.exports = { startProxy, send, encodeBody, decodeBody, bodyOf, headerOf, keepHeaders };
