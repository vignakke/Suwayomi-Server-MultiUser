package suwayomi.tachidesk.server.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.server.database.migration.M0060_MultiUserIdentity
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserSessionTable
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.server.user.security.PasswordHasher
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class IdentityServiceTest {
    private val now = Instant.parse("2026-07-19T12:00:00Z")

    @Test
    fun `require admin accepts authenticated administrators`() {
        val identity = AuthenticatedUser(42, UserRole.ADMIN, UUID.randomUUID().toString())

        assertEquals(42, UserType.Authenticated(identity).requireAdmin())
    }

    @Test
    fun `require admin rejects authenticated non-administrators`() {
        val identity = AuthenticatedUser(42, UserRole.USER, UUID.randomUUID().toString())

        assertThrows(ForbiddenException::class.java) { UserType.Authenticated(identity).requireAdmin() }
    }

    @Test
    fun `login returns a verifiable database-backed identity`() =
        withService { service, _ ->
            val userId = service.createUser("alice", "correct horse".toCharArray(), UserRole.ADMIN)

            val tokens = service.login("alice", "correct horse".toCharArray())

            assertEquals(
                AuthenticatedUser(userId, UserRole.ADMIN, tokens.sessionFamilyId),
                service.verifyAccessIdentity(tokens.accessToken),
            )
        }

    @Test
    fun `username normalization trims and uses locale root lowercase`() =
        withService { service, _ ->
            service.createUser("  \u0130STANBUL  ", "password".toCharArray())

            val account = service.authenticate("i\u0307stanbul", "password".toCharArray())

            assertEquals("i\u0307stanbul", account.normalizedUsername)
        }

    @Test
    fun `wrong username password and disabled status use one generic failure`() =
        withService { service, _ ->
            val userId = service.createUser("alice", "password".toCharArray())
            val wrongUsername = assertThrows(AuthenticationException::class.java) { service.authenticate("bob", "password".toCharArray()) }
            val wrongPassword = assertThrows(AuthenticationException::class.java) { service.authenticate("alice", "wrong".toCharArray()) }
            service.disableUser(userId)
            val disabled = assertThrows(AuthenticationException::class.java) { service.authenticate("alice", "password".toCharArray()) }

            assertEquals(wrongUsername.message, wrongPassword.message)
            assertEquals(wrongUsername.message, disabled.message)
        }

    @Test
    fun `refresh tokens are opaque and only their SHA-256 hash is stored`() =
        withService { service, database ->
            service.createUser("alice", "password".toCharArray())
            val tokens = service.login("alice", "password".toCharArray())
            val decoded = Base64.getUrlDecoder().decode(tokens.refreshToken)
            val persistedHash = transaction(database) { UserSessionTable.selectAll().single()[UserSessionTable.tokenHash] }

            assertTrue(decoded.size >= 32)
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(tokens.refreshToken.toByteArray()), persistedHash)
            assertFalse(String(persistedHash).contains(tokens.refreshToken))
        }

    @Test
    fun `refresh rotation retains old row and creates one active successor in the family`() =
        withService { service, database ->
            service.createUser("alice", "password".toCharArray())
            val first = service.login("alice", "password".toCharArray())

            val second = service.rotateRefreshToken(first.refreshToken)

            assertNotEquals(first.refreshToken, second.refreshToken)
            assertEquals(first.sessionFamilyId, second.sessionFamilyId)
            assertEquals(2, transaction(database) { UserSessionTable.selectAll().count() })
            assertEquals(1, activeSessions(database, first.sessionFamilyId))
            assertEquals(second.sessionFamilyId, service.verifyAccessIdentity(second.accessToken).sessionFamilyId)
        }

    @Test
    fun `reusing a rotated refresh token revokes the entire family immediately`() =
        withService { service, database ->
            service.createUser("alice", "password".toCharArray())
            val first = service.login("alice", "password".toCharArray())
            val second = service.rotateRefreshToken(first.refreshToken)

            assertThrows(AuthenticationException::class.java) { service.rotateRefreshToken(first.refreshToken) }

            assertEquals(0, activeSessions(database, first.sessionFamilyId))
            assertThrows(AuthenticationException::class.java) { service.rotateRefreshToken(second.refreshToken) }
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(second.accessToken) }
        }

    @Test
    fun `concurrent refresh permits at most one successor and leaves no active family after loser detection`() =
        withService { service, database ->
            service.createUser("alice", "password".toCharArray())
            val first = service.login("alice", "password".toCharArray())
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)

            val attempts =
                List(2) {
                    executor.submit<Result<TokenPair>> {
                        ready.countDown()
                        start.await()
                        runCatching { service.rotateRefreshToken(first.refreshToken) }
                    }
                }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val results = attempts.map { it.get(10, TimeUnit.SECONDS) }
            executor.shutdownNow()

            assertEquals(1, results.count { it.isSuccess })
            assertEquals(1, results.count { it.exceptionOrNull() is AuthenticationException })
            assertEquals(0, activeSessions(database, first.sessionFamilyId))
        }

    @Test
    fun `logout revokes the current family without affecting another login`() =
        withService { service, database ->
            service.createUser("alice", "password".toCharArray())
            val first = service.login("alice", "password".toCharArray())
            val second = service.login("alice", "password".toCharArray())

            service.logout(service.verifyAccessIdentity(first.accessToken))

            assertEquals(0, activeSessions(database, first.sessionFamilyId))
            assertEquals(1, activeSessions(database, second.sessionFamilyId))
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(first.accessToken) }
            assertEquals(second.sessionFamilyId, service.verifyAccessIdentity(second.accessToken).sessionFamilyId)
        }

    @Test
    fun `revoking all sessions invalidates every access identity`() =
        withService { service, database ->
            val userId = service.createUser("alice", "password".toCharArray())
            val first = service.login("alice", "password".toCharArray())
            val second = service.login("alice", "password".toCharArray())

            service.revokeAllSessions(userId)

            assertEquals(0, activeSessions(database))
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(first.accessToken) }
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(second.accessToken) }
        }

    @Test
    fun `disabled user loses all sessions immediately`() =
        withService { service, database ->
            val userId = service.createUser("alice", "password".toCharArray())
            val tokens = service.login("alice", "password".toCharArray())

            service.disableUser(userId)

            assertEquals(0, activeSessions(database))
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(tokens.accessToken) }
        }

    @Test
    fun `bootstrap creates the first legacy administrator`() =
        withService { service, _ ->
            val userId = service.bootstrapLegacyAdmin("  LegacyAdmin  ", "legacy password".toCharArray())

            val account = service.authenticate("legacyadmin", "legacy password".toCharArray())
            assertEquals(userId, account.id)
            assertEquals(UserRole.ADMIN, account.role)
        }

    @Test
    fun `bootstrap is idempotent and preserves existing credentials`() =
        withService { service, _ ->
            val existingId = service.createUser("existing", "original password".toCharArray(), UserRole.USER)

            val result = service.bootstrapLegacyAdmin("replacement", "replacement password".toCharArray())

            assertEquals(null, result)
            assertEquals(existingId, service.authenticate("existing", "original password".toCharArray()).id)
            assertThrows(AuthenticationException::class.java) {
                service.authenticate("replacement", "replacement password".toCharArray())
            }
        }

    @Test
    fun `bootstrap ignores blank legacy credentials`() =
        withService { service, database ->
            assertEquals(null, service.bootstrapLegacyAdmin(" ", "password".toCharArray()))
            assertEquals(null, service.bootstrapLegacyAdmin("admin", " \t".toCharArray()))

            assertEquals(0, transaction(database) { UserTable.selectAll().count() })
        }

    @Test
    fun `concurrent bootstrap creates exactly one administrator without loser failure`() =
        withService { service, database ->
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            val attempts =
                listOf("first-admin", "second-admin").map { username ->
                    executor.submit<Result<Int?>> {
                        ready.countDown()
                        start.await()
                        runCatching { service.bootstrapLegacyAdmin(username, "password".toCharArray()) }
                    }
                }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val results = attempts.map { it.get(10, TimeUnit.SECONDS) }
            executor.shutdownNow()

            assertEquals(emptyList<String>(), results.mapNotNull { it.exceptionOrNull()?.toString() })
            assertEquals(1, results.count { it.getOrNull() != null })
            val users = transaction(database) { UserTable.selectAll().toList() }
            assertEquals(1, users.size)
            assertEquals(UserRole.ADMIN, users.single()[UserTable.role])
        }

    private fun withService(block: (IdentityService, Database) -> Unit) {
        val previousDefaultDatabase = TransactionManager.defaultDatabase
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        try {
            transaction(database) { SchemaUtils.create(*M0060_MultiUserIdentity().tables) }
            val clock = Clock.fixed(now, ZoneOffset.UTC)
            val jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "test-audience", 5.minutes, clock)
            val service = IdentityService(database, PasswordHasher(SecureRandom()), jwt, clock, SecureRandom(), 30.days)

            block(service, database)
        } finally {
            TransactionManager.closeAndUnregister(database)
            TransactionManager.defaultDatabase = previousDefaultDatabase
        }
    }

    private fun activeSessions(
        database: Database,
        familyId: String? = null,
    ): Long =
        transaction(database) {
            UserSessionTable
                .selectAll()
                .where {
                    if (familyId == null) {
                        UserSessionTable.revokedAt.isNull()
                    } else {
                        UserSessionTable.revokedAt.isNull() and (UserSessionTable.familyId eq familyId)
                    }
                }.count()
        }
}
