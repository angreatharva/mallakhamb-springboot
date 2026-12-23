'use strict';
/**
 * The seed the participation-certificate oracles (certmeets, certpublic, certlimits, certdryrun, certoff) share: the
 * login accounts plus a few meets with teams, players, entries, published score sheets, verified templates and issued
 * certificates, written as an older Node left them. Nothing here runs a server.
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');

const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';
const HANGING = 'Hanging Mallakhamb';
const BLANK = fs.readFileSync(path.join(__dirname, '..', '..', '..', 'contract', 'certs', 'blank-a4.pdf'));
const BLANK_SHA = crypto.createHash('sha256').update(BLANK).digest('hex');

const hex = (prefix, n, width = 24) => `${prefix}${String(n).padStart(width - prefix.length, '0')}`;
const id = {
  coach1: '64a0000000000000000000c1', // login.js's Cy Coach
  coach2: '64a0000000000000000000c2',
  coach3: '64a0000000000000000000c3', // an old coach with only `name`
  tpl: (n) => hex('64d0', n),
  meet: (n) => hex('64c0', 0xd0 + n), // the competitions: 64c0...d1 ... (COMP, login.js's own, is ...09)
  settings: (n) => hex('64e0', n),
  team: (n) => hex('64f0', n),
  player: (n) => hex('64a1', n),
  score: (n) => hex('6450', n),
  issue: (n) => hex('6460', n),
  email: (n) => hex('6470', n),
};
const COMP = L.COMP; // the admin's own meet
const MISSING = '64c0000000000000000000ff';

const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
const rect = (x, y, w, h) => ({ x, y, w, h });
const textField = (key, bind, label, r, extra = {}) => ({ key, type: 'text', bind, label, rect: r, font: 'poppins-600', size: 28, minSize: 12, align: 'center', case: 'title', color: '#2E2A7A', mode: 'strike', multi: false, whenNoMatch: 'strike-all', thickness: 2, ...extra });
const choiceField = (key, bind, label, options, extra = {}) => ({ key, type: 'choice', bind, label, font: 'poppins-600', size: 28, minSize: 12, align: 'left', case: 'title', color: '#2E2A7A', mode: 'strike', multi: false, whenNoMatch: 'strike-all', thickness: 2, options, ...extra });
const GENDER = () => choiceField('gender', 'entry.gender', 'Gender', [{ label: "Men's", value: 'Male', rect: rect(100, 600, 50, 20) }, { label: "Women's", value: 'Female', rect: rect(160, 600, 70, 20) }]);
const APPARATUS = (options) => choiceField('apparatus', 'entry.apparatus', 'Apparatus', options, { multi: true });
const ALL_APPARATUS = [{ label: 'Pole', value: POLE, rect: rect(100, 560, 40, 20) }, { label: 'Rope', value: ROPE, rect: rect(150, 560, 40, 20) }, { label: 'Hanging', value: HANGING, rect: rect(200, 560, 60, 20) }];

/** A verified or draft template on the blank A4 page. */
function template(n, name, status, fields = [], extra = {}) {
  const verified = status === 'verified' || status === 'archived';
  return {
    _id: L.oid(id.tpl(n)), name, version: 1, parent: null, status,
    source: { kind: 'pdf', fileName: 'blank.pdf', contentType: 'application/pdf', sha256: BLANK_SHA, size: BLANK.length },
    pdf: { $binary: { base64: BLANK.toString('base64'), subType: '00' } },
    page: { width: 595.28, height: 841.89 }, detectedBy: 'manual', fields, createdBy: null,
    verifiedBy: verified ? L.oid('64a0000000000000000000a2') : null, verifiedAt: verified ? L.date(L.NOW - 5 * DAY) : null,
    ...at((10 - n) * DAY), ...extra,
  };
}

function templates() {
  return [
    template(1, 'Draft sample', 'draft'),
    template(2, 'Participation', 'verified', [
      textField('name', 'player.fullName', 'Player name', rect(100, 700, 400, 40)),
      textField('team', 'team.name', 'Team', rect(100, 650, 400, 30), { size: 18, case: 'as-is' }),
      textField('number', 'certificate.number', 'Number', rect(100, 120, 200, 20), { size: 12, align: 'left' }),
      GENDER(), APPARATUS(ALL_APPARATUS),
    ], { detectedBy: 'text-layer' }),
    template(3, 'Old template', 'archived'),
    template(4, 'Plain', 'verified', [textField('name', 'player.fullName', 'Player name', rect(50, 400, 495, 50), { font: 'poppins-700', size: 36, color: '#112233' })]),
    // no Men's / Women's field, an apparatus field that lacks Hanging, apparatus left as printed when nothing matches
    template(5, 'No gender', 'verified', [textField('name', 'player.fullName', 'Player name', rect(100, 700, 400, 40)), { ...APPARATUS(ALL_APPARATUS.slice(0, 2)), whenNoMatch: 'leave' }]),
    template(6, 'No apparatus', 'verified', [textField('name', 'player.fullName', 'Player name', rect(100, 700, 400, 40)), GENDER()]),
  ];
}

function accounts() {
  const s = L.accounts();
  const coach = (cid, extra) => ({ _id: L.oid(cid), email: `${extra.firstName || 'old'}@x.test`.toLowerCase(), phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0, ...extra });
  s.coaches.push(
    coach(id.coach2, { firstName: 'Dee', lastName: 'Dancer', email: 'coach2@x.test' }),
    coach(id.coach3, { name: 'Old Coach', email: 'oldcoach@x.test' }),
  );
  return s;
}

const meetDoc = (meetId, name, extra = {}) => ({
  _id: L.oid(meetId), name, level: 'district', place: 'Pune', year: 2026, status: 'completed', description: 'x',
  startDate: L.date(L.NOW - 12 * DAY), endDate: L.date(L.NOW - 10 * DAY), competitionTypes: ['competition_1', 'competition_2'],
  admins: [], ageGroups: [], customAgeGroups: [], apparatusConfig: { competition_1: [POLE, ROPE, HANGING] }, isDeleted: false,
  registeredTeams: [], ...at(20 * DAY), ...extra,
});

const player = (n, firstName, lastName) => ({
  _id: L.oid(id.player(n)), firstName, ...(lastName === undefined ? {} : { lastName }), email: `p${n}@x.io`, emailType: 'self', gender: 'Male',
  dateOfBirth: L.date(Date.parse('2012-05-06')), password: 'hash', registrationNumber: `R${n}`, stateUnit: 'Pune', isActive: true, levelTeams: [], ...at(DAY),
});
const entry = (n, gender, ageGroup, apparatus) => ({ player: L.oid(id.player(n)), gender, ageGroup, ...(apparatus === undefined ? {} : { apparatus }) });
const row = (n, apparatus, finalScore, extra = {}) => ({ playerId: L.oid(id.player(n)), playerName: `P${n}`, apparatus, finalScore, averageMarks: finalScore, isFinalized: true, ...extra });
let sheetNo = 0;
const sheet = (comp, gender, ageGroup, type, playerScores, extra = {}) => ({
  _id: L.oid(id.score(++sheetNo)), competition: L.oid(comp), gender, ageGroup, competitionType: type, teamId: L.oid(id.team(1)),
  playerScores, isLocked: true, lockedApparatus: [], ...at(DAY - sheetNo * 1000), ...extra,
});
const team = (n, name, coach) => ({ _id: L.oid(id.team(n)), name, description: `${name} club`, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY) });
const meetRow = (n, meetId, code, template, extra = {}) => ({
  _id: L.oid(id.settings(n)), competition: L.oid(meetId), enabled: true, template: template === null ? null : L.oid(id.tpl(template)), publicCode: code, paused: false, nextNumber: 1,
  enabledAt: L.date(L.NOW - 2 * DAY), updatedBy: null, reconciledAt: null, ...at(2 * DAY), ...extra,
});
const issueDoc = (n, meetId, playerN, teamN, coachId, number, snap, extra = {}) => ({
  _id: L.oid(id.issue(n)), competition: L.oid(meetId), player: L.oid(id.player(playerN)), team: L.oid(id.team(teamN)), coach: L.oid(coachId), template: L.oid(id.tpl(2)),
  number, status: 'issued',
  snapshot: { fullName: snap.fullName, firstName: snap.firstName || '', lastName: snap.lastName || '', teamName: snap.teamName || '', coachName: snap.coachName || '', gender: snap.gender || 'Male', ageGroup: snap.ageGroup || 'Under14', ageGroupLabel: snap.ageGroupLabel || 'Under 14', apparatus: snap.apparatus || [POLE] },
  issuedAt: L.date(L.NOW - DAY), downloads: 0, lastDownloadedAt: null, revokedAt: null, revokedBy: null, revokedReason: null, correctedAt: null, dryRun: false, ...at(DAY), ...extra,
});

/**
 * A small meet whose scores are public: two teams, three players (Male Under14, one Female Under12), a locked sheet, its
 * template and its settings row (on, unless told). Pushes into the seed object `s`.
 */
function scoredMeet(s, meetId, { code = 'lbrd26', enabled = true, paused = false, rowNo = 1, name = 'Late Bhausaheb Ranade Divisional Mallakhamb Championship', place = 'Pune', first = 1 } = {}) {
  s.teams = s.teams || [];
  if (!s.teams.some((t) => t._id.$oid === id.team(1))) s.teams.push(team(1, 'Tigers', id.coach1), team(2, 'DSOM-A', id.coach2));
  const p = (n) => first + n;
  s.players = [...(s.players || []), player(p(0), 'ARYA', 'patil'), player(p(1), "o'neil", 'SMITH-jones'), player(p(2), 'Kiran', 'Kale')];
  s.competitions = [...(s.competitions || []), meetDoc(meetId, name, {
    place, apparatusByGender: { competition_1: { Male: [POLE, ROPE], Female: [POLE] } },
    registeredTeams: [
      { team: L.oid(id.team(1)), coach: L.oid(id.coach1), isSubmitted: true, players: [entry(p(0), 'Male', 'Under14', { competition_1: [POLE] }), entry(p(1), 'Female', 'Under12', [POLE, ROPE])] },
      { team: L.oid(id.team(2)), coach: L.oid(id.coach2), isSubmitted: true, players: [entry(p(2), 'Male', 'Under14', ROPE)] },
    ],
  })];
  s.scores = [...(s.scores || []),
    { ...sheet(meetId, 'Male', 'Under14', 'Competition I', [row(p(0), POLE, 9.1), row(p(2), ROPE, 8)]) },
    { ...sheet(meetId, 'Female', 'Under12', 'Competition I', [row(p(1), POLE, 8.2)], { teamId: L.oid(id.team(2)) }) }];
  s.certificatemeets = [...(s.certificatemeets || []), meetRow(rowNo, meetId, code, 2, { enabled, paused })];
  return s;
}

module.exports = {
  scoredMeet,
  DAY, POLE, ROPE, HANGING, BLANK, id, COMP, MISSING, at, rect, textField, choiceField, GENDER, APPARATUS, ALL_APPARATUS,
  template, templates, accounts, meetDoc, player, entry, row, sheet, team, meetRow, issueDoc, L,
};
