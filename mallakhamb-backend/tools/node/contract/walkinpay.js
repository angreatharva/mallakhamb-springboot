#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, taking payment without the gateway (Stage 4, walkin W5b): Node's real server in production
 * (contract/login.js's settings; the twin's discount code TWINRUNFREE is on) answering an Admin or Super Admin at
 * /api/desk/drafts/:draftId/payment/{resubmit,discount/quote,discount}: a reopened team locked again at no charge, and
 * the discount code quoted and redeemed; and the order and verify refused without Razorpay keys: contract/walkinpay.json.
 *
 *   node contract/walkinpay.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinpay.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const Q = (n) => `64a00000000000000000002${n}`;
const W = (n) => `64b10000000000000000000${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0].competitions.push(L.oid(COMP_C));
  const coach = (n, first) => ({ _id: L.oid(C(n)), firstName: first, lastName: 'Coach', email: `c${n}@x.test`, phone: `900000000${n}`, password: L.hash('Coach-Pass-1'), isActive: true, ...base });
  s.coaches.push(coach(2, 'Dee'), coach(3, 'Cyra'), coach(4, 'Noteam'), coach(5, 'Fresh'), coach(6, 'Owes'), coach(7, 'Empty'));
  s.teams = [1, 2, 3, 5, 6, 7].map((n) => ({ _id: L.oid(T(n)), name: ['', 'Tigers', 'Lions', 'Hawks', '', 'Eagles', 'Owls', 'Crows'][n], coach: L.oid(C(n)), isActive: true, ...base }));
  const kid = (n, firstName, lastName, gender, dob, extra = {}) => ({
    _id: L.oid(P(n)), firstName, lastName, gender, dateOfBirth: L.date(Date.parse(`${dob}T00:00:00Z`)), loginId: `${firstName.toLowerCase().replace(/[^a-z]/g, '')}.${n}`, isActive: true, levelTeams: [], ...base, ...extra,
  });
  s.players.push(
    kid(1, 'Asha', 'Rao', 'Female', '2014-02-03', { team: L.oid(T(1)) }),
    kid(2, 'Ravi', 'Kale', 'Male', '2015-05-05', { team: L.oid(T(2)), levelTeams: [{ level: 'district', team: L.oid(T(2)) }] }),
    kid(3, 'Meera', 'Joshi', 'Female', '2013-07-07'),
    kid(4, 'Om', 'Patil', 'Male', '2016-01-01', { team: L.oid(T(3)) }),
    kid(5, 'Sai', 'Dev', 'Male', '2014-09-09', { team: L.oid(T(1)) }),
    kid(6, 'Neha', 'Shah', 'Female', '2014-01-01'),
    kid(7, 'Ria', 'D&#x27;Souza', 'Female', '2012-03-03'),
    kid(8, 'Kai', 'Lee', 'Male', '2014-04-04', { team: L.oid(T(2)) }),
    kid(9, 'Tara', 'Nair', 'Female', '2014-06-07', { team: L.oid(T(1)) }),
  );
  const more = (n, firstName, lastName, gender, dob, extra = {}) => ({ ...kid(0, firstName, lastName, gender, dob, extra), _id: L.oid(Q(n)), loginId: `${firstName.toLowerCase()}.q${n}` });
  s.players.push(
    // this team's at this level only, through levelTeams: links itself
    more(0, 'Zoe', 'Kim', 'Female', '2013-05-05', { team: L.oid(T(5)), levelTeams: [{ level: 'district', team: L.oid(T(1)) }] }),
    // on this team, but another team holds them here: never automatic
    more(1, 'Leo', 'Das', 'Male', '2014-03-03', { team: L.oid(T(1)), levelTeams: [{ level: 'district', team: L.oid(T(2)) }] }),
    // another team's, entered by it in this meet
    more(2, 'Max', 'Roy', 'Male', '2015-02-02', { team: L.oid(T(3)) }),
    // close to Neha Shah by name on the same day
    more(3, 'Nina', 'Shah', 'Female', '2014-01-01'),
    ...[2, 3, 4, 5, 6].map((d, i) => more(4 + i, 'Neha', 'Shah', 'Female', `2014-01-0${d}`)),
  );
  const entry = (id, gender, ageGroup, apparatus) => ({ player: L.oid(id), gender, ageGroup, apparatus });
  const paid = (id, amount) => ({ player: L.oid(id), amount, paidAt: L.date(L.NOW - 5 * DAY) });
  const meet = (id) => s.competitions.find((c) => c._id.$oid === id);
  meet(COMP_B).registeredTeams = [];
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', status: 'upcoming',
      startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), feeDueDate: L.date(L.NOW - DAY),
      playerFee: 300, lateFee: 50, apparatusFees: { 'Hanging Mallakhamb': 25 }, maxTeamSize: 4, isDeleted: false,
      competitionTypes: ['competition_1', 'competition_2'],
      apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb', 'Hanging Mallakhamb'], Female: ['Rope Mallakhamb'] }, competition_2: { Male: ['Rope Mallakhamb'] } },
      ageGroups: [
        { gender: 'Male', ageGroup: 'Under10' }, { gender: 'Male', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'Under14' },
        { gender: 'Male', ageGroup: 'CustomOpen' },
        { gender: 'Female', ageGroup: 'Under12' }, { gender: 'Female', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under16' },
        { gender: 'Female', ageGroup: 'CustomMini' },
      ],
      customAgeGroups: [{ key: 'CustomOpen', label: 'Open', minAge: 15, maxAge: null }, { key: 'CustomMini', label: 'Mini', minAge: 5, maxAge: 7 }],
      registeredTeams: [
        { team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: false, players: [entry(P(1), 'Female', 'Under14', ['Rope Mallakhamb'])] },
        // submitted at the desk, nothing paid yet
        { team: L.oid(T(2)), coach: L.oid(C(2)), isSubmitted: false, paymentStatus: 'pending', players: [entry(P(4), 'Male', 'Under10', ['Pole Mallakhamb']), entry(P(8), 'Male', 'Under14', ['Pole Mallakhamb', 'Hanging Mallakhamb'])] },
        // paid from the dashboard
        { team: L.oid(T(3)), coach: L.oid(C(3)), isSubmitted: true, paymentStatus: 'completed', paymentAmount: 35000, paymentId: 'pay_3', players: [entry(Q(2), 'Male', 'Under12', ['Pole Mallakhamb'])], paidEntries: [paid(Q(2), 350)] },
        // reopened, everyone still on it paid for
        { team: L.oid(T(5)), coach: L.oid(C(5)), isSubmitted: false, paymentStatus: 'completed', paymentAmount: 35000, players: [entry(Q(0), 'Female', 'Under14', ['Rope Mallakhamb'])], paidEntries: [paid(Q(0), 350), paid(Q(1), 350)] },
        // reopened, and one player added since
        { team: L.oid(T(6)), coach: L.oid(C(6)), isSubmitted: false, paymentStatus: 'completed', players: [entry(P(5), 'Male', 'Under14', ['Pole Mallakhamb']), entry(P(9), 'Female', 'Under14', ['Rope Mallakhamb'])], paidEntries: [paid(P(5), 300)] },
        // reopened, and every player taken off
        { team: L.oid(T(7)), coach: L.oid(C(7)), isSubmitted: false, paymentStatus: 'completed', players: [], paidEntries: [paid(P(6), 300)] },
        // a team since deleted
        { team: L.oid(T(4)), coach: L.oid(C(4)), isSubmitted: false, players: [entry(P(3), 'Female', 'Under14', ['Rope Mallakhamb'])] },
      ],
    },
    { _id: L.oid(COMP_C), name: 'Last Week', level: 'state', place: 'Pune', startDate: L.date(L.NOW - 8 * DAY), endDate: L.date(L.NOW - 7 * DAY), playerFee: 300, isDeleted: false, registeredTeams: [{ team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: false, players: [entry(P(1), 'Female', 'Under14', ['Rope Mallakhamb'])] }], ...base },
  );
  const row = (n, firstName, lastName, dateOfBirth, gender, ageGroup, apparatus, extra = {}) => ({
    _id: L.oid(`64b2000000000000000000${String(n).padStart(2, '0')}`), source: 'manual', firstName, lastName, dateOfBirth, dobRaw: '',
    gender, writtenAgeGroup: null, ageGroup, apparatus, confirmDuplicate: false, matchChoice: null, matchPlayer: null, player: null, loginId: null, entered: false, ...extra,
  });
  const draft = (n, coachN, teamN, status, rows, extra = {}) => ({
    _id: L.oid(W(n)), competition: L.oid(COMP), coach: L.oid(C(coachN)), team: L.oid(T(teamN)), createdBy: L.oid('64a0000000000000000000a1'),
    status, guardianConsent: false, rows, scans: [], imports: [], submitLockedAt: null, createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0, ...extra,
  });
  s.walkinregistrations = [
    draft(1, 1, 1, 'draft', []),
    draft(2, 2, 2, 'submitted', []),
    draft(3, 3, 3, 'submitted', []),
    draft(9, 3, 3, 'submitted', []),
    draft(4, 5, 5, 'submitted', []),
    draft(5, 6, 6, 'submitted', []),
    draft(6, 7, 7, 'submitted', []),
    draft(7, 9, 9, 'submitted', []),
    draft(8, 4, 4, 'submitted', []),
    draft('a', 1, 1, 'submitted', [], { competition: L.oid(COMP_C) }),
  ];
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}) });
const ad = step('ada', 'admin');
const su = step('sam', 'superadmin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const pay = (n, what) => `/api/desk/drafts/${W(n)}/payment/${what}`;
const CODE = 'TWINRUNFREE';

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  // ---- every route: the form must be submitted, and the code given
  ad('resubmit: not an id', 'POST', '/api/desk/drafts/nope/payment/resubmit', {}),
  ad('resubmit: no such form', 'POST', pay(0, 'resubmit'), {}),
  ad('resubmit: not submitted yet', 'POST', pay(1, 'resubmit'), {}),
  ad('quote: no code', 'POST', pay(2, 'discount/quote'), {}),
  ad('quote: blank code', 'POST', pay(2, 'discount/quote'), { discountCode: '   ' }),
  ad('quote: code too long', 'POST', pay(2, 'discount/quote'), { discountCode: 'x'.repeat(129) }),
  ad('quote: not submitted yet', 'POST', pay(1, 'discount/quote'), { discountCode: CODE }),
  ad('redeem: not an id', 'POST', '/api/desk/drafts/nope/payment/discount', { discountCode: CODE }),
  // ---- resubmitting a reopened team
  ad('resubmit: never paid', 'POST', pay(2, 'resubmit'), {}),
  ad('resubmit: a player added since', 'POST', pay(5, 'resubmit'), {}),
  ad('resubmit: no players left', 'POST', pay(6, 'resubmit'), {}),
  ad('quote: everyone paid already', 'POST', pay(4, 'discount/quote'), { discountCode: CODE }),
  su('resubmit: everyone paid, locked again', 'POST', pay(4, 'resubmit'), {}),
  ad('resubmit: already submitted', 'POST', pay(9, 'resubmit'), {}),
  // ---- the discount code
  ad('quote: wrong code', 'POST', pay(2, 'discount/quote'), { discountCode: 'NOPE' }),
  ad('quote: right code, padded', 'POST', pay(2, 'discount/quote'), { discountCode: `  ${CODE}  ` }),
  ad('quote: already submitted', 'POST', pay(3, 'discount/quote'), { discountCode: CODE }),
  ad('quote: coach gone', 'POST', pay(7, 'discount/quote'), { discountCode: CODE }),
  ad('quote: the meet has ended', 'POST', pay('a', 'discount/quote'), { discountCode: CODE }),
  ad('redeem: coach gone', 'POST', pay(7, 'discount'), { discountCode: CODE }),
  ad('redeem: team gone', 'POST', pay(8, 'discount'), { discountCode: CODE }),
  ad('redeem: wrong code', 'POST', pay(2, 'discount'), { discountCode: 'twinrunfree' }),
  ad('redeem: right code, submitted', 'POST', pay(2, 'discount'), { discountCode: CODE }),
  ad('redeem: again, the form is paid', 'POST', pay(2, 'discount'), { discountCode: CODE }),
  su('redeem: already submitted', 'POST', pay(3, 'discount'), { discountCode: 'ANYTHING' }),
  // ---- no Razorpay keys in this run: the gateway refuses before any call
  ad('order: no Razorpay keys', 'POST', pay(5, 'order'), {}),
  ad('verify: no Razorpay keys', 'POST', pay(5, 'verify'), { razorpay_order_id: 'order_x', razorpay_payment_id: 'pay_x', razorpay_signature: 'sig' }),
];

recordSteps({
  label: 'walkinpay',
  script: 'walkinpay.js',
  out: OUT,
  mongoPort: 27184,
  nodePort: 5156,
  db: 'twin_test_walkinpay_e2e',
  collections: ['competitions', 'walkinregistrations', 'auditlogs', 'transactions'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
