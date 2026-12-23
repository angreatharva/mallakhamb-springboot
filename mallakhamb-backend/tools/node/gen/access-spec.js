'use strict';
/**
 * Access decisions for gen/access.js (08 §8, ADR-013). The route stack and each route's guard chain are read
 * from the running Node app in the sandbox; this file states what the guards mean (read at
 * Server/src/middleware/auth.middleware.js, competition-context.middleware.js, competition-lock.middleware.js,
 * 1ccade8) and names the capabilities. The generator fails on a guard label or a chain not listed here.
 */

/**
 * Role guards. `roles`: admitted when req.userType OR req.user.role is one of them (requireRole). `orSeats`:
 * also admitted when the user is a judge holding one of these seats. `code`/`message`: what a refusal sends
 * (status from ErrorCode). `sendsRequiredRoles`: requireRole's refusal also sends error.requiredRoles, in `roles` order (on error itself, not in
 * details). Unauthenticated: AUTH_REQUIRED, 'Authentication required'.
 */
const ROLE_GUARDS = {
  requirePlayer: { roles: ['player'], sendsRequiredRoles: true, code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Insufficient permissions.' },
  requireCoach: { roles: ['coach'], sendsRequiredRoles: true, code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Insufficient permissions.' },
  requireJudge: { roles: ['judge'], sendsRequiredRoles: true, code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Insufficient permissions.' },
  requireAdmin: { roles: ['admin', 'superadmin'], sendsRequiredRoles: true, code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Insufficient permissions.' },
  'requireRole(judge,admin,superadmin)': { roles: ['judge', 'admin', 'superadmin'], sendsRequiredRoles: true, code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Insufficient permissions.' },
  requireSuperAdmin: { roles: ['superadmin'], code: 'SUPER_ADMIN_REQUIRED', message: 'Access denied. Super Admin privileges required.' },
  requireAdminOrScorer: { roles: ['admin', 'superadmin'], orSeats: ['Scorer'], code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Requires Admin or Scorer permissions.' },
  requireSequenceManager: { roles: ['admin', 'superadmin'], orSeats: ['Senior Judge', 'Scorer'], code: 'INSUFFICIENT_PERMISSIONS', message: 'Access denied. Only the Senior Judge or Scorer can set the running order.' },
};

/** Guards that are not about who: the competition the request acts on, and the lock after a meet ends. */
const SCOPE_GUARDS = new Set(['validateCompetitionContext', 'requireCompetitionAccess']);
const LOCK_GUARD = /^requireUnlockedCompetition(?:\(param="([A-Za-z]+)"\))?$/;

/** Capability = the chain of authentication + role guards. Named by the lead. */
const CAPABILITIES = {
  '': 'PUBLIC',
  authenticate: 'AUTHENTICATED',
  'authenticate > requirePlayer': 'PLAYER',
  'authenticate > requireCoach': 'COACH',
  'authenticate > requireJudge': 'JUDGE',
  'authenticate > requireAdmin': 'ADMIN',
  'authenticate > requireSuperAdmin': 'SUPERADMIN',
  'authenticate > requireAdminOrScorer': 'ADMIN_OR_SCORER',
  'authenticate > requireJudge > requireSequenceManager': 'SEQUENCE_MANAGER_JUDGE',
  'authenticate > requireRole(judge,admin,superadmin)': 'JUDGE_OR_ADMIN',
};

/**
 * Routes Node serves that its Server/docs/openapi.json does not list (Node's own `docs:openapi:check` reports them):
 * the operationId each would get. Remove an entry once the old repo documents the route (K151).
 */
const UNDOCUMENTED_OPERATIONS = {
  'POST /api/desk/excel/preview': 'deskExcelPreview',
  'POST /api/desk/excel/report': 'deskExcelReport',
  'POST /api/desk/excel/start': 'deskExcelStart',
};

module.exports = { ROLE_GUARDS, SCOPE_GUARDS, LOCK_GUARD, CAPABILITIES, UNDOCUMENTED_OPERATIONS };
