'use strict';
/**
 * Error catalogue decisions (docs/springboot-migration/11-VOCABULARY-DECISIONS.md, C-rows), as data for
 * gen/errors.js. Registry codes (errors/error-codes.js) take their status from the registry's own group
 * comments, which agree with the error classes and the error middleware. Everything below was read at its
 * Node site (2026-11-24, 1ccade8); the generator re-checks that each code still appears in Server/src.
 */

/** Error codes Node sends that are not in the registry, with the status their sites send. */
const INLINE_CODES = {
  ACCOUNT_INACTIVE: { status: 401, at: 'middleware/auth.middleware.js' },
  AUTH_ERROR: { status: 500, at: 'middleware/auth.middleware.js' },
  AUTH_RATE_LIMIT_EXCEEDED: { status: 429, at: 'middleware/security.middleware.js' }, // express-rate-limit default 429; handlers send 429
  AUTH_REQUIRED: { status: 401, at: 'middleware/auth.middleware.js' },
  BAD_HOST: { status: 400, at: 'infrastructure/createApp.js' },
  COMPETITION_ACCESS_DENIED: { status: 403, at: 'middleware/competition-context.middleware.js' },
  COMPETITION_CONTEXT_REQUIRED: { status: 400, at: 'middleware/competition-context.middleware.js' },
  FORBIDDEN: { status: 403, at: 'controllers/admin.controller.js' },
  IDENTITY_MISMATCH: { status: 401, at: 'middleware/auth.middleware.js' },
  NO_REFRESH_TOKEN: { status: 401, at: 'controllers/auth.controller.js' },
  NO_TOKEN: { status: 401, at: 'middleware/auth.middleware.js' },
  OCR_BUSY: { status: 503, at: 'services/walk-in/ocr.client.js' }, // OcrUnavailableError
  OCR_UNAVAILABLE: { status: 503, at: 'services/walk-in/ocr.client.js' }, // OcrUnavailableError default
  OCR_UNREADABLE: { status: 422, at: 'services/walk-in/ocr.client.js' }, // new BaseError(message, 422, ...)
  PLACE_LOOKUP_UNAVAILABLE: { status: 503, at: 'services/competition/place-lookup.service.js' },
  RATE_LIMIT_EXCEEDED: { status: 429, at: 'middleware/security.middleware.js' },
  SUPER_ADMIN_REQUIRED: { status: 403, at: 'middleware/auth.middleware.js' },
  TEAM_NOT_FOUND: { status: 404, at: 'controllers/team.controller.js' },
  TOKEN_INVALIDATED_LOGOUT: { status: 401, at: 'middleware/auth.middleware.js' },
  USER_NOT_FOUND: { status: 401, at: 'middleware/auth.middleware.js' },
  USER_RATE_LIMIT_EXCEEDED: { status: 429, at: 'middleware/security.middleware.js' },
};

/**
 * Values Node sends inside `error.details`, not as `error.code`: the code on the wire is the error class's
 * (BUSINESS_RULE_VIOLATION, CONFLICT, VALIDATION_ERROR, ...). `key` is the details field that carries it.
 */
const DETAIL_VALUES = {
  AGE_GROUP_NOT_ALLOWED: { key: 'reason' },
  CUSTOM_AGE_GROUP_IN_USE: { key: 'reason' },
  ENTERED_FOR_OLD_TEAM: { key: 'reason' },
  GUARDIAN_CONSENT: { key: 'reason' },
  NOT_ON_TEAM: { key: 'reason' },
  NOT_READY: { key: 'reason' },
  NOT_SUBMITTED: { key: 'reason' },
  ON_ANOTHER_TEAM: { key: 'reason' },
  POSSIBLE_DUPLICATE: { key: 'reason' },
  PREVIEW_CHANGED: { key: 'reason' }, // walk-in excel start (K151)
  ROWS_INVALID: { key: 'reason' },
  SQUAD_FULL: { key: 'reason' },
  TEAM_FINAL_AT_LEVEL: { key: 'reason' },
  TEAM_SUBMITTED: { key: 'reason' },
  EDIT_LIMIT_REACHED: { key: 'code' },
};

module.exports = { INLINE_CODES, DETAIL_VALUES };
