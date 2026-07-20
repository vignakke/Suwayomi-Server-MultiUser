/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.server

import com.expediagroup.graphql.generator.execution.FlowSubscriptionExecutionStrategy
import com.expediagroup.graphql.server.execution.GraphQLRequestHandler
import com.expediagroup.graphql.server.execution.GraphQLServer
import graphql.GraphQL
import graphql.GraphqlErrorBuilder
import graphql.execution.AsyncExecutionStrategy
import graphql.execution.DataFetcherExceptionHandler
import graphql.execution.DataFetcherExceptionHandlerResult
import io.github.oshai.kotlinlogging.KotlinLogging
import io.javalin.http.Context
import io.javalin.websocket.WsCloseContext
import io.javalin.websocket.WsMessageContext
import kotlinx.coroutines.flow.map
import suwayomi.tachidesk.graphql.server.subscriptions.ApolloSubscriptionProtocolHandler
import suwayomi.tachidesk.graphql.server.subscriptions.GraphQLSubscriptionHandler
import suwayomi.tachidesk.server.JavalinSetup.future
import suwayomi.tachidesk.server.user.AuthenticationException
import suwayomi.tachidesk.server.user.ForbiddenException
import suwayomi.tachidesk.server.user.InvalidAccessTokenException
import suwayomi.tachidesk.server.user.UnauthorizedException
import tools.jackson.module.kotlin.jacksonObjectMapper

class TachideskGraphQLServer(
    requestParser: JavalinGraphQLRequestParser,
    contextFactory: TachideskGraphQLContextFactory,
    requestHandler: GraphQLRequestHandler,
    subscriptionHandler: GraphQLSubscriptionHandler,
) : GraphQLServer<Context>(requestParser, contextFactory, requestHandler) {
    private val objectMapper = jacksonObjectMapper()
    private val subscriptionProtocolHandler = ApolloSubscriptionProtocolHandler(contextFactory, subscriptionHandler, objectMapper)

    fun handleSubscriptionMessage(context: WsMessageContext) {
        val messages =
            subscriptionProtocolHandler
                .handleMessage(context)
                .map { objectMapper.writeValueAsString(it) }
                .map { context.send(it) }
        subscriptionProtocolHandler.launchMessage(context, messages)
    }

    fun handleSubscriptionDisconnect(context: WsCloseContext) {
        subscriptionProtocolHandler.handleDisconnect(context)
    }

    companion object {
        private val logger = KotlinLogging.logger {}

        internal val exceptionHandler =
            DataFetcherExceptionHandler { handlerParameters ->
                future {
                    val exception = handlerParameters.exception
                    val sourceLocation = handlerParameters.sourceLocation
                    val path = handlerParameters.path

                    val clientError = clientError(exception)
                    if (clientError.code == "INTERNAL_SERVER_ERROR") {
                        logger.error(exception) { "GraphQL execution failed" }
                    } else {
                        logger.debug { "GraphQL request rejected code=${clientError.code}" }
                    }
                    val error =
                        GraphqlErrorBuilder
                            .newError()
                            .message(clientError.message)
                            .path(path)
                            .location(sourceLocation)
                            .extensions(mapOf("code" to clientError.code))
                            .build()

                    DataFetcherExceptionHandlerResult.newResult().error(error).build()
                }
            }

        internal data class ClientError(
            val message: String,
            val code: String,
        )

        internal fun clientError(exception: Throwable): ClientError =
            when (exception) {
                is AuthenticationException, is InvalidAccessTokenException -> ClientError("Authentication failed", "UNAUTHENTICATED")
                is UnauthorizedException -> ClientError("Unauthorized", "UNAUTHORIZED")
                is ForbiddenException -> ClientError("Forbidden", "FORBIDDEN")
                is ClientSafeGraphQLException -> ClientError(exception.message ?: "Invalid request", exception.code)
                is IllegalArgumentException -> ClientError("Invalid request", "BAD_REQUEST")
                else -> ClientError("Internal server error", "INTERNAL_SERVER_ERROR")
            }

        private fun getGraphQLObject(): GraphQL =
            GraphQL
                .newGraphQL(schema)
                .queryExecutionStrategy(AsyncExecutionStrategy(exceptionHandler))
                .mutationExecutionStrategy(AsyncExecutionStrategy(exceptionHandler))
                .subscriptionExecutionStrategy(FlowSubscriptionExecutionStrategy(exceptionHandler))
                .build()

        fun create(): TachideskGraphQLServer {
            val graphQL = getGraphQLObject()

            val requestParser = JavalinGraphQLRequestParser()
            val contextFactory = TachideskGraphQLContextFactory()
            val dataLoaderRegistryFactory = TachideskDataLoaderRegistryFactory.create()
            val requestHandler = GraphQLRequestHandler(graphQL, dataLoaderRegistryFactory)
            val subscriptionHandler = GraphQLSubscriptionHandler(graphQL, dataLoaderRegistryFactory)

            return TachideskGraphQLServer(requestParser, contextFactory, requestHandler, subscriptionHandler)
        }
    }
}
