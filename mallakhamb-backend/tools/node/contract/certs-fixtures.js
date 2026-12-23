#!/usr/bin/env node
'use strict';
/**
 * Writes the small fixtures contract/certtemplates.js uploads and seeds (contract/certs/): a blank A4 page, a two-page
 * PDF, a PNG and the oracle's seeded one-page template. encouragement.pdf is Node's own test fixture
 * (Server/tests/fixtures/certificates/) and photo.jpg a small JPEG from the Web app's assets, both copied as they are.
 * Re-run only to rebuild; the output is committed and does not change from run to run (no dates, no random).
 */
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const { requireServer } = require('../lib/server');

const { PDFDocument, StandardFonts } = requireServer('node_modules/pdf-lib');
const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'certs');

function crc(buf) {
  let c;
  let crcv = 0xffffffff;
  for (let n = 0; n < buf.length; n++) {
    c = (crcv ^ buf[n]) & 0xff;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    crcv = (crcv >>> 8) ^ c;
  }
  return (crcv ^ 0xffffffff) >>> 0;
}
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type, 'latin1'), data]);
  const sum = Buffer.alloc(4); sum.writeUInt32BE(crc(body));
  return Buffer.concat([len, body, sum]);
}
/** An RGB gradient PNG, no alpha. */
function png(w, h) {
  const raw = Buffer.alloc((w * 3 + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (w * 3 + 1)] = 0;
    for (let x = 0; x < w; x++) {
      const o = y * (w * 3 + 1) + 1 + x * 3;
      raw[o] = Math.floor((x * 255) / w); raw[o + 1] = Math.floor((y * 255) / h); raw[o + 2] = 128;
    }
  }
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

async function pdf(pages, size = [595.28, 841.89]) {
  const doc = await PDFDocument.create();
  const font = await doc.embedFont(StandardFonts.Helvetica);
  for (let i = 1; i <= pages; i++) doc.addPage(size).drawText(`Page ${i}`, { x: 40, y: 40, size: 12, font });
  doc.setCreationDate(new Date(0)); doc.setModificationDate(new Date(0));
  return Buffer.from(await doc.save());
}

(async () => {
  fs.mkdirSync(OUT, { recursive: true });
  const blank = await (async () => { const d = await PDFDocument.create(); d.addPage([595.28, 841.89]); d.setCreationDate(new Date(0)); d.setModificationDate(new Date(0)); return Buffer.from(await d.save()); })();
  fs.writeFileSync(path.join(OUT, 'blank-a4.pdf'), blank);
  fs.writeFileSync(path.join(OUT, 'two-pages.pdf'), await pdf(2, [600, 400]));
  fs.writeFileSync(path.join(OUT, 'card.png'), png(150, 100));
  console.log('certs fixtures written');
})();
