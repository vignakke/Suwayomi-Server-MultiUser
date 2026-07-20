# Task 6 Quality Remediation Design

## Scope

This remediation closes all Task 6 quality findings without retaining legacy-profile behavior. Tenant category membership and metadata become relationally valid, tenant-aware GraphQL reads and caches become deterministic, Apollo state becomes race-safe, and all stale legacy backup and global scheduler entry points are disabled for the MVP.

## Data Invariants

- `user_category_manga (user_id, category_id)` references `user_category (user_id, id)` with cascade.
- `user_category_manga (user_id, manga_id)` references `user_manga (user_id, manga_id)` with cascade.
- Real category metadata references a real `(user_id, category_id)`.
- Virtual category metadata is stored separately as `(user_id, key)` and represents category `0` only.
- Adding a manga to a tenant library and assigning its real default category happens in one transaction. Without a real default category, category `0` derives membership from the library row.
- Membership services validate tenant library and category ownership before insertion so callers receive deterministic domain errors before database constraint errors.

## Query And Cache Semantics

Category `0` is materialized into the same in-memory category sequence as real categories before condition, filter, ordering, cursors, offsets, and limits. Page information and total count are derived from that single sequence. Personal loaders group keys by user and perform one set-based query per user. Every personal mutation clears all affected `PersonalDataLoaderKey` entries, including list keys containing a changed manga ID.

Unread count is the shared chapter count for the manga minus the tenant's `is_read = true` state rows. Missing state rows are unread.

## Protocol Semantics

Apollo session state tracks initialization separately per WebSocket session. `subscribe` before initialization closes with `4401`; repeated `connection_init` closes with `4429`. Reserving `(sessionId, operationId)` is atomic and occurs before GraphQL execution. A failed duplicate closes with `4409` without starting or leaking a collector.

## Disabled MVP Features

- Updater construction and configuration changes never schedule global updates.
- Any manual shared updater action is explicitly administrator-only or unavailable.
- Both REST restore endpoints reject before parsing, settings changes, or legacy-table writes.
- GraphQL, manual, and REST backup exports reject with explicit unsupported/client-safe errors and create no files.
- Automated backup scheduling is removed or inert and configuration changes cannot schedule it.
- Tenant-aware backup import/export remains deferred and is recorded in `TODO.md`.

## Verification

Each behavior is introduced with a failing focused test. H2 tests use deterministic isolated roots and unquoted schema-compatible identifiers; migrations remain unchanged except for the new required schema. PostgreSQL 17 runs the migration, constraints, metadata split, and concurrent membership cases. Final verification includes focused tests, PostgreSQL integration, ktlint, full isolated suite, `git diff --check`, and content audits for backup/updater scheduling and unscoped personal loader queries.
