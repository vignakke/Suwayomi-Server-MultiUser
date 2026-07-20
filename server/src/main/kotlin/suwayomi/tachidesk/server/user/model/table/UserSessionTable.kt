package suwayomi.tachidesk.server.user.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable

object UserSessionTable : IntIdTable("user_session") {
    val tokenHash = binary("token_hash", 32).uniqueIndex()
    val familyId = varchar("family_id", 36).index()
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val expiresAt = long("expires_at")
    val revokedAt = long("revoked_at").nullable()
    val createdAt = long("created_at")
    val lastUsedAt = long("last_used_at")
}
