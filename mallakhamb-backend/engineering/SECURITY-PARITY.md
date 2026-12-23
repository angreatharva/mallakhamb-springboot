# Security parity: Server/tests/security against Java

One row per Node test declaration (171 in 17 files; `.each` and loops count once).
`oracle:"step"` is a step or vector in `contract/<oracle>.json`, replayed against Java by that oracle's test.
New steps are in `tools/node/contract/security.js` (`contract/security.json`, `contract/security-lockout.json`),
replayed by `SecurityContractHttpTest` and `SecurityLockoutContractHttpTest`.

The filter order is pinned by `FilterChainOrderTest`. There is no Spring Security filter chain
(only `spring-security-crypto` is a dependency): the chain is the servlet filters, then `AccessInterceptor`.

| Status | Rows |
|---|---|
| covered by an existing oracle, vector or test | 135 |
| new step or new test | 30 |
| not applicable to Java | 6 |

Open gap: the `METRICS_TOKEN` full health report (row M6 below; only the anonymous summary is ported).

| File | Node test | Status |
|---|---|---|
| account-lockout.security.test.js | ten wrong passwords never lock, and the right one still signs in | new step in contract:security ("coach: wrong password 1..10", "the right password still signs in") |
| account-lockout.security.test.js | a lock stored before the switch went off is ignored | covered by login:"admin: locked counter ignored while lockout is off" |
| account-lockout.security.test.js | a wrong password increments the stored counter | covered by login:"lockout: wrong password 1" |
| account-lockout.security.test.js | the 5th failure locks the account and says so | covered by login:"lockout: wrong password 5" |
| account-lockout.security.test.js | a locked account rejects even the CORRECT password | covered by login:"lockout: right password while locked" |
| account-lockout.security.test.js | an expired lock lets the user back in | new step in contract:security (lockout run) ("an expired lock lets the user back in") |
| account-lockout.security.test.js | a successful login clears the counter | covered by login:"lockout: success clears a stale counter" |
| account-lockout.security.test.js | the counters never appear in the login response | covered by login:"coach: success (sensitive fields stripped)" |
| account-lockout.security.test.js | judge login locks after the configured attempts | new step in contract:security (lockout run) ("judge: wrong password 1..5", "locked even with the right password") |
| account-lockout.security.test.js | an unknown e-mail still costs a bcrypt comparison | not applicable to Java: a jest spy on bcryptjs. Java calls BcryptJs.equalizeFailedLoginTiming (LoginService, JudgeLoginService); no test pins that call |
| account-lockout.security.test.js | an unknown e-mail is indistinguishable from a wrong password by message | covered by login:"admin: wrong password" / "admin: unknown account" |
| account-routes.security.test.js | %s %s needs a session | new step in contract:security ("anon: GET/PUT/POST/DELETE /api/auth/me...", 6 routes) |
| account-routes.security.test.js | the account page reads the profile without credentials | covered by account:"coach: own account" |
| account-routes.security.test.js | a weak new password is refused before the service sees it | covered by account:"coach: weak new password" |
| account-routes.security.test.js | a password change sets fresh cookies for this session | covered by account:"coach: password changed" |
| account-routes.security.test.js | an email change answers with where the code went | covered by email:"coach: change started" |
| account-routes.security.test.js | a code that is not six digits is refused | covered by email:"coach: code not six digits" |
| audit-2026-10-31.security.test.js | a freshly self-registered judge can no longer read or rewrite scores there | new step in contract:security ("scoring: read is gone", "... under v1", "write is gone") |
| audit-2026-10-31.security.test.js | refuses self-assignment and edits on a meet the admin is not assigned to | covered by competitionwrites:"admin: update refused"/"delete refused", competitionsa:"admin: assigning refused", entries:"list: another meet"; status PATCH: new step in contract:security ("admin: the status of another meet") |
| audit-2026-10-31.security.test.js | still lets the admin read registrations of their own meet, and the super admin assign admins | covered by entries:"list: the admin's meet", competitionsa:"competition admins: assign" |
| audit-2026-10-31.security.test.js | another coach cannot remove athletes from the squad | covered by entries:"remove: another coach's squad" |
| audit-2026-10-31.security.test.js | the owning coach still can | covered by entries (the "remove:" success steps) |
| audit-2026-10-31.security.test.js | another coach cannot read the entry; the owner reads it without any email | covered by entries:"entry: another coach's" / "entry: the coach's own" |
| audit-2026-10-31.security.test.js | a meet admin cannot name another meet to read a team, and cannot reach player records by id | covered by adminroster:"team: a meet the admin may not act on", "player detail: an admin is refused"; ?competition= and player status: new step in contract:security |
| audit-2026-10-31.security.test.js | reading a team in their own meet still works | covered by adminroster:"team: in the admin's meet" |
| audit-2026-10-31.security.test.js | stores only the hash, still verifies the emailed code, and no admin listing carries it | covered by reset:"forgot: coach, by email" to "coach: signs in with the new password"; listing: new step in contract:security ("super: the coach list carries no reset code") |
| audit-2026-10-31.security.test.js | serves the published rows without contact details | covered by scorepublic:"the whole meet" |
| audit-2026-10-31.security.test.js | a logout survives a restart: a fresh process still refuses the old token | new step in contract:security ("a logout stored by an earlier process still refuses the token", "another user ... is not logged out") |
| audit-2026-10-31.security.test.js | rotation stops extending a session after 30 days, and keeps going inside them | covered by auth.json rotate vectors (AuthNodeParityTest) |
| audit-2026-10-31.security.test.js | only HS256 tokens are accepted | covered by auth.json verify "alg-none", "alg-hs512" (AuthNodeParityTest) |
| audit-2026-10-31.security.test.js | anonymous callers get statuses only; the metrics token gets the full report | covered by platform:"health/ready: the public summary" (anonymous half). GAP: the METRICS_TOKEN full report is not ported (HealthController shortcut) |
| audit-2026-10-31.security.test.js | ignores lockout counters and other internals in the body | new step in contract:security ("super: an admin edit ignores internals") |
| audit-2026-10-31.security.test.js | stops repeated failures against one account without touching other accounts or correct sign-ins | new step in contract:security (lockout run) ("one account: wrong password 1..11", "another account: correct sign-in 1..12") |
| auth-me.security.test.js | requires authentication | covered by session:"me: no session" |
| auth-me.security.test.js | rejects a token that resolves to nobody | new step in contract:security ("anon: a forged bearer on /me") |
| auth-me.security.test.js | returns the authenticated principal and its role | covered by session:"me: admin" / "me: coach" / "me: judge" / "me: player" |
| auth-me.security.test.js | leaks no credential, reset token or lockout counter | covered by session:"me: coach" (the seed coach holds a password, reset token and playerDefaultPassword) |
| auth-rate-limit.security.test.js | %s %s is limited | covered by route-security.json limiter chains (gen:access, Node live guards), limits.json "reset-request-*"/"reset-guess"/"auth-ip" (LimitsNodeParityTest), LimitsHttpTest |
| auth-rate-limit.security.test.js | the legacy URL-token reset is gone, not merely limited | new step in contract:security ("anon: the URL-token reset is gone") |
| auth-rate-limit.security.test.js | %s %s is never 429 | covered by route-security.json: no limiter in these operations' chains; AccessInterceptor runs from that manifest |
| auth-rate-limit.security.test.js | one venue can rehydrate a six-judge panel without being throttled | covered by route-security.json (authMe, setCompetition have no limiter) |
| auth-rate-limit.security.test.js | the versioned mount behaves the same way | covered by route-security.json; both mounts share one chain (ApiRoutesTest) |
| competition-lock.security.test.js | is still open on the final millisecond of the end date | new test CompetitionLockInstantTest (a millisecond boundary a frozen-clock recording cannot reach) |
| competition-lock.security.test.js | is locked one millisecond later | covered by CompetitionLockInstantTest; competition.json lock:"yesterday" |
| competition-lock.security.test.js | reads the day in UTC, not the host zone | covered by CompetitionLockInstantTest |
| competition-lock.security.test.js | never locks a competition with no end date | covered by competition.json lock:"no-end-date" |
| competition-lock.security.test.js | closes at the same instant the fee window does | covered by golden fees/resolveFeeWindow (closesAt) + CompetitionLockInstantTest |
| competition-lock.security.test.js | names the meet and the day it closed | covered by competition.json lock:"closed" (message and lockedAt) |
| competition-lock.security.test.js | admits both spellings of the role, from the claim or the document | covered by competition.json lock:"superadmin-closed", "admin-role-superadmin" |
| competition-lock.security.test.js | admits nobody else | covered by competition.json lock:"closed", "user-competition", "judge-assignment" |
| competition-lock.security.test.js | answers 423 with COMPETITION_LOCKED | covered by competition.json lock:"closed" |
| competition-lock.security.test.js | does NOT answer 403 — that code means something else to the client | covered by competition.json lock:"closed" (423) |
| competition-lock.security.test.js | refuses a judge the same way | covered by competition.json lock:"judge-assignment"; over HTTP: new step in contract:security ("a judge cannot write to an ended meet") |
| competition-lock.security.test.js | refuses a coach the same way | covered by competition.json lock:"user-current"; entries:"enter: a finished meet (locked)" |
| competition-lock.security.test.js | lets a superadmin through | covered by competition.json lock:"superadmin-closed" |
| competition-lock.security.test.js | lets every read through, whoever asks | covered by competition.json lock:"get-closed", "head-closed", "options-closed" |
| competition-lock.security.test.js | reads the meet from the route param when told to | covered by competition.json lock:"param" |
| competition-lock.security.test.js | reads the meet off a score document when told to | new step in contract:security ("admin: unlock a sheet of an ended meet") |
| competition-lock.security.test.js | passes a request naming no competition to the handler | covered by competition.json lock:"no-competition" |
| competition-lock.security.test.js | passes an unknown competition to the handler, which 404s it | covered by competition.json lock:"missing" |
| competition-lock.security.test.js | lets a meet that has not ended through | covered by competition.json lock:"open" |
| competition-lock.security.test.js | surfaces the error instead of letting the write through | not applicable to Java: a stub repository that throws; in Java the store exception propagates out of the interceptor, no allow path |
| competition-lock.security.test.js | goes inert, loudly, when there is no competition repository to read | not applicable to Java: jest DI container without a repository; Spring fails to start instead |
| competition-lock.security.test.js | builds even when the container has no score repository | not applicable to Java: jest DI container wiring |
| competition-lock.security.test.js | lets a ${userType} write freely to a meet that is still open | covered by competition.json lock:"open" |
| competition-lock.security.test.js | refuses that same ${userType} on the closed meet | covered by competition.json lock:"closed", "user-competition" |
| competition-lock.security.test.js | judges each request on its own, not on the token the caller carries | covered by competition.json lock:"req-beats-query" |
| competition-lock.security.test.js | covers every mutating verb on the open meet | covered by competition.json lock:"delete-closed", "param" |
| competition-scope.security.test.js | still lets an assigned admin through, from the header | covered by competition.json context:"admin-header" |
| competition-scope.security.test.js | refuses a header naming another meet | covered by competition.json context:"admin-not-assigned" |
| competition-scope.security.test.js | refuses it in the body and in the query too | covered by competition.json context:"admin-body", "admin-query", access:"query-not-assigned" |
| competition-scope.security.test.js | refuses a token claim for a meet the admin has since been removed from | covered by competition.json context:"admin-not-assigned", "current-beats-header" |
| competition-scope.security.test.js | still answers 400, not 403, when no meet is named at all | covered by competition.json context:"admin-no-context" |
| competition-scope.security.test.js | lets a superadmin through for any meet | covered by competition.json context:"superadmin-any" |
| competition-scope.security.test.js | lets a coach name a meet they have no registration in yet | covered by competition.json context:"coach-any" |
| competition-scope.security.test.js | lets a player through the same way | covered by competition.json context:"coach-any" (same unscoped branch) |
| competition-scope.security.test.js | lets a judge through for a meet they hold a seat at | covered by competition.json context:"judge-seat" |
| competition-scope.security.test.js | refuses a Scorer who names a meet they hold no seat at | covered by competition.json context:"judge-no-seat" |
| competition-scope.security.test.js | refuses an unassigned judge outright | covered by competition.json context:"judge-no-assignments" |
| competition-scope.security.test.js | pins the meet on the request, which is what defeats ?competition= | covered by competition.json context:"current-beats-header", lock:"req-beats-query" |
| competition-scope.security.test.js | issues a token for a meet the admin is assigned to | covered by session:"set-competition: an assigned meet" |
| competition-scope.security.test.js | refuses a meet the admin is not assigned to | covered by session:"set-competition: a meet not assigned" |
| competition-scope.security.test.js | refuses an admin with no assignments at all | new step in contract:security ("set-competition: an admin with no assignments") |
| competition-scope.security.test.js | issues a token to a superadmin for any meet | covered by session:"set-competition: super admin, any meet" |
| competition-scope.security.test.js | sends judges to their own route rather than answering here | covered by session:"set-competition: judges use their own route" |
| competition-scope.security.test.js | still reports a missing competition as not-found, before any access check | covered by session:"set-competition: a deleted meet" |
| competition-scope.security.test.js | compares ids as strings, so an ObjectId assignment matches its hex form | covered by competition.json access:"param-assigned" (AuthNodeParityTest/CompetitionNodeParityTest ids as hex) |
| competition-scope.security.test.js | denies an admin with no competitions field at all | covered by competition.json context:"admin-no-competitions" |
| cookie-policy.security.test.js | uses SameSite=None with Secure in production | covered by csrf.json setCookie (CsrfNodeParityTest) |
| cookie-policy.security.test.js | stays lax and insecure in development | covered by csrf.json setCookie (lax, not Secure) |
| cookie-policy.security.test.js | is never strict, which is what broke cross-site delivery | covered by csrf.json setCookie |
| cookie-policy.security.test.js | keeps auth cookies httpOnly while applying the cross-site policy | covered by session:"admin: admin login" Set-Cookie, auth.json cookies |
| cookie-policy.security.test.js | lets callers override path without losing the policy | covered by session:"refresh: admin rotates" (Path=/api/auth/refresh) |
| cookie-policy.security.test.js | sends the CSRF cookie as SameSite=None; Secure in production | covered by platform:"csrf-token: a token in the body and in the cookie" |
| cookie-policy.security.test.js | sends the access token cookie as SameSite=None; Secure in production | covered by login:"admin: success (stale counter cleared)" Set-Cookie |
| cookie-policy.security.test.js | accepts login when the cookie never came back but the header is server-signed | covered by csrf.json decisions (signed header, no cookie) |
| cookie-policy.security.test.js | still rejects a cookieless login whose header this server did not sign | covered by csrf.json decisions (unsigned header) |
| cookie-policy.security.test.js | accepts login when the cookie is returned alongside the header | covered by csrf.json decisions (cookie and header) |
| cop-rules.public.test.js | is reachable with no credentials | covered by publicboard:"cop-rules: the tables, cached, with an ETag" |
| cop-rules.public.test.js | serves the server’s own constants rather than a second copy | covered by publicboard cop-rules steps (whole body) |
| cop-rules.public.test.js | carries the tables the client currently mirrors by hand | covered by publicboard cop-rules steps (whole body) |
| cop-rules.public.test.js | exposes no functions — only serializable data | covered by publicboard cop-rules steps (whole body) |
| cop-rules.public.test.js | is cacheable and honours If-None-Match | covered by publicboard:"cop-rules: the same ETag answers 304" |
| cop-rules.public.test.js | getTolerance(%p) === %p | covered by golden scoring/getTolerance |
| cop-rules.public.test.js | getTimeDeduction(%p) === %p | covered by golden scoring/getTimeDeduction |
| cop-rules.public.test.js | non-numeric input falls back safely | covered by golden scoring/getTolerance, getTimeDeduction (hostile inputs) |
| csrf-cookieless.security.test.js | can register | covered by csrf.json decisions |
| csrf-cookieless.security.test.js | can log in | covered by csrf.json decisions |
| csrf-cookieless.security.test.js | is still refused with no header at all (an HTML form post) | covered by csrf.json decisions (no header: CSRF_TOKEN_MISSING) |
| csrf-cookieless.security.test.js | is refused with a token this server did not sign | covered by csrf.json decisions (token "other") |
| csrf-cookieless.security.test.js | is refused with a tampered signature | covered by csrf.json decisions (token "tampered") |
| csrf-cookieless.security.test.js | is refused when the expiry was pushed out without re-signing | covered by csrf.json decisions (tampered) |
| csrf-cookieless.security.test.js | is refused with an expired token, which the client recovers from by re-fetching | covered by csrf.json decisions (token "expired") |
| csrf-cookieless.security.test.js | is refused with a perfectly signed header but no csrf cookie | covered by csrf.json decisions (access_token cookie) |
| csrf-cookieless.security.test.js | covers the refresh cookie too | covered by csrf.json decisions (refresh_token cookie) |
| csrf-cookieless.security.test.js | passes when cookie and header match | covered by csrf.json decisions (cookie = header) |
| csrf-cookieless.security.test.js | fails when the header is a DIFFERENT signed token than the cookie | covered by csrf.json decisions (two different tokens) |
| csrf-cookieless.security.test.js | exempts Bearer requests exactly as before | covered by csrf.json decisions (Bearer) |
| csrf-cookieless.security.test.js | accepts what generateCsrfToken issues | covered by csrf.json tokens "good" (CsrfNodeParityTest) |
| csrf-cookieless.security.test.js | rejects %s | covered by csrf.json decisions (a.b.c and malformed tokens) |
| csrf-cookieless.security.test.js | rejects a token signed under a different secret | covered by csrf.json tokens "other" |
| payment-binding.security.test.js | accepts the payment for the registration it was ordered for | covered by coachpay:"verify: the co-coach pays for the main coach" |
| payment-binding.security.test.js | refuses a payment whose order was made for another meet | new step in contract:security ("dee: a payment ordered for another meet") |
| payment-binding.security.test.js | refuses a payment whose order was made for another coach | covered by coachpay:"verify: an order for someone else" |
| payment-binding.security.test.js | refuses a payment that has already paid for a registration | new step in contract:security ("dee: a payment already used") |
| public-routes.security.test.js | should require authentication | new step in contract:security ("anon: the judge list") |
| public-routes.security.test.js | the stored password really is a bcrypt hash (pre-save hook ran) | not applicable to Java: checks the Mongoose pre-save hook of the fixture; hashing on write is pinned by register:"judge: registered" |
| public-routes.security.test.js | does not expose the password hash to an authenticated judge | covered by panelreads:"public: by query competition" |
| public-routes.security.test.js | keeps the fields panel-size detection depends on | covered by panelreads:"public: by query competition" |
| public-routes.security.test.js | carries the person, not a credential | covered by panelreads:"public: by query competition" |
| public-routes.security.test.js | should reject an unauthenticated score submission | new step in contract:security ("anon: a score") |
| public-routes.security.test.js | an anonymous submission is not persisted | new step in contract:security ("anon: a score", database unchanged) |
| public-routes.security.test.js | rejects a token that does not resolve to a real principal | new step in contract:security ("anon: a score with a forged bearer") |
| public-routes.security.test.js | should not let an anonymous caller write to the Senior Judge slot | new step in contract:security ("anon: a Senior Judge Final Submit") |
| public-routes.security.test.js | a judge asserting another role in the body still writes their own slot | new step in contract:security ("a judge claiming Senior Judge writes its own slot") |
| public-routes.security.test.js | a judge holding two seats writes the role that matches the category | new step in contract:security ("a second seat writes the role of its category") |
| public-routes.security.test.js | a registered judge on no panel cannot submit a slip | new step in contract:security ("a judge with no seat cannot send a slip") |
| public-routes.security.test.js | should not let an anonymous caller finalize and lock a performer | new step in contract:security ("anon: a Senior Judge Final Submit") |
| public-routes.security.test.js | a non-senior judge cannot trigger Final Submit | covered by scoresave:"judge 1: Final Submit refused" |
| public-routes.security.test.js | the Senior Judge can Final Submit | covered by scoresave:"senior judge: Final Submit" |
| public-routes.security.test.js | scoring the same team in Competition II does not overwrite its Competition I document | new step in contract:security ("the same team in Competition II is its own sheet") |
| public-routes.security.test.js | a payload with no competitionType still defaults to Competition I | new step in contract:security ("no competitionType means Competition I") |
| public-routes.security.test.js | three simultaneous submissions all survive | new Java test SecurityContractHttpTest.threeSimultaneousSlipsAllSurvive (concurrency cannot be recorded) |
| socket-scoring.security.test.js | an assignment entitles the judge to BOTH room-id forms | covered by realtime:"judge: auto-joins its seats", golden rooms/scoringRoomIds |
| socket-scoring.security.test.js | a judge is authorized in their own category, in either form | covered by realtime:"judge: a score in the display form of the room" |
| socket-scoring.security.test.js | a judge is NOT authorized in another gender, age group or category | covered by realtime:"judge: another category is refused" |
| socket-scoring.security.test.js | auto-join only joins rooms the judge is then authorized for | covered by realtime:"judge: auto-joins its seats", "judge: a score ..." |
| socket-scoring.security.test.js | rejects a judge broadcasting into a category they are not assigned to | covered by realtime:"judge: a category not its own" |
| socket-scoring.security.test.js | stamps judgeType from the socket identity, not the payload | covered by realtime:"judge: its claimed seat is replaced by its own" |
| socket-scoring.security.test.js | a non-senior judge cannot override another slip via overrideBySenior | covered by realtime:"judge: a Senior Judge override of another seat" |
| socket-scoring.security.test.js | a Senior Judge cannot broadcast a correction for another judge either | new step in contract:security ("jo: a Senior Judge override over the socket") |
| socket-scoring.security.test.js | a non-judge cannot broadcast score updates at all | covered by realtime:"admin: only judges update scores" |
| submitted-teams.security.test.js | should require authentication | covered by submitted:"anonymous: refused" |
| submitted-teams.security.test.js | the fixture really does store bcrypt hashes (pre-save hooks ran) | not applicable to Java: checks the fixture itself |
| submitted-teams.security.test.js | should not expose any bcrypt hash | covered by submitted:"judge: a category" (whole body) |
| submitted-teams.security.test.js | should not expose a minor's date of birth or e-mail | covered by submitted:"judge: a category" (whole body) |
| submitted-teams.security.test.js | should not expose the coach e-mail | covered by submitted:"judge: a category" (whole body) |
| submitted-teams.security.test.js | still returns the fields the judge dashboard renders | covered by submitted:"judge: a category" |
| superadmin-owner.security.test.js | Add Admin always creates an admin, and refuses a superadmin role | covered by superadmins:"create: a second Super Admin refused" |
| superadmin-owner.security.test.js | /api/admin/register cannot smuggle a role in either | covered by register:"admin: registered by the super admin" (sends role superadmin) |
| superadmin-owner.security.test.js | an admin cannot be promoted | covered by superadmins:"update: made a Super Admin" |
| superadmin-owner.security.test.js | the owner cannot be demoted, deactivated or deleted, but can edit their name | covered by superadmins:"update: the Super Admin deactivated", "delete: the Super Admin"; demotion: new step in contract:security ("super: the owner cannot be demoted") |
| superadmin-owner.security.test.js | an ordinary admin can still be edited and deleted | covered by superadmins:"delete: an admin", "update: reactivated" |
| superadmin-owner.security.test.js | the schema declares the single-owner index | covered by indexes.json (IndexReconcilerMongoTest) |
| superadmin-refresh.security.test.js | sign in → refresh → Super Admin pages still answer, on cookies alone | new step in contract:security ("super: signs in" to "super: logout") |
| superadmin-refresh.security.test.js | a superadmin-typed token issued before the fix still authenticates | covered by auth.json middleware:"superadmin" (AuthNodeParityTest) |
| team-detail.security.test.js | requires authentication | new step in contract:security ("anon: a team detail") |
| team-detail.security.test.js | returns the roster to an authenticated caller | covered by teams:"coach: a team with its roster" |
| team-detail.security.test.js | does not leak player email or date of birth | covered by teams:"coach: a team with its roster" (whole body) |
| team-detail.security.test.js | does not leak the coach email | covered by teams:"coach: a team with its roster" (whole body) |
| team-detail.security.test.js | does not leak date of birth on the anonymous feed | covered by publicboard:"teams: the submitted squads, players projected" |
