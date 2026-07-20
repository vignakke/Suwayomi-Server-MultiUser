package suwayomi.tachidesk.server.user.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import de.neonew.exposed.migrations.MigrationsTable
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.test.ApplicationTest

class IdentityMigrationTest : ApplicationTest() {
    @Test
    fun `application migration startup discovers and runs M0060`() =
        transaction {
            val migration = MigrationsTable.selectAll().single { it[MigrationsTable.id].value == 60 }

            assertEquals("MultiUserIdentity", migration[MigrationsTable.name])
            assertTrue(SchemaUtils.listTables().any { it.endsWith("user_session", ignoreCase = true) })
            assertTrue(SchemaUtils.listTables().any { it.endsWith("password_reset_token", ignoreCase = true) })
            assertTrue(
                UserSessionTable.indices.any {
                    it.columns == listOf(UserSessionTable.familyId) && !it.unique
                },
            )
        }

    @Test
    fun `database startup reports successful migration`() {
        val database = transaction { db }
        assertTrue(databaseUp(database))
    }
}
