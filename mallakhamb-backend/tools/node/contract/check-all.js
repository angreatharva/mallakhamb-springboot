'use strict';
/**
 * Every oracle in this directory with --check, five at a time, never two that share a port (~6 minutes). Each one's
 * output goes to build/oracles/<name>.log; exits 1 if any recording differs from what Node answers now.
 *
 *   npm run contract:check:all
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');

const LOGS = path.resolve(__dirname, '..', '..', '..', 'build', 'oracles');
const AT_ONCE = 5;

const queue = fs.readdirSync(__dirname).filter((f) => f.endsWith('.js'))
  .map((file) => ({ file, source: fs.readFileSync(path.join(__dirname, file), 'utf8') }))
  .filter(({ source }) => source.startsWith('#!') && source.includes('--check'))
  .map(({ file, source }) => ({ file, ports: source.match(/\b(27\d{3}|5[0-4]\d{2})\b/g) || [] }));
const total = queue.length;
const busy = new Set();
const differs = [];
let running = 0;

function next() {
  while (running < AT_ONCE) {
    const i = queue.findIndex(({ ports }) => !ports.some((p) => busy.has(p)));
    if (i < 0) break;
    const [{ file, ports }] = queue.splice(i, 1);
    ports.forEach((p) => busy.add(p));
    running++;
    const log = path.join(LOGS, `${file}.log`);
    const out = fs.openSync(log, 'w');
    spawn(process.execPath, [path.join(__dirname, file), '--check'], { stdio: ['ignore', out, out], windowsHide: true }).on('exit', (code) => {
      fs.closeSync(out);
      running--;
      ports.forEach((p) => busy.delete(p));
      if (code !== 0) {
        differs.push(file);
        console.log(`${file}: ${fs.readFileSync(log, 'utf8').trim().split('\n').slice(-2).join(' / ').slice(0, 300)}`);
      }
      next();
    });
  }
  if (!running && !queue.length) {
    console.log(`${total - differs.length} of ${total} oracles up to date`);
    process.exitCode = differs.length ? 1 : 0;
  }
}

fs.mkdirSync(LOGS, { recursive: true });
next();
