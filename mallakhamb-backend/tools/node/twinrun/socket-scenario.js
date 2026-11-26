'use strict';
/**
 * The scripted socket step of the twin-run: what a client sends over Socket.IO, which the HTTP season never does
 * (03 §5 client → server, 04 §5 contract cases). Built once while recording, from the identities the season revealed
 * (sockets.js `known`), and stored in the corpus as `kind: 'socket'` entries; the replay sends the same actions with
 * the recorded tokens and ids translated to its own.
 *
 * Cases: a seated judge joins its room and a room it has no seat in; relays a slip (and the forged, the cross-room
 * and the incomplete one); a non-Time-Keeper and a Time Keeper record a time (and a fractional one); `scores_saved`
 * as a judge and as an admin; a coach joins its own competition room and another, leaves, and tries the judge events;
 * a handshake with no token and with a bad one.
 */

const { SERVER } = require('../lib/server');
const { standardScoringRooms } = require('./sockets');

const { scoringRoomIds } = require(`${SERVER}/src/utils/data/scoring-room.util`);

const TIME_KEEPER = 'Time Keeper';

const byKey = (map) => [...map.values()];

/** The actions, or null with the reason when the season did not reveal what they need. */
function buildScenario(known, { playerId, teamId }) {
  const judges = byKey(known.judges).filter((j) => j.competitionId && j.seats.length);
  // A room with a Time Keeper and another judge seated in it, in the same competition.
  let tk;
  let judge;
  for (const t of judges) {
    const seat = t.seats.find((s) => s.judgeType === TIME_KEEPER);
    if (!seat) continue;
    const other = judges.find((j) => j !== t && j.competitionId === t.competitionId
      && j.seats.some((s) => s.roomId === seat.roomId && s.judgeType !== TIME_KEEPER));
    if (other) {
      tk = { ...t, seat };
      judge = { ...other, seat: other.seats.find((s) => s.roomId === seat.roomId && s.judgeType !== TIME_KEEPER) };
      break;
    }
  }
  if (!tk) return { actions: null, reason: 'no room with a Time Keeper and another judge seated' };
  // A real category room the judge has no seat in (the seeded judges sit in every seated room, so take a standard one).
  const seated = new Set(judge.seats.flatMap((m) => scoringRoomIds(m.gender, m.ageGroup, m.competitionType)));
  const elsewhere = standardScoringRooms().find((r) => !seated.has(r));
  // Coach tokens carry no competition claim in the season (Node keeps the coach's meet out of the JWT), so the
  // coach's joins are refused unless one ever does; prefer one that has a claim.
  const coaches = byKey(known.coaches);
  const coach = coaches.find((c) => c.competitionId) ?? coaches[0];
  const otherCompetition = judges.find((j) => j.competitionId !== judge.competitionId)?.competitionId;
  const missing = [!known.admin && 'admin', !coach && 'coach', !elsewhere && 'second room', !otherCompetition && 'second competition'].filter(Boolean);
  if (missing.length) return { actions: null, reason: `the season revealed no ${missing.join(', ')}` };
  const coachCompetition = coach.competitionId ?? judge.competitionId;

  const room = judge.seat.roomId;
  const slip = { roomId: room, playerId, teamId, judgeType: judge.seat.judgeType, score: 8.5, breakdown: { execution: 8.5 }, apparatus: judge.seat.apparatus };
  const time = { roomId: room, playerId, teamId, apparatus: tk.seat.apparatus, seconds: 62 };
  const emit = (as, event, data) => ({ action: 'emit', as, event, data });
  const actions = [
    { action: 'connect', as: 'actor:judge', token: judge.token },
    { action: 'connect', as: 'actor:tk', token: tk.token },
    emit('actor:judge', 'join_scoring_room', { roomId: room }),
    emit('actor:judge', 'join_scoring_room', { roomId: elsewhere }),
    emit('actor:judge', 'join_scoring_room', {}),
    emit('actor:judge', 'score_update', slip),
    emit('actor:judge', 'score_update', { ...slip, roomId: elsewhere }),
    emit('actor:judge', 'score_update', { ...slip, judgeType: 'Senior Judge', overrideBySenior: true }),
    emit('actor:judge', 'score_update', { roomId: room, playerId }),
    emit('actor:judge', 'time_record', time),
    emit('actor:tk', 'time_record', time),
    emit('actor:tk', 'time_record', { ...time, seconds: 61.5 }),
    emit('actor:tk', 'time_record', { ...time, roomId: elsewhere }),
    emit('actor:judge', 'scores_saved', { roomId: room, playerId, teamId, scores: { finalScore: 8.5 } }),
    emit('actor:judge', 'leave_scoring_room', { roomId: room }),
    { action: 'connect', as: 'actor:admin', token: known.admin },
    emit('actor:admin', 'join_scoring_room', { roomId: room }),
    emit('actor:admin', 'scores_saved', { roomId: room, playerId, teamId, scores: { finalScore: 8.5 } }),
    emit('actor:admin', 'join_competition_room', { competitionId: otherCompetition }),
    { action: 'connect', as: 'actor:coach', token: coach.token },
    emit('actor:coach', 'join_competition_room', { competitionId: coachCompetition }),
    emit('actor:coach', 'join_competition_room', { competitionId: otherCompetition }),
    emit('actor:coach', 'leave_competition_room', { competitionId: coachCompetition }),
    emit('actor:coach', 'join_scoring_room', { roomId: room }),
    emit('actor:coach', 'score_update', slip),
    emit('actor:coach', 'time_record', time),
    { action: 'connect', as: 'actor:anonymous', token: null },
    { action: 'connect', as: 'actor:forged', token: 'eyJhbGciOiJIUzI1NiJ9.eyJ1c2VySWQiOiJ4In0.c2lnbmF0dXJl' },
    ...['actor:judge', 'actor:tk', 'actor:admin', 'actor:coach', 'actor:anonymous', 'actor:forged'].map((as) => ({ action: 'disconnect', as })),
  ];
  return { actions, reason: null };
}

/** A player and a team id the season inserted (the relay events carry them; they are not looked up). */
function sampleIds(entries) {
  const first = (coll) => {
    for (const e of entries) for (const c of e.db) if (c.coll === coll && c.op === 'insert' && c.key?.$oid) return c.key.$oid;
    return null;
  };
  return { playerId: first('players'), teamId: first('teams') };
}

module.exports = { buildScenario, sampleIds, TIME_KEEPER };
