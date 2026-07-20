package suwayomi.tachidesk.manga.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.greaterEq
import suwayomi.tachidesk.server.user.model.table.UserTable

object UserChapterStateTable : Table("user_chapter_state") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val chapter = reference("chapter_id", ChapterTable, ReferenceOption.CASCADE)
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
