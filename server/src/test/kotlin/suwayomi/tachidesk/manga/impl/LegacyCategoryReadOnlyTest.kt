package suwayomi.tachidesk.manga.impl

import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.impl.backup.proto.handlers.BackupCategoryHandler
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupCategory
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.test.ApplicationTest

class LegacyCategoryReadOnlyTest : ApplicationTest() {
    @Test
    fun `legacy category writers and restore are disabled without changing rollback tables`() {
        val categoryId =
            transaction {
                CategoryTable
                    .insertAndGetId {
                        it[name] = "Rollback"
                        it[order] = 1
                    }.value
            }
        val before = transaction { CategoryTable.selectAll().map { it[CategoryTable.id].value to it[CategoryTable.name] } }

        assertThrows(LegacyCategoryWriteDisabledException::class.java) { Category.createCategory("blocked") }
        assertThrows(LegacyCategoryWriteDisabledException::class.java) {
            Category.updateCategory(categoryId, "blocked", null, null, null)
        }
        assertThrows(LegacyCategoryWriteDisabledException::class.java) { Category.removeCategory(categoryId) }
        assertThrows(LegacyCategoryWriteDisabledException::class.java) { CategoryManga.addMangaToCategory(1, categoryId) }
        assertThrows(LegacyCategoryWriteDisabledException::class.java) {
            BackupCategoryHandler.restore(listOf(BackupCategory("blocked", 1)))
        }

        assertEquals(before, transaction { CategoryTable.selectAll().map { it[CategoryTable.id].value to it[CategoryTable.name] } })
        assertEquals(0, transaction { CategoryMangaTable.selectAll().count() })
    }
}
