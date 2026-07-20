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
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.server.database.migration.M0060_MultiUserIdentity
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserSessionTable
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.server.user.security.PasswordHasher
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "SUWAYOMI_TEST_POSTGRES_URL", matches = "jdbc:postgresql:.*")
class PostgresIdentityIntegrationTest {
    private lateinit var database: Database
    private lateinit var service: IdentityService
    private val migrationTables = M0060_MultiUserIdentity().tables

    @BeforeAll
    fun connect() {
        database =
            Database.connect(
                url = requireNotNull(System.getenv("SUWAYOMI_TEST_POSTGRES_URL")),
                driver = "org.postgresql.Driver",
                user = requireNotNull(System.getenv("SUWAYOMI_TEST_POSTGRES_USER")),
                password = requireNotNull(System.getenv("SUWAYOMI_TEST_POSTGRES_PASSWORD")),
            )
    }

    @BeforeEach
    fun resetSchema() {
        transaction(database) {
            SchemaUtils.drop(*migrationTables)
            SchemaUtils.create(*migrationTables)
        }
        val clock = Clock.fixed(Instant.parse("2026-07-19T12:00:00Z"), ZoneOffset.UTC)
        val jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "postgres-test", 5.minutes, clock)
        service = IdentityService(database, PasswordHasher(SecureRandom()), jwt, clock, SecureRandom(), 30.days)
    }

    @AfterAll
    fun disconnect() {
        transaction(database) { SchemaUtils.drop(*migrationTables) }
        TransactionManager.closeAndUnregister(database)
    }

    @Test
    fun `invitation has one winner under PostgreSQL concurrency`() {
        val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
        val invitation = service.createInvitation(adminId)

        val attempts =
            concurrentAttempts {
                service.register(
                    invitation.token,
                    "user-${Thread.currentThread().threadId()}",
                    "correct horse battery".toCharArray(),
                )
            }

        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(1, attempts.count { it.exceptionOrNull() is RegistrationException })
    }

    @Test
    fun `password reset has one winner under PostgreSQL concurrency`() {
        val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
        val userId = service.createUser("alice", "old password".toCharArray())
        val reset = service.createPasswordReset(adminId, userId)

        val attempts = concurrentAttempts { service.resetPassword(reset.token, "new secure password".toCharArray()) }

        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(1, attempts.count { it.exceptionOrNull() is OneTimeTokenException })
    }

    @Test
    fun `normalized username has one winner under PostgreSQL concurrency`() {
        val adminId = service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
        val invitations = listOf(service.createInvitation(adminId), service.createInvitation(adminId))
        val index = AtomicInteger()

        val attempts =
            concurrentAttempts {
                val attempt = index.getAndIncrement()
                val invitation = invitations[attempt]
                val username = if (attempt == 0) "  SAME-user  " else "same-USER"
                service.register(invitation.token, username, "correct horse battery".toCharArray())
            }

        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(1, attempts.count { it.exceptionOrNull() is RegistrationException })
    }

    @Test
    fun `refresh rotation and reuse revoke family under PostgreSQL concurrency`() {
        service.createUser("alice", "legacy password".toCharArray())
        val first = service.login("alice", "legacy password".toCharArray())

        val attempts = concurrentAttempts { service.rotateRefreshToken(first.refreshToken) }

        assertEquals(1, attempts.count { it.isSuccess })
        assertEquals(1, attempts.count { it.exceptionOrNull() is AuthenticationException })
        assertEquals(
            0,
            transaction(database) {
                UserSessionTable
                    .selectAll()
                    .where { (UserSessionTable.familyId eq first.sessionFamilyId) and UserSessionTable.revokedAt.isNull() }
                    .count()
            },
        )
    }

    @Test
    fun `concurrent administrator disablement leaves one enabled PostgreSQL administrator`() {
        val firstAdmin = service.createUser("admin-one", "legacy password".toCharArray(), UserRole.ADMIN)
        val secondAdmin = service.createUser("admin-two", "legacy password".toCharArray(), UserRole.ADMIN)
        val index = AtomicInteger()
        val operations = listOf(firstAdmin to secondAdmin, secondAdmin to firstAdmin)

        concurrentAttempts {
            val (actor, target) = operations[index.getAndIncrement()]
            service.setUserEnabled(actor, target, false)
        }

        assertEquals(
            1,
            transaction(database) {
                UserTable
                    .selectAll()
                    .where { (UserTable.role eq UserRole.ADMIN) and (UserTable.status eq UserStatus.ENABLED) }
                    .count()
            },
        )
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
            attempts.map { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}
