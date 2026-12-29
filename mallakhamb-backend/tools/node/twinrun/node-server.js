'use strict';
/**
 * Starts the Node reference server for the twin-run: `Server/scripts/startup.js --migrate` (migrations, index
 * reconciliation, then serve), against a twin_test_* database on the private MongoDB, under the guard and clock
 * preloads and seeded `crypto.randomInt`, with the twin-run's fixed fake settings. Nothing from Server/.env.
 */
const fs = require('node:fs');
const path = require('node:path');
const net = require('node:net');
const { spawn } = require('node:child_process');
const { SERVER } = require('../lib/server');
const { assertTwinUri } = require('../lib/mongo');

const GUARD = path.join(__dirname, 'guard-preload.js');
const CLOCK = path.join(__dirname, 'clock-preload.js');
const RANDOM = path.join(__dirname, 'random-preload.js');
// The call tracer (trace/trace-preload.js): does nothing unless TWINRUN_TRACE names an output file.
const TRACE = path.join(__dirname, '..', 'trace', 'trace-preload.js');
// Points the Razorpay SDK at a local fake (razorpay-host-preload.js): does nothing unless TWINRUN_RAZORPAY_HOST is set.
const RAZORPAY = path.join(__dirname, 'razorpay-host-preload.js');
// Points Google Geocoding at a local fake: does nothing unless TWINRUN_GEOCODING_HOST is set.
const GEOCODING = path.join(__dirname, 'geocoding-host-preload.js');
const BACKEND = path.resolve(__dirname, '..', '..', '..');
/** The seed of the twin-run's random draws (random-preload.js); a corpus records the one it used. */
const DEFAULT_SEED = 20261219;

/** The settings every twin-run side uses. Nothing here is a real credential. */
const TWIN_SETTINGS = {
  // Both sides read zone-less date-times in this zone; UTC like the golden vectors until O4 says otherwise.
  TZ: 'UTC',
  NODE_ENV: 'development',
  JWT_SECRET: 'twinrun-only-not-a-secret-0123456789abcdef0123456789abcdef',
  CSRF_SECRET: 'twinrun-only-not-a-secret-csrf-0123456789abcdef01234567',
  EMAIL_PROVIDER: 'none',
  EMAIL_CAPTURE: 'true',
  RAZORPAY_KEY_ID: '',
  RAZORPAY_KEY_SECRET: '',
  DISCOUNT_CODE_ENABLED: 'true',
  DISCOUNT_CODE: 'TWINRUNFREE',
  RATE_LIMIT_ENABLED: 'false',
  ACCOUNT_RATE_LIMIT_ENABLED: 'false',
  KEEP_ALIVE: 'false',
  ENABLE_METRICS: 'false',
  CACHE_TTL_SECONDS: '0',
  OCR_URL: '',
  GOOGLE_GEOCODING_API_KEY: '',
  COMPETITION_REQUEST_EMAILS: '',
};

const portOpen = (port) =>
  new Promise((resolve) => {
    const s = net.connect(port, '127.0.0.1');
    s.once('connect', () => { s.destroy(); resolve(true); });
    s.once('error', () => resolve(false));
  });

/** The environment for a Node process of the twin-run: only these keys, plus what Windows needs to run. */
function twinEnv(extra) {
  const keep = ['SYSTEMROOT', 'PATH', 'TEMP', 'TMP', 'APPDATA', 'LOCALAPPDATA', 'USERPROFILE', 'HOMEDRIVE', 'HOMEPATH', 'COMSPEC'];
  const env = Object.fromEntries(keep.filter((k) => process.env[k]).map((k) => [k, process.env[k]]));
  const all = { ...env, ...TWIN_SETTINGS, ...extra, NODE_OPTIONS: `--require ${JSON.stringify(GUARD)}` };
  // A key set to undefined in `extra` is removed (a profile that wants Node's own default).
  return Object.fromEntries(Object.entries(all).filter(([, v]) => v !== undefined));
}

/**
 * Start Node on `port` against `mongoUri` (a twin_test_* database on the private MongoDB; EMAIL_PROVIDER=none also
 * requires the name to end in _e2e). Resolves when it answers /api/health/live.
 */
async function startNodeServer({ port, mongoUri, mongoPort, clockStart, seed = DEFAULT_SEED, name, env: profile = {} }) {
  const db = assertTwinUri(mongoUri.replace(/\?.*$/, ''), mongoPort);
  if (!db.endsWith('_e2e')) throw new Error(`twinrun: ${db} must end in _e2e (Node allows EMAIL_PROVIDER=none only there)`);
  const logFile = path.join(BACKEND, 'build', 'twinrun', `node-${name}.log`);
  fs.mkdirSync(path.dirname(logFile), { recursive: true });
  const log = fs.openSync(logFile, 'w');
  const env = twinEnv({ PORT: String(port), MONGODB_URI: mongoUri, BACKUP_URI: mongoUri, TWINRUN_CLOCK_START: clockStart, TWINRUN_SEED: String(seed), MIGRATE_ON_START: 'true', ...profile });
  const proc = spawn(process.execPath, ['--require', GUARD, '--require', CLOCK, '--require', RANDOM, '--require', TRACE, '--require', RAZORPAY, '--require', GEOCODING, 'scripts/startup.js', '--migrate'], { cwd: SERVER, env, stdio: ['ignore', log, log], windowsHide: true });
  let exited = null;
  proc.once('exit', (code) => { exited = code; });
  const end = Date.now() + 90000;
  while (Date.now() < end) {
    if (exited !== null) throw new Error(`twinrun: Node exited (${exited}); see ${logFile}`);
    if (await portOpen(port)) {
      try {
        const res = await fetch(`http://127.0.0.1:${port}/api/health/live`, { headers: { 'X-Forwarded-Proto': 'https' } });
        if (res.ok) break;
      } catch {
        /* not ready */
      }
    }
    await new Promise((r) => setTimeout(r, 300));
  }
  if (!(await portOpen(port))) throw new Error(`twinrun: Node did not come up on ${port}; see ${logFile}`);
  return {
    url: `http://127.0.0.1:${port}`,
    logFile,
    async stop() {
      proc.kill();
      await new Promise((r) => (exited !== null ? r() : proc.once('exit', r)));
    },
  };
}

module.exports = { startNodeServer, twinEnv, TWIN_SETTINGS, GUARD, DEFAULT_SEED };
