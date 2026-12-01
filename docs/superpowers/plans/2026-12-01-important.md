# Important mail implementation plan

**Goal:** Let the user manually mark/unmark cached email as Important independently of pinning, across Gmail and Yahoo.
**Architecture:** Local per-message flag in Room with additive v4→v5 migration; exact-message queue/count and account filtering. Maintain the flag on refresh; do not change provider labels or require provider credentials.
**Tech stack:** Kotlin / Compose / Room / SQLite, existing Android CI.
**Constraints:** No change to Google/Yahoo authorization or cloud labels; exclude Trash/Spam from the Important queue. Regular policy Auto-Clean must skip important mail, even when already queued; explicit manual operations remain available.

- [x] Test migration and SQL with old cached mail, multiple accounts, archived mail, spam, trash, mark/unmark and clean candidates. Add Android Room migration/refresh test.
- [x] Test AutoCleaner protection and cancellation of previously planned cleanup.
- [x] Implement field, migrations, projections, DAO, repository counts/actions, policy and normal refresh preservation.
- [x] Implement accessible card flag, thread mark/unmark, selection actions and Important radar queue with account filter. Augment Android UI test with synthetic mail.
- [ ] Run Python tests, review diff, build/test/lint and device CI; publish signed release only once verified.
