package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchUpsert
import org.jetbrains.exposed.v1.jdbc.selectAll
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable

internal object UserChapterStateRemapper {
    fun JdbcTransaction.remapAllUsers(
        oldChapterId: Int,
        replacementChapterId: Int,
    ) {
        if (oldChapterId == replacementChapterId) return

        val oldStates = statesByUser(oldChapterId)
        if (oldStates.isEmpty()) return
        val replacementStates = statesByUser(replacementChapterId)
        val resolved =
            oldStates.map { (userId, oldState) ->
                val replacementState = replacementStates[userId]
                if (replacementState == null || oldState.updatedAt > replacementState.updatedAt) {
                    oldState.copy(chapterId = replacementChapterId)
                } else {
                    replacementState
                }
            }

        UserChapterStateTable.batchUpsert(
            resolved,
            UserChapterStateTable.user,
            UserChapterStateTable.chapter,
            shouldReturnGeneratedValues = false,
        ) { state ->
            this[UserChapterStateTable.user] = state.userId
            this[UserChapterStateTable.chapter] = state.chapterId
            this[UserChapterStateTable.isRead] = state.isRead
            this[UserChapterStateTable.isBookmarked] = state.isBookmarked
            this[UserChapterStateTable.lastPageRead] = state.lastPageRead
            this[UserChapterStateTable.lastReadAt] = state.lastReadAt
            this[UserChapterStateTable.updatedAt] = state.updatedAt
        }
    }

    private fun JdbcTransaction.statesByUser(chapterId: Int): Map<Int, StoredState> =
        UserChapterStateTable
            .selectAll()
            .where { UserChapterStateTable.chapter eq chapterId }
            .associate { row ->
                val userId = row[UserChapterStateTable.user].value
                userId to
                    StoredState(
                        userId = userId,
                        chapterId = chapterId,
                        isRead = row[UserChapterStateTable.isRead],
                        isBookmarked = row[UserChapterStateTable.isBookmarked],
                        lastPageRead = row[UserChapterStateTable.lastPageRead],
                        lastReadAt = row[UserChapterStateTable.lastReadAt],
                        updatedAt = row[UserChapterStateTable.updatedAt],
                    )
            }

    private data class StoredState(
        val userId: Int,
        val chapterId: Int,
        val isRead: Boolean,
        val isBookmarked: Boolean,
        val lastPageRead: Int,
        val lastReadAt: Long,
        val updatedAt: Long,
    )
}
