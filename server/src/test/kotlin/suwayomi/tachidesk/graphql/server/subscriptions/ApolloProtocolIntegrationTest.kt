package suwayomi.tachidesk.graphql.server.subscriptions

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import graphql.GraphQL
import graphql.Scalars
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLSchema
import io.javalin.websocket.WsMessageContext
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.server.TachideskGraphQLContextFactory
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.types.AuthMode
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.model.table.UserRole
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.util.UUID

class ApolloProtocolIntegrationTest {
    @Test
    fun `same operation id executes with each websocket tenant context`() =
        runBlocking {
            val firstUser = AuthenticatedUser(101, UserRole.USER, UUID.randomUUID().toString())
            val secondUser = AuthenticatedUser(202, UserRole.USER, UUID.randomUUID().toString())
            val identityService = mockk<IdentityService>()
            every { identityService.verifyAccessIdentity("first-token") } returns firstUser
            every { identityService.verifyAccessIdentity("second-token") } returns secondUser
            every { identityService.revalidateAccessIdentity(firstUser) } returns firstUser
            every { identityService.revalidateAccessIdentity(secondUser) } returns secondUser

            val handler =
                ApolloSubscriptionProtocolHandler(
                    TachideskGraphQLContextFactory(),
                    GraphQLSubscriptionHandler(graphQL()),
                    jacksonObjectMapper(),
                    identityService,
                    authMode = { AuthMode.UI_LOGIN },
                )
            val firstContext = context("first-session")
            val secondContext = context("second-session")

            assertEquals(
                "connection_ack",
                handler
                    .handleMessage(firstContext.message(init("first-token")))
                    .toList()
                    .single()
                    .type,
            )
            assertEquals(
                "connection_ack",
                handler
                    .handleMessage(secondContext.message(init("second-token")))
                    .toList()
                    .single()
                    .type,
            )

            val firstMessages = handler.handleMessage(firstContext.message(subscribe())).toList()
            val secondMessages = handler.handleMessage(secondContext.message(subscribe())).toList()
            val firstResult = firstMessages.first()
            val secondResult = secondMessages.first()

            assertEquals("next", firstResult.type)
            assertEquals("next", secondResult.type)
            assertEquals("complete", firstMessages.last().type)
            assertEquals("complete", secondMessages.last().type)
            assertEquals(mapOf("catalogId" to 7, "tenantId" to 101), responseData(firstResult))
            assertEquals(mapOf("catalogId" to 7, "tenantId" to 202), responseData(secondResult))

            val errorMessages = handler.handleMessage(firstContext.message(subscribe("invalid-operation", "{ missing }"))).toList()
            assertEquals(listOf("error"), errorMessages.map { it.type })
        }

    private fun graphQL(): GraphQL {
        val query =
            GraphQLObjectType
                .newObject()
                .name("Query")
                .field(
                    GraphQLFieldDefinition
                        .newFieldDefinition()
                        .name("catalogId")
                        .type(Scalars.GraphQLInt)
                        .dataFetcher { 7 },
                ).field(
                    GraphQLFieldDefinition
                        .newFieldDefinition()
                        .name("tenantId")
                        .type(Scalars.GraphQLInt)
                        .dataFetcher { environment -> environment.graphQlContext.authenticatedUser().id },
                ).build()
        return GraphQL.newGraphQL(GraphQLSchema.newSchema().query(query).build()).build()
    }

    private fun context(sessionId: String): TestContext {
        val attributes = mutableMapOf<String, Any>()
        val context =
            mockk<WsMessageContext>(relaxed = true).also {
                every { it.sessionId() } returns sessionId
                every { it.attribute<Any>(any()) } answers { attributes[firstArg()] }
                every { it.attribute(any(), any()) } answers { attributes[firstArg()] = secondArg() }
            }
        return TestContext(context)
    }

    private fun TestContext.message(value: String): WsMessageContext = context.also { every { it.message() } returns value }

    private fun init(token: String): String =
        jacksonObjectMapper().writeValueAsString(
            mapOf("type" to "connection_init", "payload" to mapOf("Authorization" to "Bearer $token")),
        )

    private fun subscribe(
        id: String = "shared-operation",
        query: String = "{ catalogId tenantId }",
    ): String =
        jacksonObjectMapper().writeValueAsString(
            mapOf("id" to id, "type" to "subscribe", "payload" to mapOf("query" to query)),
        )

    @Suppress("UNCHECKED_CAST")
    private fun responseData(message: SubscriptionOperationMessage): Map<String, Int> {
        val response = message.payload as com.expediagroup.graphql.server.types.GraphQLResponse<*>
        return response.data as Map<String, Int>
    }

    private data class TestContext(
        val context: WsMessageContext,
    )
}
