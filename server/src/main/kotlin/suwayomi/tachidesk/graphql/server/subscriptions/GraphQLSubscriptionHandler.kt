/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.server.subscriptions

import com.expediagroup.graphql.dataloader.KotlinDataLoaderRegistryFactory
import com.expediagroup.graphql.server.extensions.toExecutionInput
import com.expediagroup.graphql.server.extensions.toGraphQLKotlinType
import com.expediagroup.graphql.server.extensions.toGraphQLResponse
import com.expediagroup.graphql.server.types.GraphQLRequest
import com.expediagroup.graphql.server.types.GraphQLResponse
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.GraphqlErrorBuilder
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer

open class GraphQLSubscriptionHandler(
    private val graphQL: GraphQL,
    private val dataLoaderRegistryFactory: KotlinDataLoaderRegistryFactory? = null,
) {
    private val logger = KotlinLogging.logger {}

    open fun executeSubscription(
        graphQLRequest: GraphQLRequest,
        graphQLContext: GraphQLContext = GraphQLContext.of(emptyMap<Any, Any>()),
    ): Flow<GraphQLResponse<*>> {
        val dataLoaderRegistry = dataLoaderRegistryFactory?.generate(graphQLContext)
        val input = graphQLRequest.toExecutionInput(graphQLContext, dataLoaderRegistry)

        val res = graphQL.execute(input)
        val data = res.getData<Any?>()
        if (data !is Flow<*>) return flowOf(res.toGraphQLResponse())

        @Suppress("UNCHECKED_CAST")
        val mapped = (data as Flow<ExecutionResult>).map { result -> result.toGraphQLResponse() }
        return mapped.catch { throwable ->
            logger.error(throwable) { "GraphQL subscription flow failed" }
            val clientError = TachideskGraphQLServer.clientError(throwable)
            val error =
                GraphqlErrorBuilder
                    .newError()
                    .message(clientError.message)
                    .extensions(mapOf("code" to clientError.code))
                    .build()
            emit(GraphQLResponse<Any?>(errors = listOf(error.toGraphQLKotlinType())))
        }
    }
}
