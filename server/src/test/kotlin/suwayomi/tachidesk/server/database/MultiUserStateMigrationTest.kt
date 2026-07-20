package suwayomi.tachidesk.server.database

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
import suwayomi.tachidesk.test.ApplicationTest

class MultiUserStateMigrationTest : ApplicationTest() {
    @Test
    fun `application migration startup discovers and runs M0061`() =
        transaction {
            val migration = MigrationsTable.selectAll().single { it[MigrationsTable.id].value == 61 }
            val tables = SchemaUtils.listTables()

            assertEquals("MultiUserState", migration[MigrationsTable.name])
            listOf(
                "user_manga",
                "user_chapter_state",
                "user_category",
                "user_category_manga",
                "legacy_user_state_migration",
            ).forEach { expected ->
                assertTrue(tables.any { it.endsWith(expected, ignoreCase = true) }, "missing table $expected")
            }
        }
}
