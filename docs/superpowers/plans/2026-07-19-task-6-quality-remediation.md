# Task 6 Quality Remediation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close all Task 6 quality findings with portable tenant constraints, correct query/cache semantics, race-safe Apollo handling, and disabled legacy backup/global scheduling behavior.

**Architecture:** Establish database invariants first, then make repositories, loaders, and GraphQL reflect those invariants. Treat Apollo session transitions as atomic state-machine operations. Reject unsupported legacy backup behavior at every external boundary before side effects.

**Tech Stack:** Kotlin 2.4, Exposed, GraphQL Kotlin/Java, Javalin, coroutines/Flow, JUnit 5, MockK, H2, PostgreSQL 17, Gradle, ktlint.

---

### Task 1: Deterministic Test Database Isolation

**Files:**
- Modify: `server/src/test/kotlin/suwayomi/tachidesk/test/ApplicationTest.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/database/DBManager.kt` only if production/test configuration currently shares identifier quoting state
- Test: category/cache tests under `server/src/test/kotlin/suwayomi/tachidesk/`

- [ ] Add a failing regression test that starts an isolated H2 root, runs migrations through M0061, and queries `user_category.sort_order` without a quoted `order` mismatch.
- [ ] Run the affected category/cache classes and capture the current migration failure.
- [ ] Give every test database a unique root/name and reset Exposed database/config state between roots; do not alter historical migration SQL to tolerate inconsistent quoting.
- [ ] Re-run every category/cache test and verify none are skipped by setup failure.

### Task 2: Membership And Default-Assignment Constraints

**Files:**
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/database/migration/M0061_MultiUserState.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/UserCategoryMangaTable.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/manga/impl/user/UserCategories.kt`
- Modify: tenant library repository/service under `server/src/main/kotlin/suwayomi/tachidesk/manga/impl/user/`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/manga/model/table/MultiUserStateSchemaTest.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/manga/impl/user/UserCategoriesTest.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/database/PostgresMultiUserStateIntegrationTest.kt`

- [ ] Add RED tests proving cross-user/non-library membership is rejected, library deletion cascades membership, and category deletion cascades membership on H2 and PostgreSQL.
- [ ] Add RED concurrent add/remove tests and a library-add test that assigns only the tenant's real `isDefault` category.
- [ ] Add composite FKs `(user, category)` and `(user, manga)` to migration/runtime tables with `CASCADE`.
- [ ] Validate library membership and category ownership in the same transaction before insert.
- [ ] Insert `UserManga`, resolve the tenant's real default category, and insert membership atomically; leave membership empty when only virtual category `0` applies.
- [ ] Run focused H2 tests, then PostgreSQL membership tests.

### Task 3: Virtual Category Metadata Split

**Files:**
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/UserVirtualCategoryMetaTable.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/database/migration/M0061_MultiUserState.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/database/LegacyUserStateMigrator.kt`
- Modify: category metadata repository/loaders
- Test: schema, migrator, GraphQL category, and PostgreSQL integration tests

- [ ] Add RED tests for real-category FK enforcement, virtual `(user,key)` uniqueness, arbitrary/orphan ID rejection, and independent virtual/real metadata values.
- [ ] Add RED migration tests proving legacy default/virtual metadata lands in the virtual table while real category metadata retains its mapped real category.
- [ ] Add `user_virtual_category_meta(user_id,key,value)` and the missing real category composite FK.
- [ ] Route category `0` metadata exclusively to the virtual table and positive IDs exclusively through owned real categories.
- [ ] Update M0061 and `LegacyUserStateMigrator` idempotently; run H2 and PostgreSQL tests.

### Task 4: Unified Category Query Pipeline

**Files:**
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/queries/CategoryQuery.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/graphql/UserCategoryGraphqlTest.kt`

- [ ] Add RED cases for condition/filter inclusion and exclusion of ID `0`; ID/name/order/default sorting; first/last/offset; before/after; and pageInfo/totalCount.
- [ ] Materialize virtual and real `CategoryType` rows before applying all condition/filter/order/cursor/pagination operations.
- [ ] Use deterministic ID tie-breaking and derive edges/pageInfo/total from the final unified model.
- [ ] Run the complete category GraphQL test class.

### Task 5: Unread Count Semantics

**Files:**
- Modify: chapter/manga aggregate loader in `server/src/main/kotlin/suwayomi/tachidesk/graphql/dataLoaders/`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/graphql/UserReadingGraphqlTest.kt`

- [ ] Add a RED test with three shared chapters, one read state, one unread state, and one absent state; expect unread count `2` for that tenant and independent results for another tenant.
- [ ] Compute total shared chapters minus tenant `isRead = true` rows, without an inner join that removes absent rows.
- [ ] Run focused reading GraphQL tests.

### Task 6: Personal Cache Invalidation

**Files:**
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/dataLoaders/PersonalDataLoaderKey.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/types/MangaType.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/types/ChapterType.kt`
- Modify: relevant mutations
- Test: `server/src/test/kotlin/suwayomi/tachidesk/graphql/MultiUserCacheIsolationTest.kt`

- [ ] Add RED stale-cache tests that prime two users, mutate one, and assert all personal manga/chapter/category/meta/aggregate/list loaders refresh only that tenant.
- [ ] Enumerate every personal loader in the registry and clear its `PersonalDataLoaderKey` form.
- [ ] Traverse `MangaForIdsDataLoader` cache keys as personal keys and clear every list containing the changed manga ID.
- [ ] Run cache-isolation and mutation tests.

### Task 7: Set-Based Personal Loaders

**Files:**
- Modify: `CategoryDataLoader.kt`, category metadata loader, `MangaDataLoader.kt`, and `ChapterDataLoader.kt`
- Test: loader batch tests under `server/src/test/kotlin/suwayomi/tachidesk/graphql/dataLoaders/`

- [ ] Add RED batch tests with multiple keys for two users and query-count instrumentation; expect one set-based query per user per loader and no `FOR UPDATE`/user-row lock.
- [ ] Group `PersonalDataLoaderKey` values by user, issue `inList`/set-based aggregate queries, index results, and restore output order including missing values.
- [ ] Cover category, category meta, manga personal aggregates, and chapter aggregate/count loaders.
- [ ] Run all loader batch and cache tests.

### Task 8: Apollo Session State Machine

**Files:**
- Modify: `ApolloSubscriptionSessionState.kt`
- Modify: `ApolloSubscriptionProtocolHandler.kt`
- Test: `ApolloAuthenticationTest.kt` and `ApolloProtocolIntegrationTest.kt`

- [ ] Add RED tests for subscribe-before-init `4401`, repeated init `4429`, concurrent duplicate operation `4409`, one execution only, and no surviving duplicate collector.
- [ ] Track initialized sessions and expose atomic `initialize` and `reserveOperation` transitions backed by concurrent-map atomic operations.
- [ ] Reserve before GraphQL execution; release reservation on parse/execution failure and normal/error completion; clear all state on disconnect/revocation.
- [ ] Run focused Apollo tests repeatedly to exercise races.

### Task 9: Disable Global Updater Scheduling

**Files:**
- Modify: updater implementation and `ServerSetup.kt`
- Test: updater scheduling tests

- [ ] Add RED tests asserting construction and config flow changes never call `HAScheduler.schedule`, `scheduleCron`, or trigger update work.
- [ ] Remove constructor/config subscriptions that schedule global updates.
- [ ] Make any remaining explicit shared refresh administrator-only or unsupported.
- [ ] Run updater and authorization tests.

### Task 10: Reject Backup Restore Before Side Effects

**Files:**
- Modify: both REST restore routes/controllers and `BackupMutation.kt`
- Test: backup boundary tests

- [ ] Add RED tests snapshotting settings and legacy tables, invoking each REST restore endpoint, and asserting explicit unsupported response plus unchanged state.
- [ ] Reject at route/controller entry before multipart parsing, import, settings mutation, or restore job creation.
- [ ] Run restore boundary tests.

### Task 11: Disable Backup Export And Scheduling

**Files:**
- Modify: `BackupMutation.kt`, `BackupController.kt`, REST/GraphQL routes, backup scheduler setup
- Modify: `TODO.md`
- Test: backup export/scheduling tests

- [ ] Add RED GraphQL/manual/REST export tests asserting client-safe unsupported errors and no file creation.
- [ ] Add RED config/startup tests asserting no automated backup job is scheduled.
- [ ] Replace every legacy export boundary with explicit unsupported behavior and remove/inert scheduling registration.
- [ ] Record tenant-aware backup import/export as deferred in `TODO.md`.
- [ ] Run all backup tests and audit reachable export/restore routes.

### Task 12: Cross-Database And Final Verification

**Files:**
- Modify only defects exposed by verification

- [ ] Run focused schema/category/cache/loader/Apollo/updater/backup tests with Temurin 21, H2, isolated root, port `14567`, and 4 GiB limits.
- [ ] Start disposable PostgreSQL 17, run identity/state migrations and all PostgreSQL integration tests, then remove the container.
- [ ] Run `:server:ktlintCheck` and `git diff --check`.
- [ ] Run the full isolated `:server:test` suite and record exact passed/failed/skipped counts.
- [ ] Audit for reachable legacy backup import/export, backup/updater scheduling, per-key personal queries, read locks, and unscoped personal cache clears.
- [ ] Report implemented behavior, exact commands/results, skipped/unverified items, limitations, deviations, trade-offs, and outstanding concerns; do not commit.
