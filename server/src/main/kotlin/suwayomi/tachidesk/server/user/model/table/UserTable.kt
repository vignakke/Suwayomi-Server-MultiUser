package suwayomi.tachidesk.server.user.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.dao.id.IntIdTable

object UserTable : IntIdTable("user_account") {
    val normalizedUsername = varchar("normalized_username", 128).uniqueIndex()
    val passwordHash = varchar("password_hash", 512)
    val role = enumerationByName("role", 16, UserRole::class)
    val status = enumerationByName("status", 16, UserStatus::class)
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
}
