# Suwayomi Multi-user MVP Design

## Requirements

The fork runs one Suwayomi process for two to five invited users. Users share an administrator-approved extension catalog while retaining private libraries, categories, bookmarks, progress, and histories. The existing account and profile data migrate to the administrator.

The public service uses `mihon.stakestats.bet`. Registration requires a single-use invitation code. Users cannot install extensions. Downloads, trackers, private source credentials, OPDS, and legacy REST access are excluded from the MVP.

## Components

### Identity

The identity service owns password verification, invitations, access tokens, refresh rotation, account disablement, and administrator-assisted password reset. It exposes typed domain results so GraphQL does not contain credential logic.

### User Context

HTTP and WebSocket adapters verify credentials and create `AuthenticatedUser(id, role, sessionId)`. Authorization directives inject this context into resolvers. Personal repositories never accept a user ID directly from GraphQL input.

### Shared Catalog

Extensions, sources, manga metadata, chapter metadata, and page content remain shared. An administrator publishes a subset of installed extensions. Source and extension queries enforce publication server-side for normal users.

### Personal State

Library membership, categories, bookmarks, progress, and history move to user-owned tables. Queries combine shared catalog rows with state belonging to the authenticated user. Missing state yields unread, unbookmarked defaults without creating a row.

### Administration

Administrators create and revoke invitations, disable accounts, revoke sessions, reset passwords, and publish installed extensions. Administrative operations require the `ADMIN` role at resolver and service boundaries.

## Error Handling

Authentication failures use a generic response. Invitation consumption and registration are atomic. Duplicate usernames and invitation reuse are rejected by database constraints. Refresh-token reuse revokes the affected session. Database failures roll back personal-state mutations. Disabled users fail authentication immediately.

## Migration and Rollback

Migration creates the first administrator from legacy credentials, copies existing global profile state into user-owned rows, and records completion in the migration table. It is idempotent. Raw database and application backups are created before migration. The original instance is not modified during dry runs and can be restored by switching the tunnel back.

## Acceptance Criteria

1. Two users can read the same chapter concurrently and retain different progress and history.
2. No normal-user query, mutation, subscription, cache, or direct identifier can expose another user's state.
3. Only published extensions and sources are visible and callable by normal users.
4. Existing library, categories, progress, bookmarks, and history belong to the migrated administrator.
5. Disabling an account invalidates its HTTP and WebSocket access.
6. The baseline and new isolation tests pass before public deployment.
