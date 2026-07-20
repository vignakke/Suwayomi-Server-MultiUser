package suwayomi.tachidesk.server.database.migration

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import de.neonew.exposed.migrations.helpers.AddTableMigration
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable

@Suppress("ClassName", "unused")
class M0060_MultiUserIdentity : AddTableMigration() {
    private class UserTable : IntIdTable("user_account") {
        val normalizedUsername = varchar("normalized_username", 128).uniqueIndex()
        val passwordHash = varchar("password_hash", 512)
        val role = varchar("role", 16)
        val status = varchar("status", 16)
        val createdAt = long("created_at")
        val updatedAt = long("updated_at")
    }

    private class IdentityBootstrapTable : Table("identity_bootstrap") {
        val id = integer("id")

        override val primaryKey = PrimaryKey(id)
    }

    private class InvitationTable(
        userTable: UserTable,
    ) : IntIdTable("user_invitation") {
        val tokenHash = binary("token_hash", 32).uniqueIndex()
        val createdBy = reference("created_by", userTable, ReferenceOption.RESTRICT)
        val expiresAt = long("expires_at")
        val consumedAt = long("consumed_at").nullable()
        val consumedBy = reference("consumed_by", userTable, ReferenceOption.RESTRICT).nullable()
        val revokedAt = long("revoked_at").nullable()
        val createdAt = long("created_at")
    }

    private class PasswordResetTokenTable(
        userTable: UserTable,
    ) : IntIdTable("password_reset_token") {
        val tokenHash = binary("token_hash", 32).uniqueIndex()
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val createdBy = reference("created_by", userTable, ReferenceOption.RESTRICT)
        val expiresAt = long("expires_at")
        val consumedAt = long("consumed_at").nullable()
        val createdAt = long("created_at")
    }

    private class UserSessionTable(
        userTable: UserTable,
    ) : IntIdTable("user_session") {
        val tokenHash = binary("token_hash", 32).uniqueIndex()
        val familyId = varchar("family_id", 36).index()
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val expiresAt = long("expires_at")
        val revokedAt = long("revoked_at").nullable()
        val createdAt = long("created_at")
        val lastUsedAt = long("last_used_at")
    }

    override val tables: Array<Table>
        get() {
            val userTable = UserTable()
            return arrayOf(
                userTable,
                IdentityBootstrapTable(),
                InvitationTable(userTable),
                UserSessionTable(userTable),
                PasswordResetTokenTable(userTable),
            )
        }
}
