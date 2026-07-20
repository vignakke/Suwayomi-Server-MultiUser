# Task 6 Important Remediation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close the remaining filter, cursor, cache, batching, Apollo lifecycle, and category/library race issues.

**Architecture:** Extract canonical scalar/string/filter evaluation and compare it directly to Exposed SQL results. Centralize tenant cache clearing, batch by user, serialize category/library writes with the same user-row lock, and move WebSocket operations into atomically closed per-session coroutine lifecycles.

**Tech Stack:** Kotlin, Exposed, GraphQL Kotlin/Java, Javalin, coroutines, JUnit 5, MockK, H2, PostgreSQL 17, Gradle, ktlint.

---

### Task 1: Canonical Filter Evaluator
- [ ] Add table-driven SQL-versus-memory equivalence tests for every `IntFilter`, `BooleanFilter`, and `StringFilter` operator and nested `and`/`or`/`not`.
- [ ] Run tests and confirm current ad hoc evaluator differs.
- [ ] Extract generic scalar/string evaluators matching `OpAnd` all/any inversion and SQL LIKE semantics, then use them from `CategoryQuery`.
- [ ] Add explicit category `0` cases and run all filter tests.

### Task 2: Single Category Sort Cursor
- [ ] Add RED tests rejecting multiple explicit order entries with a client-safe validation error.
- [ ] Add duplicate name/order tie pagination tests proving each category appears once.
- [ ] Enforce one explicit effective order plus ID and use the same comparator for sorting and cursor comparison.
- [ ] Run category pagination tests.

### Task 3: Tenant Cache Invalidation
- [ ] Add sequential multi-field mutation tests that prime chapter, manga, category, metadata, list, and aggregate caches for two users.
- [ ] Confirm one tenant remains stale or receives raw-ID clearing.
- [ ] Centralize chapter/manga/category invalidation using `PersonalDataLoaderKey` for every personal loader and invoke it from all personal mutations.
- [ ] Verify the mutated tenant refreshes and the other tenant remains unchanged.

### Task 4: Remaining Loader Batching
- [ ] Add query-count instrumentation tests with many keys across two users.
- [ ] Confirm current count scales with keys.
- [ ] Group remaining category/manga loader keys by user, issue set queries, and restore key order.
- [ ] Assert query count scales with distinct users.

### Task 5: Structured Apollo Lifecycle
- [ ] Add RED tests for failed-auth retry, malformed/synchronous-failure ID reuse, concurrent duplicate, and subscribe/disconnect stress.
- [ ] Replace split maps with atomic per-session lifecycle state containing initialization, context, reservations, operation jobs, mutex, and scope.
- [ ] Mark initialized only after authentication/context creation; release reservations in `finally`; atomically close and cancel on disconnect.
- [ ] Replace `GlobalScope` message collection with the session-owned scope and run race tests repeatedly.

### Task 6: User Library And Category Lock Ordering
- [ ] Add H2 and PostgreSQL races between default replacement/removal and library add.
- [ ] Confirm stale or orphan assignment is currently possible.
- [ ] Acquire the user-row lock before library/default reads and writes, matching `UserCategories.write` lock order.
- [ ] Assert each outcome is current-default membership or virtual fallback and all FKs remain valid.

### Task 7: Verification
- [ ] Run focused H2 tests on port `14567` with Temurin 21 and 4 GiB limits.
- [ ] Run all PostgreSQL 17 integrations in a disposable container and remove it.
- [ ] Run `:server:ktlintCheck`, full isolated `:server:test`, and `git diff --check`.
- [ ] Report exact pass/fail/skip totals, residual concerns, and no commit.
