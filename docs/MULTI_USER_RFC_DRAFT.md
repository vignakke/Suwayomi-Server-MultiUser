# RFC Draft: First-class Multi-user Profiles

## Summary

This proposal adds invited multi-user profiles to one Suwayomi server. Extensions, sources, manga, and chapter metadata remain shared, while library membership, categories, bookmarks, progress, and history are isolated per account.

## Motivation

Suwayomi currently authenticates a single global administrator. Sharing a remotely hosted server therefore also shares private reading state. A multi-user model allows a household or small trusted group to use one extension catalog without exposing or overwriting each other's library and history.

## Proposed Model

- Database-backed users with `ADMIN` and `USER` roles.
- Argon2id password hashes and rotating, revocable refresh sessions.
- Single-use, expiring invitation links for registration.
- Shared catalog tables for extensions, sources, manga, and chapters.
- User-owned tables for library membership, chapter state, categories, and metadata.
- Composite `(user_id, chapter_id)` state keys so simultaneous reading never conflicts.
- Administrator-controlled publication of installed extensions.
- Tenant identity included in GraphQL DataLoader keys and WebSocket execution context.

## Security Invariants

- User identity always comes from the verified session, never GraphQL input.
- A user cannot query, filter, sort, mutate, cache, or subscribe to another user's state.
- Refresh-token reuse revokes the complete session family.
- Disabling an account invalidates HTTP and WebSocket access.
- Extension installation and publication remain administrator-only.

## Migration

The existing profile becomes the first administrator. Legacy library, progress, history, categories, and bookmarks are copied transactionally into user-owned rows. Legacy columns remain temporarily for rollback but stop being authoritative.

## Validation Performed

- 201 backend tests passing on H2.
- PostgreSQL concurrency and constraint tests exercised separately.
- Migration validated against a copy of a real H2 database with matching history/read/category counts.
- Two-user runtime validation confirmed a new user starts with empty history while the administrator retains existing history.
- WebUI typecheck, lint, formatting, production build, invitation registration, account administration, and extension publication verified.

## Current Limitations

This branch is an RFC/prototype, not merge-ready:

- Downloads, trackers, OPDS, legacy REST profile operations, backups, scheduled updates, SyncYomi, and KOReader sync are disabled or administrator-restricted until tenant-aware implementations exist.
- Refresh tokens are still stored in JavaScript-accessible storage; an HttpOnly cookie flow is preferred.
- WebUI has no automated browser test suite.
- Legacy state columns remain during the rollback window.

## Suggested Upstream Path

1. Agree on the shared-catalog/user-state data model.
2. Merge identity and session infrastructure independently.
3. Migrate library and chapter state behind a feature flag.
4. Add categories and extension publication.
5. Make backups, downloads, trackers, and sync tenant-aware before enabling multi-user mode by default.

## Testing Request

Maintainers should review authorization boundaries and migration semantics before UI details. The most important acceptance test is two users reading and categorizing the same manga concurrently without either account observing or modifying the other's state.
