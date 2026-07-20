package suwayomi.tachidesk.graphql

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import com.expediagroup.graphql.generator.SchemaGeneratorConfig
import com.expediagroup.graphql.generator.TopLevelObject
import com.expediagroup.graphql.generator.toSchema
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.AsyncExecutionStrategy
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.graphql.mutations.UserMutation
import suwayomi.tachidesk.graphql.queries.UserQuery
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer
import suwayomi.tachidesk.graphql.types.AuthMode
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.database.migration.M0060_MultiUserIdentity
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.getUserFromToken
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.security.PasswordHasher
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class UserAccountGraphqlTest {
    private val now = Instant.parse("2026-07-19T12:00:00Z")

    @Test
    fun `create invitation register me and users execute without secret fields`() =
        withGraphQL { fixture ->
            fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val adminToken = fixture.login("admin", "legacy password")
            val invitation = fixture.createInvitation(adminToken)
            val registration = fixture.register(invitation.token, "alice", "correct horse battery")
            assertSuccess(registration)
            val userToken = registration.path<String>("register", "accessToken")

            val me = fixture.execute(userToken, "query { me { id username role status createdAt updatedAt } }")
            val users = fixture.execute(adminToken, "query { users { id username role status createdAt updatedAt } }")
            val introspection = fixture.execute(null, "{ __type(name: \"UserSummary\") { fields { name } } }")

            assertSuccess(me)
            assertSuccess(users)
            assertEquals("alice", me.path<String>("me", "username"))
            assertEquals(2, users.path<List<Map<String, Any?>>>("users").size)
            val fields = introspection.path<List<Map<String, String>>>("__type", "fields").map { it.getValue("name") }.toSet()
            assertEquals(setOf("id", "username", "role", "status", "createdAt", "updatedAt"), fields)
            assertFalse(fields.any { it.contains("hash", true) || it.contains("password", true) || it.contains("token", true) })
        }

    @Test
    fun `user and visitor are denied every administrator operation`() =
        withGraphQL { fixture ->
            fixture.service.createUser("alice", "legacy password".toCharArray())
            val userToken = fixture.login("alice", "legacy password")
            val operations =
                listOf(
                    "mutation { createInvitation(input: {}) { token } }",
                    "mutation { revokeInvitation(input: { invitationId: 1 }) }",
                    "mutation { revokeUserSessions(input: { userId: 1 }) }",
                    "mutation { deleteUser(input: { userId: 1 }) }",
                    "mutation { setUserEnabled(input: { userId: 1, enabled: false }) }",
                    "mutation { createPasswordReset(input: { userId: 1 }) { token } }",
                    "query { users { id } }",
                )

            operations.forEach { operation ->
                assertError(fixture.execute(userToken, operation), "Forbidden", "FORBIDDEN")
                assertError(fixture.execute(null, operation), "Unauthorized", "UNAUTHORIZED")
            }
        }

    @Test
    fun `registration failures have one GraphQL message and code`() =
        withGraphQL { fixture ->
            val adminId = fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            fixture.service.createUser("alice", "legacy password".toCharArray())
            val adminToken = fixture.login("admin", "legacy password")
            val consumed = fixture.createInvitation(adminToken)
            assertSuccess(fixture.register(consumed.token, "first-user", "correct horse battery"))
            val revoked = fixture.createInvitation(adminToken)
            assertSuccess(fixture.execute(adminToken, "mutation { revokeInvitation(input: { invitationId: ${revoked.id} }) }"))
            val expired = fixture.createInvitation(adminToken, 1)
            fixture.clock.advance(2.hours)
            val renewedAdminToken = fixture.login("admin", "legacy password")
            val duplicate = fixture.createInvitation(renewedAdminToken)

            val failures =
                listOf(
                    fixture.register("unknown", "unknown-user", "correct horse battery"),
                    fixture.register(consumed.token, "consumed-user", "correct horse battery"),
                    fixture.register(revoked.token, "revoked-user", "correct horse battery"),
                    fixture.register(expired.token, "expired-user", "correct horse battery"),
                    fixture.register(duplicate.token, "alice", "correct horse battery"),
                )

            failures.forEach { assertError(it, "Registration failed", "BAD_REQUEST") }
            assertEquals(UserRole.ADMIN, fixture.service.currentUser(adminId).role)
        }

    @Test
    fun `concurrent registrations enforce invitation and username uniqueness generically`() =
        withGraphQL { fixture ->
            fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val adminToken = fixture.login("admin", "legacy password")
            val invitation = fixture.createInvitation(adminToken)

            val oneInvitation =
                concurrentGraphQL {
                    fixture.register(invitation.token, "user-${Thread.currentThread().threadId()}", "correct horse battery")
                }

            assertEquals(1, oneInvitation.count { it.errors.isEmpty() })
            assertEquals(1, oneInvitation.count { it.hasError("Registration failed", "BAD_REQUEST") })
            val first = fixture.createInvitation(adminToken)
            val second = fixture.createInvitation(adminToken)
            val sameUsername =
                listOf(first, second)
                    .let { invitations ->
                        val index = AtomicInteger()
                        concurrentGraphQL {
                            fixture.register(
                                invitations[index.getAndIncrement()].token,
                                "same-user",
                                "correct horse battery",
                            )
                        }
                    }
            assertEquals(1, sameUsername.count { it.errors.isEmpty() })
            assertEquals(1, sameUsername.count { it.hasError("Registration failed", "BAD_REQUEST") })
        }

    @Test
    fun `invitation expiry bounds and registration policy execute through GraphQL`() =
        withGraphQL { fixture ->
            fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val adminToken = fixture.login("admin", "legacy password")
            assertError(fixture.createInvitationResult(adminToken, 0), "Invalid account details", "BAD_REQUEST")
            assertError(fixture.createInvitationResult(adminToken, 169), "Invalid account details", "BAD_REQUEST")

            val policyInvitation = fixture.createInvitation(adminToken)
            listOf(
                fixture.register(policyInvitation.token, "ab", "123456789012"),
                fixture.register(policyInvitation.token, "a".repeat(33), "123456789012"),
                fixture.register(policyInvitation.token, "valid-user", "1".repeat(5)),
                fixture.register(policyInvitation.token, "valid-user", "1".repeat(257)),
            ).forEach { assertError(it, "Invalid account details", "BAD_REQUEST") }
            assertSuccess(fixture.register(policyInvitation.token, "abc", "1".repeat(6)))
            val maxInvitation = fixture.createInvitation(adminToken)
            assertSuccess(fixture.register(maxInvitation.token, "a".repeat(32), "1".repeat(256)))
        }

    @Test
    fun `password reset lifecycle is atomic and revokes old sessions`() =
        withGraphQL { fixture ->
            fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = fixture.service.createUser("alice", "old password".toCharArray())
            val adminToken = fixture.login("admin", "legacy password")
            val oldUserToken = fixture.login("alice", "old password")
            val reset = fixture.createPasswordReset(adminToken, userId)

            assertSuccess(fixture.resetPassword(reset.token, "new secure password"))
            assertError(fixture.execute(oldUserToken, "query { me { id } }"), "Unauthorized", "UNAUTHORIZED")
            assertError(fixture.loginResult("alice", "old password"), "Authentication failed", "UNAUTHENTICATED")
            assertTrue(fixture.login("alice", "new secure password").isNotBlank())
            assertError(fixture.resetPassword(reset.token, "another password"), "Invalid or expired token", "BAD_REQUEST")
            assertError(fixture.resetPassword("unknown", "another password"), "Invalid or expired token", "BAD_REQUEST")

            val expired = fixture.createPasswordReset(adminToken, userId, 1)
            fixture.clock.advance(2.hours)
            assertError(fixture.resetPassword(expired.token, "another password"), "Invalid or expired token", "BAD_REQUEST")
            val renewedAdminToken = fixture.login("admin", "legacy password")
            val active = fixture.createPasswordReset(renewedAdminToken, userId)
            val attempts = concurrentGraphQL { fixture.resetPassword(active.token, "concurrent password") }
            assertEquals(1, attempts.count { it.errors.isEmpty() })
            assertEquals(1, attempts.count { it.hasError("Invalid or expired token", "BAD_REQUEST") })
        }

    @Test
    fun `administrator permanently deletes another account through GraphQL`() =
        withGraphQL { fixture ->
            val adminId = fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = fixture.service.createUser("alice", "secret".toCharArray())
            val adminToken = fixture.login("admin", "legacy password")
            val userToken = fixture.login("alice", "secret")

            assertSuccess(fixture.execute(adminToken, "mutation { deleteUser(input: { userId: $userId }) }"))
            assertError(fixture.execute(userToken, "query { me { id } }"), "Unauthorized", "UNAUTHORIZED")
            val remainingUserIds =
                fixture
                    .execute(adminToken, "query { users { id } }")
                    .path<List<Map<String, Int>>>("users")
                    .map { it.getValue("id") }
            assertEquals(listOf(adminId), remainingUserIds)
            assertError(
                fixture.execute(adminToken, "mutation { deleteUser(input: { userId: $adminId }) }"),
                "Account operation not allowed",
                "BAD_REQUEST",
            )
        }

    @Test
    fun `password reset and invitation expiry policy bounds are enforced through GraphQL`() =
        withGraphQL { fixture ->
            fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = fixture.service.createUser("alice", "old password".toCharArray())
            val adminToken = fixture.login("admin", "legacy password")
            listOf(0, 25).forEach { hours ->
                assertError(
                    fixture.createPasswordResetResult(adminToken, userId, hours),
                    "Invalid account details",
                    "BAD_REQUEST",
                )
            }
            val reset = fixture.createPasswordReset(adminToken, userId)
            assertError(fixture.resetPassword(reset.token, "1".repeat(5)), "Invalid account details", "BAD_REQUEST")
            assertError(fixture.resetPassword(reset.token, "1".repeat(257)), "Invalid account details", "BAD_REQUEST")
            assertSuccess(fixture.resetPassword(reset.token, "1".repeat(6)))
        }

    @Test
    fun `account status guards logout and revocation execute through authenticated GraphQL context`() =
        withGraphQL { fixture ->
            val adminId = fixture.service.createUser("admin", "legacy password".toCharArray(), UserRole.ADMIN)
            val secondAdminId = fixture.service.createUser("admin-two", "legacy password".toCharArray(), UserRole.ADMIN)
            val userId = fixture.service.createUser("alice", "legacy password".toCharArray())
            val adminToken = fixture.login("admin", "legacy password")
            assertError(
                fixture.execute(adminToken, "mutation { setUserEnabled(input: { userId: $adminId, enabled: false }) }"),
                "Account operation not allowed",
                "BAD_REQUEST",
            )
            val userToken = fixture.login("alice", "legacy password")

            assertSuccess(fixture.execute(adminToken, "mutation { setUserEnabled(input: { userId: $userId, enabled: false }) }"))
            assertError(fixture.execute(userToken, "query { me { id } }"), "Unauthorized", "UNAUTHORIZED")
            assertSuccess(fixture.execute(adminToken, "mutation { setUserEnabled(input: { userId: $userId, enabled: true }) }"))
            val enabledToken = fixture.login("alice", "legacy password")
            assertSuccess(fixture.execute(adminToken, "mutation { revokeUserSessions(input: { userId: $userId }) }"))
            assertError(fixture.execute(enabledToken, "query { me { id } }"), "Unauthorized", "UNAUTHORIZED")

            assertSuccess(
                fixture.execute(adminToken, "mutation { setUserEnabled(input: { userId: $secondAdminId, enabled: false }) }"),
            )
            assertError(
                fixture.execute(adminToken, "mutation { setUserEnabled(input: { userId: $adminId, enabled: false }) }"),
                "Account operation not allowed",
                "BAD_REQUEST",
            )
            val logoutToken = fixture.login("alice", "legacy password")
            assertSuccess(fixture.execute(logoutToken, "mutation { logout }"))
            assertError(fixture.execute(logoutToken, "query { me { id } }"), "Unauthorized", "UNAUTHORIZED")
        }

    @Test
    fun `concurrent administrator GraphQL disablement preserves one enabled administrator`() =
        withGraphQL { fixture ->
            val firstAdminId = fixture.service.createUser("admin-one", "legacy password".toCharArray(), UserRole.ADMIN)
            val secondAdminId = fixture.service.createUser("admin-two", "legacy password".toCharArray(), UserRole.ADMIN)
            val operations =
                listOf(
                    fixture.login("admin-one", "legacy password") to secondAdminId,
                    fixture.login("admin-two", "legacy password") to firstAdminId,
                )
            val index = AtomicInteger()

            val results =
                concurrentGraphQL {
                    val (token, targetId) = operations[index.getAndIncrement()]
                    fixture.execute(token, "mutation { setUserEnabled(input: { userId: $targetId, enabled: false }) }")
                }

            assertEquals(1, results.count { it.errors.isEmpty() })
            assertEquals(1, results.count { it.errors.size == 1 })
            val enabled =
                listOf(firstAdminId, secondAdminId)
                    .count { userId ->
                        fixture.service
                            .currentUser(userId)
                            .status.name == "ENABLED"
                    }
            assertEquals(1, enabled)
        }

    private fun concurrentGraphQL(block: () -> ExecutionResult): List<ExecutionResult> {
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        return try {
            val attempts =
                List(2) {
                    executor.submit<ExecutionResult> {
                        ready.countDown()
                        start.await()
                        block()
                    }
                }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            attempts.map { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun assertSuccess(result: ExecutionResult) {
        assertEquals(emptyList<Any>(), result.errors)
    }

    private fun assertError(
        result: ExecutionResult,
        message: String,
        code: String,
    ) {
        assertTrue(result.hasError(message, code), result.errors.toString())
    }

    private fun ExecutionResult.hasError(
        message: String,
        code: String,
    ): Boolean = errors.size == 1 && errors.single().message == message && errors.single().extensions?.get("code") == code

    @Suppress("UNCHECKED_CAST")
    private fun <T> ExecutionResult.path(vararg names: String): T {
        var value: Any? = getData<Map<String, Any?>>()
        names.forEach { name -> value = (value as Map<String, Any?>)[name] }
        return value as T
    }

    private fun withGraphQL(block: (Fixture) -> Unit) {
        val previousDefaultDatabase = TransactionManager.defaultDatabase
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        try {
            transaction(database) {
                SchemaUtils.create(*M0060_MultiUserIdentity().tables, ExtensionTable, PublishedExtensionTable)
            }
            val clock = MutableClock(now)
            val jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "test-audience", 5.minutes, clock)
            val service = IdentityService(database, PasswordHasher(SecureRandom()), jwt, clock, SecureRandom(), 30.days)
            val schema =
                toSchema(
                    SchemaGeneratorConfig(
                        supportedPackages = listOf("suwayomi.tachidesk.graphql"),
                        hooks = CustomSchemaGeneratorHooks(),
                    ),
                    queries = listOf(TopLevelObject(UserQuery(service))),
                    mutations = listOf(TopLevelObject(UserMutation(service))),
                )
            val graphQL =
                GraphQL
                    .newGraphQL(schema)
                    .queryExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                    .mutationExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                    .build()

            block(Fixture(graphQL, service, clock))
        } finally {
            TransactionManager.closeAndUnregister(database)
            TransactionManager.defaultDatabase = previousDefaultDatabase
        }
    }

    private data class OneTimePayload(
        val id: Int,
        val token: String,
    )

    private inner class Fixture(
        private val graphQL: GraphQL,
        val service: IdentityService,
        val clock: MutableClock,
    ) {
        fun execute(
            accessToken: String?,
            operation: String,
        ): ExecutionResult {
            val user = getUserFromToken(accessToken, service, AuthMode.UI_LOGIN)
            return graphQL.execute(
                ExecutionInput
                    .newExecutionInput()
                    .query(operation)
                    .graphQLContext { builder -> builder.of(mapOf<Any, Any>(Attribute.TachideskUser to user)) }
                    .build(),
            )
        }

        fun login(
            username: String,
            password: String,
        ): String {
            val result = loginResult(username, password)
            assertSuccess(result)
            return result.path("login", "accessToken")
        }

        fun loginResult(
            username: String,
            password: String,
        ): ExecutionResult =
            execute(
                null,
                "mutation { login(input: { username: \"$username\", password: \"$password\" }) { accessToken } }",
            )

        fun register(
            invitationToken: String,
            username: String,
            password: String,
        ): ExecutionResult =
            execute(
                null,
                "mutation { register(input: { invitationToken: \"$invitationToken\", username: \"$username\", " +
                    "password: \"$password\" }) { accessToken refreshToken } }",
            )

        fun createInvitation(
            adminToken: String,
            expiresInHours: Int? = null,
        ): OneTimePayload {
            val result = createInvitationResult(adminToken, expiresInHours)
            assertSuccess(result)
            return OneTimePayload(result.path("createInvitation", "id"), result.path("createInvitation", "token"))
        }

        fun createInvitationResult(
            adminToken: String,
            expiresInHours: Int?,
        ): ExecutionResult {
            val expiry = expiresInHours?.let { "expiresInHours: $it" }.orEmpty()
            return execute(adminToken, "mutation { createInvitation(input: { $expiry }) { id token expiresAt } }")
        }

        fun createPasswordReset(
            adminToken: String,
            userId: Int,
            expiresInHours: Int? = null,
        ): OneTimePayload {
            val result = createPasswordResetResult(adminToken, userId, expiresInHours)
            assertSuccess(result)
            return OneTimePayload(result.path("createPasswordReset", "id"), result.path("createPasswordReset", "token"))
        }

        fun createPasswordResetResult(
            adminToken: String,
            userId: Int,
            expiresInHours: Int?,
        ): ExecutionResult {
            val expiry = expiresInHours?.let { ", expiresInHours: $it" }.orEmpty()
            return execute(
                adminToken,
                "mutation { createPasswordReset(input: { userId: $userId$expiry }) { id token expiresAt } }",
            )
        }

        fun resetPassword(
            token: String,
            password: String,
        ): ExecutionResult =
            execute(
                null,
                "mutation { resetPassword(input: { resetToken: \"$token\", password: \"$password\" }) { success } }",
            )
    }

    private class MutableClock(
        private var current: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current

        fun advance(duration: Duration) {
            current = current.plusMillis(duration.inWholeMilliseconds)
        }
    }
}
