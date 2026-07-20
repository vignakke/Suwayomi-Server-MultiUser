package suwayomi.tachidesk.server.database

import de.neonew.exposed.migrations.MigrationsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest

class ExtensionPublicationMigrationTest : ApplicationTest() {
    @Test
    fun `M0062 creates unique publication with extension cascade`() =
        transaction {
            val migration = MigrationsTable.selectAll().single { it[MigrationsTable.id].value == 62 }
            assertEquals("ExtensionPublication", migration[MigrationsTable.name])
            assertTrue(SchemaUtils.listTables().any { it.endsWith("published_extension", ignoreCase = true) })

            val admin =
                UserTable.insertAndGetId {
                    it[normalizedUsername] = "publication-admin"
                    it[passwordHash] = "hash"
                    it[role] = UserRole.ADMIN
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = 1
                    it[updatedAt] = 1
                }
            val extension = createExtension("migration.extension")
            PublishedExtensionTable.insert {
                it[PublishedExtensionTable.extension] = extension
                it[publishedAt] = 1
                it[publishedBy] = admin
            }
            assertThrows(ExposedSQLException::class.java) {
                PublishedExtensionTable.insert {
                    it[PublishedExtensionTable.extension] = extension
                    it[publishedAt] = 2
                    it[publishedBy] = admin
                }
            }

            ExtensionTable.deleteWhere { ExtensionTable.id eq extension }
            assertEquals(0, PublishedExtensionTable.selectAll().count())
        }

    private fun createExtension(pkgName: String) =
        ExtensionTable.insertAndGetId {
            it[apkName] = "$pkgName.apk"
            it[name] = pkgName
            it[ExtensionTable.pkgName] = pkgName
            it[versionName] = "1"
            it[versionCode] = 1
            it[extensionLib] = "1.0"
            it[lang] = "en"
            it[contentWarning] = 0
            it[isInstalled] = true
        }
}
