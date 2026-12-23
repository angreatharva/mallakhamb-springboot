'use strict';
/**
 * The seed the Email coaches desk oracles (certemail, certemaillimit, certemaildry, certemaildry0, certemailtick)
 * share: the login accounts, one meet with eleven teams and their coaches (each coach in a different state of the desk),
 * issued certificates and the desk's own rows as an older Node left them. Nothing here runs a server.
 */
const S = require('./certs-seed');

const { L, id, DAY, POLE, ROPE } = S;
const COMP = S.COMP;
const cid = (n) => `64a00000000000000000${(0xc000 + n).toString(16)}`; // 64a0...c004 ... c00b
const COACHES = {
  c1: id.coach1, c2: id.coach2, c3: id.coach3, c4: cid(4), c5: cid(5), c6: cid(6), c7: cid(7), c8: cid(8), c9: cid(9), c10: cid(10), c11: cid(11),
};

const coachDoc = (key, extra) => ({ _id: L.oid(COACHES[key]), phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...S.at(DAY), ...extra });

/** A desk row as it was left: `status` and the rest as the model's defaults make them. */
function mail(n, key, teamN, teamName, coachName, email, extra = {}) {
  return {
    _id: L.oid(id.email(n)), competition: L.oid(COMP), batch: 'a1b2c3d4e5f6', coach: L.oid(COACHES[key]), team: L.oid(id.team(teamN)), teamName, coachName, email,
    status: 'sent', autoContinue: false, carriedOver: false, certificatesIncluded: 0, attempts: 1, lastError: null, leaseUntil: null, messageId: null,
    queuedAt: L.date(L.NOW - 2 * DAY), sentAt: null, createdBy: null, createdByName: null, dryRun: false, ...S.at(2 * DAY), ...extra,
  };
}

/** Eleven coaches, a meet, certificates, the desk's old rows, the Gmail settings (limit 104, reserve 100: three left). */
function seed({ emailSettings = true, dryRun = false } = {}) {
  const s = S.accounts();
  s.certificatetemplates = S.templates();
  const teams = [[1, 'Tigers', 'c1'], [2, 'DSOM-A', 'c2'], [3, 'Old Guard', 'c3'], [4, 'Hawks', 'c4'], [5, 'Owls', 'c5'], [6, 'Finches', 'c6'], [7, 'Gulls', 'c7'], [8, 'Herons', 'c8'], [9, 'Ibis', 'c9'], [10, 'Jays', 'c10'], [11, 'eagles', 'c11']];
  s.teams = teams.map(([n, name, k]) => S.team(n, name, COACHES[k]));
  s.coaches.push(
    coachDoc('c2', { firstName: 'Dee', lastName: 'Dancer', email: 'coach2@x.test' }),
    coachDoc('c3', { name: 'Old Coach', email: 'oldcoach@x.test' }),
    coachDoc('c4', { firstName: 'Noor', lastName: 'Mail' }),
    coachDoc('c5', { firstName: 'Eve', lastName: 'Badaddress', email: 'bad address@x.io' }),
    coachDoc('c6', { firstName: 'Fay', lastName: 'Finch', email: 'fay@x.io' }),
    coachDoc('c7', { firstName: 'Gus', lastName: 'Gull', email: 'gus@x.io' }),
    coachDoc('c8', { firstName: 'Hal', lastName: 'Heron', email: 'hal@x.io' }),
    coachDoc('c9', { firstName: 'Ivy', lastName: 'Ibis', email: 'ivy@x.io' }),
    coachDoc('c10', { firstName: 'Jon', lastName: 'Jay', email: 'jon@x.io' }),
    coachDoc('c11', { firstName: 'Kay', lastName: 'Eagle', email: 'KAY@X.io' }),
  );
  s.coaches = s.coaches.filter((c, i, all) => all.findIndex((o) => o._id.$oid === c._id.$oid) === i);
  s.competitions = [...s.competitions, S.meetDoc(COMP, 'Late Bhausaheb Ranade Divisional Mallakhamb Championship', { apparatusByGender: { competition_1: { Male: [POLE, ROPE] } } }), S.meetDoc(id.meet(3), 'Disabled Meet')];
  const snap = (name, teamName, coachName) => ({ fullName: name, teamName, coachName, gender: 'Male', apparatus: [POLE] });
  const per = { c1: 2, c2: 1, c3: 1, c4: 1, c5: 1, c6: 1, c7: 2, c8: 1, c9: 1, c10: 1, c11: 1 };
  const names = { c1: 'Cy Coach', c2: 'Dee Dancer', c3: 'Old Coach', c4: 'Noor Mail', c5: 'Eve Badaddress', c6: 'Fay Finch', c7: 'Gus Gull', c8: 'Hal Heron', c9: 'Ivy Ibis', c10: 'Jon Jay', c11: 'Kay Eagle' };
  s.certificateissues = [];
  let n = 0;
  for (const [tn, teamName, k] of teams) {
    for (let j = 0; j < per[k]; j += 1) {
      n += 1;
      s.certificateissues.push(S.issueDoc(n, COMP, 100 + n, tn, COACHES[k], `LBRD26-${String(n).padStart(4, '0')}`, snap(`Player ${n}`, teamName, names[k]), { dryRun }));
    }
  }
  // a revoked one and a dry-run one (hidden in live mode) that no desk row may count
  s.certificateissues.push(
    S.issueDoc(50, COMP, 150, 2, COACHES.c2, 'LBRD26-0050', snap('Rina Revoked', 'DSOM-A', 'Dee Dancer'), { status: 'revoked', revokedAt: L.date(L.NOW - DAY), revokedReason: 'Wrong person', dryRun }),
    S.issueDoc(51, COMP, 151, 8, COACHES.c8, 'LBRD26-0051', snap('Dara Dry', 'Herons', 'Hal Heron'), { dryRun: true }),
  );
  s.certificatemeets = [S.meetRow(1, COMP, 'lbrd26', 2, { nextNumber: 60 }), S.meetRow(3, id.meet(3), 'm3-off', null, { enabled: false, enabledAt: null })];
  s.certificateemails = [
    mail(1, 'c6', 6, 'Finches', 'Fay Finch', 'fay@x.io', { status: 'uncertain', lastError: 'The server stopped while this email was being sent. It may or may not have arrived.', certificatesIncluded: 0 }),
    mail(2, 'c7', 7, 'Gulls', 'Gus Gull', 'gus@x.io', { status: 'sent', certificatesIncluded: 1, sentAt: L.date(L.NOW - DAY), messageId: 'seed-1' }),
    mail(3, 'c8', 8, 'Herons', 'Hal Heron', 'hal@x.io', { status: 'sent', certificatesIncluded: 1, sentAt: L.date(L.NOW - DAY), messageId: 'seed-2' }),
    mail(4, 'c8', 8, 'Herons', 'Hal Heron', 'hal@x.io', { status: 'sent', certificatesIncluded: 5, sentAt: L.date(L.NOW - 6 * 36e5), messageId: 'seed-3', dryRun: true }),
    mail(5, 'c9', 9, 'Ibis', 'Ivy Ibis', 'ivy@x.io', { status: 'failed', lastError: 'Seeded failure' }),
    mail(6, 'c10', 10, 'Jays', 'Jon Jay', 'jon@x.io', { status: 'failed', lastError: 'Gmail said no' }),
  ];
  if (emailSettings) s.emailsettings = [{ _id: 'main', dailyLimit: 104, reserve: 100, quotaExhaustedUntil: null, reservingUntil: null, reservingBy: null, updatedAt: null, updatedBy: null }];
  s.emailsendlogs = [
    { _id: L.oid('64c000000000000000000001'), at: L.date(L.NOW - 36e5), kind: 'password_reset', account: 'main', competition: null, outcome: 'sent' },
    { _id: L.oid('64c000000000000000000002'), at: L.date(L.NOW - 30 * 36e5), kind: 'password_reset', account: 'main', competition: null, outcome: 'sent' },
  ];
  return s;
}

const sa = (name, method, p, extra = {}) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...extra });
const ad = (name, method, p, extra = {}) => ({ name, actor: 'ada', method, path: p, userType: 'admin', ...extra });
const login = [
  { name: 'super admin: signs in', actor: 'sam', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'ada', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
];

module.exports = { seed, sa, ad, login, COMP, COACHES, id, L, S, SA: '/api/superadmin/certificates', AD: '/api/admin/certificates' };
