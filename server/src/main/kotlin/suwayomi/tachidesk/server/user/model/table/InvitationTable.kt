package suwayomi.tachidesk.server.user.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable

object InvitationTable : IntIdTable("user_invitation") {
    val tokenHash = binary("token_hash", 32).uniqueIndex()
    val createdBy = reference("created_by", UserTable, ReferenceOption.RESTRICT)
    val expiresAt = long("expires_at")
    val consumedAt = long("consumed_at").nullable()
    val consumedBy = reference("consumed_by", UserTable, ReferenceOption.RESTRICT).nullable()
    val revokedAt = long("revoked_at").nullable()
    val createdAt = long("created_at")
}
