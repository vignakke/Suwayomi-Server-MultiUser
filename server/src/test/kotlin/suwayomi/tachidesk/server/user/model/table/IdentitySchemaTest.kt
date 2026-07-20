package suwayomi.tachidesk.server.user.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.server.database.migration.M0060_MultiUserIdentity
import java.util.UUID

class IdentitySchemaTest {
    @Test
    fun `migration creates identity tables with unique normalized usernames`() =
        withIdentitySchema {
            createUser("alice")

            assertThrows(ExposedSQLException::class.java) {
                createUser("alice")
            }
        }

    @Test
    fun `persists user role and status`() =
        withIdentitySchema {
            createUser("admin", UserRole.ADMIN, UserStatus.DISABLED)

            val user = UserTable.selectAll().single()
            assertEquals(UserRole.ADMIN, user[UserTable.role])
            assertEquals(UserStatus.DISABLED, user[UserTable.status])
            assertEquals(1000L, user[UserTable.createdAt])
            assertEquals(2000L, user[UserTable.updatedAt])
        }

    @Test
    fun `invitation hashes are unique and consumption is persisted`() =
        withIdentitySchema {
            val creatorId = createUser("creator")
            val consumerId = createUser("consumer")
            val tokenHash = ByteArray(32) { 1 }
            val invitationId =
                InvitationTable.insertAndGetId {
                    it[InvitationTable.tokenHash] = tokenHash
                    it[createdBy] = creatorId
                    it[expiresAt] = 5000L
                    it[createdAt] = 1000L
                }

            val unconsumed = InvitationTable.selectAll().single()
            assertNull(unconsumed[InvitationTable.consumedAt])
            assertNull(unconsumed[InvitationTable.consumedBy])

            InvitationTable.update({ InvitationTable.id eq invitationId }) {
                it[consumedAt] = 2000L
                it[consumedBy] = consumerId
            }

            val consumed = InvitationTable.selectAll().single()
            assertEquals(2000L, consumed[InvitationTable.consumedAt])
            assertEquals(consumerId, consumed[InvitationTable.consumedBy])
            assertThrows(ExposedSQLException::class.java) {
                InvitationTable.insert {
                    it[InvitationTable.tokenHash] = tokenHash
                    it[createdBy] = creatorId
                    it[expiresAt] = 6000L
                    it[createdAt] = 1000L
                }
            }
        }

    @Test
    fun `session token hashes are unique and revocation is persisted`() =
        withIdentitySchema {
            val userId = createUser("session-user")
            val tokenHash = ByteArray(32) { 2 }
            val familyId = UUID.randomUUID().toString()
            val sessionId =
                UserSessionTable.insertAndGetId {
                    it[UserSessionTable.tokenHash] = tokenHash
                    it[UserSessionTable.familyId] = familyId
                    it[user] = userId
                    it[expiresAt] = 5000L
                    it[createdAt] = 1000L
                    it[lastUsedAt] = 1000L
                }

            val active = UserSessionTable.selectAll().single()
            assertArrayEquals(tokenHash, active[UserSessionTable.tokenHash])
            assertEquals(familyId, active[UserSessionTable.familyId])
            assertNull(active[UserSessionTable.revokedAt])

            UserSessionTable.update({ UserSessionTable.id eq sessionId }) {
                it[revokedAt] = 2000L
                it[lastUsedAt] = 1500L
            }

            val revoked = UserSessionTable.selectAll().single()
            assertEquals(2000L, revoked[UserSessionTable.revokedAt])
            assertEquals(1500L, revoked[UserSessionTable.lastUsedAt])
            assertThrows(ExposedSQLException::class.java) {
                UserSessionTable.insert {
                    it[UserSessionTable.tokenHash] = tokenHash
                    it[UserSessionTable.familyId] = familyId
                    it[user] = userId
                    it[expiresAt] = 6000L
                    it[createdAt] = 1000L
                    it[lastUsedAt] = 1000L
                }
            }
        }

    @Test
    fun `session family is indexed and preserves rotated token rows`() =
        withIdentitySchema {
            val userId = createUser("rotation-user")
            val familyId = UUID.randomUUID().toString()

            repeat(2) { tokenNumber ->
                UserSessionTable.insert {
                    it[tokenHash] = ByteArray(32) { tokenNumber.toByte() }
                    it[UserSessionTable.familyId] = familyId
                    it[user] = userId
                    it[expiresAt] = 5000L
                    it[createdAt] = 1000L + tokenNumber
                    it[lastUsedAt] = 1000L + tokenNumber
                }
            }

            assertEquals(2, UserSessionTable.selectAll().count())
            assertTrue(UserSessionTable.indices.any { it.columns == listOf(UserSessionTable.familyId) && !it.unique })
        }

    @Test
    fun `password reset tokens persist only a unique hash and consumption state`() =
        withIdentitySchema {
            val administratorId = createUser("admin", UserRole.ADMIN)
            val userId = createUser("reset-user")
            val tokenHash = ByteArray(32) { 7 }

            PasswordResetTokenTable.insert {
                it[PasswordResetTokenTable.tokenHash] = tokenHash
                it[user] = userId
                it[createdBy] = administratorId
                it[expiresAt] = 5000L
                it[createdAt] = 1000L
            }

            val token = PasswordResetTokenTable.selectAll().single()
            assertArrayEquals(tokenHash, token[PasswordResetTokenTable.tokenHash])
            assertNull(token[PasswordResetTokenTable.consumedAt])
            assertThrows(ExposedSQLException::class.java) {
                PasswordResetTokenTable.insert {
                    it[PasswordResetTokenTable.tokenHash] = tokenHash
                    it[user] = userId
                    it[createdBy] = administratorId
                    it[expiresAt] = 6000L
                    it[createdAt] = 1000L
                }
            }
        }

    private fun withIdentitySchema(block: JdbcTransaction.() -> Unit) {
        val database = inMemoryDatabase()
        transaction(database) {
            val migrationTables = M0060_MultiUserIdentity().tables
            SchemaUtils.create(*migrationTables)
            migrationTables.forEach {
                assertNotNull(SchemaUtils.listTables().find { name -> name.endsWith(it.tableName, ignoreCase = true) })
            }
            block()
        }
    }

    private fun inMemoryDatabase(): Database =
        Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")

    private fun createUser(
        username: String,
        role: UserRole = UserRole.USER,
        status: UserStatus = UserStatus.ENABLED,
    ): EntityID<Int> =
        UserTable.insertAndGetId {
            it[normalizedUsername] = username
            it[passwordHash] = "\$argon2id\$v=19\$m=65536,t=3,p=1\$salt\$hash"
            it[UserTable.role] = role
            it[UserTable.status] = status
            it[createdAt] = 1000L
            it[updatedAt] = 2000L
        }
}
