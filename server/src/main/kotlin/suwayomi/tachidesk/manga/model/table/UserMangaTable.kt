package suwayomi.tachidesk.manga.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import suwayomi.tachidesk.server.user.model.table.UserTable

object UserMangaTable : Table("user_manga") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val manga = reference("manga_id", MangaTable, ReferenceOption.CASCADE)
    val inLibraryAt = long("in_library_at").default(0)
    val createdAt = long("created_at").default(0)

    override val primaryKey = PrimaryKey(user, manga)

    init {
        index(false, user, inLibraryAt)
    }
}
