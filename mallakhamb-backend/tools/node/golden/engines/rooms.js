'use strict';
/**
 * Golden vectors for Socket.IO room ids (utils/data/scoring-room.util; competition rooms are
 * `competition_<id>` in socket.manager and the services). Pins Node's quirks: the raw room uses whatever
 * competition-type form it is given (even undefined), and alternateRoomId replaces the first occurrence of a type
 * slug or display name anywhere in the id, display names longest first.
 */
const { fc } = require('./arb');
const { requireServer } = require('../../lib/server');

const rooms = requireServer('src/utils/data/scoring-room.util');

const gender = fc.oneof({ weight: 6, arbitrary: fc.constantFrom('Male', 'Female') }, { weight: 1, arbitrary: fc.constantFrom('', null, undefined, 'male') });
const ageGroup = fc.oneof(
  { weight: 6, arbitrary: fc.constantFrom('Under10', 'Under14', 'Above18', 'AllAges', 'CustomOpen', 'CustomMasters35') },
  { weight: 1, arbitrary: fc.constantFrom('', null, undefined, 'Customcompetition', 'CustomCompetitionI') },
);
const type = fc.oneof(
  { weight: 6, arbitrary: fc.constantFrom('competition_1', 'competition_2', 'competition_3', 'Competition I', 'Competition II', 'Competition III') },
  { weight: 1, arbitrary: fc.constantFrom('', null, undefined, 'Competition IV', 'competition_4') },
);

const roomId = fc.oneof(
  { weight: 5, arbitrary: fc.tuple(gender, ageGroup, type).map(([g, a, t]) => `scoring_${g}_${a}_${t}`) },
  { weight: 1, arbitrary: fc.constantFrom('competition_665f1c2e9b1e8a0012345678', 'scoring_', 'scoring_Male_Under14', 'x', '', 'scoring_Male_CustomCompetitionI_competition_1', 'scoring_Male_Customcompetition_1x_Competition III') },
  { weight: 1, arbitrary: fc.constantFrom(null, undefined, 42) },
);

const operations = {
  scoringRoomIds: { run: (g, a, t) => rooms.scoringRoomIds(g, a, t), args: fc.tuple(gender, ageGroup, type) },
  alternateRoomId: { run: (r) => rooms.alternateRoomId(r), args: fc.tuple(roomId) },
  normalizeCompetitionType: { run: (t) => rooms.normalizeCompetitionType(t), args: fc.tuple(type) },
};

function curated() {
  return {
    scoringRoomIds: [['Male', 'Under14', 'competition_1'], ['Male', 'Under14', 'Competition I'], ['Male', 'Under14', undefined], ['', 'Under14', 'competition_1']],
    alternateRoomId: [['scoring_Male_Under14_competition_1'], ['scoring_Male_Under14_Competition III'], ['scoring_Male_Under14_Competition I']],
  };
}

const counts = { scoringRoomIds: { committed: 1000, full: 20000 }, normalizeCompetitionType: { committed: 200, full: 2000 } };

module.exports = { name: 'rooms', operations, curated, counts };
