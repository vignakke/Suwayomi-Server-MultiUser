package suwayomi.tachidesk.server.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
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
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.server.database.migration.M0060_MultiUserIdentity
import suwayomi.tachidesk.server.user.model.table.InvitationTable
import suwayomi.tachidesk.server.user.model.table.PasswordResetTokenTable
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.server.user.security.PasswordHasher
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class IdentityAccountServiceTest {
    private val now = Instant.parse("2026-07-19T12:00:00Z")

    @Test
    fun `invitation registration creates a user account and stores only the token hash`() =
        withService { service, database, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val invitation = service.createInvitation(adminId)

            val tokens = service.register(invitation.token, "  Alice-1  ", "correct horse battery".toCharArray())

            val identity = service.verifyAccessIdentity(tokens.accessToken)
            assertEquals(UserRole.USER, identity.role)
            assertEquals("alice-1", service.currentUser(identity.id).username)
            val storedHash = transaction(database) { InvitationTable.selectAll().single()[InvitationTable.tokenHash] }
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(invitation.token.toByteArray()), storedHash)
            assertFalse(String(storedHash).contains(invitation.token))
        }

    @Test
    fun `registration failures do not reveal invitation or username state`() =
        withService { service, _, clock ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val invitation = service.createInvitation(adminId, 1.hours)
            service.register(invitation.token, "alice", "correct horse battery".toCharArray())

            val consumed =
                assertThrows(RegistrationException::class.java) {
                    service.register(invitation.token, "other", "correct horse battery".toCharArray())
                }
            val duplicateInvitation = service.createInvitation(adminId)
            val duplicate =
                assertThrows(RegistrationException::class.java) {
                    service.register(duplicateInvitation.token, "alice", "correct horse battery".toCharArray())
                }
            val revokedInvitation = service.createInvitation(adminId)
            service.revokeInvitation(adminId, revokedInvitation.id)
            val revoked =
                assertThrows(RegistrationException::class.java) {
                    service.register(revokedInvitation.token, "revoked", "correct horse battery".toCharArray())
                }
            val expiring = service.createInvitation(adminId, 1.hours)
            clock.advance(2.hours)
            val expired =
                assertThrows(RegistrationException::class.java) {
                    service.register(expiring.token, "third", "correct horse battery".toCharArray())
                }
            val unknown =
                assertThrows(RegistrationException::class.java) {
                    service.register("not-a-token", "fourth", "correct horse battery".toCharArray())
                }

            assertEquals("Registration failed", consumed.message)
            listOf(duplicate, revoked, expired, unknown).forEach { failure ->
                assertEquals(consumed.message, failure.message)
            }
        }

    @Test
    fun `two concurrent registrations consume one invitation exactly once`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val invitation = service.createInvitation(adminId)

            val results =
                concurrentAttempts {
                    val suffix = Thread.currentThread().threadId()
                    service.register(invitation.token, "user-$suffix", "correct horse battery".toCharArray())
                }

            assertEquals(1, results.count(Result<TokenPair>::isSuccess))
            assertEquals(1, results.count { it.exceptionOrNull() is RegistrationException })
        }

    @Test
    fun `concurrent username uniqueness race uses generic registration failure`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val invitations = listOf(service.createInvitation(adminId), service.createInvitation(adminId))
            val index = AtomicInteger()

            val results =
                concurrentAttempts {
                    service.register(
                        invitations[index.getAndIncrement()].token,
                        "same-user",
                        "correct horse battery".toCharArray(),
                    )
                }

            assertEquals(1, results.count(Result<TokenPair>::isSuccess))
            val failure = results.single { it.isFailure }.exceptionOrNull()
            assertTrue(failure is RegistrationException)
            assertEquals("Registration failed", failure?.message)
        }

    @Test
    fun `username and password registration policies enforce exact boundaries`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)

            fun register(
                username: String,
                password: String,
            ) = service.register(
                service.createInvitation(adminId).token,
                username,
                password.toCharArray(),
            )

            register("abc", "123456")
            register("a".repeat(32), "p".repeat(256))
            listOf("ab", "a".repeat(33), "unsafe name", "ümlaut").forEach { username ->
                assertThrows(AccountValidationException::class.java) { register(username, "123456") }
            }
            assertThrows(AccountValidationException::class.java) { register("shortpass", "1".repeat(5)) }
            assertThrows(AccountValidationException::class.java) { register("longpass", "1".repeat(257)) }
        }

    @Test
    fun `user summaries expose no credential or token fields`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            service.createUser("alice", "legacy password".toCharArray())

            val summary = service.listUsers(adminId).single { it.username == "alice" }
            val fields =
                summary::class.java.declaredFields
                    .map { it.name }
                    .toSet()

            assertEquals(setOf("id", "username", "role", "status", "createdAt", "updatedAt"), fields)
        }

    @Test
    fun `disable is immediate and self and last administrator guards are enforced`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = service.createUser("alice", "legacy password".toCharArray())
            val session = service.login("alice", "legacy password".toCharArray())

            service.setUserEnabled(adminId, userId, false)

            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(session.accessToken) }
            assertThrows(AccountOperationException::class.java) { service.setUserEnabled(adminId, adminId, false) }
            val secondAdmin = service.createUser("admin-two", "legacy password".toCharArray(), UserRole.ADMIN)
            service.setUserEnabled(adminId, secondAdmin, false)
            service.setUserEnabled(adminId, userId, true)
            assertEquals(UserStatus.ENABLED, service.currentUser(userId).status)
        }

    @Test
    fun `administrator session revocation invalidates every target session`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = service.createUser("alice", "legacy password".toCharArray())
            val first = service.login("alice", "legacy password".toCharArray())
            val second = service.login("alice", "legacy password".toCharArray())

            service.revokeUserSessions(adminId, userId)

            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(first.accessToken) }
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(second.accessToken) }
        }

    @Test
    fun `administrator permanently deletes another account and its sessions`() =
        withService { service, database, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val invitation = service.createInvitation(adminId)
            val session = service.register(invitation.token, "alice", "secret".toCharArray())
            val userId = service.listUsers(adminId).single { it.username == "alice" }.id

            service.deleteUser(adminId, userId)

            assertThrows(AuthenticationException::class.java) { service.currentUser(userId) }
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(session.accessToken) }
            assertEquals(listOf("admin"), service.listUsers(adminId).map { it.username })
            assertEquals(0, transaction(database) { InvitationTable.selectAll().count() })
            assertThrows(AccountOperationException::class.java) { service.deleteUser(adminId, adminId) }
        }

    @Test
    fun `password reset is one use changes password and revokes old sessions`() =
        withService { service, database, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = service.createUser("alice", "old password".toCharArray())
            val oldSession = service.login("alice", "old password".toCharArray())
            val reset = service.createPasswordReset(adminId, userId)

            service.resetPassword(reset.token, "new secure password".toCharArray())

            assertThrows(AuthenticationException::class.java) { service.login("alice", "old password".toCharArray()) }
            assertThrows(InvalidAccessTokenException::class.java) { service.verifyAccessIdentity(oldSession.accessToken) }
            assertTrue(service.login("alice", "new secure password".toCharArray()).accessToken.isNotBlank())
            assertThrows(OneTimeTokenException::class.java) {
                service.resetPassword(reset.token, "another secure password".toCharArray())
            }
            val row = transaction(database) { PasswordResetTokenTable.selectAll().single() }
            assertNotEquals(reset.token, String(row[PasswordResetTokenTable.tokenHash]))
        }

    @Test
    fun `successful password reset consumes every outstanding token for user`() =
        withService { service, database, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = service.createUser("alice", "old password".toCharArray())
            val first = service.createPasswordReset(adminId, userId)
            val second = service.createPasswordReset(adminId, userId)

            service.resetPassword(first.token, "new secure password".toCharArray())

            assertThrows(OneTimeTokenException::class.java) {
                service.resetPassword(second.token, "another password".toCharArray())
            }
            assertTrue(
                transaction(database) {
                    PasswordResetTokenTable.selectAll().all { it[PasswordResetTokenTable.consumedAt] != null }
                },
            )
        }

    @Test
    fun `expired and concurrent password resets are rejected atomically`() =
        withService { service, _, clock ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = service.createUser("alice", "old password".toCharArray())
            val expired = service.createPasswordReset(adminId, userId, 1.hours)
            clock.advance(2.hours)
            assertThrows(OneTimeTokenException::class.java) {
                service.resetPassword(expired.token, "new secure password".toCharArray())
            }
            val active = service.createPasswordReset(adminId, userId)

            val results = concurrentAttempts { service.resetPassword(active.token, "new secure password".toCharArray()) }

            assertEquals(1, results.count(Result<Unit>::isSuccess))
            assertEquals(1, results.count { it.exceptionOrNull() is OneTimeTokenException })
        }

    @Test
    fun `non administrator cannot invoke domain administrator actions`() =
        withService { service, _, _ ->
            val userId = service.createUser("alice", "legacy password".toCharArray())

            assertThrows(ForbiddenException::class.java) { service.createInvitation(userId) }
            assertThrows(ForbiddenException::class.java) { service.listUsers(userId) }
            assertThrows(ForbiddenException::class.java) { service.createPasswordReset(userId, userId) }
        }

    @Test
    fun `revoked invitation cannot register and expiry ranges are bounded`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val invitation = service.createInvitation(adminId)

            service.revokeInvitation(adminId, invitation.id)

            assertThrows(RegistrationException::class.java) {
                service.register(invitation.token, "alice", "correct horse battery".toCharArray())
            }
            assertThrows(AccountValidationException::class.java) { service.createInvitation(adminId, 59.minutes) }
            assertThrows(AccountValidationException::class.java) { service.createInvitation(adminId, 8.days) }
            val userId = service.createUser("reset-target", "legacy password".toCharArray())
            assertThrows(AccountValidationException::class.java) { service.createPasswordReset(adminId, userId, 14.minutes) }
            assertThrows(AccountValidationException::class.java) { service.createPasswordReset(adminId, userId, 2.days) }
        }

    @Test
    fun `password reset enforces password boundaries without consuming token`() =
        withService { service, _, _ ->
            val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = service.createUser("alice", "old password".toCharArray())
            val reset = service.createPasswordReset(adminId, userId)

            assertThrows(AccountValidationException::class.java) { service.resetPassword(reset.token, "1".repeat(5).toCharArray()) }
            assertThrows(AccountValidationException::class.java) { service.resetPassword(reset.token, "1".repeat(257).toCharArray()) }
            service.resetPassword(reset.token, "1".repeat(6).toCharArray())

            assertTrue(service.login("alice", "1".repeat(6).toCharArray()).accessToken.isNotBlank())
        }

    @Test
    fun `concurrent administrator disablement leaves one enabled administrator`() =
        withService { service, database, _ ->
            val firstAdmin = service.createUser("admin-one", "legacy password".toCharArray(), UserRole.ADMIN)
            val secondAdmin = service.createUser("admin-two", "legacy password".toCharArray(), UserRole.ADMIN)
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            val attempts =
                listOf(firstAdmin to secondAdmin, secondAdmin to firstAdmin).map { (actor, target) ->
                    executor.submit<Result<Unit>> {
                        ready.countDown()
                        start.await()
                        runCatching { service.setUserEnabled(actor, target, false) }
                    }
                }
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                attempts.forEach { it.get(10, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }

            val enabledAdministrators =
                transaction(database) {
                    UserTable
                        .selectAll()
                        .where { (UserTable.role eq UserRole.ADMIN) and (UserTable.status eq UserStatus.ENABLED) }
                        .count()
                }
            assertEquals(1, enabledAdministrators)
        }

    @Test
    fun `obviously invalid unauthenticated inputs are rejected before Argon2`() {
        val previousDefaultDatabase = TransactionManager.defaultDatabase
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        val hasher = mockk<PasswordHasher>()
        try {
            transaction(database) {
                SchemaUtils.create(*M0060_MultiUserIdentity().tables, ExtensionTable, PublishedExtensionTable)
            }
            val clock = Clock.fixed(now, ZoneOffset.UTC)
            val jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "test-audience", 5.minutes, clock)
            val service = IdentityService(database, hasher, jwt, clock, SecureRandom(), 30.days)
            val malformedTokens = listOf("", "a".repeat(42), "a".repeat(44), "!".repeat(43), "a".repeat(43) + "=")

            listOf("", " ", "a".repeat(33)).forEach { username ->
                assertThrows(AuthenticationException::class.java) { service.login(username, "legacy".toCharArray()) }
            }
            listOf("", "a".repeat(257)).forEach { password ->
                assertThrows(AuthenticationException::class.java) { service.login("alice", password.toCharArray()) }
            }
            malformedTokens.forEach { token ->
                assertThrows(AuthenticationException::class.java) { service.rotateRefreshToken(token) }
                assertThrows(RegistrationException::class.java) {
                    service.register(token, "alice", "correct horse battery".toCharArray())
                }
                assertThrows(OneTimeTokenException::class.java) {
                    service.resetPassword(token, "correct horse battery".toCharArray())
                }
            }

            verify(exactly = 0) { hasher.verify(any(), any()) }
            verify(exactly = 0) { hasher.hash(any()) }
        } finally {
            TransactionManager.closeAndUnregister(database)
            TransactionManager.defaultDatabase = previousDefaultDatabase
        }
    }

    @Test
    fun `legacy login accepts non-empty credentials through maximum boundaries`() =
        withService { service, _, _ ->
            val username = "a".repeat(32)
            val password = "p".repeat(256)
            service.createUser(username, password.toCharArray())

            assertTrue(service.login("  $username  ", password.toCharArray()).accessToken.isNotBlank())
        }

    private fun <T> concurrentAttempts(block: () -> T): List<Result<T>> {
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        return try {
            val attempts =
                List(2) {
                    executor.submit<Result<T>> {
                        ready.countDown()
                        start.await()
                        runCatching(block)
                    }
                }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            attempts.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun withService(block: (IdentityService, Database, MutableClock) -> Unit) {
        val previousDefaultDatabase = TransactionManager.defaultDatabase
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        try {
            transaction(database) {
                SchemaUtils.create(*M0060_MultiUserIdentity().tables, ExtensionTable, PublishedExtensionTable)
            }
            val clock = MutableClock(now)
            val jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "test-audience", 5.minutes, clock)
            val service = IdentityService(database, PasswordHasher(SecureRandom()), jwt, clock, SecureRandom(), 30.days)
            block(service, database, clock)
        } finally {
            TransactionManager.closeAndUnregister(database)
            TransactionManager.defaultDatabase = previousDefaultDatabase
        }
    }

    private class MutableClock(
        private var current: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current

        fun advance(duration: kotlin.time.Duration) {
            current = current.plusMillis(duration.inWholeMilliseconds)
        }
    }
}
