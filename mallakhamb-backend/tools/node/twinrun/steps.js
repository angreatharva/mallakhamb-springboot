'use strict';
/**
 * The steps the twin-run can record: Node's own API season, `Server/scripts/setupApi.js`, with each step's `command`
 * copied verbatim (test/twinrun-steps.test.js fails if they drift apart). `npm run x -- args` is resolved through
 * Server/package.json so the twin-run starts the script directly, under its guard and clock.
 *
 * Not here: `prepare` (the server under test runs it on start, `startup.js --migrate`), and the three trailing checks
 * of the chain (`mail`, `owner-tools`, `coverage`) - reports about the seeded database, recorded later if useful.
 * `bootstrap` steps write to the database directly; the rest only talk HTTP.
 */
const fs = require('node:fs');
const path = require('node:path');
const { SERVER } = require('../lib/server');

const STEPS = [
  { id: 'superadmin', bootstrap: true, command: ['node', 'scripts/createSuperAdmin.js'] },
  { id: 'admin', command: ['node', 'scripts/seedApi.js', 'admin'] },
  { id: 'competitions', command: ['node', 'scripts/seedApi.js', 'competitions'] },
  { id: 'coaches', command: ['node', 'scripts/seedApi.js', 'coaches'] },
  { id: 'players', command: ['node', 'scripts/seedApi.js', 'players'] },
  { id: 'judges', command: ['node', 'scripts/seedApi.js', 'judges'] },
  { id: 'squads', command: ['node', 'scripts/seedApi.js', 'squads'] },
  { id: 'walkin', command: ['node', 'scripts/seedWalkIn.js'] },
  { id: 'desk-v2', command: ['node', 'scripts/seedDeskV2.js'] },
  { id: 'panels', command: ['npm', 'run', 'seed:panels'] },
  // Reads the database directly to find the entries, then pays them over HTTP.
  { id: 'pay', command: ['npm', 'run', 'pay:discount'] },
  { id: 'order', command: ['node', 'scripts/seedCompetitionDay.js', 'order'] },
  { id: 'scores', command: ['npm', 'run', 'seed:scores', '--', '--stage=one'] },
  { id: 'results', command: ['node', 'scripts/seedCompetitionDay.js', 'results', 'one'] },
  { id: 'corrections', command: ['node', 'scripts/seedCompetitionDay.js', 'corrections'] },
  { id: 'finals', command: ['node', 'scripts/seedCompetitionDay.js', 'finals'] },
  { id: 'finals-panels', command: ['npm', 'run', 'seed:panels', '--', '--finals'] },
  { id: 'finals-scores', command: ['npm', 'run', 'seed:scores', '--', '--stage=finals'] },
  { id: 'finals-results', command: ['node', 'scripts/seedCompetitionDay.js', 'results', 'finals'] },
  { id: 'judge-screens', command: ['node', 'scripts/seedCompetitionDay.js', 'judges'] },
];

/** The node arguments a step's command runs: `node a b` as is, `npm run x -- c` through Server/package.json. */
function nodeArgv(command) {
  const [tool, ...rest] = command;
  if (tool === 'node') return rest;
  if (tool !== 'npm' || rest[0] !== 'run') throw new Error(`twinrun: cannot run ${command.join(' ')}`);
  const scripts = JSON.parse(fs.readFileSync(path.join(SERVER, 'package.json'), 'utf8')).scripts;
  const script = scripts[rest[1]];
  if (!script) throw new Error(`twinrun: Server/package.json has no script ${rest[1]}`);
  const words = script.split(/\s+/);
  if (words[0] !== 'node' || words.some((w) => /[&|;<>$"'`]/.test(w))) throw new Error(`twinrun: npm script ${rest[1]} is not a plain node command: ${script}`);
  const extra = rest[2] === '--' ? rest.slice(3) : rest.slice(2);
  return [...words.slice(1), ...extra];
}

const withArgv = (step) => ({ ...step, argv: nodeArgv(step.command) });

/** The steps named in `list` ("a,b,c" or "a..c"), in season order, each with the `argv` it runs. */
function selectSteps(list) {
  if (!list) return STEPS.map(withArgv);
  const index = (id) => {
    const i = STEPS.findIndex((s) => s.id === id);
    if (i < 0) throw new Error(`twinrun: unknown step ${id} (known: ${STEPS.map((s) => s.id).join(', ')})`);
    return i;
  };
  const range = list.match(/^([\w-]+)\.\.([\w-]+)$/);
  if (range) return STEPS.slice(index(range[1]), index(range[2]) + 1).map(withArgv);
  const wanted = new Set(list.split(',').map((s) => s.trim()));
  for (const id of wanted) index(id);
  return STEPS.filter((s) => wanted.has(s.id)).map(withArgv);
}

module.exports = { STEPS, selectSteps, nodeArgv };
