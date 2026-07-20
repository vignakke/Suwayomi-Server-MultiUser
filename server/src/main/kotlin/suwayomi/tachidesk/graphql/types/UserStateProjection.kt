package suwayomi.tachidesk.graphql.types

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ResultRow
import suwayomi.tachidesk.manga.impl.user.ChapterState
import suwayomi.tachidesk.manga.impl.user.LibraryMembership
import suwayomi.tachidesk.manga.impl.user.UserChapterState
import suwayomi.tachidesk.manga.impl.user.UserLibrary
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.user.AuthenticatedUser

fun List<ResultRow>.toMangaTypes(user: AuthenticatedUser): List<MangaType> {
    val memberships = UserLibrary().memberships(user, map { it[MangaTable.id].value })
    return map { row -> MangaType(row, memberships[row[MangaTable.id].value]) }
}

fun List<ResultRow>.toChapterTypes(user: AuthenticatedUser): List<ChapterType> {
    val states = UserChapterState().get(user, map { it[ChapterTable.id].value })
    return map { row -> ChapterType(row, states.getValue(row[ChapterTable.id].value)) }
}

fun List<ResultRow>.toJoinedMangaTypes(): List<MangaType> =
    map { row ->
        val mangaId = row[MangaTable.id].value
        val membership =
            row.getOrNull(UserMangaTable.manga)?.let {
                LibraryMembership(mangaId, row[UserMangaTable.inLibraryAt], row[UserMangaTable.createdAt])
            }
        MangaType(row, membership)
    }

fun List<ResultRow>.toJoinedChapterTypes(): List<ChapterType> =
    map { row ->
        val chapterId = row[ChapterTable.id].value
        val state =
            row.getOrNull(UserChapterStateTable.chapter)?.let {
                ChapterState(
                    chapterId = chapterId,
                    isRead = row[UserChapterStateTable.isRead],
                    isBookmarked = row[UserChapterStateTable.isBookmarked],
                    lastPageRead = row[UserChapterStateTable.lastPageRead],
                    lastReadAt = row[UserChapterStateTable.lastReadAt],
                    updatedAt = row[UserChapterStateTable.updatedAt],
                )
            } ?: ChapterState(chapterId)
        ChapterType(row, state)
    }
