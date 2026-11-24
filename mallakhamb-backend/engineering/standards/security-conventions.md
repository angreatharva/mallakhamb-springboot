# Security conventions

Owns: authorization, identity, secrets and log hygiene. Design: `docs/springboot-migration/02-TARGET-ARCHITECTURE.md` §8, ADR-005, ADR-013.

- Who may call a route is declared once, with `@Requires(Capability.X)`, and decided by `AccessMatrix`. Never compare a role or user type in a module.
- Ownership (the team's coach, the seat holder, the admin's competitions) is checked through `Ownership.*`, at the same point in the flow as Node checks it.
- Identity comes only from the verified token (`AuthPrincipal`). Never trust a role, user id or competition id sent in a body, query or socket payload.
- The auth contract is Node's: JWT HS256 with the same claims, per-role httpOnly cookies, the cookie outranks the `Authorization` header, the project's own CSRF (double-submit cookie plus signed header). Spring's CSRF and session management stay off.
- Rate limits are keyed (per IP on guessable endpoints, per principal, per submitted email). No global limiter.
- Passwords with BCrypt (reads the existing `$2a$`/`$2b$` hashes).
- Secrets come from the environment through `AppProperties`. Never commit a secret, a production URL or `Server/.env` content.
- Never log a request or response body, a token, a cookie, a password, an OTP, an email address or a phone number.
- A change to auth, cookies, CSRF or CORS needs a security review of the diff (`security-review` skill) before merge.
