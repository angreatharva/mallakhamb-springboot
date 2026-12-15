'use strict';
/**
 * Writing generated files, shared by the generators: write mode replaces files and removes ones the generator
 * no longer produces (only files carrying its marker); --check mode writes nothing and fails on any difference.
 */
const fs = require('node:fs');
const path = require('node:path');

const BACKEND = path.resolve(__dirname, '..', '..', '..');

/**
 * @param {string} name       generator name, for messages
 * @param {Object} files      absolute path -> text
 * @param {string[]} owned    directories whose marked files belong to this generator
 * @param {string} marker     text every file this generator writes contains
 * @param {boolean} check     compare instead of writing
 * @returns {number} number of stale files (check mode)
 */
function writeOrCheck(name, files, owned, marker, check) {
  const stale = [];
  for (const [file, text] of Object.entries(files)) {
    const current = fs.existsSync(file) ? fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n') : null;
    if (current === text) continue;
    if (check) stale.push(path.relative(BACKEND, file));
    else {
      fs.mkdirSync(path.dirname(file), { recursive: true });
      fs.writeFileSync(file, text);
    }
  }
  for (const dir of owned) {
    for (const f of fs.existsSync(dir) ? fs.readdirSync(dir) : []) {
      const full = path.join(dir, f);
      if (!files[full] && fs.statSync(full).isFile() && fs.readFileSync(full, 'utf8').includes(marker)) {
        if (check) stale.push(`${path.relative(BACKEND, full)} (no longer generated)`);
        else fs.unlinkSync(full);
      }
    }
  }
  if (check) {
    if (stale.length) console.error(`${name} --check: ${stale.length} file(s) differ from the generator:\n  ${stale.join('\n  ')}`);
    else console.log(`${name} --check: ${Object.keys(files).length} files up to date`);
  } else console.log(`${name}: ${Object.keys(files).length} files`);
  return stale.length;
}

module.exports = { BACKEND, writeOrCheck };
