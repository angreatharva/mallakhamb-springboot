'use strict';
/**
 * The vocabulary decisions (docs/springboot-migration/11-VOCABULARY-DECISIONS.md)
 * as data for gen/kernel.js. Wire values are never written here: each concept
 * names where Node defines them (a config export or a schema field). What is
 * written here is only what Node doesn't say: the Java name, subset names, and
 * which concept a field belongs to when its value set fits more than one.
 */

/** Java enum -> where Node defines its wire values, in Node's order. */
const CONCEPTS = {
  Gender: { config: 'cop-rules.GENDERS' },
  Apparatus: { config: 'cop-rules.APPARATUS' },
  CompetitionType: { config: 'cop-rules.COMPETITION_TYPE_SLUGS', display: true },
  CompetitionLevel: { config: 'competition-levels.COMPETITION_LEVELS' },
  JudgeSeat: { config: 'judge-seats.JUDGE_SEAT_TYPES', seats: true },
  JudgeRole: { field: 'Score.playerScores[].judgeSlips[].judgeRole' },
  Role: { field: 'RefreshToken.userType' },
  LevelSetBy: { field: 'Player.levelTeams[].setByType' },
  CompetitionStatus: { field: 'Competition.status' },
  ChampionshipType: { field: 'Competition.championshipType' },
  PaymentStatus: { field: 'Transaction.paymentStatus' },
  PaymentGateway: { field: 'Competition.registeredTeams[].paymentGateway' },
  CertificationLevel: { field: 'JudgeAccount.certificationLevel' },
  EmailType: { field: 'Player.emailType' },
  AccountRequestKind: { field: 'AccountRequest.kind' },
  AccountRequestStatus: { field: 'AccountRequest.status' },
  CompetitionRequestStatus: { field: 'CompetitionRequest.status' },
  QualificationStatus: { field: 'Qualification.status' },
  SkipReason: { field: 'Qualification.skipped[].reason' },
  TransactionSource: { field: 'Transaction.source' },
  TransactionType: { field: 'Transaction.type' },
  WalkInStatus: { field: 'WalkInRegistration.status' },
  RowSource: { field: 'WalkInRegistration.rows[].source' },
  MatchChoice: { field: 'WalkInRegistration.rows[].matchChoice' },
  ImportKind: { field: 'WalkInRegistration.imports[].kind' },
  ElementPhase: { field: 'Score.playerScores[].elementSelections[].phase' },
  ElementClass: { field: 'Score.playerScores[].elementSelections[].class' },
  SlipAttribution: { field: 'Score.playerScores[].judgeSlips[].attribution' },
  CertificateEmailStatus: { field: 'CertificateEmail.status' },
  CertificateIssueStatus: { field: 'CertificateIssue.status' },
  CertificateTemplateStatus: { field: 'CertificateTemplate.status' },
  CertificateTemplateKind: { field: 'CertificateTemplate.source.kind' },
  CertificateTemplateDetectedBy: { field: 'CertificateTemplate.detectedBy' },
  CertificateTemplateType: { field: 'CertificateTemplate.fields[].type' },
  CertificateTemplateAlign: { field: 'CertificateTemplate.fields[].align' },
  CertificateTemplateCase: { field: 'CertificateTemplate.fields[].case' },
  CertificateTemplateMode: { field: 'CertificateTemplate.fields[].mode' },
  CertificateTemplateWhenNoMatch: { field: 'CertificateTemplate.fields[].whenNoMatch' },
  EmailSendLogKind: { field: 'EmailSendLog.kind' },
  EmailSendLogAccount: { field: 'EmailSendLog.account' },
  EmailSendLogOutcome: { field: 'EmailSendLog.outcome' },
  PasswordResetRequestKind: { field: 'PasswordResetRequest.kind' },
  PasswordResetRequestDelivery: { field: 'PasswordResetRequest.delivery' },
  PasswordResetRequestSource: { field: 'PasswordResetRequest.source' },
  PasswordResetRequestClosedReason: { field: 'PasswordResetRequest.closedReason' },
};

/** Named subsets: a field that accepts fewer values than its concept (decisions E3, E5). */
const SUBSETS = {
  'Role.ACCOUNT_REQUESTERS': 'AccountRequest.userType',
  'Role.REQUEST_DECIDERS': 'AccountRequest.decidedBy.userType',
  'Role.AUDITED_ACTORS': 'AuditLog.adminType',
  'Role.ADMIN_ROLES': 'Admin.role',
  'EmailType.CONTACT': 'AccountRequest.newEmailType',
  'CompetitionType.FINALS': 'Qualification.competitionType',
  'Role.RESET_ACCOUNTS': 'PasswordResetRequest.accountType',
};

/** Fields whose value set fits several concepts: the decision, stated once. */
const FIELD_CONCEPT = {
  'Transaction.source': 'TransactionSource',
  'AccountRequest.decidedBy.userType': 'Role',
};

/** Fields stored in a concept's display form (08 §4). */
const DISPLAY_FORM_FIELDS = { 'Score.competitionType': 'CompetitionType' };

/** Pattern fields: which AgeGroup parser (or the custom-key rule) validates them (decision E1). */
const PATTERN_FIELDS = {
  'cop-rules.AGE_GROUP_PATTERN': 'AgeGroup.entry',
  'cop-rules.CATEGORY_AGE_GROUP_PATTERN': 'AgeGroup.category',
  'cop-rules.CUSTOM_AGE_GROUP_RE': 'AgeGroup.custom key',
};

/** Pattern fields whose regex is the model's own (no shared config constant): validated by that module. */
const FIELD_PATTERNS = {
  'CertificateTemplate.fields[].color': 'pattern ^#[0-9a-fA-F]{6}$ (CertificateTemplate)',
  'CertificateMeet.publicCode': 'pattern ^[a-z0-9-]{3,24}$ (certificates module)',
};

module.exports = { CONCEPTS, SUBSETS, FIELD_CONCEPT, DISPLAY_FORM_FIELDS, PATTERN_FIELDS, FIELD_PATTERNS };
