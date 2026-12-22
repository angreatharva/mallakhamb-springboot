'use strict';
/**
 * The Java side of the twin-run (Stage 2, I5b): the Spring Boot war (app/build/libs/mallakhamb-backend.war, run with
 * `java -jar`) on `port`, against a twin_test_* database on the private MongoDB, with the twin-run's settings and the
 * corpus's clock (TWINRUN_CLOCK_START; ClockConfig refuses it on any other database). Same interface as
 * node-server.js's startNodeServer.
 */
const fs = require('node:fs');
const net = require('node:net');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { TWIN_SETTINGS, DEFAULT_SEED } = require('./node-server');
const { assertTwinUri } = require('../lib/mongo');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const WAR = path.join(BACKEND, 'app', 'build', 'libs', 'mallakhamb-backend.war');

const portOpen = (port) =>
  new Promise((resolve) => {
    const s = net.connect(port, '127.0.0.1');
    s.once('connect', () => { s.destroy(); resolve(true); });
    s.once('error', () => resolve(false));
  });

/** JAVA_HOME's java, else the one on PATH. */
function javaBin() {
  const home = process.env.JAVA_HOME;
  const exe = process.platform === 'win32' ? 'java.exe' : 'java';
  return home && fs.existsSync(path.join(home, 'bin', exe)) ? path.join(home, 'bin', exe) : 'java';
}

async function startJavaServer({ port, mongoUri, mongoPort, clockStart, seed = DEFAULT_SEED, name, env: profile = {} }) {
  assertTwinUri(mongoUri.replace(/\?.*$/, ''), mongoPort);
  if (!fs.existsSync(WAR)) throw new Error(`twinrun: ${WAR} is missing; build it with ./gradlew :app:bootWar`);
  const logFile = path.join(BACKEND, 'build', 'twinrun', `java-${name}.log`);
  fs.mkdirSync(path.dirname(logFile), { recursive: true });
  const log = fs.openSync(logFile, 'w');
  const keep = ['SYSTEMROOT', 'PATH', 'TEMP', 'TMP', 'APPDATA', 'LOCALAPPDATA', 'USERPROFILE', 'HOMEDRIVE', 'HOMEPATH', 'COMSPEC', 'JAVA_HOME'];
  const env = {
    ...Object.fromEntries(keep.filter((k) => process.env[k]).map((k) => [k, process.env[k]])),
    ...TWIN_SETTINGS,
    PORT: String(port),
    SOCKET_PORT: String(port + 1000), // Socket.IO on its own port, as Caddy splits it in production
    MONGODB_URI: mongoUri,
    TWINRUN_CLOCK_START: clockStart,
    TWINRUN_SEED: String(seed), // the same seeded randomInt as Node's random-preload.js (RandomInts)
    ...profile,
  };
  const proc = spawn(javaBin(), ['-Duser.timezone=UTC', '-jar', WAR], { cwd: BACKEND, env, stdio: ['ignore', log, log], windowsHide: true });
  let exited = null;
  proc.once('exit', (code) => { exited = code; });
  const end = Date.now() + 120000;
  let up = false;
  while (Date.now() < end && !up) {
    if (exited !== null) throw new Error(`twinrun: Java exited (${exited}); see ${logFile}`);
    if (await portOpen(port)) {
      try {
        const res = await fetch(`http://127.0.0.1:${port}/`, { headers: { 'X-Forwarded-Proto': 'https' } }); // health routes are not ported yet
        up = res.ok;
      } catch {
        /* not ready */
      }
    }
    if (!up) await new Promise((r) => setTimeout(r, 300));
  }
  if (!up) {
    proc.kill();
    throw new Error(`twinrun: Java did not come up on ${port}; see ${logFile}`);
  }
  return {
    url: `http://127.0.0.1:${port}`,
    socketUrl: `http://127.0.0.1:${port + 1000}`,
    logFile,
    async stop() {
      proc.kill();
      await new Promise((r) => (exited !== null ? r() : proc.once('exit', r)));
    },
  };
}

module.exports = { startJavaServer, WAR };
