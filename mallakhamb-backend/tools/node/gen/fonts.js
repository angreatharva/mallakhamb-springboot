#!/usr/bin/env node
'use strict';
/**
 * The certificate fonts, as TrueType for the Java renderer (PDFBox reads TTF, not WOFF): the exact WOFF files Node's
 * certificate-renderer.js loads from Server/node_modules/@fontsource/* (poppins 400/500/600/700, noto-sans 400/700,
 * latin subset), each rebuilt as an sfnt (WOFF 1.0 = the sfnt's tables, each zlib-compressed when that is smaller),
 * written to app/src/main/resources/certificates/fonts/<key>.ttf with the fonts' SIL Open Font License text.
 * The war never reads Server/ at runtime; commit the output.
 *
 *   node gen/fonts.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const { SERVER } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'app', 'src', 'main', 'resources', 'certificates', 'fonts');

/** certificate-renderer.js FONT_FILES: key -> [package, file]. */
const FONTS = {
  'poppins-400': ['poppins', 'poppins-latin-400-normal.woff'],
  'poppins-500': ['poppins', 'poppins-latin-500-normal.woff'],
  'poppins-600': ['poppins', 'poppins-latin-600-normal.woff'],
  'poppins-700': ['poppins', 'poppins-latin-700-normal.woff'],
  'noto-400': ['noto-sans', 'noto-sans-latin-400-normal.woff'],
  'noto-700': ['noto-sans', 'noto-sans-latin-700-normal.woff'],
};

const checksum = (buf) => {
  let sum = 0;
  const padded = Buffer.concat([buf, Buffer.alloc((4 - (buf.length % 4)) % 4)]);
  for (let i = 0; i < padded.length; i += 4) sum = (sum + padded.readUInt32BE(i)) >>> 0;
  return sum;
};

/** WOFF 1.0 -> sfnt (TrueType or CFF, as the WOFF's `flavor` says). */
function woffToSfnt(woff) {
  if (woff.toString('latin1', 0, 4) !== 'wOFF') throw new Error('not a WOFF 1.0 file');
  const flavor = woff.readUInt32BE(4);
  const numTables = woff.readUInt16BE(12);
  const tables = [];
  for (let i = 0; i < numTables; i++) {
    const at = 44 + i * 20;
    const [offset, compLength, origLength, origChecksum] = [woff.readUInt32BE(at + 4), woff.readUInt32BE(at + 8), woff.readUInt32BE(at + 12), woff.readUInt32BE(at + 16)];
    const raw = woff.subarray(offset, offset + compLength);
    const data = compLength < origLength ? zlib.inflateSync(raw) : raw;
    if (data.length !== origLength) throw new Error(`table ${woff.toString('latin1', at, at + 4)}: length ${data.length}, header says ${origLength}`);
    tables.push({ tag: woff.toString('latin1', at, at + 4), data, origChecksum });
  }
  tables.sort((a, b) => (a.tag < b.tag ? -1 : 1));
  let entrySelector = 0;
  while (2 ** (entrySelector + 1) <= numTables) entrySelector++;
  const searchRange = 2 ** entrySelector * 16;
  const head = Buffer.alloc(12 + numTables * 16);
  head.writeUInt32BE(flavor, 0);
  head.writeUInt16BE(numTables, 4);
  head.writeUInt16BE(searchRange, 6);
  head.writeUInt16BE(entrySelector, 8);
  head.writeUInt16BE(numTables * 16 - searchRange, 10);
  let offset = head.length;
  const parts = [head];
  tables.forEach((t, i) => {
    const at = 12 + i * 16;
    head.write(t.tag, at, 'latin1');
    head.writeUInt32BE(t.origChecksum, at + 4);
    head.writeUInt32BE(offset, at + 8);
    head.writeUInt32BE(t.data.length, at + 12);
    const pad = Buffer.alloc((4 - (t.data.length % 4)) % 4);
    parts.push(t.data, pad);
    offset += t.data.length + pad.length;
  });
  return Buffer.concat(parts);
}

function files() {
  const out = {};
  const licences = new Set();
  for (const [key, [pkg, file]] of Object.entries(FONTS)) {
    const dir = path.join(SERVER, 'node_modules', '@fontsource', pkg);
    out[`${key}.ttf`] = woffToSfnt(fs.readFileSync(path.join(dir, 'files', file)));
    licences.add(pkg);
  }
  const text = [...licences].sort().map((pkg) => `==== @fontsource/${pkg} ====\n${fs.readFileSync(path.join(SERVER, 'node_modules', '@fontsource', pkg, 'LICENSE'), 'utf8').replace(/\r\n/g, '\n').trimEnd()}\n`).join('\n');
  out['OFL.txt'] = Buffer.from(`Fonts of the participation certificates (Poppins and Noto Sans, Latin subset), converted from the\nWOFF files of @fontsource/poppins and @fontsource/noto-sans 5.3.0 by tools/node/gen/fonts.js.\n\n${text}`, 'utf8');
  return out;
}

if (require.main === module) {
  const check = process.argv.includes('--check');
  const want = files();
  let stale = 0;
  for (const [name, bytes] of Object.entries(want)) {
    const file = path.join(OUT, name);
    const same = fs.existsSync(file) && fs.readFileSync(file).equals(bytes);
    if (same) continue;
    stale++;
    if (!check) { fs.mkdirSync(OUT, { recursive: true }); fs.writeFileSync(file, bytes); }
  }
  console.log(check ? (stale ? `fonts: ${stale} file(s) differ from what the WOFFs give` : 'fonts: up to date') : `fonts: ${Object.keys(want).length} files written, ${stale} changed`);
  if (check && stale) process.exitCode = 1;
}

module.exports = { woffToSfnt, checksum, FONTS };
