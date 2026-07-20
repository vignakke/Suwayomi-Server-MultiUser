package suwayomi.tachidesk.manga.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import suwayomi.tachidesk.manga.model.dataclass.IncludeOrExclude
import suwayomi.tachidesk.server.user.model.table.UserTable

object UserCategoryTable : Table("user_category") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val id = integer("id")
    val name = varchar("name", 64)
    val order = integer("sort_order").default(0)
    val isDefault = bool("is_default").default(false)
    val defaultMarker = integer("default_marker").nullable()
    val includeInUpdate = integer("include_in_update").default(IncludeOrExclude.UNSET.value)
    val includeInDownload = integer("include_in_download").default(IncludeOrExclude.UNSET.value)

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
