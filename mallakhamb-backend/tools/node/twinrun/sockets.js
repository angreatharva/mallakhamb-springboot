'use strict';
/**
 * The Socket.IO side of the twin-run (03 §5, 04 §5): sockets that watch every room and user the season reaches and
 * record each frame the server pushes, tagged with the exchange that caused it.
 *
 * The same code runs while recording and while replaying, driven only by what the server under test answers, so
 * both sides open the same sockets at the same exchange:
 *
 * - `room:<id>`: an admin socket in exactly one room, so a frame's `to` says which rooms an emit reached. Opened when
 *   the first admin token without a competition claim appears, for every standard scoring room (both id forms, from
 *   Server/src/utils/data/scoring-room.util); for `competition_<id>` when a competition is inserted; for any other
 *   scoring room a judge is auto-joined to (custom age groups).
 * - `coach:<userId>`: the coach's first token, kept connected: `emitToUser(coach)` events land here (and the
 *   coach's own competition room, which the token's claim auto-joins).
 * - `judge:<userId>`: a probe per new judge token (user and competition claim): connect, collect the auto-join
 *   frames (`room_joined` with the seat), disconnect.
 * Not observed: players (their sockets only auto-join `competition_<id>`, watched above; nothing emits to a player)
 * and broadcasts beyond these sockets (a broadcast reaches every one of them, so it is recorded anyway).
 *
 * - `actor:<name>`: the sockets of the scripted step (socket-scenario.js), which emit as a client would.
 * - `admin`: the sentinel, an admin socket in no room (it still gets broadcasts).
 *
 * A fence on a socket: it sends `leave_scoring_room` for a room nobody is in and waits for its `room_left`. Frames on
 * one socket arrive in the order the server sent them, so the answer comes after every frame sent to that socket
 * before it. Fence frames are not recorded. A fresh socket is fenced with retries: Node registers its event handlers
 * only after the auto-join.
 *
 * After every exchange that wrote (non-GET, or database changes), the sentinel is fenced, then the event loop is let
 * run until every socket has been read (K36). The server writes an emit's frames to all its sockets before it reads
 * the fence, and on loopback what was written first is readable first. `TWINRUN_SOCKET_FENCE=all` fences every socket
 * instead: exact, and about 0.3 s per write with ~140 sockets.
 *
 * Frames of one exchange: [{ event, data, to: [labels] }], identical (event, data) merged, `to` sorted with repeats
 * kept (an emit to both forms of a scoring room reaches a socket in both twice). Compared as a multiset.
 */
const { io } = require('socket.io-client');
const { SERVER } = require('../lib/server');

const { GENDERS, CATEGORY_AGE_GROUPS, COMPETITION_TYPE_SLUGS } = require(`${SERVER}/src/config/cop-rules`);
const { scoringRoomIds } = require(`${SERVER}/src/utils/data/scoring-room.util`);

const FENCE_ROOM = 'twinrun_fence_';
const JWT = /eyJ[\w-]+\.(eyJ[\w-]+)\.[\w-]+/g;
const CONNECT_TIMEOUT_MS = 10000;
const FENCE_TIMEOUT_MS = 10000;
const FENCE_RETRY_MS = 100;
const DRAIN_MS = 5;
const ACTOR_QUIET_MS = 1500;
const FENCE_ALL = process.env.TWINRUN_SOCKET_FENCE === 'all';

/** Relaxations the comparison always applies to socket frames: which sockets got a frame is a set with repeats. */
const SOCKET_RULES = [
  { compare: 'multiset', whereRe: /^sockets$/, finding: 'frames of one exchange reach different sockets in no fixed order' },
  { compare: 'multiset', whereRe: /^sockets\[\d+\]\.to$/, finding: 'labels hold ids, so their sorted order differs between runs' },
];

/** The standard scoring rooms: every gender, age group and competition type, both id forms. */
function standardScoringRooms() {
  const rooms = [];
  for (const g of GENDERS) for (const a of CATEGORY_AGE_GROUPS) for (const c of COMPETITION_TYPE_SLUGS) rooms.push(...scoringRoomIds(g, a, c));
  return rooms;
}

/** The JWT claims of every token in an exchange's response (headers and body), in order of appearance, once each. */
function tokensIn(response) {
  if (!response) return [];
  const seen = new Set();
  const out = [];
  for (const m of JSON.stringify([response.headers, response.body]).matchAll(JWT)) {
    if (seen.has(m[0])) continue;
    seen.add(m[0]);
    try {
      out.push({ token: m[0], claims: JSON.parse(Buffer.from(m[1], 'base64url').toString('utf8')) });
    } catch {
      // not a token after all
    }
  }
  return out;
}

class Observer {
  constructor(label, url, token) {
    this.label = label;
    this.frames = [];
    this.fenceSeq = 0;
    this.waiting = null;
    this.closing = false;
    this.socket = io(url, { transports: ['websocket'], auth: { token }, reconnection: false, forceNew: true, timeout: CONNECT_TIMEOUT_MS });
    this.socket.onAny((event, data) => {
      if (event === 'room_left' && typeof data?.roomId === 'string' && data.roomId.startsWith(FENCE_ROOM)) {
        if (this.waiting && data.roomId === `${FENCE_ROOM}${this.fenceSeq}`) this.waiting();
        return;
      }
      this.frames.push({ event, data: data === undefined ? null : data });
    });
    this.socket.on('disconnect', (reason) => {
      if (!this.closing) this.frames.push({ event: 'disconnect', data: reason });
      if (this.waiting) this.waiting();
    });
    this.connected = new Promise((resolve) => {
      this.socket.once('connect', () => resolve(true));
      this.socket.once('connect_error', (error) => {
        this.frames.push({ event: 'connect_error', data: error.message });
        resolve(false);
      });
    });
  }

  get live() {
    return this.socket.connected;
  }

  emit(event, data) {
    this.socket.emit(event, data);
  }

  /** Wait until every frame the server sent this socket so far has arrived. `retry`: resend until answered. */
  async fence(retry = false) {
    if (!this.live) return;
    const n = ++this.fenceSeq;
    const answered = new Promise((resolve) => { this.waiting = resolve; });
    const send = () => this.socket.emit('leave_scoring_room', { roomId: `${FENCE_ROOM}${n}` });
    send();
    const timer = retry ? setInterval(send, FENCE_RETRY_MS) : null;
    let timeout;
    try {
      await Promise.race([answered, new Promise((_, reject) => { timeout = setTimeout(() => reject(new Error(`twinrun: socket fence timed out on ${this.label}`)), FENCE_TIMEOUT_MS); })]);
    } finally {
      clearInterval(timer);
      clearTimeout(timeout);
      this.waiting = null;
    }
  }

  /** Wait until a frame beyond the first `count` arrives (an answer), the socket drops, or `ms` pass. */
  async answer(count, ms = ACTOR_QUIET_MS) {
    const until = Date.now() + ms;
    while (this.frames.length === count && this.live && Date.now() < until) await new Promise((resolve) => setTimeout(resolve, 5));
  }

  take() {
    const out = this.frames;
    this.frames = [];
    return out;
  }

  close() {
    this.closing = true;
    this.socket.disconnect();
  }
}

/** Sockets over one server (`url`): call `after(exchange)` once per corpus entry, in order. */
function createObservers(url) {
  const observers = new Map(); // label -> Observer, kept connected
  const coaches = new Set();
  const judges = new Set();
  const pendingRooms = [];
  let adminToken = null;
  let sentinel = null;
  // What the scripted step (socket-scenario.js) may act as: the latest token of each identity, and judges' seats.
  const known = { admin: null, coaches: new Map(), judges: new Map() };
  const actors = new Map(); // label -> Observer, opened by act()

  /** Every frame the server has sent so far is in the observers' buffers. */
  async function fenceAll() {
    if (FENCE_ALL || !sentinel?.live) {
      await Promise.all([...observers.values()].map((o) => o.fence()));
      return;
    }
    await sentinel.fence();
    await new Promise((resolve) => setTimeout(resolve, DRAIN_MS));
    await new Promise((resolve) => setImmediate(resolve));
  }

  /** Open `room:<roomId>` as the admin, join, and wait for its answer. */
  async function openRoom(roomId, fresh) {
    const label = `room:${roomId}`;
    if (observers.has(label)) return;
    if (!adminToken) {
      if (!pendingRooms.includes(roomId)) pendingRooms.push(roomId);
      return;
    }
    const o = new Observer(label, url, adminToken);
    observers.set(label, o);
    fresh.push(o);
    if (!(await o.connected)) return;
    await o.fence(true); // handlers registered
    // Wait for the join's answer: the handler awaits its validator, so a fence sent behind it is answered first.
    const count = o.frames.length;
    const competition = roomId.match(/^competition_(.+)$/);
    if (competition) o.emit('join_competition_room', { competitionId: competition[1] });
    else o.emit('join_scoring_room', { roomId });
    await o.answer(count);
  }

  async function after({ method, response, db }) {
    const fresh = [];
    const probes = [];
    // What the exchange made the server push to the sockets already open.
    const wrote = (method && method !== 'GET') || (db && db.length > 0);
    if (wrote && observers.size) await fenceAll();

    // New identities and rooms this exchange revealed.
    for (const { token, claims } of tokensIn(response)) {
      const { userType, userId, competitionId } = claims;
      const key = `${userId}|${competitionId ?? ''}`;
      if (userType === 'coach' && userId) known.coaches.set(key, { token, userId, competitionId });
      if (userType === 'judge' && known.judges.has(key)) known.judges.get(key).token = token;
      if ((userType === 'admin' || userType === 'superadmin') && !competitionId && !adminToken) {
        adminToken = token;
        known.admin = token;
        sentinel = new Observer('admin', url, token);
        observers.set(sentinel.label, sentinel);
        fresh.push(sentinel);
        await sentinel.connected;
        for (const roomId of [...standardScoringRooms(), ...pendingRooms.splice(0)]) await openRoom(roomId, fresh);
      } else if (userType === 'coach' && userId && !coaches.has(userId)) {
        coaches.add(userId);
        const o = new Observer(`coach:${userId}`, url, token);
        observers.set(o.label, o);
        fresh.push(o);
        await o.connected;
      } else if (userType === 'judge' && userId && !judges.has(`${userId}|${competitionId}`)) {
        judges.add(`${userId}|${competitionId}`);
        const o = new Observer(`judge:${userId}`, url, token);
        probes.push(o);
        if (await o.connected) await o.fence(true);
        const seats = o.frames.filter((f) => f.event === 'room_joined' && f.data?.assignment).map((f) => ({ roomId: f.data.roomId, ...f.data.assignment }));
        known.judges.set(key, { token, userId, competitionId, seats });
        for (const f of o.frames) {
          const a = f.event === 'room_joined' && f.data?.assignment;
          if (a) for (const roomId of scoringRoomIds(a.gender, a.ageGroup, a.competitionType)) await openRoom(roomId, fresh);
        }
      }
    }
    for (const c of db || []) {
      if (c.coll === 'competitions' && c.op === 'insert' && c.key?.$oid) await openRoom(`competition_${c.key.$oid}`, fresh);
    }
    // A new socket's own frames (its join answer, a coach's auto-join): fence it once its handlers are up.
    await Promise.all(fresh.map((o) => o.fence(true)));

    const frames = new Map();
    for (const o of [...observers.values(), ...probes]) {
      for (const f of o.take()) {
        const key = JSON.stringify([f.event, f.data]);
        if (!frames.has(key)) frames.set(key, { event: f.event, data: f.data, to: [] });
        frames.get(key).to.push(o.label);
      }
    }
    for (const o of probes) o.close();
    for (const [label, o] of observers) if (!o.live) observers.delete(label); // reported once, as a disconnect frame
    return [...frames.entries()].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)).map(([, f]) => ({ ...f, to: f.to.sort() }));
  }

  /**
   * One scripted socket action (socket-scenario.js): `{ action: 'connect', as, token }`, `{ action: 'emit', as, event,
   * data }` or `{ action: 'disconnect', as }`. An actor is an observer too, so its own frames are recorded under `as`.
   * After an emit, wait for the actor's answer (a handler may await the database, so a fence on the same socket could
   * overtake it); an emit that gets no answer waits ACTOR_QUIET_MS. Then call after() as for an exchange.
   */
  async function act({ action, as, token, event, data }) {
    if (action === 'connect') {
      const o = new Observer(as, url, token ?? undefined);
      observers.set(as, o);
      actors.set(as, o);
      if (await o.connected) await o.fence(true);
      return;
    }
    const o = actors.get(as);
    if (!o) throw new Error(`twinrun: no socket actor ${as}`);
    if (action === 'disconnect') {
      o.close();
      observers.delete(as);
      actors.delete(as);
      return;
    }
    const count = o.frames.length;
    o.emit(event, data);
    await o.answer(count);
  }

  function close() {
    for (const o of observers.values()) o.close();
    observers.clear();
  }

  return { after, act, close, known, get size() { return observers.size; } };
}

/** Compare the frames of one exchange (`cmp` carries SOCKET_RULES). */
function compareSockets(cmp, recorded = [], replayed = []) {
  if (recorded.length !== replayed.length) {
    cmp.diff('sockets', recorded.map((f) => f.event), replayed.map((f) => f.event), 'a different number of socket frames');
  }
  cmp.multiset('sockets', recorded, replayed, false);
}

module.exports = { createObservers, compareSockets, tokensIn, standardScoringRooms, SOCKET_RULES, FENCE_ROOM };
