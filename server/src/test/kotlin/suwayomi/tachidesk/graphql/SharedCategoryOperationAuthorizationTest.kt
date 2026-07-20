package suwayomi.tachidesk.graphql

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import graphql.GraphQLContext
import graphql.schema.DataFetchingEnvironment
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.queries.UpdateQuery
import suwayomi.tachidesk.graphql.server.ClientSafeGraphQLException
import suwayomi.tachidesk.graphql.subscriptions.UpdateSubscription
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.ForbiddenException
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.model.table.UserRole

class SharedCategoryOperationAuthorizationTest {
    @Test
    fun `normal users cannot read global category update status over HTTP or websocket`() {
        val environment = mockk<DataFetchingEnvironment>()
        every { environment.graphQlContext } returns
            GraphQLContext.of(
                mapOf<Any, Any>(
                    Attribute.TachideskUser to
                        UserType.Authenticated(AuthenticatedUser(2, UserRole.USER, "session")),
                ),
            )

        assertThrows(ForbiddenException::class.java) { UpdateQuery().libraryUpdateStatus(environment) }
        assertThrows(ForbiddenException::class.java) {
            UpdateSubscription().libraryUpdateStatusChanged(
                environment,
                UpdateSubscription.LibraryUpdateStatusChangedInput(10),
            )
        }
        assertThrows(ForbiddenException::class.java) {
            suwayomi
                .tachidesk
                .graphql
                .mutations
                .BackupMutation()
                .createBackup(environment)
        }
    }

    @Test
    fun `administrator backup export is explicitly unsupported`() {
        val environment = mockk<DataFetchingEnvironment>()
        every { environment.graphQlContext } returns
            GraphQLContext.of(
                mapOf<Any, Any>(
                    Attribute.TachideskUser to
                        UserType.Authenticated(AuthenticatedUser(1, UserRole.ADMIN, "admin-session")),
                ),
            )

        val error =
            assertThrows(ClientSafeGraphQLException::class.java) {
                suwayomi
                    .tachidesk
                    .graphql
                    .mutations
                    .BackupMutation()
                    .createBackup(environment)
            }

        kotlin.test.assertEquals("UNSUPPORTED", error.code)
    }
}
