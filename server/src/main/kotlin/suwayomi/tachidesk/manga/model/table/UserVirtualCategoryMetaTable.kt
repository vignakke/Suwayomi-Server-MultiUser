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

object UserVirtualCategoryMetaTable : Table("user_virtual_category_meta") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val key = varchar("key", 256)
    val value = text("value")

    override val primaryKey = PrimaryKey(user, key)
}
