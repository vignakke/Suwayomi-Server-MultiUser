package suwayomi.tachidesk.server.database

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.CategoryMetaTable
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMetaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserDefaultCategoryTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.manga.model.table.UserVirtualCategoryMetaTable
import suwayomi.tachidesk.server.user.model.table.LegacyUserStateMigrationTable
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import java.time.Clock

enum class LegacyUserStateMigrationResult {
    COMPLETED,
    ALREADY_COMPLETED,
    NO_ADMIN,
}

class LegacyUserStateMigrator(
    private val database: Database? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun migrate(): LegacyUserStateMigrationResult = tx { migrateInTransaction() }

    private fun JdbcTransaction.migrateInTransaction(): LegacyUserStateMigrationResult {
        if (
            LegacyUserStateMigrationTable
                .selectAll()
                .where { LegacyUserStateMigrationTable.completedAt.isNotNull() }
                .any()
        ) {
            return LegacyUserStateMigrationResult.ALREADY_COMPLETED
        }

        val administrator =
            UserTable
                .selectAll()
                .where { (UserTable.role eq UserRole.ADMIN) and (UserTable.status eq UserStatus.ENABLED) }
                .orderBy(UserTable.id to SortOrder.ASC)
                .forUpdate()
                .firstOrNull()
                ?.get(UserTable.id)
                ?: return LegacyUserStateMigrationResult.NO_ADMIN

        if (
            LegacyUserStateMigrationTable
                .selectAll()
                .where { LegacyUserStateMigrationTable.completedAt.isNotNull() }
                .any()
        ) {
            return LegacyUserStateMigrationResult.ALREADY_COMPLETED
        }

        LegacyUserStateMigrationTable.insert {
            it[id] = MARKER_ID
        }

        copyLibrary(administrator)
        copyChapterState(administrator)
        copyCategories(administrator)

        LegacyUserStateMigrationTable.update({ LegacyUserStateMigrationTable.id eq MARKER_ID }) {
            it[completedBy] = administrator.value
            it[completedAt] = clock.instant().toEpochMilli()
        }
        return LegacyUserStateMigrationResult.COMPLETED
    }

    private fun JdbcTransaction.copyLibrary(administrator: EntityID<Int>) {
        MangaTable
            .selectAll()
            .where { MangaTable.inLibrary eq true }
            .forEach { manga ->
                val inLibraryAt = manga[MangaTable.inLibraryAt]
                val mangaId = manga[MangaTable.id]
                if (
                    UserMangaTable
                        .selectAll()
                        .where { (UserMangaTable.user eq administrator) and (UserMangaTable.manga eq mangaId) }
                        .empty()
                ) {
                    UserMangaTable.insert {
                        it[user] = administrator
                        it[UserMangaTable.manga] = mangaId
                        it[UserMangaTable.inLibraryAt] = inLibraryAt
                        it[createdAt] = inLibraryAt
                    }
                }
            }
    }

    private fun JdbcTransaction.copyChapterState(administrator: EntityID<Int>) {
        ChapterTable
            .selectAll()
            .where {
                (ChapterTable.isRead eq true) or
                    (ChapterTable.isBookmarked eq true) or
                    (ChapterTable.lastPageRead greater 0) or
                    (ChapterTable.lastReadAt greater 0)
            }.forEach { chapter ->
                val chapterId = chapter[ChapterTable.id]
                if (
                    UserChapterStateTable
                        .selectAll()
                        .where {
                            (UserChapterStateTable.user eq administrator) and
                                (UserChapterStateTable.chapter eq chapterId)
                        }.empty()
                ) {
                    UserChapterStateTable.insert {
                        it[user] = administrator
                        it[UserChapterStateTable.chapter] = chapterId
                        it[isRead] = chapter[ChapterTable.isRead]
                        it[isBookmarked] = chapter[ChapterTable.isBookmarked]
                        it[lastPageRead] = chapter[ChapterTable.lastPageRead]
                        it[lastReadAt] = chapter[ChapterTable.lastReadAt]
                        it[updatedAt] = maxOf(chapter[ChapterTable.lastModifiedAt], chapter[ChapterTable.lastReadAt])
                    }
                }
            }
    }

    private fun JdbcTransaction.copyCategories(administrator: EntityID<Int>) {
        val categoryByName =
            UserCategoryTable
                .selectAll()
                .where { UserCategoryTable.user eq administrator }
                .associate { it[UserCategoryTable.name] to it[UserCategoryTable.id] }
                .toMutableMap()

        CategoryTable
            .selectAll()
            .orderBy(CategoryTable.id to SortOrder.ASC)
            .forEach { legacyCategory ->
                val name = legacyCategory[CategoryTable.name]
                val legacyCategoryId = legacyCategory[CategoryTable.id].value
                val userCategoryId =
                    if (legacyCategoryId == 0) {
                        if (UserDefaultCategoryTable.selectAll().where { UserDefaultCategoryTable.user eq administrator }.empty()) {
                            UserDefaultCategoryTable.insert {
                                it[user] = administrator
                                it[includeInUpdate] = legacyCategory[CategoryTable.includeInUpdate]
                                it[includeInDownload] = legacyCategory[CategoryTable.includeInDownload]
                            }
                        }
                        0
                    } else {
                        categoryByName[name]
                            ?: legacyCategoryId.also { categoryId ->
                                UserCategoryTable.insert {
                                    it[user] = administrator
                                    it[id] = categoryId
                                    it[UserCategoryTable.name] = name
                                    it[order] = legacyCategory[CategoryTable.order]
                                    it[isDefault] = legacyCategory[CategoryTable.isDefault]
                                    it[defaultMarker] = if (legacyCategory[CategoryTable.isDefault]) 1 else null
                                    it[includeInUpdate] = legacyCategory[CategoryTable.includeInUpdate]
                                    it[includeInDownload] = legacyCategory[CategoryTable.includeInDownload]
                                }
                            }
                    }
                categoryByName[name] = userCategoryId

                if (userCategoryId != 0) {
                    CategoryMangaTable
                        .selectAll()
                        .where { CategoryMangaTable.category eq legacyCategory[CategoryTable.id] }
                        .forEach { membership ->
                            val mangaId = membership[CategoryMangaTable.manga]
                            if (
                                UserCategoryMangaTable
                                    .selectAll()
                                    .where {
                                        (UserCategoryMangaTable.user eq administrator) and
                                            (UserCategoryMangaTable.category eq userCategoryId) and
                                            (UserCategoryMangaTable.manga eq mangaId)
                                    }.empty()
                            ) {
                                UserCategoryMangaTable.insert {
                                    it[user] = administrator
                                    it[category] = userCategoryId
                                    it[manga] = mangaId
                                }
                            }
                        }
                }

                CategoryMetaTable
                    .selectAll()
                    .where { CategoryMetaTable.ref eq legacyCategory[CategoryTable.id] }
                    .forEach { legacyMeta ->
                        val key = legacyMeta[CategoryMetaTable.key]
                        if (userCategoryId == 0) {
                            val exists =
                                UserVirtualCategoryMetaTable
                                    .selectAll()
                                    .where {
                                        (UserVirtualCategoryMetaTable.user eq administrator) and
                                            (UserVirtualCategoryMetaTable.key eq key)
                                    }.any()
                            if (!exists) {
                                UserVirtualCategoryMetaTable.insert {
                                    it[user] = administrator
                                    it[UserVirtualCategoryMetaTable.key] = key
                                    it[value] = legacyMeta[CategoryMetaTable.value]
                                }
                            }
                        } else {
                            val exists =
                                UserCategoryMetaTable
                                    .selectAll()
                                    .where {
                                        (UserCategoryMetaTable.user eq administrator) and
                                            (UserCategoryMetaTable.category eq userCategoryId) and
                                            (UserCategoryMetaTable.key eq key)
                                    }.any()
                            if (!exists) {
                                UserCategoryMetaTable.insert {
                                    it[user] = administrator
                                    it[category] = userCategoryId
                                    it[UserCategoryMetaTable.key] = key
                                    it[value] = legacyMeta[CategoryMetaTable.value]
                                }
                            }
                        }
                    }
            }
    }

    private fun <T> tx(block: JdbcTransaction.() -> T): T =
        if (database == null) transaction(statement = block) else transaction(database, statement = block)

    private companion object {
        const val MARKER_ID = 1
    }
}
