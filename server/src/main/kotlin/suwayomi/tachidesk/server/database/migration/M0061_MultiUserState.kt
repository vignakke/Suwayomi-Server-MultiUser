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
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or

@Suppress("ClassName", "unused")
class M0061_MultiUserState : AddTableMigration() {
    private class UserTable : IntIdTable("user_account")

    private class MangaTable : IntIdTable("manga")

    private class ChapterTable : IntIdTable("chapter")

    private class UserMangaTable(
        userTable: UserTable,
        mangaTable: MangaTable,
    ) : Table("user_manga") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val manga = reference("manga_id", mangaTable, ReferenceOption.CASCADE)
        val inLibraryAt = long("in_library_at").default(0)
        val createdAt = long("created_at").default(0)

        override val primaryKey = PrimaryKey(user, manga)

        init {
            index(false, user, inLibraryAt)
        }
    }

    private class UserChapterStateTable(
        userTable: UserTable,
        chapterTable: ChapterTable,
    ) : Table("user_chapter_state") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val chapter = reference("chapter_id", chapterTable, ReferenceOption.CASCADE)
        val isRead = bool("is_read").default(false)
        val isBookmarked = bool("is_bookmarked").default(false)
        val lastPageRead = integer("last_page_read").default(0)
        val lastReadAt = long("last_read_at").default(0)
        val updatedAt = long("updated_at").default(0)

        override val primaryKey = PrimaryKey(user, chapter)

        init {
            check("user_chapter_state_last_page_read_nonnegative") { lastPageRead greaterEq 0 }
            index(false, user, lastReadAt)
            index(false, chapter)
        }
    }

    private class UserCategoryTable(
        userTable: UserTable,
    ) : Table("user_category") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val id = integer("id")
        val name = varchar("name", 64)
        val order = integer("sort_order").default(0)
        val isDefault = bool("is_default").default(false)
        val defaultMarker = integer("default_marker").nullable()
        val includeInUpdate = integer("include_in_update").default(0)
        val includeInDownload = integer("include_in_download").default(0)

        override val primaryKey = PrimaryKey(user, id)

        init {
            uniqueIndex(user, name)
            uniqueIndex(user, defaultMarker)
            check("user_category_default_marker_consistent") {
                ((isDefault eq false) and defaultMarker.isNull()) or ((isDefault eq true) and (defaultMarker eq 1))
            }
            index(false, user, order)
        }
    }

    private class UserCategoryMangaTable(
        userTable: UserTable,
        userCategoryTable: UserCategoryTable,
        userMangaTable: UserMangaTable,
        mangaTable: MangaTable,
    ) : Table("user_category_manga") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val category = integer("category_id")
        val manga = reference("manga_id", mangaTable, ReferenceOption.CASCADE)

        override val primaryKey = PrimaryKey(user, category, manga)

        init {
            foreignKey(user, category, target = userCategoryTable.primaryKey, onDelete = ReferenceOption.CASCADE)
            foreignKey(user, manga, target = userMangaTable.primaryKey, onDelete = ReferenceOption.CASCADE)
            index(false, manga)
        }
    }

    private class UserCategoryMetaTable(
        userTable: UserTable,
        userCategoryTable: UserCategoryTable,
    ) : Table("user_category_meta") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val category = integer("category_id")
        val key = varchar("key", 256)
        val value = text("value")

        override val primaryKey = PrimaryKey(user, category, key)

        init {
            foreignKey(user, category, target = userCategoryTable.primaryKey, onDelete = ReferenceOption.CASCADE)
        }
    }

    private class UserVirtualCategoryMetaTable(
        userTable: UserTable,
    ) : Table("user_virtual_category_meta") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val key = varchar("key", 256)
        val value = text("value")

        override val primaryKey = PrimaryKey(user, key)
    }

    private class UserDefaultCategoryTable(
        userTable: UserTable,
    ) : Table("user_default_category") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val includeInUpdate = integer("include_in_update").default(-1)
        val includeInDownload = integer("include_in_download").default(0)
        override val primaryKey = PrimaryKey(user)
    }

    private class LegacyUserStateMigrationTable : Table("legacy_user_state_migration") {
        val id = integer("id")
        val completedBy = integer("completed_by").nullable()
        val completedAt = long("completed_at").nullable()

        override val primaryKey = PrimaryKey(id)
    }

    override val tables: Array<Table>
        get() {
            val userTable = UserTable()
            val mangaTable = MangaTable()
            val chapterTable = ChapterTable()
            val userCategoryTable = UserCategoryTable(userTable)
            val userMangaTable = UserMangaTable(userTable, mangaTable)
            return arrayOf(
                userMangaTable,
                UserChapterStateTable(userTable, chapterTable),
                userCategoryTable,
                UserCategoryMangaTable(userTable, userCategoryTable, userMangaTable, mangaTable),
                UserCategoryMetaTable(userTable, userCategoryTable),
                UserVirtualCategoryMetaTable(userTable),
                UserDefaultCategoryTable(userTable),
                LegacyUserStateMigrationTable(),
            )
        }
}
