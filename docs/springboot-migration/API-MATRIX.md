# API compatibility matrix (generated)

Generated from `Server/docs/openapi.json` by `tools/gen-api-matrix.js`. **298 operations.**
Every row is also served under `/api/v1`. The Java side must answer both prefixes identically.

Columns: *Java module* is the first assignment (see 02 §3). *Java handler*, *Frontend change*,
*Status* and *Notes* are maintained by hand and survive re-generation. *Status* values:
`Not started` → `Ported` → `Diff-green` (differential test passes against Node) → `Accepted`.
A Frontend change other than `None` needs owner approval first (02 §6).

| Module | Ops |
|---|---|
| competition | 41 |
| identity | 63 |
| panel | 22 |
| payment | 13 |
| platform | 6 |
| qualification | 18 |
| registration | 38 |
| results | 12 |
| runningorder | 11 |
| scoring | 25 |
| stats | 4 |
| team | 19 |
| walkin | 26 |

| Module | Method | Path | operationId | Summary | Auth | Java handler | Frontend change | Status | Notes |
|---|---|---|---|---|---|---|---|---|---|
| competition | POST | `/api/admin/age-groups/{ageGroup}/end` | adminEndAgeGroup | Close a category and lock its scores | bearerAuth, cookieAuth | AgeGroupController.end | None | Diff-green | contract:agegroups (K95) |
| competition | POST | `/api/admin/age-groups/start` | adminStartAgeGroup | Open a category for scoring | bearerAuth, cookieAuth | AgeGroupController.start | None | Diff-green | contract:agegroups (K95) |
| competition | GET | `/api/admin/age-groups/status` | adminAgeGroupStatus | Which categories are open, started or ended | bearerAuth, cookieAuth | AgeGroupController.status | None | Diff-green | contract:agegroups (K95) |
| competition | GET | `/api/admin/dashboard` | adminDashboard | Dashboard statistics | bearerAuth, cookieAuth | AgeGroupController.dashboard | None | Diff-green | contract:agegroups (K95) |
| competition | GET | `/api/admin/dashboard/stats` | adminDashboardStats | Dashboard statistics | bearerAuth, cookieAuth | AgeGroupController.dashboard | None | Diff-green | contract:agegroups (K95) |
| competition | GET | `/api/admin/system/health` | adminSystemHealth | System health as seen by an admin | bearerAuth, cookieAuth | AgeGroupController.health | None | Diff-green | contract:agegroups (K95) |
| competition | GET | `/api/auth/competitions/assigned` | assignedCompetitions | Competitions this principal may act in | bearerAuth, cookieAuth | CompetitionMenuController.assigned | None | Diff-green | contract:competitionmenus (K96) |
| competition | GET | `/api/coaches/competition/team-status` | coachTeamStatus | Entry status of the coach's team | bearerAuth, cookieAuth | CompetitionMenuController.teamStatus | None | Diff-green | contract:competitionmenus (K96) |
| competition | GET | `/api/coaches/competitions/open` | coachOpenCompetitions | Competitions open for entry | bearerAuth, cookieAuth | CompetitionMenuController.coachOpen | None | Diff-green | contract:competitionmenus (K96) |
| competition | POST | `/api/coaches/select-competition` | coachSelectCompetition | Choose the competition to work in | bearerAuth, cookieAuth | CompetitionMenuController.select | None | Diff-green | contract:competitionmenus (K96) |
| competition | GET | `/api/competitions` | listCompetitions | All competitions | bearerAuth, cookieAuth | CompetitionController.list | None | Diff-green | contract:competitions (K92) |
| competition | POST | `/api/competitions` | createCompetition | Create a competition | bearerAuth, cookieAuth | CompetitionController.create | None | Diff-green | contract:competitionwrites (K93) |
| competition | DELETE | `/api/competitions/{id}` | deleteCompetition | Delete a competition (soft) | bearerAuth, cookieAuth | CompetitionController.delete | None | Diff-green | contract:competitionwrites (K93) |
| competition | GET | `/api/competitions/{id}` | getCompetition | Competition by id | bearerAuth, cookieAuth | CompetitionController.get | None | Diff-green | contract:competitions (K92) |
| competition | PUT | `/api/competitions/{id}` | updateCompetition | Update a competition | bearerAuth, cookieAuth | CompetitionController.update | None | Diff-green | contract:competitionwrites (K93) |
| competition | POST | `/api/competitions/{id}/admins` | competitionAssignAdmin | Assign an admin to a competition | bearerAuth, cookieAuth | CompetitionController.assignAdmin | None | Diff-green | contract:competitionsa (K94) |
| competition | DELETE | `/api/competitions/{id}/admins/{adminId}` | competitionRemoveAdmin | Remove an admin from a competition | bearerAuth, cookieAuth | CompetitionController.removeAdmin | None | Diff-green | contract:competitionsa (K94) |
| competition | PATCH | `/api/competitions/{id}/status` | updateCompetitionStatus | Change competition status | bearerAuth, cookieAuth | CompetitionController.setStatus | None | Diff-green | contract:competitionwrites (K93) |
| competition | GET | `/api/competitions/status/{status}` | competitionsByStatus | Competitions in a given status | bearerAuth, cookieAuth | CompetitionController.byStatus | None | Diff-green | contract:competitions (K92) |
| competition | GET | `/api/competitions/upcoming` | upcomingCompetitions | Upcoming competitions | none | CompetitionController.upcoming | None | Diff-green | contract:competitions (K92) |
| competition | GET | `/api/players/competitions/open` | playerOpenCompetitions | Competitions open for registration | bearerAuth, cookieAuth | CompetitionMenuController.playerOpen | None | Diff-green | contract:competitionmenus (K96) |
| competition | POST | `/api/superadmin/age-groups/start` | superAdminStartAgeGroup | Open a category for scoring | bearerAuth, cookieAuth | AgeGroupController.superAdminStart | None | Diff-green | contract:agegroups (K95) |
| competition | POST | `/api/superadmin/competition/age-group/start` | superAdminStartAgeGroupAlias | Open a category for scoring (alias) | bearerAuth, cookieAuth | AgeGroupController.superAdminStart | None | Diff-green | contract:agegroups (K95) |
| competition | GET | `/api/superadmin/competitions` | superAdminListCompetitions | All competitions | bearerAuth, cookieAuth | SuperAdminCompetitionController.list | None | Diff-green | contract:competitionsa (K94) |
| competition | POST | `/api/superadmin/competitions` | superAdminCreateCompetition | Create a competition | bearerAuth, cookieAuth | SuperAdminCompetitionController.create | None | Diff-green | contract:competitionsa (K94) |
| competition | GET | `/api/superadmin/competitions-deleted` | saDeletedCompetitions | Deleted competitions that can be restored | bearerAuth, cookieAuth | SuperAdminCompetitionController.deleted | None | Diff-green | contract:competitionsa (K94) |
| competition | DELETE | `/api/superadmin/competitions/{id}` | superAdminDeleteCompetition | Delete a competition | bearerAuth, cookieAuth | SuperAdminCompetitionController.delete | None | Diff-green | contract:competitionsa (K94) |
| competition | GET | `/api/superadmin/competitions/{id}` | superAdminGetCompetition | Competition by id | bearerAuth, cookieAuth | SuperAdminCompetitionController.get | None | Diff-green | contract:competitionsa (K94) |
| competition | PUT | `/api/superadmin/competitions/{id}` | superAdminUpdateCompetition | Update a competition | bearerAuth, cookieAuth | SuperAdminCompetitionController.update | None | Diff-green | contract:competitionsa (K94) |
| competition | POST | `/api/superadmin/competitions/{id}/admins` | superAdminAssignAdmin | Assign an admin to a competition | bearerAuth, cookieAuth | SuperAdminCompetitionController.assignAdmin | None | Diff-green | contract:competitionsa (K94) |
| competition | DELETE | `/api/superadmin/competitions/{id}/admins/{adminId}` | superAdminRemoveAdmin | Remove an admin from a competition | bearerAuth, cookieAuth | SuperAdminCompetitionController.removeAdmin | None | Diff-green | contract:competitionsa (K94) |
| competition | POST | `/api/superadmin/competitions/{id}/restore` | saRestoreCompetition | Restore a deleted competition | bearerAuth, cookieAuth | SuperAdminCompetitionController.restore | None | Diff-green | contract:competitionsa (K94) |
| competition | GET | `/api/superadmin/dashboard` | superAdminDashboard | Platform dashboard | bearerAuth, cookieAuth | AgeGroupController.superDashboard | None | Diff-green | contract:agegroups (K95) |
| competition | POST | `/api/superadmin/fix/transfer` | saTransfer | Move a player to another team at a level (and their entries) | bearerAuth, cookieAuth |  | None | Not started |  |
| competition | GET | `/api/superadmin/fix/transfer/preview` | saTransferPreview | What moving a player to another team at a level would change | bearerAuth, cookieAuth |  | None | Not started |  |
| competition | GET | `/api/superadmin/history` | saHistory | Everything on record, newest first (corrections and audited actions) | bearerAuth, cookieAuth | HistoryController.list | None | Diff-green | contract:history (K97) |
| competition | POST | `/api/superadmin/history/{logId}/undo` | saUndo | Undo a plain field edit (replayed through the same service) | bearerAuth, cookieAuth | HistoryController.undo | None | Diff-green | contract:history (K97) |
| competition | GET | `/api/superadmin/player-teams/conflicts` | saPlayerTeamsConflicts | Players entered for two teams at one level (from before the rule) | bearerAuth, cookieAuth |  | None | Not started |  |
| competition | POST | `/api/superadmin/player-teams/conflicts/{conflictId}/resolve` | saPlayerTeamsResolve | Resolve a conflict by choosing the team | bearerAuth, cookieAuth |  | None | Not started |  |
| competition | GET | `/api/superadmin/player-teams/history` | saPlayerTeamsHistory | Changes to players’ teams per level | bearerAuth, cookieAuth |  | None | Not started |  |
| competition | GET | `/api/superadmin/stats` | superAdminStats | Platform-wide counts | bearerAuth, cookieAuth | AgeGroupController.stats | None | Diff-green | contract:agegroups (K95) |
| identity | POST | `/api/admin/login` | loginAdmin | Admin login | none | LoginController.loginAdmin | None | Diff-green | contract:login (K64) |
| identity | POST | `/api/admin/register` | registerAdmin | Create an admin | bearerAuth, cookieAuth | RegistrationController.registerAdmin | None | Diff-green | contract:register (K69) |
| identity | POST | `/api/auth/forgot-password` | forgotPassword | Send a password-reset OTP | none | PasswordResetController.forgotPassword | None | Diff-green | contract:reset (K73) |
| identity | POST | `/api/auth/logout` | authLogout | Log out | bearerAuth, cookieAuth | SessionController.logout | None | Diff-green | contract:session (K66) |
| identity | GET | `/api/auth/me` | authMe | The authenticated principal | bearerAuth, cookieAuth | SessionController.me | None | Diff-green | contract:session (K66) |
| identity | PUT | `/api/auth/me` | updateOwnAccount | Edit own profile | bearerAuth, cookieAuth | AccountController.updateOwnAccount | None | Diff-green | contract:account (K72) |
| identity | GET | `/api/auth/me/account` | getOwnAccount | Own account, for the profile page | bearerAuth, cookieAuth | AccountController.getOwnAccount | None | Diff-green | contract:account (K72) |
| identity | DELETE | `/api/auth/me/email` | cancelOwnEmailChange | Cancel an email change in progress | bearerAuth, cookieAuth | AccountController.cancelOwnEmailChange | None | Diff-green | contract:email (K74) |
| identity | POST | `/api/auth/me/email` | requestOwnEmailChange | Start an email change | bearerAuth, cookieAuth | AccountController.requestOwnEmailChange | None | Diff-green | contract:email (K74) |
| identity | POST | `/api/auth/me/email/confirm` | confirmOwnEmailChange | Finish an email change with the mailed code | bearerAuth, cookieAuth | AccountController.confirmOwnEmailChange | None | Diff-green | contract:email (K74) |
| identity | PUT | `/api/auth/me/password` | changeOwnPassword | Change own password | bearerAuth, cookieAuth | AccountController.changeOwnPassword | None | Diff-green | contract:account (K72) |
| identity | POST | `/api/auth/refresh` | authRefresh | Exchange the refresh cookie for a new access token | none | SessionController.refresh | None | Diff-green | contract:session (K66) |
| identity | POST | `/api/auth/reset-password-coach` | resetPasswordCoach | Reset a password with the code from your coach | none | PasswordResetController.resetPasswordCoach | None | Diff-green | contract:reset (K73) |
| identity | POST | `/api/auth/reset-password-otp` | resetPasswordOtp | Reset a password with an OTP | none | PasswordResetController.resetPasswordOtp | None | Diff-green | contract:reset (K73) |
| identity | POST | `/api/auth/set-competition` | setCompetition | Bind the session to a competition | bearerAuth, cookieAuth | SessionController.setCompetition | None | Diff-green | contract:session (K66) |
| identity | POST | `/api/auth/verify-otp` | verifyOtp | Verify a reset OTP | none | PasswordResetController.verifyOtp | None | Diff-green | contract:reset (K73) |
| identity | GET | `/api/coaches/account-requests` | coachAccountRequests | Resets and email additions waiting for approval | bearerAuth, cookieAuth | AccountRequestController.coachList | None | Diff-green | contract:requests (K75) |
| identity | POST | `/api/coaches/account-requests/{requestId}/approve` | coachApproveAccountRequest | Approve a request | bearerAuth, cookieAuth | AccountRequestController.coachApprove | None | Diff-green | contract:requests (K75) |
| identity | POST | `/api/coaches/account-requests/{requestId}/reject` | coachRejectAccountRequest | Turn a request down | bearerAuth, cookieAuth | AccountRequestController.coachReject | None | Diff-green | contract:requests (K75) |
| identity | GET | `/api/coaches/co-coaches` | coachListCoCoaches | The team’s main coach and co-coaches | bearerAuth, cookieAuth | CoachTeamController.listCoCoaches | None | Diff-green | contract:coachteam (K76) |
| identity | POST | `/api/coaches/co-coaches/{coachId}/remove` | coachRemoveCoCoach | Remove a co-coach from the team | bearerAuth, cookieAuth | CoachTeamController.removeCoCoach | None | Diff-green | contract:coachteam (K76) |
| identity | POST | `/api/coaches/login` | loginCoach | Coach login | none | LoginController.loginCoach | None | Diff-green | contract:login (K64) |
| identity | GET | `/api/coaches/paper-form/draft` | paperFormCurrent | The coach’s unfinished form at this meet, and whether the squad is submitted | bearerAuth, cookieAuth | PaperFormController.current | None | Diff-green | contract:walkinpaper (K119) |
| identity | POST | `/api/coaches/paper-form/draft` | paperFormOpen | Open (or resume) the coach’s form | bearerAuth, cookieAuth | PaperFormController.open | None | Diff-green | contract:walkinpaper (K119) |
| identity | DELETE | `/api/coaches/paper-form/draft/{draftId}` | paperFormCancel | Discard the form | bearerAuth, cookieAuth | PaperFormController.cancel | None | Diff-green | contract:walkinpaper (K119) |
| identity | GET | `/api/coaches/paper-form/draft/{draftId}` | paperFormGet | The form with each row’s checks | bearerAuth, cookieAuth | PaperFormController.get | None | Diff-green | contract:walkinpaper (K119) |
| identity | PUT | `/api/coaches/paper-form/draft/{draftId}/rows` | paperFormSaveRows | Save the review grid | bearerAuth, cookieAuth | PaperFormController.saveRows | None | Diff-green | contract:walkinpaper (K119) |
| identity | POST | `/api/coaches/paper-form/draft/{draftId}/scan` | paperFormScan | Read one photographed page | bearerAuth, cookieAuth | PaperFormController.scan | None | Diff-green | contract:walkinscan (K123) |
| identity | GET | `/api/coaches/paper-form/form` | paperFormPdf | The printable form (A4 PDF) | bearerAuth, cookieAuth | PaperFormController.formPdf | None | Diff-green | contract:walkinpdf (K121) |
| identity | GET | `/api/coaches/paper-form/ocr/status` | paperFormOcrStatus | Is the form reader answering? | bearerAuth, cookieAuth | PaperFormController.ocrStatus | None | Diff-green | contract:walkinocr (K120) |
| identity | GET | `/api/coaches/player-default-password` | coachGetPlayerDefaultPassword | The default password for players this coach registers | bearerAuth, cookieAuth | CoachTeamController.getDefaultPassword | None | Diff-green | contract:coachteam (K76) |
| identity | PUT | `/api/coaches/player-default-password` | coachSetPlayerDefaultPassword | Set or change the default player password | bearerAuth, cookieAuth | CoachTeamController.setDefaultPassword | None | Diff-green | contract:coachteam (K76) |
| identity | GET | `/api/coaches/profile` | coachProfile | Own profile | bearerAuth, cookieAuth | AccountController.coachProfile | None | Diff-green | contract:account (K72) |
| identity | POST | `/api/coaches/register` | registerCoach | Register a coach | none | RegistrationController.registerCoach | None | Diff-green | contract:register (K69) |
| identity | GET | `/api/coaches/status` | coachStatus | Onboarding status | bearerAuth, cookieAuth | AccountController.coachStatus | None | Diff-green | contract:account (K72) |
| identity | POST | `/api/judge/login` | loginJudge | Judge login | none | LoginController.loginJudge | None | Diff-green | contract:login (K65) |
| identity | GET | `/api/judge/profile` | judgeProfile | Own profile | bearerAuth, cookieAuth | AccountController.judgeProfile | None | Diff-green | contract:account (K72) |
| identity | PUT | `/api/judge/profile` | judgeUpdateProfile | Update own profile | bearerAuth, cookieAuth | AccountController.judgeUpdateProfile | None | Diff-green | contract:account (K72) |
| identity | PUT | `/api/judge/profile/password` | judgeChangePassword | Change own password | bearerAuth, cookieAuth | AccountController.judgeChangePassword | None | Diff-green | contract:account (K72) |
| identity | POST | `/api/judge/register` | registerJudge | Judge self-registration | none | RegistrationController.registerJudge | None | Diff-green | contract:register (K69) |
| identity | POST | `/api/players/login` | loginPlayer | Athlete login | none | LoginController.loginPlayer | None | Diff-green | contract:login (K64) |
| identity | GET | `/api/players/profile` | playerProfile | Own profile | bearerAuth, cookieAuth | AccountController.playerProfile | None | Diff-green | contract:account (K72) |
| identity | POST | `/api/players/register` | registerPlayer | Register an athlete | none | RegistrationController.registerPlayer | None | Diff-green | contract:register (K70) |
| identity | GET | `/api/superadmin/account-requests` | superAdminAccountRequests | Resets and email additions waiting for approval | bearerAuth, cookieAuth | AccountRequestController.superAdminList | None | Diff-green | contract:requests (K75) |
| identity | POST | `/api/superadmin/account-requests/{requestId}/approve` | superAdminApproveAccountRequest | Approve a request | bearerAuth, cookieAuth | AccountRequestController.superAdminApprove | None | Diff-green | contract:requests (K75) |
| identity | POST | `/api/superadmin/account-requests/{requestId}/reject` | superAdminRejectAccountRequest | Turn a request down | bearerAuth, cookieAuth | AccountRequestController.superAdminReject | None | Diff-green | contract:requests (K75) |
| identity | GET | `/api/superadmin/accounts` | saSearchAccounts | Find accounts of any role | bearerAuth, cookieAuth | AccountsAdminController.search | None | Diff-green | contract:accounts (K78) |
| identity | GET | `/api/superadmin/accounts/{type}/{accountId}` | saGetAccount | One account in full | bearerAuth, cookieAuth | AccountsAdminController.get | None | Diff-green | contract:accounts (K78) |
| identity | PUT | `/api/superadmin/accounts/{type}/{accountId}` | saUpdateAccount | Correct an account’s fields (name, email, phone, DOB, gender…) | bearerAuth, cookieAuth | AccountsAdminController.update | None | Diff-green | contract:accounts (K78) |
| identity | POST | `/api/superadmin/accounts/{type}/{accountId}/active` | saSetActive | Activate or deactivate an account (coaches cannot be deactivated) | bearerAuth, cookieAuth | AccountsAdminController.setActive | None | Diff-green | contract:accounts (K78) |
| identity | POST | `/api/superadmin/accounts/{type}/{accountId}/reset-password` | saResetPassword | Set a temporary password (returned once) | bearerAuth, cookieAuth | AccountsAdminController.resetPassword | None | Diff-green | contract:accounts (K78) |
| identity | POST | `/api/superadmin/accounts/{type}/{accountId}/sign-out` | saSignOutEverywhere | End every session of the account | bearerAuth, cookieAuth | AccountsAdminController.signOut | None | Diff-green | contract:accounts (K78) |
| identity | GET | `/api/superadmin/admins` | superAdminListAdmins | All admins | bearerAuth, cookieAuth | SuperAdminController.listAdmins | None | Diff-green | contract:superadmins (K77) |
| identity | POST | `/api/superadmin/admins` | superAdminCreateAdmin | Create an admin | bearerAuth, cookieAuth | SuperAdminController.createAdmin | None | Diff-green | contract:superadmins (K77) |
| identity | DELETE | `/api/superadmin/admins/{adminId}` | superAdminDeleteAdmin | Delete an admin | bearerAuth, cookieAuth | SuperAdminController.deleteAdmin | None | Diff-green | contract:superadmins (K77) |
| identity | PUT | `/api/superadmin/admins/{adminId}` | superAdminUpdateAdmin | Update an admin | bearerAuth, cookieAuth | SuperAdminController.updateAdmin | None | Diff-green | contract:superadmins (K77) |
| identity | GET | `/api/superadmin/coaches` | superAdminListCoaches | All coaches | bearerAuth, cookieAuth | SuperAdminController.listCoaches | None | Diff-green | contract:superadmins (K77) |
| identity | PUT | `/api/superadmin/coaches/{coachId}/status` | superAdminCoachStatus | Activate a coach | bearerAuth, cookieAuth | SuperAdminController.coachStatus | None | Diff-green | contract:superadmins (K77) |
| identity | POST | `/api/superadmin/login` | loginSuperAdmin | Super admin login | none | LoginController.loginSuperAdmin | None | Diff-green | contract:login (K64) |
| identity | GET | `/api/superadmin/player-teams/players` | saPlayerTeamsSearch | Find players and their team at each level | bearerAuth, cookieAuth |  | None | Not started |  |
| identity | GET | `/api/superadmin/player-teams/players/{playerId}` | saPlayerTeamsDetail | A player’s team per level and their entries | bearerAuth, cookieAuth | PlayerTeamsAdminController.detail | None | Diff-green | contract:playerteamsadmin (K107) |
| identity | POST | `/api/superadmin/player-teams/players/{playerId}/correct` | saPlayerTeamsCorrect | Correct a player’s team at a level | bearerAuth, cookieAuth |  | None | Not started |  |
| identity | POST | `/api/superadmin/players/add` | superAdminAddPlayer | Add an athlete to an entry directly | bearerAuth, cookieAuth | SuperAdminPlayersController.add | None | Diff-green | contract:saplayerpay (K128) |
| panel | GET | `/api/admin/judge-accounts` | adminSearchJudgeAccounts | Search registered judges to seat | bearerAuth, cookieAuth | PanelReadsController.adminAccounts | None | Diff-green | contract:panelreads (K108) |
| panel | GET | `/api/admin/judges` | adminGetJudges | The panel seated for a category and apparatus | bearerAuth, cookieAuth | PanelReadsController.adminJudges | None | Diff-green | contract:panelreads (K108) |
| panel | POST | `/api/admin/judges` | adminCreateJudge | Seat one judge | bearerAuth, cookieAuth | PanelWritesController.adminCreate | None | Diff-green | contract:panelwrites (K109) |
| panel | DELETE | `/api/admin/judges/{judgeId}` | adminDeleteJudge | Empty a seat | bearerAuth, cookieAuth | PanelWritesController.adminDelete | None | Diff-green | contract:panelwrites (K109) |
| panel | PUT | `/api/admin/judges/{judgeId}` | adminUpdateJudge | Change who sits in a seat | bearerAuth, cookieAuth | PanelWritesController.adminUpdate | None | Diff-green | contract:panelwrites (K109) |
| panel | POST | `/api/admin/judges/bulk` | adminSaveJudgesBulk | Seat a whole panel | bearerAuth, cookieAuth | PanelWritesController.adminBulk | None | Diff-green | contract:panelwrites (K109) |
| panel | GET | `/api/admin/judges/summary` | adminJudgesSummary | Panel coverage across every category | bearerAuth, cookieAuth | PanelReadsController.adminSummary | None | Diff-green | contract:panelreads (K108) |
| panel | GET | `/api/judge/assignments` | judgeAssignments | Every panel seat this account holds | bearerAuth, cookieAuth | PanelJudgeController.assignments | None | Diff-green | contract:paneljudge (K110) |
| panel | GET | `/api/judge/competition/{competitionId}` | judgeCompetitionDetails | Competition detail for a judge | bearerAuth, cookieAuth | PanelJudgeController.details | None | Diff-green | contract:paneljudge (K110) |
| panel | PUT | `/api/judge/competition/{competitionId}/set` | judgeSetCompetition | Bind the judge session to a competition | bearerAuth, cookieAuth | PanelJudgeController.setCompetition | None | Diff-green | contract:paneljudge (K110) |
| panel | GET | `/api/judge/competitions` | judgeCompetitions | Competitions this judge is seated in | bearerAuth, cookieAuth | PanelJudgeController.competitions | None | Diff-green | contract:paneljudge (K110) |
| panel | GET | `/api/judge/judges` | judgePanel | The panel this judge sits on | bearerAuth, cookieAuth | PanelReadsController.judgePanel | None | Diff-green | contract:panelreads (K108) |
| panel | GET | `/api/judge/judges/summary` | judgePanelSummary | Panel coverage summary | bearerAuth, cookieAuth | PanelReadsController.judgeSummary | None | Diff-green | contract:panelreads (K108) |
| panel | GET | `/api/judge/teams/{teamId}/players` | judgeTeamPlayers | One team's athletes in a category | bearerAuth, cookieAuth | PanelJudgeController.teamPlayers | None | Diff-green | contract:paneljudge (K110) |
| panel | GET | `/api/public/judges` | publicJudges | The panel for a category | bearerAuth, cookieAuth | PanelReadsController.publicJudges | None | Diff-green | contract:panelreads (K108) |
| panel | GET | `/api/superadmin/judge-accounts` | superAdminSearchJudgeAccounts | Search registered judges | bearerAuth, cookieAuth | PanelReadsController.superAccounts | None | Diff-green | contract:panelreads (K108) |
| panel | GET | `/api/superadmin/judges` | superAdminGetJudges | The panel for a category | bearerAuth, cookieAuth | PanelReadsController.superJudges | None | Diff-green | contract:panelreads (K108) |
| panel | POST | `/api/superadmin/judges` | superAdminCreateJudge | Seat one judge | bearerAuth, cookieAuth | PanelWritesController.superCreate | None | Diff-green | contract:panelwrites (K109) |
| panel | DELETE | `/api/superadmin/judges/{judgeId}` | superAdminDeleteJudge | Empty a seat | bearerAuth, cookieAuth | PanelWritesController.superDelete | None | Diff-green | contract:panelwrites (K109) |
| panel | PUT | `/api/superadmin/judges/{judgeId}` | superAdminUpdateJudge | Change who sits in a seat | bearerAuth, cookieAuth | PanelWritesController.superUpdate | None | Diff-green | contract:panelwrites (K109) |
| panel | POST | `/api/superadmin/judges/bulk` | superAdminSaveJudgesBulk | Seat a whole panel | bearerAuth, cookieAuth | PanelWritesController.superBulk | None | Diff-green | contract:panelwrites (K109) |
| panel | GET | `/api/superadmin/judges/summary` | superAdminJudgesSummary | Panel coverage | bearerAuth, cookieAuth | PanelReadsController.superSummary | None | Diff-green | contract:panelreads (K108) |
| payment | GET | `/api/admin/transactions` | adminTransactions | Payments, filtered and paginated | bearerAuth, cookieAuth | TransactionsController.list | None | Diff-green | contract:txreads (K127) |
| payment | GET | `/api/admin/transactions/{transactionId}` | adminTransactionDetails | One payment | bearerAuth, cookieAuth | TransactionsController.details | None | Diff-green | contract:txreads (K127) |
| payment | GET | `/api/admin/transactions/summary` | adminPaymentSummary | Payment totals for a competition | bearerAuth, cookieAuth | TransactionsController.summary | None | Diff-green | contract:txreads (K127) |
| payment | POST | `/api/coaches/payments/create-order` | coachCreateOrder | Create the Razorpay order for a squad entry | bearerAuth, cookieAuth | CoachPaymentController.createOrder | None | Diff-green | contract:coachpay (K125) |
| payment | POST | `/api/coaches/payments/discount/redeem` | coachRedeemDiscount | Redeem a 100%-off discount code and final-submit the squad | bearerAuth, cookieAuth | CoachPaymentController.redeemDiscount | None | Diff-green | contract:coachpay (K125) |
| payment | POST | `/api/coaches/payments/discount/validate` | coachValidateDiscount | Price the entry with a discount code, without submitting | bearerAuth, cookieAuth | CoachPaymentController.validateDiscount | None | Diff-green | contract:coachpay (K125) |
| payment | POST | `/api/coaches/payments/resubmit` | coachResubmitPaidTeam | Submit a reopened team again when every player is already paid for | bearerAuth, cookieAuth | CoachPaymentController.resubmit | None | Diff-green | contract:coachpay (K125) |
| payment | POST | `/api/coaches/payments/verify-and-submit` | coachVerifyAndSubmit | Verify payment and final-submit the squad | bearerAuth, cookieAuth | CoachPaymentController.verify | None | Diff-green | contract:coachpay (K125) |
| payment | POST | `/api/public/payments/razorpay/webhook` | razorpayWebhookPublic | Razorpay webhook | none | RazorpayWebhookController.reconcile | None | Diff-green | contract:webhook (K126) |
| payment | POST | `/api/superadmin/players/payment/create` | superAdminCreatePlayerPayment | Create a per-athlete payment order | bearerAuth, cookieAuth | SuperAdminPlayersController.createOrder | None | Diff-green | contract:saplayerpay (K128) |
| payment | POST | `/api/superadmin/players/payment/verify` | superAdminVerifyPlayerPayment | Verify a per-athlete payment and add the athlete | bearerAuth, cookieAuth | SuperAdminPlayersController.verify | None | Diff-green | contract:saplayerpay (K128) |
| payment | GET | `/api/superadmin/transactions` | superAdminTransactions | All payments | bearerAuth, cookieAuth | TransactionsController.all | None | Diff-green | contract:txreads (K127) |
| payment | POST | `/api/webhooks/razorpay` | razorpayWebhook | Razorpay webhook (preferred path) | none | RazorpayWebhookController.reconcile | None | Diff-green | contract:webhook (K126) |
| platform | GET | `/api/csrf-token` | csrfToken | Issue a CSRF token | none |  | None | Not started |  |
| platform | GET | `/api/health` | health | Detailed health check | none |  | None | Not started |  |
| platform | GET | `/api/health-legacy` | healthLegacy | Legacy liveness string | none |  | None | Not started |  |
| platform | GET | `/api/health/live` | healthLive | Liveness probe | none |  | None | Not started |  |
| platform | GET | `/api/health/ping` | healthPing | Uptime ping | none |  | None | Not started |  |
| platform | GET | `/api/health/ready` | healthReady | Readiness probe | none |  | None | Not started |  |
| qualification | GET | `/api/admin/finals` | apiadminListFinals | Every final with its qualifiers and state | bearerAuth, cookieAuth | QualificationReadsController.adminList | None | Diff-green | contract:finalsreads (K136) |
| qualification | POST | `/api/admin/finals/{finalId}/draw` | apiadminDrawFinal | Record the physical lucky draw that breaks a tie at the cut-off | bearerAuth, cookieAuth | QualificationReadsController.adminDraw | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/admin/finals/{finalId}/finalize` | apiadminFinalizeFinal | Finalize one final | bearerAuth, cookieAuth | QualificationReadsController.adminFinalize | None | Diff-green | contract:finalsfinalize (K138) |
| qualification | POST | `/api/admin/finals/{finalId}/reinstate` | apiadminReinstateFinalist | Reinstate a withdrawn qualifier | bearerAuth, cookieAuth | QualificationReadsController.adminReinstate | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/admin/finals/{finalId}/withdraw` | apiadminWithdrawFinalist | Withdraw a qualifier (the next one moves up) | bearerAuth, cookieAuth | QualificationReadsController.adminWithdraw | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/admin/finals/finalize-all` | apiadminFinalizeAllFinals | Finalize every final that is ready: enter the qualifiers | bearerAuth, cookieAuth | QualificationReadsController.adminFinalizeAll | None | Diff-green | contract:finalsfinalize (K138) |
| qualification | POST | `/api/admin/finals/recompute` | apiadminRecomputeFinals | Recompute qualifiers from published Competition I scores (unfinalized finals only) | bearerAuth, cookieAuth | QualificationReadsController.adminRecompute | None | Diff-green | contract:finalsrecompute (K137) |
| qualification | GET | `/api/coaches/finals` | coachFinals | The coach’s players who qualified for Competition II / III | bearerAuth, cookieAuth | QualificationReadsController.coach | None | Diff-green | contract:finalsreads (K136) |
| qualification | GET | `/api/players/finals` | playerFinals | The player’s own qualification for Competition II / III | bearerAuth, cookieAuth | QualificationReadsController.player | None | Diff-green | contract:finalsreads (K136) |
| qualification | GET | `/api/public/finals` | publicFinals | Who qualified for each Competition II / III final | none | QualificationReadsController.publicFinals | None | Diff-green | contract:finalsreads (K136) |
| qualification | GET | `/api/superadmin/finals` | apisuperadminListFinals | Every final with its qualifiers and state | bearerAuth, cookieAuth | QualificationReadsController.superAdminList | None | Diff-green | contract:finalsreads (K136) |
| qualification | POST | `/api/superadmin/finals/{finalId}/draw` | apisuperadminDrawFinal | Record the physical lucky draw that breaks a tie at the cut-off | bearerAuth, cookieAuth | QualificationReadsController.superAdminDraw | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/superadmin/finals/{finalId}/finalize` | apisuperadminFinalizeFinal | Finalize one final | bearerAuth, cookieAuth | QualificationReadsController.superAdminFinalize | None | Diff-green | contract:finalsfinalize (K138) |
| qualification | POST | `/api/superadmin/finals/{finalId}/reinstate` | apisuperadminReinstateFinalist | Reinstate a withdrawn qualifier | bearerAuth, cookieAuth | QualificationReadsController.superAdminReinstate | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/superadmin/finals/{finalId}/reopen` | superadminReopenFinal | Reopen a finalized final (Super Admin only) | bearerAuth, cookieAuth | QualificationReadsController.superAdminReopen | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/superadmin/finals/{finalId}/withdraw` | apisuperadminWithdrawFinalist | Withdraw a qualifier (the next one moves up) | bearerAuth, cookieAuth | QualificationReadsController.superAdminWithdraw | None | Diff-green | contract:finalsactions (K139) |
| qualification | POST | `/api/superadmin/finals/finalize-all` | apisuperadminFinalizeAllFinals | Finalize every final that is ready: enter the qualifiers | bearerAuth, cookieAuth | QualificationReadsController.superAdminFinalizeAll | None | Diff-green | contract:finalsfinalize (K138) |
| qualification | POST | `/api/superadmin/finals/recompute` | apisuperadminRecomputeFinals | Recompute qualifiers from published Competition I scores (unfinalized finals only) | bearerAuth, cookieAuth | QualificationReadsController.superAdminRecompute | None | Diff-green | contract:finalsrecompute (K137) |
| registration | GET | `/api/admin/players` | adminListPlayers | Athletes entered in the competition, filtered and paginated | bearerAuth, cookieAuth | AdminPlayersController.list | None | Diff-green | contract:adminroster (K103) |
| registration | GET | `/api/admin/players/{playerId}` | adminPlayerDetails | Athlete detail with scores | bearerAuth, cookieAuth | AdminPlayersController.details | None | Diff-green | contract:adminroster (K103) |
| registration | PUT | `/api/admin/players/{playerId}/status` | adminUpdatePlayerStatus | Activate or deactivate an athlete | bearerAuth, cookieAuth | AdminPlayersController.status | None | Diff-green | contract:adminroster (K103) |
| registration | PUT | `/api/admin/players/{playerId}/team` | adminAssignPlayerTeam | Move an athlete to a team | bearerAuth, cookieAuth | AdminPlayersController.assign | None | Diff-green | contract:adminroster (K103) |
| registration | GET | `/api/admin/teams` | adminListTeams | Entered teams, filtered and paginated | bearerAuth, cookieAuth | TeamAdminController.adminTeams | None | Diff-green | contract:adminroster (K103) |
| registration | GET | `/api/admin/teams/{teamId}` | adminTeamDetails | Team detail | bearerAuth, cookieAuth | TeamAdminController.adminTeam | None | Diff-green | contract:adminroster (K103) |
| registration | PUT | `/api/admin/teams/{teamId}/approve` | adminApproveTeam | Approve a team | bearerAuth, cookieAuth | TeamAdminController.approve | None | Diff-green | contract:adminroster (K103) |
| registration | PUT | `/api/admin/teams/{teamId}/reject` | adminRejectTeam | Reject a team | bearerAuth, cookieAuth | TeamAdminController.reject | None | Diff-green | contract:adminroster (K103) |
| registration | GET | `/api/admin/teams/submitted` | adminSubmittedTeams | Submitted teams with per-athlete scoring state | bearerAuth, cookieAuth | SubmittedTeamsController.admin | None | Diff-green | contract:submitted (K104) |
| registration | POST | `/api/coaches/add-player` | coachAddPlayer | Add an athlete to a squad place | bearerAuth, cookieAuth | SquadController.addPlayer | None | Diff-green | contract:squad (K101) |
| registration | GET | `/api/coaches/dashboard` | coachDashboard | Squad dashboard | bearerAuth, cookieAuth | SquadController.dashboard | None | Diff-green | contract:coachboard (K102) |
| walkin | POST | `/api/coaches/paper-form/draft/{draftId}/submit` | paperFormSubmit | Register and enter every player | bearerAuth, cookieAuth | PaperFormController.submit | None | Diff-green | contract:walkinpaper (K119) |
| registration | POST | `/api/coaches/players` | coachRegisterPlayer | Register a player with no email onto this coach’s team | bearerAuth, cookieAuth | SquadController.registerPlayer | None | Diff-green | contract:coachboard (K102) |
| registration | DELETE | `/api/coaches/remove-player/{playerId}` | coachRemovePlayer | Remove an athlete from the squad | bearerAuth, cookieAuth | SquadController.removePlayer | None | Diff-green | contract:squad (K101) |
| registration | GET | `/api/coaches/search-players` | coachSearchPlayers | Find registered athletes to add to a squad | bearerAuth, cookieAuth | SquadController.search | None | Diff-green | contract:squad (K101) |
| registration | POST | `/api/coaches/team/{teamId}/register-competition` | coachRegisterTeam | Enter a team in a competition | bearerAuth, cookieAuth | SquadController.register | None | Diff-green | contract:squad (K101) |
| registration | POST | `/api/competitions/{competitionId}/register` | competitionRegisterTeam | Enter a team | bearerAuth, cookieAuth | EntryController.register | None | Diff-green | contract:entries (K100) |
| registration | DELETE | `/api/competitions/{competitionId}/register/{teamId}` | competitionUnregisterTeam | Withdraw a team | bearerAuth, cookieAuth | EntryController.unregister | None | Diff-green | contract:entries (K100) |
| registration | GET | `/api/competitions/{competitionId}/registrations` | competitionRegistrations | Entries in a competition, paginated | bearerAuth, cookieAuth | EntryController.list | None | Diff-green | contract:entries (K100) |
| registration | GET | `/api/competitions/{competitionId}/teams/{teamId}` | competitionTeamRegistration | One team's entry detail | bearerAuth, cookieAuth | EntryController.teamRegistration | None | Diff-green | contract:entries (K100) |
| registration | POST | `/api/competitions/{competitionId}/teams/{teamId}/players` | competitionAddPlayer | Add an athlete to an entry | bearerAuth, cookieAuth | EntryController.addPlayer | None | Diff-green | contract:entries (K100) |
| registration | DELETE | `/api/competitions/{competitionId}/teams/{teamId}/players/{playerId}` | competitionRemovePlayer | Remove an athlete from an entry | bearerAuth, cookieAuth | EntryController.removePlayer | None | Diff-green | contract:entries (K100) |
| registration | GET | `/api/players/team` | playerTeam | The athlete's team in the current competition | bearerAuth, cookieAuth | RoleTeamController.playerTeam | None | Diff-green | contract:playerteams (K105) |
| registration | POST | `/api/players/team/join` | playerJoinTeam | Join a team | bearerAuth, cookieAuth | RoleTeamController.join | None | Diff-green | contract:playerteams (K105) |
| registration | GET | `/api/players/teams` | playerAvailableTeams | Teams an athlete may join | bearerAuth, cookieAuth | RoleTeamController.available | None | Diff-green | contract:playerteams (K105) |
| registration | GET | `/api/public/submitted-teams` | publicSubmittedTeams | Submitted teams | bearerAuth, cookieAuth | SubmittedTeamsController.scoring | None | Diff-green | contract:submitted (K104) |
| registration | GET | `/api/superadmin/fix/entries/{competitionId}` | saEntryTeams | Teams entered in a meet | bearerAuth, cookieAuth | EntriesAdminController.teams | None | Diff-green | contract:entriesadmin (K106) |
| registration | GET | `/api/superadmin/fix/entries/{competitionId}/{teamId}` | saEntry | One team’s entry: players, payment, paid entries | bearerAuth, cookieAuth | EntriesAdminController.entry | None | Diff-green | contract:entriesadmin (K106) |
| registration | POST | `/api/superadmin/fix/entries/{competitionId}/{teamId}/money` | saEntryMoney | Record money that moved outside the app (cash, bank, refund) | bearerAuth, cookieAuth | EntriesAdminController.money | None | Diff-green | contract:entriesadmin (K106) |
| registration | POST | `/api/superadmin/fix/entries/{competitionId}/{teamId}/players` | saEntryAddPlayer | Add an athlete to the squad (COP age rule and squad size apply unless overridden) | bearerAuth, cookieAuth | EntriesAdminController.addPlayer | None | Diff-green | contract:entriesadmin (K106) |
| registration | PUT | `/api/superadmin/fix/entries/{competitionId}/{teamId}/players/{playerId}` | saEntryUpdatePlayer | Change an athlete’s age group, gender or apparatus | bearerAuth, cookieAuth | EntriesAdminController.updatePlayer | None | Diff-green | contract:entriesadmin (K106) |
| registration | POST | `/api/superadmin/fix/entries/{competitionId}/{teamId}/players/{playerId}/remove` | saEntryRemovePlayer | Remove an athlete from the squad (a paid entry is not refunded) | bearerAuth, cookieAuth | EntriesAdminController.removePlayer | None | Diff-green | contract:entriesadmin (K106) |
| registration | POST | `/api/superadmin/fix/entries/{competitionId}/{teamId}/status` | saEntryStatus | Correct submitted / payment status (unsubmitting a paid team records its players as paid) | bearerAuth, cookieAuth | EntriesAdminController.status | None | Diff-green | contract:entriesadmin (K106) |
| registration | POST | `/api/superadmin/player-teams/players/{playerId}/remove-entries` | saPlayerTeamsRemoveEntries | Remove a player’s entries at a level | bearerAuth, cookieAuth | PlayerTeamsAdminController.removeEntries | None | Diff-green | contract:playerteamsadmin (K107) |
| registration | GET | `/api/superadmin/submitted-teams` | superAdminSubmittedTeamsAlias | Submitted teams (alias) | bearerAuth, cookieAuth | SubmittedTeamsController.superAdminAlias | None | Diff-green | contract:submitted (K104) |
| registration | GET | `/api/superadmin/teams/submitted` | superAdminSubmittedTeams | Submitted teams | bearerAuth, cookieAuth | SubmittedTeamsController.superAdmin | None | Diff-green | contract:submitted (K104) |
| registration | DELETE | `/api/teams/{id}/players` | teamRemovePlayer | Remove an athlete from a team | bearerAuth, cookieAuth | TeamController.removePlayer | None | Diff-green | contract:playerteams (K105) |
| registration | POST | `/api/teams/{id}/players` | teamAddPlayer | Add an athlete to a team | bearerAuth, cookieAuth | TeamController.addPlayer | None | Diff-green | contract:playerteams (K105) |
| results | GET | `/api/admin/rankings/individual` | adminIndividualRankings | Individual rankings | bearerAuth, cookieAuth | RankingsController.adminIndividual | None | Diff-green | contract:rankings (K140) |
| results | GET | `/api/admin/rankings/team` | adminTeamRankings | Team rankings | bearerAuth, cookieAuth | RankingsController.adminTeam | None | Diff-green | contract:rankings (K140) |
| results | GET | `/api/admin/scores/team-rankings` | adminTeamRankingsAlias | Team rankings (alias) | bearerAuth, cookieAuth | RankingsController.adminTeamAlias | None | Diff-green | contract:rankings (K140) |
| results | DELETE | `/api/admin/tie-break/draws` | adminClearTieBreakDraw | Remove a recorded lucky draw | bearerAuth, cookieAuth | TieBreakDrawsController.adminClear | None | Diff-green | contract:tiebreak (K141) |
| results | POST | `/api/admin/tie-break/draws` | adminRecordTieBreakDraw | Record the lucky draw for one tied group | bearerAuth, cookieAuth | TieBreakDrawsController.adminRecord | None | Diff-green | contract:tiebreak (K141) |
| results | GET | `/api/public/competitions` | publicCompetitions | Competitions for the public site | none | PublicBoardController.competitions | None | Diff-green | contract:publicboard (K142) |
| results | GET | `/api/public/cop-rules` | publicCopRules | The COP scoring constants | none | PublicBoardController.copRules | None | Diff-green | contract:publicboard (K142) |
| results | GET | `/api/public/team-championship` | publicTeamChampionship | Team Championship standing for one category | none | PublicBoardController.teamChampionship | None | Diff-green | contract:publicboard (K142) |
| results | GET | `/api/public/teams` | publicTeams | Submitted teams for the public score filters | none | PublicBoardController.teams | None | Diff-green | contract:publicboard (K142) |
| results | GET | `/api/superadmin/scores/team-rankings` | superAdminTeamRankings | Team rankings | bearerAuth, cookieAuth | RankingsController.superAdminTeam | None | Diff-green | contract:rankings (K140) |
| results | DELETE | `/api/superadmin/tie-break/draws` | superAdminClearTieBreakDraw | Remove a recorded lucky draw | bearerAuth, cookieAuth | TieBreakDrawsController.superAdminClear | None | Diff-green | contract:tiebreak (K141) |
| results | POST | `/api/superadmin/tie-break/draws` | superAdminRecordTieBreakDraw | Record the lucky draw for one tied group | bearerAuth, cookieAuth | TieBreakDrawsController.superAdminRecord | None | Diff-green | contract:tiebreak (K141) |
| runningorder | GET | `/api/admin/lots` | adminGetLots | The running order for a category | bearerAuth, cookieAuth | RunningOrderController.adminGet | None | Diff-green | contract:lots (K129) |
| runningorder | POST | `/api/admin/lots/draw` | adminDrawLots | Draw lots | bearerAuth, cookieAuth | RunningOrderController.adminDraw | None | Diff-green | contract:lots (K129) |
| runningorder | PUT | `/api/admin/lots/players` | adminSetPlayerOrder | Set one team's athlete order | bearerAuth, cookieAuth | RunningOrderController.adminPlayers | None | Diff-green | contract:lots (K129) |
| runningorder | PUT | `/api/admin/lots/teams` | adminSetTeamOrder | Set the team running order | bearerAuth, cookieAuth | RunningOrderController.adminTeams | None | Diff-green | contract:lots (K129) |
| runningorder | GET | `/api/judge/lots` | judgeGetLots | Read the running order | bearerAuth, cookieAuth | RunningOrderController.judgeGet | None | Diff-green | contract:lots (K129) |
| runningorder | PUT | `/api/judge/lots/players` | judgeSetPlayerOrder | Re-sequence one team's athletes | bearerAuth, cookieAuth | RunningOrderController.judgePlayers | None | Diff-green | contract:lots (K129) |
| runningorder | PUT | `/api/judge/lots/teams` | judgeSetTeamOrder | Re-sequence the teams | bearerAuth, cookieAuth | RunningOrderController.judgeTeams | None | Diff-green | contract:lots (K129) |
| runningorder | GET | `/api/superadmin/lots` | superAdminGetLots | Running order | bearerAuth, cookieAuth | RunningOrderController.superAdminGet | None | Diff-green | contract:lots (K129) |
| runningorder | POST | `/api/superadmin/lots/draw` | superAdminDrawLots | Draw lots | bearerAuth, cookieAuth | RunningOrderController.superAdminDraw | None | Diff-green | contract:lots (K129) |
| runningorder | PUT | `/api/superadmin/lots/players` | superAdminSetPlayerOrder | Set one team's athlete order | bearerAuth, cookieAuth | RunningOrderController.superAdminPlayers | None | Diff-green | contract:lots (K129) |
| runningorder | PUT | `/api/superadmin/lots/teams` | superAdminSetTeamOrder | Set the team order | bearerAuth, cookieAuth | RunningOrderController.superAdminTeams | None | Diff-green | contract:lots (K129) |
| scoring | PUT | `/api/admin/scores/{scoreId}/players/{playerId}/restore-edits` | apiadminRestoreSlipEdits | Give the judges their Edit My Score allowance (3) back on one athlete. No mark changes. | bearerAuth, cookieAuth | ScoreLocksController.adminRestore | None | Diff-green | contract:scorelocks (K131) |
| scoring | PUT | `/api/admin/scores/{scoreId}/players/{playerId}/unlock` | adminUnlockPlayerForJudges | Reopen one athlete for the judges | bearerAuth, cookieAuth | ScoreLocksController.adminUnlockAthlete | None | Diff-green | contract:scorelocks (K131) |
| scoring | PUT | `/api/admin/scores/{scoreId}/unlock` | adminUnlockScore | Unlock one score sheet for correction | bearerAuth, cookieAuth | ScoreLocksController.adminUnlock | None | Diff-green | contract:scorelocks (K131) |
| scoring | GET | `/api/admin/scores/individual` | adminIndividualScores | Athlete-by-athlete scores for a category | bearerAuth, cookieAuth | ScoreReadsController.adminIndividual | None | Diff-green | contract:scorereads (K130) |
| scoring | PUT | `/api/admin/scores/lock` | adminLockScores | Lock every score sheet in an age group | bearerAuth, cookieAuth | ScoreLocksController.adminLock | None | Diff-green | contract:scorelocks (K131) |
| scoring | POST | `/api/admin/scores/recalculate` | adminRecalculateScores | Recompute every score in an age group | bearerAuth, cookieAuth | ScoreLocksController.adminRecalculate | None | Diff-green | contract:scorerecalc (K132) |
| scoring | POST | `/api/admin/scores/save` | adminSaveScores | Write a judge slip or a whole score sheet | bearerAuth, cookieAuth | ScoreSavesController.adminSave | None | Diff-green | contract:scoresave (K133) |
| scoring | GET | `/api/admin/scores/team` | adminTeamScores | Team-by-team scores for a category | bearerAuth, cookieAuth | ScoreReadsController.adminTeam | None | Diff-green | contract:scorereads (K130) |
| scoring | GET | `/api/coaches/paper-form/draft/{draftId}/slip` | paperFormSlip | Player IDs for the registered players | bearerAuth, cookieAuth | PaperFormController.slip | None | Diff-green | contract:walkinpaper (K119) |
| scoring | PUT | `/api/judge/scores/{scoreId}/players/{playerId}/restore-edits` | judgeRestoreSlipEdits | Senior Judge gives one seat (their own included) its Edit My Score allowance (3) back on one athlete, once used up. | bearerAuth, cookieAuth | ScoreLocksController.seniorRestore | None | Diff-green | contract:scorelocks (K131) |
| scoring | POST | `/api/judge/scores/save` | judgeSaveScores | Write a slip or a score sheet (shared handler) | bearerAuth, cookieAuth | ScoreSavesController.judgeSave | None | Diff-green | contract:scoresave (K133) |
| scoring | GET | `/api/judge/scores/team` | judgeTeamScores | Team scores (Scorer interface) | bearerAuth, cookieAuth | ScoreReadsController.judgeTeam | None | Diff-green | contract:scorereads (K130) |
| scoring | POST | `/api/public/save-score` | publicSaveScore | Write a judge slip | bearerAuth, cookieAuth | ScoreSavesController.publicSave | None | Diff-green | contract:scoresave (K133) |
| scoring | GET | `/api/public/scores` | publicScores | Published results | none | ScoreReadsController.publicScores | None | Diff-green | contract:scorepublic (K135) |
| scoring | GET | `/api/superadmin/fix/scores` | saListScores | Score sheets to correct | bearerAuth, cookieAuth | ScoreCorrectionsController.list | None | Diff-green | contract:scorefix (K134) |
| scoring | POST | `/api/superadmin/fix/scores/{scoreId}/players/{playerId}/unlock` | saUnlockForJudges | Unlock one athlete for the judges (clears Final Submit) | bearerAuth, cookieAuth | ScoreCorrectionsController.unlock | None | Diff-green | contract:scorefix (K134) |
| scoring | POST | `/api/superadmin/fix/scores/{scoreId}/rows/{rowId}` | saCorrectScore | Correct one athlete’s marks, time or deductions (totals recomputed) | bearerAuth, cookieAuth | ScoreCorrectionsController.correct | None | Diff-green | contract:scorefix (K134) |
| scoring | PUT | `/api/superadmin/scores/{scoreId}/lock` | superAdminLockScore | Lock a score sheet | bearerAuth, cookieAuth | ScoreLocksController.superLock | None | Diff-green | contract:scorelocks (K131) |
| scoring | PUT | `/api/superadmin/scores/{scoreId}/players/{playerId}/restore-edits` | apisuperadminRestoreSlipEdits | Give the judges their Edit My Score allowance (3) back on one athlete. No mark changes. | bearerAuth, cookieAuth | ScoreLocksController.superRestore | None | Diff-green | contract:scorelocks (K131) |
| scoring | PUT | `/api/superadmin/scores/{scoreId}/players/{playerId}/unlock` | superAdminUnlockPlayerForJudges | Reopen one athlete for the judges | bearerAuth, cookieAuth | ScoreLocksController.superUnlockAthlete | None | Diff-green | contract:scorelocks (K131) |
| scoring | PUT | `/api/superadmin/scores/{scoreId}/unlock` | superAdminUnlockScore | Unlock a score sheet | bearerAuth, cookieAuth | ScoreLocksController.superUnlock | None | Diff-green | contract:scorelocks (K131) |
| scoring | GET | `/api/superadmin/scores/individual` | superAdminIndividualScores | Individual scores | bearerAuth, cookieAuth | ScoreReadsController.superAdminIndividual | None | Diff-green | contract:scorereads (K130) |
| scoring | POST | `/api/superadmin/scores/recalculate` | superAdminRecalculateScores | Recompute an age group | bearerAuth, cookieAuth | ScoreLocksController.superRecalculate | None | Diff-green | contract:scorerecalc (K132) |
| scoring | POST | `/api/superadmin/scores/save` | superAdminSaveScores | Write a slip or a score sheet | bearerAuth, cookieAuth | ScoreSavesController.superSave | None | Diff-green | contract:scoresave (K133) |
| scoring | GET | `/api/superadmin/scores/team` | superAdminTeamScores | Team scores | bearerAuth, cookieAuth | ScoreReadsController.superAdminTeam | None | Diff-green | contract:scorereads (K130) |
| stats | GET | `/api/stats/coach` | statsCoach | Published performances of every athlete on the coach's teams | bearerAuth, cookieAuth | StatsController.coach | None | Diff-green | contract:statsboard (K143) |
| stats | GET | `/api/stats/judge` | statsJudge | The signed-in judge's marking pattern | bearerAuth, cookieAuth |  | None | Not started |  |
| stats | GET | `/api/stats/judge-fairness` | statsJudgeFairness | Judge × team leans for a meet | bearerAuth, cookieAuth |  | None | Not started |  |
| stats | GET | `/api/stats/player` | statsPlayer | The signed-in player's published performances | bearerAuth, cookieAuth | StatsController.player | None | Diff-green | contract:statsboard (K143) |
| team | POST | `/api/coaches/team` | coachCreateTeam | Create a team | bearerAuth, cookieAuth | RoleTeamController.create | None | Diff-green | contract:teams (K87) |
| team | GET | `/api/coaches/teams` | coachTeams | Own teams | bearerAuth, cookieAuth | RoleTeamController.list | None | Diff-green | contract:teams (K87) |
| team | GET | `/api/players/team/level` | playerTeamAtLevel | The player’s team at one competition level (final per level) | bearerAuth, cookieAuth | RoleTeamController.atLevel | None | Diff-green | contract:teams (K87) |
| team | GET | `/api/superadmin/fix/teams` | saSearchTeams | Find teams by name or coach | bearerAuth, cookieAuth | TeamAdminController.search | None | Diff-green | contract:teamadmin (K88) |
| team | GET | `/api/superadmin/fix/teams/{teamId}` | saTeamDetail | A team with its coaches, players and entries | bearerAuth, cookieAuth | TeamAdminController.detail | None | Diff-green | contract:teamadmin (K88) |
| team | PUT | `/api/superadmin/fix/teams/{teamId}` | saRenameTeam | Rename a team | bearerAuth, cookieAuth | TeamAdminController.rename | None | Diff-green | contract:teamadmin (K88) |
| team | POST | `/api/superadmin/fix/teams/{teamId}/change-coach` | saChangeCoach | Give the team a new main coach | bearerAuth, cookieAuth | TeamAdminController.changeCoach | None | Diff-green | contract:teamadmin (K88) |
| team | POST | `/api/superadmin/fix/teams/{teamId}/co-coaches/{coachId}/remove` | saRemoveCoCoach | Remove a co-coach | bearerAuth, cookieAuth | TeamAdminController.removeCoCoach | None | Diff-green | contract:teamadmin (K88) |
| team | POST | `/api/superadmin/fix/teams/{teamId}/delete` | saDeleteTeam | Delete (hide) a team | bearerAuth, cookieAuth | TeamAdminController.delete | None | Diff-green | contract:teamadmin (K88) |
| team | POST | `/api/superadmin/fix/teams/{teamId}/restore` | saRestoreTeam | Restore a deleted team | bearerAuth, cookieAuth | TeamAdminController.restore | None | Diff-green | contract:teamadmin (K88) |
| team | GET | `/api/superadmin/teams` | superAdminListTeams | All teams | bearerAuth, cookieAuth | TeamAdminController.listTeams | None | Diff-green | contract:teamadmin (K89) |
| team | DELETE | `/api/superadmin/teams/{teamId}` | superAdminDeleteTeam | Delete a team | bearerAuth, cookieAuth | TeamAdminController.hideTeam | None | Diff-green | contract:teamadmin (K89) |
| team | GET | `/api/superadmin/teams/{teamId}` | superAdminTeamDetails | Team detail | bearerAuth, cookieAuth | TeamAdminController.teamDetails | None | Diff-green | contract:teamadmin (K89) |
| team | GET | `/api/teams` | listTeams | The calling coach's teams | bearerAuth, cookieAuth | TeamController.list | None | Diff-green | contract:teams (K86) |
| team | POST | `/api/teams` | createTeam | Create a team | bearerAuth, cookieAuth | TeamController.create | None | Diff-green | contract:teams (K86) |
| team | DELETE | `/api/teams/{id}` | deleteTeam | Delete a team | bearerAuth, cookieAuth | TeamController.delete | None | Diff-green | contract:teams (K86) |
| team | GET | `/api/teams/{id}` | getTeam | Team detail with roster | bearerAuth, cookieAuth | TeamController.get | None | Diff-green | contract:teams (K86) |
| team | PUT | `/api/teams/{id}` | updateTeam | Update a team | bearerAuth, cookieAuth | TeamController.update | None | Diff-green | contract:teams (K86) |
| team | GET | `/api/teams/{id}/stats` | teamStats | Team statistics | bearerAuth, cookieAuth | TeamController.stats | None | Diff-green | contract:teams (K86) |
| walkin | GET | `/api/desk/coaches` | deskFindCoach | Find returning coaches by name, email, phone or team name | bearerAuth, cookieAuth | WalkInCoachController.findCoach | None | Diff-green | contract:walkincoach (K111) |
| walkin | POST | `/api/desk/coaches` | deskCreateCoach | Create a coach account at the desk | bearerAuth, cookieAuth | WalkInCoachController.createCoach | None | Diff-green | contract:walkincoach (K111) |
| walkin | GET | `/api/desk/coaches/{coachId}/player-default-password` | deskGetCoachDefaultPassword | The coach’s default player password, for the coach to read at the desk | bearerAuth, cookieAuth | WalkInCoachController.getDefaultPassword | None | Diff-green | contract:walkincoach (K111) |
| walkin | PUT | `/api/desk/coaches/{coachId}/player-default-password` | deskSetCoachDefaultPassword | Set a returning coach’s default player password | bearerAuth, cookieAuth | WalkInCoachController.setDefaultPassword | None | Diff-green | contract:walkincoach (K111) |
| walkin | POST | `/api/desk/coaches/{coachId}/team` | deskEnsureTeam | Create the coach’s team unless they have one | bearerAuth, cookieAuth | WalkInCoachController.ensureTeam | None | Diff-green | contract:walkincoach (K111) |
| walkin | GET | `/api/desk/drafts` | deskListDrafts | Unfinished walk-in forms at a meet | bearerAuth, cookieAuth | WalkInFormsController.listDrafts | None | Diff-green | contract:walkinteams (K112) |
| walkin | POST | `/api/desk/drafts` | deskOpenDraft | Enter the coach’s team in the meet and open (or resume) a form | bearerAuth, cookieAuth | WalkInFormsController.openDraft | None | Diff-green | contract:walkinview (K113) |
| walkin | DELETE | `/api/desk/drafts/{draftId}` | deskCancelDraft | Discard a form nobody was registered from | bearerAuth, cookieAuth | WalkInFormsController.cancelDraft | None | Diff-green | contract:walkinteams (K112) |
| walkin | GET | `/api/desk/drafts/{draftId}` | deskGetDraft | A form with each row’s age, eligible groups and issues | bearerAuth, cookieAuth | WalkInFormsController.getDraft | None | Diff-green | contract:walkinview (K113) |
| walkin | POST | `/api/desk/drafts/{draftId}/excel` | deskImportExcel | Add a filled template’s players to the form for review | bearerAuth, cookieAuth | WalkInFormsController.importExcel | None | Diff-green | contract:walkinexcel (K122) |
| walkin | POST | `/api/desk/drafts/{draftId}/payment/discount` | deskDiscountRedeem | Submit the entry with the discount code | bearerAuth, cookieAuth | WalkInFormsController.redeemDiscount | None | Diff-green | contract:walkinpay (K117) |
| walkin | POST | `/api/desk/drafts/{draftId}/payment/discount/quote` | deskDiscountQuote | Price the entry with the discount code | bearerAuth, cookieAuth | WalkInFormsController.quoteDiscount | None | Diff-green | contract:walkinpay (K117) |
| walkin | POST | `/api/desk/drafts/{draftId}/payment/order` | deskPaymentOrder | Razorpay order for the coach’s entry | bearerAuth, cookieAuth | WalkInFormsController.createPaymentOrder | None | Diff-green | contract:walkinrzp (K118) |
| walkin | POST | `/api/desk/drafts/{draftId}/payment/resubmit` | deskResubmitPaid | Submit a reopened team whose players are all paid for (nothing to charge) | bearerAuth, cookieAuth | WalkInFormsController.resubmitPaid | None | Diff-green | contract:walkinpay (K117) |
| walkin | POST | `/api/desk/drafts/{draftId}/payment/verify` | deskPaymentVerify | Verify the checkout and submit the team | bearerAuth, cookieAuth | WalkInFormsController.verifyPayment | None | Diff-green | contract:walkinrzp (K118) |
| walkin | PUT | `/api/desk/drafts/{draftId}/rows` | deskSaveRows | Save the review grid | bearerAuth, cookieAuth | WalkInFormsController.saveRows | None | Diff-green | contract:walkinsave (K114) |
| walkin | POST | `/api/desk/drafts/{draftId}/scan` | deskScanPage | Read one photographed page into the form | bearerAuth, cookieAuth | WalkInFormsController.scanPage | None | Diff-green | contract:walkinscan (K123) |
| walkin | GET | `/api/desk/drafts/{draftId}/slip` | deskSlip | The slip to hand the coach: Player IDs and payment | bearerAuth, cookieAuth | WalkInFormsController.slip | None | Diff-green | contract:walkinslip (K116) |
| walkin | POST | `/api/desk/drafts/{draftId}/submit` | deskSubmit | Create and enter every player (resumable) | bearerAuth, cookieAuth | WalkInFormsController.submit | None | Diff-green | contract:walkinsubmit (K115) |
| walkin | GET | `/api/desk/excel-template` | deskExcelTemplate | The walk-in Excel template (.xlsx): Coach, Players and Read me sheets | bearerAuth, cookieAuth | WalkInFormsController.excelTemplate | None | Diff-green | contract:walkinexcel (K122) |
| walkin | POST | `/api/desk/excel/parse` | deskParseExcel | Read a filled template without saving anything | bearerAuth, cookieAuth | WalkInFormsController.parseExcel | None | Diff-green | contract:walkinexcel (K122) |
| walkin | GET | `/api/desk/form` | deskFormPdf | The printable walk-in form (A4 PDF) — one form for every competition | bearerAuth, cookieAuth | WalkInFormsController.formPdf | None | Diff-green | contract:walkinpdf (K121) |
| walkin | GET | `/api/desk/meets` | deskOpenMeets | Meets whose fee window is open now | bearerAuth, cookieAuth | WalkInCoachController.meets | None | Diff-green | contract:walkincoach (K111) |
| walkin | GET | `/api/desk/ocr/status` | deskOcrStatus | Is the form reader configured and answering? | bearerAuth, cookieAuth | WalkInCoachController.ocrStatus | None | Diff-green | contract:walkinocr (K120) |
| walkin | GET | `/api/desk/teams/status` | deskTeamStatus | Is the coach’s team entered / submitted / paid at this meet? | bearerAuth, cookieAuth | WalkInFormsController.teamStatus | None | Diff-green | contract:walkinteams (K112) |
| walkin | POST | `/api/desk/teams/unlock` | deskUnlockTeam | Unlock a submitted team so players can be added | bearerAuth, cookieAuth | WalkInFormsController.unlockTeam | None | Diff-green | contract:walkinteams (K112) |
