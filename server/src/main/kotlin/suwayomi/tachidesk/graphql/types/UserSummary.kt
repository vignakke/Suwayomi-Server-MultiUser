package suwayomi.tachidesk.graphql.types

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import suwayomi.tachidesk.server.user.UserSummary as DomainUserSummary

data class UserSummary(
    val id: Int,
    val username: String,
    val role: String,
    val status: String,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        fun from(summary: DomainUserSummary) =
            UserSummary(
                summary.id,
                summary.username,
                summary.role.name,
                summary.status.name,
                summary.createdAt,
                summary.updatedAt,
            )
    }
}
