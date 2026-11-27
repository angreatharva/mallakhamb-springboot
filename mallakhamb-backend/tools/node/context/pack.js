#!/usr/bin/env node
'use strict';
/**
 * context-pack (07 §2): one Markdown file per unit (an operationId), holding only what a builder needs to port it:
 *
 *   1. the Node slice: the handler and the service/repository methods the operation reached in the traced season
 *      (generated/CALL-GRAPH.json), plus the util functions those call (a Babel pass over each function, two levels
 *      deep), each cut out with file:line. An operation the season never reached gets a static slice instead
 *      (calls read from the source), marked as such;
 *   2. side effects found in the slice (socket emits, email, audit, cache, arrayFilters / __v, transactions);
 *   3. the route as the Java side knows it (ApiRoutes constant, Capability, scope, lock). The controller, request
 *      and response skeletons join here when generators 7–9 exist (milestone 2b);
 *   4. up to 3 recorded exchanges from the season corpus (masked, trimmed) and the DB changes of one write;
 *   5. recipe tags (P0–P12, engineering/recipes.md) chosen by rules over the slice;
 *   6. the module's README rules section, once the module exists;
 *   7. the single sources the slice touches (ErrorCode, MessageKey, RealtimeEvent, kernel vocabulary), as
 *      signatures;
 *   8. lines of Server/MEMORY that mention a function in the slice.
 *
 * Hard cap 12k tokens (estimated as characters / 4). Over it, util bodies shrink to their first line, then the
 * slice is split across `<opId>.part<n>.md`.
 *
 *   node context/pack.js <operationId>...      -> build/context-packs/<opId>.md
 *   node context/pack.js --all                 -> every operation, plus build/context-packs/INDEX.md
 *
 * Reads Server/ (never writes it), the call graph, the corpus (twinrun/corpus/season, if present) and the
 * generated catalogues. Function locations come from the Node app loaded in the sandbox (context/sandbox/locate.js).
 */
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const parser = require('@babel/parser');
const traverse = require('@babel/traverse').default;
const { runInSandbox } = require('../lib/sandbox');
const { SERVER } = require('../lib/server');
const { maskValue } = require('../contract/render');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const REPO = path.resolve(BACKEND, '..');
const MANIFEST = path.join(BACKEND, 'app', 'src', 'main', 'resources', 'access', 'route-security.json');
const CALL_GRAPH = path.join(BACKEND, 'generated', 'CALL-GRAPH.json');
const CORPUS = path.join(BACKEND, 'twinrun', 'corpus', 'season', 'exchanges.jsonl.gz');
const MATRIX = path.join(REPO, 'docs', 'springboot-migration', 'API-MATRIX.md');
const GEN_APP = path.join(BACKEND, 'app', 'src', 'generated', 'java', 'com', 'mallakhamb');
const VOCABULARY = path.join(BACKEND, 'kernel', 'src', 'generated', 'java', 'com', 'mallakhamb', 'kernel', 'vocabulary');
const MESSAGES = path.join(BACKEND, 'app', 'src', 'main', 'resources', 'messages', 'messages.properties');
const MODULES = path.join(BACKEND, 'app', 'src', 'main', 'java', 'com', 'mallakhamb', 'modules');
const MEMORY = path.join(SERVER, 'MEMORY');
const OUT = path.join(BACKEND, 'build', 'context-packs');

const TOKEN_CAP = 12000;
const tokens = (text) => Math.ceil(text.length / 4);
const normal = (route) => route.replace(/^\/api\/v1(?=\/|$)/, '/api').replace(/:[A-Za-z_]\w*|\{[^}]+\}/g, '{}').replace(/(.)\/$/, '$1');
const constName = (operationId) => operationId.replace(/([a-z0-9])([A-Z])/g, '$1_$2').replace(/[^A-Za-z0-9]+/g, '_').toUpperCase();

// -- Node source: files, Babel, functions ------------------------------------------------------------------------

const sources = new Map();
function source(file) {
  if (!sources.has(file)) {
    const text = fs.readFileSync(path.join(SERVER, file), 'utf8');
    const ast = parser.parse(text, { sourceType: 'unambiguous', errorRecovery: true, plugins: ['classProperties', 'optionalChaining'] });
    const functions = [];
    traverse(ast, { Function(p) { functions.push(p); } });
    const lineStarts = [0];
    for (let i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', i + 1)) lineStarts.push(i + 1);
    sources.set(file, { file, text, ast, functions, lineStarts });
  }
  return sources.get(file);
}
const lineOf = (src, offset) => {
  let lo = 0;
  let hi = src.lineStarts.length - 1;
  while (lo < hi) {
    const mid = (lo + hi + 1) >> 1;
    if (src.lineStarts[mid] <= offset) lo = mid;
    else hi = mid - 1;
  }
  return lo + 1;
};

/** The name a function is known by in its file: method, declaration, `key: asyncHandler(fn)`, `const x = fn`. */
function nameOf(p) {
  const n = p.node;
  if (n.key && (n.key.name || n.key.value)) return n.key.name || n.key.value;
  if (n.id?.name) return n.id.name;
  for (let q = p.parentPath, hops = 0; q && hops < 3; q = q.parentPath, hops++) {
    if (q.isObjectProperty() || q.isClassProperty()) return q.node.key.name || q.node.key.value;
    if (q.isVariableDeclarator() && q.node.id.type === 'Identifier') return q.node.id.name;
    if (q.isAssignmentExpression() && q.node.left.type === 'MemberExpression') return q.node.left.property.name;
    if (!q.isCallExpression()) break;
  }
  return null;
}

/** The smallest function in `file` containing `at`: a slice entry { file, name, path, start, end, line, endLine, code }. */
function functionAt(file, at) {
  const src = source(file);
  let best = null;
  for (const p of src.functions) {
    const { start, end } = p.node;
    if (start <= at && at < end && (!best || end - start < best.node.end - best.node.start)) best = p;
  }
  if (!best) return null;
  // A class method or an object method starts at its key; keep `async`/`static` with it.
  const start = best.node.start;
  return entry(src, best, start, best.node.end);
}
function entry(src, p, start, end) {
  return { file: src.file, name: nameOf(p), path: p, start, end, line: lineOf(src, start), endLine: lineOf(src, end - 1), code: src.text.slice(start, end) };
}

/** Top-level function `name` of a file: a declaration, `const name = fn`, or `exports.name = fn` / `module.exports = { name }`. */
function exportedFunction(file, name) {
  const src = source(file);
  const top = src.functions.find((p) => {
    if (nameOf(p) !== name) return false;
    const fnParent = p.getFunctionParent();
    return !fnParent || (fnParent && !p.findParent((q) => q.isFunction()));
  });
  return top ? entry(src, top, top.node.start, top.node.end) : null;
}

/** `./x` required from `file`, as a Server-relative path, or null when it is a package or not a .js file. */
function resolveRequire(file, spec) {
  if (!spec.startsWith('.')) return null;
  const base = path.join(SERVER, path.dirname(file), spec);
  for (const c of [base, `${base}.js`, path.join(base, 'index.js')]) {
    if (fs.existsSync(c) && fs.statSync(c).isFile()) return path.relative(SERVER, c).split(path.sep).join('/');
  }
  return null;
}
const requireSpec = (node) =>
  node?.type === 'CallExpression' && node.callee.name === 'require' && node.arguments[0]?.type === 'StringLiteral' ? node.arguments[0].value : null;

/** Util functions a slice function calls: bare identifiers bound to a local function or to a require. */
function utilCallees(fn) {
  const found = [];
  fn.path.traverse({
    CallExpression(c) {
      const callee = c.node.callee;
      let binding;
      let prop = null;
      if (callee.type === 'Identifier') binding = c.scope.getBinding(callee.name);
      else if (callee.type === 'MemberExpression' && callee.object.type === 'Identifier' && !callee.computed) {
        binding = c.scope.getBinding(callee.object.name);
        prop = callee.property.name;
      }
      if (!binding) return;
      const b = binding.path;
      if (!prop && b.isFunctionDeclaration()) {
        found.push(entry(source(fn.file), b, b.node.start, b.node.end));
        return;
      }
      if (!b.isVariableDeclarator()) return;
      const init = b.node.init;
      if (!prop && (init?.type === 'ArrowFunctionExpression' || init?.type === 'FunctionExpression')) {
        const p = b.get('init');
        found.push(entry(source(fn.file), p, b.node.start, b.node.end));
        return;
      }
      const spec = requireSpec(init) ?? (init?.type === 'MemberExpression' ? requireSpec(init.object) : null);
      const target = spec && resolveRequire(fn.file, spec);
      if (!target || /\/models\//.test(target)) return;
      const name = prop ?? (b.node.id.type === 'ObjectPattern' ? b.node.id.properties.find((q) => q.value?.name === callee.name)?.key?.name : null);
      if (!name) return;
      const hit = exportedFunction(target, name);
      if (hit) found.push(hit);
    },
  });
  return found;
}

/** Container calls written in a function's source (static slice for unreached operations). */
function staticCallees(fn, { members, fields }, ownName) {
  const out = [];
  for (const m of fn.code.matchAll(/\b(?:this\.)?(\w+(?:Service|Repository))\.(\w+)\s*\(/g)) out.push(`${m[1]}.${m[2]}`);
  // `const service = () => container.resolve('qualificationService')` in the function's file: `service().x(`.
  // ...or `const scores = svc(container, 'scoreCorrectionService')` (the corrections router's helper).
  const aliases = /\b(\w+)\s*=\s*(?:\(\)\s*=>\s*\w+\.resolve\(\s*'(\w+)'\s*\)|\w+\(\s*\w+\s*,\s*'(\w+(?:Service|Repository))'\s*\))/g;
  for (const a of [...source(fn.file).text.matchAll(aliases)].map((x) => [x[0], x[1], x[2] ?? x[3]])) {
    for (const m of fn.code.matchAll(new RegExp(`\\b${a[1]}\\(\\)\\.(\\w+)\\s*\\(`, 'g'))) out.push(`${a[2]}.${m[1]}`);
  }
  if (ownName) {
    for (const m of fn.code.matchAll(/\bthis\.(\w+)\s*\(/g)) out.push(`${ownName}.${m[1]}`);
    for (const m of fn.code.matchAll(/\bthis\.(\w+)\.(\w+)\s*\(/g)) if (fields[ownName]?.[m[1]]) out.push(`${fields[ownName][m[1]]}.${m[2]}`);
  }
  return [...new Set(out)].filter((k) => members[k]);
}

// -- inputs ------------------------------------------------------------------------------------------------------

function loadMatrix() {
  const rows = new Map();
  if (!fs.existsSync(MATRIX)) return rows;
  for (const line of fs.readFileSync(MATRIX, 'utf8').split('\n')) {
    const cells = line.split('|').map((c) => c.trim());
    if (cells.length > 6 && /^[a-z]\w*$/.test(cells[4] ?? '') && /^(GET|POST|PUT|PATCH|DELETE)$/.test(cells[2])) rows.set(cells[4], { module: cells[1], summary: cells[5] });
  }
  return rows;
}

function loadCatalogues() {
  const read = (f) => (fs.existsSync(f) ? fs.readFileSync(f, 'utf8') : '');
  const errorCodes = new Map();
  for (const m of read(path.join(GEN_APP, 'platform', 'error', 'ErrorCode.java')).matchAll(/^ {4}([A-Z][A-Z0-9_]*)\(([^)]*)\)/gm)) errorCodes.set(m[1], m[2]);
  const messages = new Map();
  for (const line of read(MESSAGES).split('\n')) {
    const m = /^([A-Z][A-Z0-9_]*)=(.*)$/.exec(line.trim());
    if (m) messages.set(m[1], m[2]);
  }
  const events = new Map();
  for (const m of read(path.join(GEN_APP, 'realtime', 'api', 'RealtimeEvent.java')).matchAll(/^ {4}([A-Z][A-Z0-9_]*)\("([^"]+)"/gm)) events.set(m[2], m[1]);
  const vocabulary = new Map();
  if (fs.existsSync(VOCABULARY)) {
    for (const f of fs.readdirSync(VOCABULARY).filter((x) => x.endsWith('.java'))) {
      for (const m of read(path.join(VOCABULARY, f)).matchAll(/^ {4}([A-Z][A-Z0-9_]*)\("([^"]+)"/gm)) {
        if (m[2].length < 3) continue;
        const list = vocabulary.get(m[2]) ?? [];
        list.push(`${f.replace(/\.java$/, '')}.${m[1]}`);
        vocabulary.set(m[2], list);
      }
    }
  }
  return { errorCodes, messages, events, vocabulary };
}

/** Bullets and paragraphs of Server/MEMORY, with their file, for the gotcha match. */
function loadMemory() {
  const items = [];
  const files = [path.join(MEMORY, 'GOTCHAS.md'), ...(fs.existsSync(path.join(MEMORY, 'modules')) ? fs.readdirSync(path.join(MEMORY, 'modules')).map((f) => path.join(MEMORY, 'modules', f)) : [])];
  for (const f of files.filter((x) => fs.existsSync(x))) {
    const rel = path.relative(REPO, f).split(path.sep).join('/');
    let current = null;
    for (const line of fs.readFileSync(f, 'utf8').split(/\r?\n/)) {
      if (/^\s*[-*] /.test(line) && !/^\s{4,}/.test(line)) {
        if (current) items.push(current);
        current = { file: rel, text: line.trim() };
      } else if (current && line.trim() && !/^#/.test(line)) current.text += ` ${line.trim()}`;
      else {
        if (current) items.push(current);
        current = null;
      }
    }
    if (current) items.push(current);
  }
  return items;
}

function loadCorpus() {
  if (!fs.existsSync(CORPUS)) return [];
  return zlib
    .gunzipSync(fs.readFileSync(CORPUS))
    .toString('utf8')
    .split('\n')
    .filter(Boolean)
    .map((l) => JSON.parse(l))
    .filter((e) => e.kind === 'http');
}

// -- the pack ----------------------------------------------------------------------------------------------------

const SIDE_EFFECTS = [
  ['socket emit', /\.emit\w*\(/g],
  ['event', /\.(publish|dispatch)\w*\(\s*(?:EventTypes|['"`])/g],
  ['socket room', /\.to\(\s*([^)]{1,80})\)/g],
  ['email', /\b(\w*[Ee]mail\w*)\.(\w+)\(|\bsend\w*Email\w*\(/g],
  ['audit', /\b(\w*[Aa]udit\w*)\s*\.\s*(\w+)\(|\baudit\w*\(/g],
  ['cache', /\b(\w*[Cc]ache\w*)\.(del|delete|invalidate\w*|clear|set|flush\w*)\(|\binvalidate\w*\(/g],
  ['arrayFilters', /\barrayFilters\b/g],
  ['__v', /__v\b/g],
  ['transaction', /\b(startSession|withTransaction|startTransaction|commitTransaction)\b/g],
  ['bulk write', /\b(bulkWrite|insertMany|updateMany|deleteMany)\b/g],
];

const RECIPES = [
  ['P0', 'Controller method (generated)', () => true],
  ['P1', 'Read with a projection', (s, op) => op.method === 'GET' && /\.(find|findOne|findById)\w*\(|\.lean\(\)|\.select\(/.test(s)],
  ['P2', 'Simple write', (s, op) => op.method !== 'GET' && /\.(create|save|updateOne|findOneAndUpdate|findByIdAndUpdate|insertOne|deleteOne|findByIdAndDelete)\(/.test(s)],
  ['P3', 'Filtered or paginated aggregation', (s) => /\.aggregate\(|\$facet|\.skip\(|paginat/i.test(s)],
  ['P4', 'Team-addressed write to registeredTeams[]', (s) => /registeredTeams/.test(s) && /arrayFilters|\$\[|\.\$\./.test(s)],
  ['P5', '__v-guarded merge with retry', (s) => /__v\b/.test(s) && /retry|VersionError|attempt/i.test(s)],
  ['P6', 'Publish after the write', (s) => /\.emit\w*\(|broadcast|notify\w*\(/i.test(s)],
  ['P7', 'External call with timeout', (s) => /razorpay|axios|\bfetch\(|ocr|webhook/i.test(s)],
  ['P8', 'Superadmin correction', (s, op) => /correction/i.test(op.path) || /correction/i.test(op.operationId)],
  ['P9', 'Scheduled job', (s) => /\bcron\b|schedule\w*\(|setInterval\(/.test(s)],
  ['P10', 'Engine call', (s) => /\b(calculate|compute|rank|tieBreak|resolveTie|qualif|eligib|panelFor|runningOrder)\w*\(/i.test(s)],
  ['P11', 'State transition', (s) => /\bstatus\s*[:=]\s*['"`]\w+|\$set:\s*\{\s*status/.test(s)],
  ['P12', 'Branching on an enum', (s) => /\bswitch\s*\(/.test(s)],
];

function trimJson(v, depth = 0) {
  if (typeof v === 'string') return v.length > 160 ? `${v.slice(0, 160)}…(${v.length} chars)` : v;
  if (Array.isArray(v)) {
    const head = v.slice(0, 2).map((x) => trimJson(x, depth + 1));
    return v.length > 2 ? [...head, `…(${v.length - 2} more)`] : head;
  }
  if (v && typeof v === 'object') {
    if (depth > 4) return '{…}';
    return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, trimJson(x, depth + 1)]));
  }
  return v;
}
function bodyOf(body) {
  if (!body) return null;
  if (body.json !== undefined) return trimJson(maskValue(body.json));
  if (body.text !== undefined) {
    try {
      return trimJson(maskValue(JSON.parse(body.text)));
    } catch {
      return body.text.length > 300 ? `${body.text.slice(0, 300)}…(${body.text.length} chars)` : body.text;
    }
  }
  if (body.base64 !== undefined) return `<binary, ${body.base64.length} base64 chars>`;
  return trimJson(maskValue(body));
}
const KEEP_REQUEST = /^(content-type|x-user-type|x-competition-id)$/i;
const KEEP_RESPONSE = /^(content-type|set-cookie|content-disposition|location)$/i;

function exchangesFor(op, corpus) {
  const re = new RegExp(`^/api(?:/v1)?${op.path.replace(/^\/api/, '').replace(/\{[^}]+\}/g, '[^/]+').replace(/\/$/, '')}/?(?:\\?.*)?$`);
  const all = corpus.filter((e) => e.request.method === op.method && re.test(e.request.path));
  const picked = [];
  const ok = all.find((e) => e.response.status < 300);
  if (ok) picked.push(ok);
  const err = all.find((e) => e.response.status >= 400);
  if (err) picked.push(err);
  const other = all.find((e) => !picked.includes(e) && !picked.some((p) => p.response.status === e.response.status));
  if (other) picked.push(other);
  const write = op.method !== 'GET' ? all.find((e) => e.db?.length) : null;
  return { count: all.length, picked, write };
}

function renderExchange(e) {
  const req = e.request;
  const res = e.response;
  const head = (hs, keep) => hs.filter(([k]) => keep.test(k)).map(([k, v]) => `${k}: ${String(maskValue(v, k))}`);
  const lines = [`\`${req.method} ${req.path.replace(/\b[0-9a-f]{24}\b/g, '<oid>')}\` → **${res.status}** (step \`${e.step}\`)`, '', '```text'];
  for (const h of head(req.headers ?? [], KEEP_REQUEST)) lines.push(`> ${h}`);
  const rb = bodyOf(req.body);
  if (rb !== null) lines.push(`> ${JSON.stringify(rb)}`);
  for (const h of head(res.headers ?? [], KEEP_RESPONSE)) lines.push(`< ${h}`);
  const sb = bodyOf(res.body);
  if (sb !== null) lines.push(`< ${JSON.stringify(sb)}`);
  lines.push('```');
  return lines.join('\n');
}

function renderDbDiff(e) {
  const rows = e.db.slice(0, 4).map((d) => {
    const { op, coll } = d;
    const rest = trimJson(maskValue(Object.fromEntries(Object.entries(d).filter(([k]) => !['op', 'coll'].includes(k)))));
    return `${op} ${coll} ${JSON.stringify(rest)}`;
  });
  if (e.db.length > 4) rows.push(`…(${e.db.length - 4} more changes)`);
  return ['```text', ...rows.map((r) => (r.length > 1200 ? `${r.slice(0, 1200)}…` : r)), '```'].join('\n');
}

/** The slice: handler first, then reached members, then utils (two levels), each once. */
function buildSlice(op, ctx) {
  const handlerLoc = ctx.handlers.get(`${op.method} ${normal(op.path)}`);
  const traced = ctx.graph.operations[op.operationId];
  const slice = [];
  const seen = new Set();
  const add = (fn, role, label) => {
    if (!fn) return null;
    const key = `${fn.file}:${fn.start}`;
    if (seen.has(key)) return null;
    seen.add(key);
    slice.push({ ...fn, role, label: label ?? fn.name ?? '(anonymous)' });
    return fn;
  };
  const handler = handlerLoc ? add(functionAt(handlerLoc.file, handlerLoc.at), 'handler') : null;
  let reached;
  if (traced) reached = [...new Set(traced.calls.map((c) => c[1]))].sort();
  else {
    // Static: what the handler names, then what those name, three levels.
    reached = [];
    let frontier = handler ? staticCallees(handler, ctx, null) : [];
    for (let depth = 0; depth < 3 && frontier.length; depth++) {
      const next = [];
      for (const k of frontier) {
        if (reached.includes(k)) continue;
        reached.push(k);
        const loc = ctx.members[k];
        const fn = loc && functionAt(loc.file, loc.at);
        if (fn) next.push(...staticCallees(fn, ctx, k.split('.')[0]));
      }
      frontier = next;
    }
    reached.sort();
  }
  const missing = [];
  for (const k of reached) {
    const loc = ctx.members[k];
    const fn = loc && functionAt(loc.file, loc.at);
    if (fn) add(fn, 'member', k);
    else missing.push(k);
  }
  let level = slice.slice();
  for (let depth = 0; depth < 2; depth++) {
    const next = [];
    for (const fn of level) for (const u of utilCallees(fn)) if (add(u, 'util', `${path.basename(u.file, '.js')}.${u.name}`)) next.push(slice[slice.length - 1]);
    level = next;
  }
  return { slice, traced: Boolean(traced), reached, missing, handlerLoc };
}

function sideEffects(slice, reached) {
  const out = [];
  for (const fn of slice) {
    const src = source(fn.file);
    for (const [kind, re] of SIDE_EFFECTS) {
      for (const m of fn.code.matchAll(re)) {
        const line = lineOf(src, fn.start + m.index);
        const text = src.text.slice(src.lineStarts[line - 1], src.lineStarts[line] ?? src.text.length).trim();
        if (/^(\/\/|\*|\/\*)/.test(text)) continue; // a comment that mentions it
        out.push({ kind, where: `${fn.file}:${line}`, text: text.length > 140 ? `${text.slice(0, 140)}…` : text });
      }
    }
  }
  // Calls into the services that do the side effect (an emit through socketService has no `.emit(` here).
  for (const k of reached) {
    const m = /^(\w*(socket|realtime|notification|email|mail|audit|cache)\w*)\.(\w+)$/i.exec(k);
    if (m) out.push({ kind: `${m[2].toLowerCase()} call`, where: k, text: k });
  }
  const seen = new Set();
  return out.filter((e) => {
    const k = `${e.kind}|${e.where}`;
    if (seen.has(k)) return false;
    seen.add(k);
    return true;
  });
}

function singleSources(sliceText, op, cats) {
  const quoted = new Set([...sliceText.matchAll(/(['"`])((?:(?!\1)[^\\\n]|\\.){1,200})\1/g)].map((m) => m[2]));
  const out = [];
  if (op.capability) out.push(`Capability.${op.capability}`);
  for (const q of quoted) {
    if (cats.errorCodes.has(q)) out.push(`ErrorCode.${q}(${cats.errorCodes.get(q)})`);
    if (cats.events.has(q)) out.push(`RealtimeEvent.${cats.events.get(q)} ("${q}")`);
    for (const v of cats.vocabulary.get(q) ?? []) out.push(`${v} ("${q}")`);
  }
  for (const [key, text] of cats.messages) {
    const fixed = text.split(/\{\d+\}/)[0].replace(/''/g, "'");
    if (fixed.length >= 12 && [...quoted].some((q) => q.startsWith(fixed) || q.includes(fixed))) out.push(`MessageKey.${key} = "${text.length > 100 ? `${text.slice(0, 100)}…` : text}"`);
  }
  return [...new Set(out)].sort();
}

function gotchas(slice, memory) {
  const names = new Set();
  for (const fn of slice) {
    const short = fn.label.split('.').pop();
    if (short && short.length >= 7 && /[a-z][A-Z]/.test(short)) names.add(short);
  }
  if (!names.size) return [];
  const re = new RegExp(`\\b(${[...names].map((n) => n.replace(/[$]/g, '\\$')).join('|')})\\b`);
  return memory.filter((m) => re.test(m.text)).slice(0, 12).map((m) => ({ file: m.file, text: m.text.length > 600 ? `${m.text.slice(0, 600)}…` : m.text }));
}

function moduleNotes(module) {
  const readme = module && path.join(MODULES, module, 'README.md');
  if (!readme || !fs.existsSync(readme)) return null;
  const text = fs.readFileSync(readme, 'utf8');
  const m = /^## Rules[^\n]*\n([\s\S]*?)(?=^## |$(?![\s\S]))/m.exec(text);
  return m ? m[1].trim() : null;
}

function render(op, ctx) {
  const info = ctx.matrix.get(op.operationId) ?? {};
  const { slice, traced, reached, missing, handlerLoc } = buildSlice(op, ctx);
  const sliceText = slice.map((f) => f.code).join('\n');
  const effects = sideEffects(slice, reached);
  const { count, picked, write } = exchangesFor(op, ctx.corpus);
  const tags = RECIPES.filter(([, , rule]) => rule(sliceText, op)).map(([id, name]) => `${id} ${name}`);
  const sources = singleSources(sliceText, op, ctx.cats);
  const notes = moduleNotes(info.module);
  const gotchaItems = gotchas(slice, ctx.memory);
  const traceRow = ctx.graph.operations[op.operationId];
  const cluster = ctx.clusters.get(op.operationId) ?? [];

  const head = [];
  head.push(`# ${op.operationId}`, '');
  head.push(`Generated by \`tools/node/context/pack.js\` (07 §2); do not edit. Node reference: \`Server/\` at the sha in CLAUDE.md.`, '');
  head.push(`- **Route:** \`${op.method} ${op.path}\` (also under \`/api/v1\`)${info.summary ? `: ${info.summary}` : ''}`);
  head.push(`- **Module:** ${info.module ?? '(not in API-MATRIX)'}`);
  head.push(`- **Java:** \`ApiRoutes.${constName(op.operationId)}\`, \`@Requires(Capability.${op.capability ?? '?'})\`${op.competitionScope ? `, competition scope \`${JSON.stringify(op.competitionScope)}\`` : ''}${op.lockedAfterEnd && Object.keys(op.lockedAfterEnd).length ? `, locked after end \`${JSON.stringify(op.lockedAfterEnd)}\`` : ''}`);
  head.push(`- **Slice:** ${traced ? `traced (season: ${traceRow.requests} requests, statuses ${Object.entries(traceRow.statuses).map(([s, n]) => `${s}×${n}`).join(' ')})` : '**static** (the season never reached this operation: calls read from the source; may list calls it never makes and miss dynamic ones)'}`);
  if (cluster.length) head.push(`- **Cluster:** same entry calls as ${cluster.map((c) => `\`${c}\``).join(', ')}: port together`);
  head.push(`- **Recipes:** ${tags.join(' · ')}`);
  head.push('');
  head.push('The controller, request and response skeletons are added here by generators 7–9 (milestone 2b).', '');

  const rest = [];
  rest.push('## Side effects in the slice', '');
  if (effects.length) for (const e of effects) rest.push(`- **${e.kind}** \`${e.where}\`: \`${e.text.replace(/`/g, "'")}\``);
  else rest.push('(none found)');
  rest.push('', '## Single sources in play', '', 'Use these; never spell the string.', '');
  rest.push(sources.length ? sources.map((s) => `- \`${s}\``).join('\n') : '(none found)');
  rest.push('', `## Recorded exchanges (${count} in the season corpus)`, '');
  if (!ctx.corpus.length) rest.push('(no corpus: run `npm run twin:record`)');
  else if (!picked.length) rest.push('(none recorded)');
  else rest.push(picked.map(renderExchange).join('\n\n'));
  if (write) rest.push('', `DB changes of one write (step \`${write.step}\`, ${write.db.length} change(s)):`, '', renderDbDiff(write));
  rest.push('', '## Module notes', '', notes ?? `(module \`${info.module ?? '?'}\` has no README rules section yet)`);
  rest.push('', '## Gotchas (Server/MEMORY)', '');
  rest.push(gotchaItems.length ? gotchaItems.map((g) => `- ${g.text} _(${g.file})_`).join('\n') : '(none mention a function in the slice)');

  const fnBlock = (f, short) => {
    const label = `### ${f.label} (${f.role}) \`Server/${f.file}:${f.line}-${f.endLine}\``;
    const code = short ? `${f.code.split('\n')[0]} … }` : f.code;
    return `${label}\n\n\`\`\`js\n${code}\n\`\`\``;
  };
  const sliceHeader = ['## Node slice', '', `${slice.length} function(s): the handler, ${reached.length} reached service/repository method(s), and the util functions they call.${missing.length ? ` Not located: ${missing.map((m) => `\`${m}\``).join(', ')}.` : ''}${handlerLoc ? '' : ' **No handler found for this route.**'}`, ''];

  const assemble = (shortUtils) => {
    const blocks = slice.map((f) => fnBlock(f, shortUtils && f.role === 'util'));
    return { blocks, fixed: [...head, ...sliceHeader].join('\n'), tail: rest.join('\n') };
  };
  let { blocks, fixed, tail } = assemble(false);
  let total = tokens(fixed) + tokens(tail) + blocks.reduce((n, b) => n + tokens(b), 0);
  let shrunk = false;
  if (total > TOKEN_CAP) {
    ({ blocks, fixed, tail } = assemble(true));
    total = tokens(fixed) + tokens(tail) + blocks.reduce((n, b) => n + tokens(b), 0);
    shrunk = true;
  }
  // Part 1: header, slice up to the cap, then the rest; later parts: more slice.
  // Budget below the cap for the joins, the notes and the continuation lines; a function bigger than a whole part
  // is cut (its file:line is in the heading).
  const budget = TOKEN_CAP - 150;
  const fit = (b) => (tokens(b) <= budget - 100 ? b : `${b.slice(0, (budget - 100) * 4 - 80)}\n… (cut to fit the cap)\n\`\`\``);
  blocks = blocks.map(fit);
  const note = shrunk ? '\n_Util functions are cut to their first line to fit the 12k-token cap; read the file:line for the body._\n' : '';
  const parts = [[]];
  let used = tokens(fixed) + tokens(tail) + tokens(note);
  for (const b of blocks) {
    // Part 1 carries the header and the rest; it may hold no function at all when those are large.
    if (used + tokens(b) > budget && (parts[parts.length - 1].length || parts.length === 1)) {
      parts.push([]);
      used = 100;
    }
    parts[parts.length - 1].push(b);
    used += tokens(b);
  }
  if (!parts[0].length && parts.length > 1 && tokens(fixed) + tokens(tail) + tokens(note) + tokens(parts[1].join('\n\n')) <= budget) parts.shift();
  const files = parts.map((p, i) => {
    if (i === 0) return `${fixed}${note}\n${p.join('\n\n')}${parts.length > 1 ? `\n\n_Continued in ${op.operationId}.part2.md._` : ''}\n\n${tail}\n`;
    return `# ${op.operationId}, part ${i + 1}\n\n## Node slice (continued)\n\n${p.join('\n\n')}${i + 1 < parts.length ? `\n\n_Continued in ${op.operationId}.part${i + 2}.md._` : ''}\n`;
  });
  return { files, tokens: files.map(tokens), traced, sliceSize: slice.length, exchanges: count, tags };
}

/** Operations whose entry calls (services the handler calls directly) are the same non-empty set. */
function clusters(graph) {
  const byKey = new Map();
  for (const [id, o] of Object.entries(graph.operations)) {
    const entry = [...new Set(o.calls.filter((c) => c[0] === 'entry').map((c) => c[1]))].sort();
    if (!entry.length) continue;
    const key = entry.join(',');
    byKey.set(key, [...(byKey.get(key) ?? []), id]);
  }
  const out = new Map();
  for (const ids of byKey.values()) if (ids.length > 1) for (const id of ids) out.set(id, ids.filter((x) => x !== id));
  return out;
}

function context() {
  const located = runInSandbox(path.join(__dirname, 'sandbox', 'locate.js'));
  const handlers = new Map();
  for (const h of located.handlers) {
    const key = `${h.method} ${normal(h.path)}`;
    if (!handlers.has(key)) handlers.set(key, h);
  }
  const graph = fs.existsSync(CALL_GRAPH) ? JSON.parse(fs.readFileSync(CALL_GRAPH, 'utf8')) : { operations: {} };
  return {
    handlers,
    members: located.members,
    fields: located.fields,
    graph,
    clusters: clusters(graph),
    matrix: loadMatrix(),
    cats: loadCatalogues(),
    memory: loadMemory(),
    corpus: loadCorpus(),
    unresolved: located.unresolved,
  };
}

function main() {
  const args = process.argv.slice(2);
  const all = args.includes('--all');
  const ids = args.filter((a) => !a.startsWith('--'));
  const { operations } = JSON.parse(fs.readFileSync(MANIFEST, 'utf8'));
  const wanted = all ? operations : ids.map((id) => operations.find((o) => o.operationId === id) ?? (() => { throw new Error(`context-pack: no operation ${id}`); })());
  if (!wanted.length) throw new Error('usage: node context/pack.js <operationId>... | --all');
  const ctx = context();
  fs.mkdirSync(OUT, { recursive: true });
  const index = [];
  for (const op of wanted) {
    const r = render(op, ctx);
    r.files.forEach((text, i) => fs.writeFileSync(path.join(OUT, i ? `${op.operationId}.part${i + 1}.md` : `${op.operationId}.md`), text));
    index.push({ id: op.operationId, ...r });
    if (!all) console.log(`  ${op.operationId}: ${r.sliceSize} functions, ${r.files.length} file(s), ~${r.tokens.join('+')} tokens, ${r.traced ? 'traced' : 'static'}, ${r.exchanges} exchanges`);
  }
  if (all) {
    const lines = ['# Context packs', '', `Generated by \`tools/node/context/pack.js --all\`. ${index.length} operations; ${index.filter((r) => r.traced).length} traced, ${index.filter((r) => !r.traced).length} static; ${index.filter((r) => r.files.length > 1).length} split.`, '', '| Operation | Slice | Functions | Files | Tokens | Exchanges | Recipes |', '|---|---|---|---|---|---|---|'];
    for (const r of index) lines.push(`| [${r.id}](${r.id}.md) | ${r.traced ? 'traced' : 'static'} | ${r.sliceSize} | ${r.files.length} | ${r.tokens.join('+')} | ${r.exchanges} | ${r.tags.map((t) => t.split(' ')[0]).join(' ')} |`);
    fs.writeFileSync(path.join(OUT, 'INDEX.md'), `${lines.join('\n')}\n`);
    const max = Math.max(...index.flatMap((r) => r.tokens));
    console.log(`  ${index.length} packs in build/context-packs (${index.filter((r) => r.traced).length} traced, ${index.filter((r) => r.files.length > 1).length} split, largest file ~${max} tokens)`);
  }
  if (ctx.unresolved.length) console.log(`  not located: ${ctx.unresolved.map((u) => u.what).join(', ')}`);
}

if (require.main === module) main();

module.exports = { render, clusters, trimJson, exchangesFor, RECIPES, TOKEN_CAP };
