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

object UserCategoryMangaTable : Table("user_category_manga") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val category = integer("category_id")
    val manga = reference("manga_id", MangaTable, ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(user, category, manga)

    init {
        foreignKey(user, category, target = UserCategoryTable.primaryKey, onDelete = ReferenceOption.CASCADE)
        foreignKey(user, manga, target = UserMangaTable.primaryKey, onDelete = ReferenceOption.CASCADE)
        index(false, manga)
    }
}
