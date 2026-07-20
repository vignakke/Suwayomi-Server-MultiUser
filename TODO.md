# Multi-user MVP Work

## Current

- [x] Add account, invitation, and session schema.
- [x] Implement password hashing and rotating sessions.
- [x] Replace the hard-coded `Admin(1)` identity with database-backed users.
- [x] Add invitation and account administration GraphQL operations.
- [x] Add per-user library, chapter state, and category schema.
- [x] Scope category GraphQL queries, mutations, metadata, memberships, filters, and personal DataLoaders.
- [x] Add administrator-controlled extension publication.
- [x] Adapt the WebUI for registration, login, and administration in `/var/home/manwhaslayer/Documents/GitHub/Suwayomi-WebUI`.
- [x] Validate migration on a copy of the current H2 database.
- [x] Configure the named tunnel for `mihon.stakestats.bet` after verification.

## Known Debt

- [x] **Task 6:** Replace every user-facing global category query, mutation, loader, count, metadata, and membership path with tenant-owned category state.
- [x] Make virtual-category filtering match every canonical GraphQL filter operator.
- [x] Restrict category cursor ordering to one field plus the ID tie-breaker.
- [x] Invalidate every tenant-keyed loader after personal-state mutations.
- [x] Finish set-based category and manga DataLoader batching and add query-count tests.
- [x] Make Apollo session initialization, operation reservation, cleanup, and disconnect atomic.
- [x] Lock library insertion against concurrent default-category replacement.
- [x] Restore the shared ApplicationTest database before each legacy test to prevent cross-test database contamination.
- Legacy global profile columns remain during the rollback window.
- Existing backup format does not export non-admin profiles.
- REST and OPDS are not tenant-aware and must remain restricted.
- Normal users cannot download chapters or configure trackers in the MVP.
- Refresh tokens remain stored in JavaScript-accessible storage until the backend HttpOnly cookie flow is implemented.
- Six-character passwords are accepted by owner request; raise the minimum before broad public registration.
- The WebUI has no automated test framework; typecheck, lint, format, build, and runtime API flows are verified manually.
- Production rollback database: `backups/database.before_multiuser_cutover_2026-07-20_02-05.mv.db`.
- Scheduled library updates, download restoration, SyncYomi, and KOReader background tasks are disabled until tenant-aware implementations exist.
# Deferred MVP Work

- Implement tenant-aware backup import/export and scheduling. Legacy profile backups are disabled in multi-user mode.
