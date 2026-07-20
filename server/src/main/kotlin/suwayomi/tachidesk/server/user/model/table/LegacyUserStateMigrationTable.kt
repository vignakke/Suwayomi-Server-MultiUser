package suwayomi.tachidesk.server.user.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.Table

object LegacyUserStateMigrationTable : Table("legacy_user_state_migration") {
    val id = integer("id")
    val completedBy = integer("completed_by").nullable()
    val completedAt = long("completed_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
