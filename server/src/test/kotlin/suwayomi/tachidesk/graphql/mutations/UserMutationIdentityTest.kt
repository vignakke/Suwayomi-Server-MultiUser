package suwayomi.tachidesk.graphql.mutations

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import graphql.schema.DataFetchingEnvironment
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.graphql.server.toGraphQLContext
import suwayomi.tachidesk.graphql.types.AuthMode
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.database.migration.M0060_MultiUserIdentity
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.AuthenticationException
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.getUserFromToken
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.security.PasswordHasher
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class UserMutationIdentityTest {
    private val now = Instant.parse("2026-07-19T12:00:00Z")

    @Test
    fun `login resolver uses database identity and token resolves through UI login`() =
        withService { service ->
            val userId = service.createUser("alice", "password".toCharArray(), UserRole.ADMIN)
            val mutation = UserMutation(service)

            val payload = mutation.login(visitorEnvironment(), UserMutation.LoginInput(username = "alice", password = "password"))
            val resolved = getUserFromToken(payload.accessToken, service, AuthMode.UI_LOGIN)

            assertEquals(userId, (resolved as UserType.Authenticated).user.id)
            assertEquals(UserRole.ADMIN, resolved.user.role)
            assertTrue(payload.refreshToken.isNotBlank())
        }

    @Test
    fun `refresh resolver rotates and returns both replacement tokens`() =
        withService { service ->
            service.createUser("alice", "password".toCharArray())
            val mutation = UserMutation(service)
            val login = mutation.login(visitorEnvironment(), UserMutation.LoginInput(username = "alice", password = "password"))

            val refreshed = mutation.refreshToken(UserMutation.RefreshTokenInput(refreshToken = login.refreshToken))

            assertNotEquals(login.refreshToken, refreshed.refreshToken)
            assertTrue(refreshed.accessToken.isNotBlank())
            assertTrue(getUserFromToken(refreshed.accessToken, service, AuthMode.UI_LOGIN) is UserType.Authenticated)
            assertThrows(AuthenticationException::class.java) {
                mutation.refreshToken(UserMutation.RefreshTokenInput(refreshToken = login.refreshToken))
            }
        }

    @Test
    fun `resolver authentication failures are generic`() =
        withService { service ->
            service.createUser("alice", "password".toCharArray())
            val mutation = UserMutation(service)

            val loginFailure =
                assertThrows(AuthenticationException::class.java) {
                    mutation.login(visitorEnvironment(), UserMutation.LoginInput(username = "missing", password = "wrong"))
                }
            val refreshFailure =
                assertThrows(AuthenticationException::class.java) {
                    mutation.refreshToken(UserMutation.RefreshTokenInput(refreshToken = "invalid"))
                }

            assertEquals(loginFailure.message, refreshFailure.message)
        }

    @Test
    fun `login while authenticated uses the same generic failure`() =
        withService { service ->
            service.createUser("alice", "password".toCharArray())
            val mutation = UserMutation(service)
            val wrongCredentials =
                assertThrows(AuthenticationException::class.java) {
                    mutation.login(visitorEnvironment(), UserMutation.LoginInput(username = "missing", password = "wrong"))
                }
            val identity = AuthenticatedUser(1, UserRole.USER, UUID.randomUUID().toString())

            val alreadyAuthenticated =
                assertThrows(AuthenticationException::class.java) {
                    mutation.login(
                        environment(UserType.Authenticated(identity)),
                        UserMutation.LoginInput(username = "alice", password = "password"),
                    )
                }

            assertEquals(wrongCredentials.message, alreadyAuthenticated.message)
        }

    @Test
    fun `disabled and revoked sessions fail immediately through UI login`() =
        withService { service ->
            val firstUser = service.createUser("alice", "password".toCharArray())
            val secondUser = service.createUser("bob", "password".toCharArray())
            val first = service.login("alice", "password".toCharArray())
            val second = service.login("bob", "password".toCharArray())

            service.disableUser(firstUser)
            service.revokeAllSessions(secondUser)

            assertEquals(UserType.Visitor, getUserFromToken(first.accessToken, service, AuthMode.UI_LOGIN))
            assertEquals(UserType.Visitor, getUserFromToken(second.accessToken, service, AuthMode.UI_LOGIN))
        }

    private fun visitorEnvironment(): DataFetchingEnvironment = environment(UserType.Visitor)

    private fun environment(user: UserType): DataFetchingEnvironment =
        mockk<DataFetchingEnvironment>().also {
            every { it.graphQlContext } returns
                mapOf<Any, Any>(Attribute.TachideskUser to user).toGraphQLContext()
        }

    private fun withService(block: (IdentityService) -> Unit) {
        val previousDefaultDatabase = TransactionManager.defaultDatabase
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        try {
            transaction(database) { SchemaUtils.create(*M0060_MultiUserIdentity().tables) }
            val clock = Clock.fixed(now, ZoneOffset.UTC)
            val jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "test-audience", 5.minutes, clock)
            val service = IdentityService(database, PasswordHasher(SecureRandom()), jwt, clock, SecureRandom(), 30.days)

            block(service)
        } finally {
            TransactionManager.closeAndUnregister(database)
            TransactionManager.defaultDatabase = previousDefaultDatabase
        }
    }
}
