package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchUpsert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.server.user.AuthenticatedUser
import java.time.Clock

data class ChapterState(
    val chapterId: Int,
    val isRead: Boolean = false,
    val isBookmarked: Boolean = false,
    val lastPageRead: Int = 0,
    val lastReadAt: Long = 0,
    val updatedAt: Long = 0,
)

data class ChapterStatePatch(
    val isRead: Boolean? = null,
    val isBookmarked: Boolean? = null,
    val lastPageRead: Int? = null,
) {
    val isEmpty: Boolean
        get() = isRead == null && isBookmarked == null && lastPageRead == null
}

class UserChapterState(
    private val database: Database? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun get(
        user: AuthenticatedUser,
        chapterId: Int,
    ): ChapterState = get(user, listOf(chapterId)).getValue(chapterId)

    fun get(
        user: AuthenticatedUser,
        chapterIds: Collection<Int>,
    ): Map<Int, ChapterState> {
        val distinctIds = chapterIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()
        return tx { getInTransaction(user, distinctIds) }
    }

    fun update(
        user: AuthenticatedUser,
        chapterIds: Collection<Int>,
        patch: ChapterStatePatch,
    ): Map<Int, ChapterState> {
        val distinctIds = chapterIds.distinct()
        if (distinctIds.isEmpty() || patch.isEmpty) return emptyMap()
        val now = clock.instant().epochSecond
        val chapters =
            tx {
                ChapterTable
                    .select(ChapterTable.id, ChapterTable.manga)
                    .where { ChapterTable.id inList distinctIds }
                    .associate { it[ChapterTable.id].value to it[ChapterTable.manga].value }
            }
        if (chapters.isEmpty()) return emptyMap()
        return CatalogStateLocks.withLocks(chapters.values, chapters.keys) {
            tx {
                val pageCounts =
                    ChapterTable
                        .select(ChapterTable.id, ChapterTable.pageCount)
                        .where { ChapterTable.id inList chapters.keys }
                        .associate { it[ChapterTable.id].value to it[ChapterTable.pageCount] }
                if (pageCounts.isEmpty()) return@tx emptyMap()

                val updates =
                    pageCounts.map { (chapterId, pageCount) ->
                        PatchValues(
                            chapterId = chapterId,
                            isRead = patch.isRead ?: false,
                            isBookmarked = patch.isBookmarked ?: false,
                            lastPageRead = patch.lastPageRead?.coerceAtMost(pageCount)?.coerceAtLeast(0) ?: 0,
                            lastReadAt = if (patch.lastPageRead != null) now else 0,
                        )
                    }

                UserChapterStateTable.batchUpsert(
                    updates,
                    UserChapterStateTable.user,
                    UserChapterStateTable.chapter,
                    onUpdate = {
                        if (patch.isRead != null) it[UserChapterStateTable.isRead] = insertValue(UserChapterStateTable.isRead)
                        if (patch.isBookmarked != null) {
                            it[UserChapterStateTable.isBookmarked] = insertValue(UserChapterStateTable.isBookmarked)
                        }
                        if (patch.lastPageRead != null) {
                            it[UserChapterStateTable.lastPageRead] = insertValue(UserChapterStateTable.lastPageRead)
                            it[UserChapterStateTable.lastReadAt] = insertValue(UserChapterStateTable.lastReadAt)
                        }
                        it[UserChapterStateTable.updatedAt] = insertValue(UserChapterStateTable.updatedAt)
                    },
                    shouldReturnGeneratedValues = false,
                ) { state ->
                    this[UserChapterStateTable.user] = user.id
                    this[UserChapterStateTable.chapter] = state.chapterId
                    this[UserChapterStateTable.isRead] = state.isRead
                    this[UserChapterStateTable.isBookmarked] = state.isBookmarked
                    this[UserChapterStateTable.lastPageRead] = state.lastPageRead
                    this[UserChapterStateTable.lastReadAt] = state.lastReadAt
                    this[UserChapterStateTable.updatedAt] = now
                }
                getInTransaction(user, pageCounts.keys)
            }
        }
    }

    private data class PatchValues(
        val chapterId: Int,
        val isRead: Boolean,
        val isBookmarked: Boolean,
        val lastPageRead: Int,
        val lastReadAt: Long,
    )

    private fun JdbcTransaction.getInTransaction(
        user: AuthenticatedUser,
        chapterIds: Collection<Int>,
    ): Map<Int, ChapterState> {
        val stored =
            UserChapterStateTable
                .selectAll()
                .where {
                    (UserChapterStateTable.user eq user.id) and
                        (UserChapterStateTable.chapter inList chapterIds)
                }.associate { row ->
                    val chapterId = row[UserChapterStateTable.chapter].value
                    chapterId to
                        ChapterState(
                            chapterId = chapterId,
                            isRead = row[UserChapterStateTable.isRead],
                            isBookmarked = row[UserChapterStateTable.isBookmarked],
                            lastPageRead = row[UserChapterStateTable.lastPageRead],
                            lastReadAt = row[UserChapterStateTable.lastReadAt],
                            updatedAt = row[UserChapterStateTable.updatedAt],
                        )
                }
        return chapterIds.associateWith { stored[it] ?: ChapterState(it) }
    }

    private fun <T> tx(block: JdbcTransaction.() -> T): T =
        if (database == null) transaction(statement = block) else transaction(database, statement = block)
}
