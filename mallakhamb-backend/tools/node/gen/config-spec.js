'use strict';
/**
 * Settings decisions for gen/config.js. The settings tree, variable names, kinds and defaults are read from
 * Node's config-manager in the sandbox. Two defaults depend on NODE_ENV (found by loading under development and
 * production); they are written here as Java over NodeEnv `env`, read at config-manager.js
 * getDefaultCorsOrigins() and load() security.rateLimitEnabled (1ccade8). The Java parity test checks both
 * expressions give Node's values in both environments.
 */
const DERIVED_DEFAULTS = {
  // getDefaultCorsOrigins(): [] when this.env === 'production', else the two local dev origins.
  CORS_ORIGINS: '"production".equals(env.nodeEnv()) ? List.of() : List.of("http://localhost:5173", "http://localhost:3000")',
  // !['development', 'test'].includes(this.getString('NODE_ENV', 'development'))
  RATE_LIMIT_ENABLED: '!List.of("development", "test").contains(env.getString("NODE_ENV", "development"))',
};

module.exports = { DERIVED_DEFAULTS };
