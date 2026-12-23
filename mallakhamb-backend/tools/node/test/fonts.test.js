'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { SERVER, requireServer } = require('../lib/server');
const { woffToSfnt, checksum, FONTS } = require('../gen/fonts');

const COMMITTED = path.join(__dirname, '..', '..', '..', 'app', 'src', 'main', 'resources', 'certificates', 'fonts');
const woffOf = ([pkg, file]) => fs.readFileSync(path.join(SERVER, 'node_modules', '@fontsource', pkg, 'files', file));

test('every table of a converted font has the checksum its directory says', () => {
  for (const [key, spec] of Object.entries(FONTS)) {
    const ttf = woffToSfnt(woffOf(spec));
    assert.equal(ttf.readUInt32BE(0), 0x00010000, `${key}: a TrueType sfnt`);
    const n = ttf.readUInt16BE(4);
    for (let i = 0; i < n; i++) {
      const at = 12 + i * 16;
      const tag = ttf.toString('latin1', at, at + 4);
      const [sum, offset, length] = [ttf.readUInt32BE(at + 4), ttf.readUInt32BE(at + 8), ttf.readUInt32BE(at + 12)];
      const data = Buffer.from(ttf.subarray(offset, offset + length));
      if (tag === 'head') data.writeUInt32BE(0, 8); // the whole-file adjustment is not part of head's own sum
      assert.equal(checksum(data), sum, `${key}: table ${tag}`);
      assert.equal(offset % 4, 0, `${key}: table ${tag} is aligned`);
    }
  }
});

test('the converted font reads as the WOFF does (same glyphs, same advances)', () => {
  const fontkit = requireServer('node_modules/@pdf-lib/fontkit');
  for (const [key, spec] of Object.entries(FONTS)) {
    const a = fontkit.create(woffOf(spec));
    const b = fontkit.create(woffToSfnt(woffOf(spec)));
    assert.equal(b.unitsPerEm, a.unitsPerEm, key);
    assert.equal(b.numGlyphs, a.numGlyphs, key);
    for (const ch of 'Aaj Wi.\'-Ṅ') {
      assert.equal(b.glyphForCodePoint(ch.codePointAt(0)).advanceWidth, a.glyphForCodePoint(ch.codePointAt(0)).advanceWidth, `${key}: ${ch}`);
    }
  }
});

test('the committed TTFs are what the WOFFs give, with the licence beside them', () => {
  for (const [key, spec] of Object.entries(FONTS)) {
    assert.ok(fs.readFileSync(path.join(COMMITTED, `${key}.ttf`)).equals(woffToSfnt(woffOf(spec))), `${key}.ttf is stale: npm run gen:fonts`);
  }
  assert.match(fs.readFileSync(path.join(COMMITTED, 'OFL.txt'), 'utf8'), /SIL Open Font License, Version 1\.1/);
});

test('something that is not a WOFF is refused', () => {
  assert.throws(() => woffToSfnt(Buffer.from('OTTO0000')), /not a WOFF/);
});
