# Multi-user Architecture

## Goal

Provide multiple isolated reader profiles in one Suwayomi process while sharing the extension-backed manga catalog. The first deployment targets two to five invited users at `mihon.stakestats.bet`.

## Security Invariants

1. The authenticated user is derived from a verified session. A client-supplied user ID is never trusted.
2. Library membership, categories, bookmarks, reading progress, and history are keyed by user ID.
3. A user cannot read or mutate another user's state, including through GraphQL batching, WebSockets, caches, or guessed identifiers.
4. Extension installation and publication are administrator-only operations.
5. Non-published extensions and their sources are inaccessible to normal users, not merely hidden in the UI.
6. The existing server and database remain untouched until migration and isolation tests pass against a copy.

## Data Boundaries

The existing `Manga`, `Chapter`, `Source`, and `Extension` records form a shared catalog. Images and source responses may be cached globally because they contain no profile state.

Personal state is stored separately:

- `User`: credentials, role, status, and audit timestamps.
- `Invitation`: single-use, expiring registration grants stored as hashes.
- `UserSession`: revocable, rotating refresh sessions stored as hashes.
- `UserManga`: per-user library membership and insertion time.
- `UserChapterState`: per-user read state, bookmark, page, and history timestamp.
- `UserCategory`: per-user category definitions and ordering.
- `UserCategoryManga`: per-user category membership.
- `UserCategoryMeta`: per-user WebUI category sort and filter settings.
- `PublishedExtension`: administrator-controlled extension visibility.

The composite key `(user_id, chapter_id)` guarantees that two users reading the same chapter update different rows.

`PublishedExtension` has the extension foreign key as its primary key, plus the publication timestamp and publishing administrator. Deleting an extension cascades its publication; deleting the publishing administrator is restricted while the publication exists. Installed extensions are unpublished by default, and an uninstall removes publication so reinstalling never republishes implicitly.

## Authentication

Passwords use Bouncy Castle Argon2id with a unique random salt. Access JWTs are short-lived and contain the user ID, role, session ID, audience, and token type. Refresh tokens are opaque random values; only their hashes are stored. Refresh rotation invalidates the previous token, and reuse revokes the session.

HTTP and WebSocket access tokens are accepted only from a strict `Bearer` authorization header or the secure authentication cookie. Apollo WebSockets may also authenticate through `connection_init`. Query-string tokens and WebSocket subprotocol tokens are not authentication sources.

Registration requires an administrator-generated invitation. Password reset is administrator-assisted in the MVP. Account disablement revokes all sessions.

Usernames are normalized by trimming and locale-independent lowercasing, then must match `[a-z0-9][a-z0-9._-]{2,31}`. New registration and reset passwords contain 6 to 256 Unicode code points with no composition rules. Invitation expiry is bounded to one hour through seven days and defaults to 24 hours; password reset expiry is bounded to 15 minutes through 24 hours and defaults to one hour.

Invitation and password-reset tokens are 256-bit random values returned only when created. Only SHA-256 token hashes are persisted. Their single-use claims, account changes, and session revocations occur in database transactions; password reset deliberately returns no login tokens and requires a normal login afterward.

Registration returns one client-safe failure for invalid, expired, revoked, or consumed invitations, existing usernames, and database uniqueness races. Deterministic username and password policy failures use a separate generic policy error because they do not depend on persisted account or invitation state.

Unauthenticated identity inputs are bounded before hashing: login usernames normalize to 1-32 characters, legacy login passwords contain 1-256 code points, and opaque refresh, invitation, and reset tokens must be exactly 43 unpadded Base64URL characters. Successful password reset consumes every outstanding reset token for that user and revokes every session in the same transaction.

Expected authentication, authorization, and client-safe GraphQL failures are logged without payloads or stack traces. Unknown Apollo message logs contain only a whitelisted message type and a bounded operation-ID fingerprint.

## Authorization Boundary

GraphQL resolvers receive an authenticated user context. Repositories that access personal data require that context as an argument. DataLoader keys include the user ID. WebSocket authentication creates the same context as HTTP authentication.

`ExtensionAccessPolicy` is the catalog authorization boundary. Administrators can access every extension and source. Normal users can access only sources belonging to installed extensions with a `PublishedExtension` row. The same predicate is applied to extension/source lists and direct DataLoaders, store-to-extension and extension-to-source relationships, manga/chapter catalog queries and loaders, source search/browse, manga/chapter refresh, and chapter page fetches. Publication mutations clear affected request DataLoaders, while separate requests and users always receive separate registries. Local Source follows the same rule and is therefore administrator-only unless its installed extension is explicitly published.

Extension installation, update, uninstall, external installation, store mutation, publication, and global source configuration are administrator-only. Publication has single and bulk GraphQL operations; `ExtensionType.isPublished` exposes current state. Source-backed read/fetch operations are available to normal users only after the policy verifies the source, manga, or chapter.

Legacy REST, OPDS, Swagger, GraphiQL, downloads, trackers, and third-party source accounts are outside the user-facing MVP. They remain unavailable to normal users until explicitly made tenant-aware.

Reading-state repositories accept `AuthenticatedUser` only. Background identity bootstrap continues to use the dedicated `LegacyUserStateMigrator`; there is no general trusted user-ID repository API. GraphQL library and chapter projections, filters, ordering, counts, and cursors use `UserManga` and `UserChapterState`. Legacy catalog profile columns remain rollback data and are not written by these operations. Legacy Koreader profile operations are administrator-only.

Category IDs are tenant-local. Reserved ID `0` is synthetic and represents the current user's in-library manga without an explicit category membership; its settings and metadata are stored separately from real categories. Category definitions, metadata, manga membership, filters, counts, and DataLoaders always use explicit authenticated-user keys. Mutations lock the owning user row before assigning IDs or changing defaults/order, and a nullable unique default marker enforces at most one real default on H2 and PostgreSQL. Legacy category tables are rollback/migration input only and have no runtime write path.

Chapter refresh treats a unique recognized chapter number plus normalized scanlator within one manga as a stable replacement when its source URL changes. Every user's state is moved to the replacement in the insertion transaction before the old row is deleted; an existing replacement row wins when its `updatedAt` is newer or tied. A missing chapter with tenant state is retained during routine refresh. Explicit catalog deletion remains the boundary that cascades its tenant state.

Reading-state mutations and chapter refresh use one process-wide, fixed-size striped catalog lock protocol. IDs map deterministically to 1,024 manga or chapter stripes; locks are deduplicated and acquired by ascending manga stripe followed by ascending chapter stripe. Refresh holds the manga stripe from catalog snapshot through in-place replacement, state remap, and deletion. Chapter patches validate persisted chapter IDs before locking, use field-specific SQL upserts, and never rewrite fields absent from the patch.

Manga and chapter cursor pagination selects one effective primary order: the first modern order, otherwise the deprecated order, otherwise ID ascending. SQL ordering, cursor predicates, and cursor values use that same primary order with an ID tie-break in the same direction.

## Migration

Migration creates the administrator from the legacy configured credentials and hashes the password. Existing global library, chapter state, and categories are copied to administrator-owned rows. Legacy columns remain temporarily for rollback but are no longer authoritative after cutover.

The profile-state schema migration runs before identity bootstrap and creates no profile data. After bootstrap, `LegacyUserStateMigrator` locks the lowest-ID enabled administrator and copies legacy state in one transaction. Existing user-owned rows win without updates; an exact category-name collision keeps the user-owned category settings and receives legacy memberships. The durable completion marker is written only in the successful copy transaction, so absent administrators and failures remain retryable.

Migration is first executed against a private copy. Counts and representative records must match before the public hostname is switched.

## Deployment

Development and migration validation run on a separate root directory and port. The production process listens on loopback. A named Cloudflare Tunnel publishes only `mihon.stakestats.bet`. The existing Quick Tunnel and server stay available until the fork passes isolation and migration checks.

## Deferred Work

- Per-user downloads and quotas
- Per-user trackers and source credentials
- Multi-user OPDS and legacy REST APIs
- Email recovery
- Self-service account deletion
- Shared download deduplication
- Multi-user scheduled library updates, download restoration, SyncYomi, and KOReader background synchronization
