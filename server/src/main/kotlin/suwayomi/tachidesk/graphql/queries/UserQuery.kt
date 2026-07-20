package suwayomi.tachidesk.graphql.queries

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import graphql.schema.DataFetchingEnvironment
import suwayomi.tachidesk.graphql.server.getAttribute
import suwayomi.tachidesk.graphql.types.UserSummary
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.requireAdmin
import suwayomi.tachidesk.server.user.requireUser
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class UserQuery(
    private val identityService: IdentityService = Injekt.get(),
) {
    fun me(dataFetchingEnvironment: DataFetchingEnvironment): UserSummary {
        val userId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireUser()
        return UserSummary.from(identityService.currentUser(userId))
    }

    fun users(dataFetchingEnvironment: DataFetchingEnvironment): List<UserSummary> {
        val administratorId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        return identityService.listUsers(administratorId).map(UserSummary::from)
    }
}
