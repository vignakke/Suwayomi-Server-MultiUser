# Suwayomi Multi-user MVP Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add invited, isolated reader profiles to one Suwayomi process while sharing an administrator-published extension catalog.

**Architecture:** Database-backed identity creates an authenticated user context for every HTTP and WebSocket operation. Shared catalog tables remain global; new user-owned tables hold all private reading state. Existing profile data migrates to the first administrator.

**Tech Stack:** Kotlin 2.4, Java 21, Javalin 7, GraphQL Kotlin 10, Exposed 1.2, H2/PostgreSQL, Auth0 JWT, Bouncy Castle Argon2id, JUnit 5.

---

### Task 1: Identity Schema and Password Hashing

**Files:**
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/user/model/table/UserTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/user/model/table/InvitationTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/user/model/table/UserSessionTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/user/PasswordHasher.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/database/migration/M0060_MultiUserIdentity.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/user/PasswordHasherTest.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/user/IdentitySchemaTest.kt`

- [ ] Write failing Argon2id hash, verify, wrong-password, and unique-salt tests.
- [ ] Run `./gradlew :server:test --tests '*PasswordHasherTest'` and confirm failure.
- [ ] Implement bounded Argon2id hashing with constant-time comparison and zeroed temporary buffers.
- [ ] Write failing migration tests for unique normalized usernames, roles, account status, hashed invitation tokens, and hashed session tokens.
- [ ] Implement Exposed tables and migration 60 for H2 and PostgreSQL.
- [ ] Run both test classes and confirm they pass.

### Task 2: Identity Service and Token Model

**Files:**
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/user/IdentityService.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/user/AuthenticatedUser.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/global/impl/util/Jwt.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/user/UserType.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/user/IdentityServiceTest.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/user/JwtTest.kt`

- [ ] Write failing tests for login, generic failure, disabled accounts, access claims, refresh rotation, reuse revocation, and logout.
- [ ] Implement transactional identity operations and opaque refresh tokens.
- [ ] Replace hard-coded `Admin(1)` token verification with database-backed `AuthenticatedUser`.
- [ ] Run identity tests and the full server test suite on isolated port `14567`.

### Task 3: Invitation and Account GraphQL API

**Files:**
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/mutations/UserMutation.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/graphql/queries/UserQuery.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/directives/RequireAuthDirectiveWiring.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/graphql/UserAccountGraphqlTest.kt`

- [ ] Write failing GraphQL tests for invitation creation, registration, current user, session revocation, account disablement, and role denial.
- [ ] Implement user and administrator operations without accepting client user IDs for self-service actions.
- [ ] Verify invitation consumption is atomic and single-use under concurrency.
- [ ] Run GraphQL account tests and schema generation.

### Task 4: Personal State Schema and Legacy Migration

**Files:**
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/UserMangaTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/UserChapterStateTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/UserCategoryTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/UserCategoryMangaTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/database/migration/M0061_MultiUserState.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/database/MultiUserStateMigrationTest.kt`

- [ ] Write failing schema tests for composite uniqueness and cascading ownership.
- [ ] Write a failing migration test with representative legacy library, categories, bookmarks, progress, and history.
- [ ] Implement migration 61 and copy legacy state to the administrator idempotently.
- [ ] Verify exact before/after counts and unchanged catalog rows.

### Task 5: Tenant-aware Reading Repositories

**Files:**
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/impl/user/UserLibrary.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/impl/user/UserChapterState.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/impl/user/UserCategories.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/queries/MangaQuery.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/queries/ChapterQuery.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/mutations/MangaMutation.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/mutations/ChapterMutation.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/manga/impl/user/UserReadingIsolationTest.kt`

- [ ] Write failing two-user tests for library, bookmark, page, read flag, and history isolation on the same manga and chapter.
- [ ] Implement repositories that require `AuthenticatedUser` and use composite keys.
- [ ] Adapt GraphQL query projections and mutations to merge shared catalog data with current-user state.
- [ ] Run concurrent isolation tests and existing manga/chapter tests.

### Task 6: Tenant-aware Categories, Loaders, and WebSockets

**Files:**
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/dataLoaders/ChapterDataLoader.kt`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/graphql/dataLoaders/MangaDataLoader.kt`
- Modify: category GraphQL queries and mutations under `server/src/main/kotlin/suwayomi/tachidesk/graphql/`
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/user/UserType.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/graphql/MultiUserCacheIsolationTest.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/graphql/MultiUserWebSocketTest.kt`

- [ ] Write failing cache-key, category ownership, and WebSocket identity tests.
- [ ] Include user ID in all personal DataLoader keys and category filters.
- [ ] Apply the same verified user context to HTTP and WebSocket execution.
- [ ] Run cache, category, subscription, and full server tests.

### Task 7: Published Extension Policy and Restricted APIs

**Files:**
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/model/table/PublishedExtensionTable.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/server/database/migration/M0062_PublishedExtensions.kt`
- Create: `server/src/main/kotlin/suwayomi/tachidesk/manga/impl/extension/ExtensionAccessPolicy.kt`
- Modify: extension and source GraphQL queries/mutations.
- Modify: `server/src/main/kotlin/suwayomi/tachidesk/server/JavalinSetup.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/manga/impl/extension/ExtensionAccessPolicyTest.kt`
- Test: `server/src/test/kotlin/suwayomi/tachidesk/server/RestrictedApiTest.kt`

- [ ] Write failing tests proving unpublished extensions and direct source IDs are denied to users.
- [ ] Implement administrator publication and server-side filtering.
- [ ] Deny normal-user access to extension mutation, downloads, trackers, REST, OPDS, Swagger, and GraphiQL.
- [ ] Run policy and route tests.

### Task 8: WebUI Account Experience

**Files:**
- Fork the pinned Suwayomi WebUI revision into a sibling worktree.
- Modify its authentication store, routes, and GraphQL operations.
- Add registration, session, user administration, invitation, and extension publication views.
- Test with the WebUI's existing unit framework and browser end-to-end framework.

- [ ] Write failing UI tests for invitation registration, login persistence, logout, disabled account handling, and admin-only controls.
- [ ] Implement secure access-token memory storage and refresh-cookie flow.
- [ ] Implement minimal account and administration views following the existing design system.
- [ ] Build the WebUI archive and bundle it into the server.

### Task 9: Migration and Deployment Verification

**Files:**
- Create: `docs/multi-user-migration-runbook.md`
- Create: `docs/multi-user-security-checklist.md`
- Update: `TODO.md`

- [ ] Build the shadow JAR and run it against a copied data root on port `14568`.
- [ ] Compare administrator library, category, bookmark, progress, and history totals before and after migration.
- [ ] Create two invited test users and execute concurrent same-chapter isolation tests through HTTP and WebSocket APIs.
- [ ] Run the complete Gradle suite, ktlint, and WebUI tests.
- [ ] Back up the live data root and document rollback commands.
- [ ] Create a named Cloudflare Tunnel route for `mihon.stakestats.bet` only after all checks pass.
- [ ] Verify HTTPS, authentication, route restrictions, restart persistence, and rollback before decommissioning the Quick Tunnel.

## Standard Verification Command

Run tests without colliding with the live server:

```bash
JAVA_HOME="$HOME/.local/share/jdks/temurin-21" \
JAVA_TOOL_OPTIONS="-Dsuwayomi.tachidesk.config.server.port=14567" \
./gradlew -Dorg.gradle.jvmargs=-Xmx4g -Pkotlin.daemon.jvmargs=-Xmx4g test
```

PostgreSQL identity race tests are opt-in and require `SUWAYOMI_TEST_POSTGRES_URL`, `SUWAYOMI_TEST_POSTGRES_USER`, and `SUWAYOMI_TEST_POSTGRES_PASSWORD`. Without the JDBC URL, `PostgresIdentityIntegrationTest` is skipped in the normal suite.
