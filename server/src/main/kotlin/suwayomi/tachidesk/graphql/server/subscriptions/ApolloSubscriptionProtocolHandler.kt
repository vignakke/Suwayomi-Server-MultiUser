/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.server.subscriptions

import com.expediagroup.graphql.server.types.GraphQLRequest
import io.github.oshai.kotlinlogging.KotlinLogging
import io.javalin.http.Header
import io.javalin.websocket.WsContext
import io.javalin.websocket.WsMessageContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.eclipse.jetty.websocket.core.CloseStatus
import suwayomi.tachidesk.graphql.server.TachideskGraphQLContextFactory
import suwayomi.tachidesk.graphql.server.getAttribute
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.ClientMessages.GQL_CONNECTION_INIT
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.ClientMessages.GQL_SUBSCRIBE
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.CommonMessages.GQL_COMPLETE
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.CommonMessages.GQL_PING
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.CommonMessages.GQL_PONG
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.ServerMessages.GQL_CONNECTION_ACK
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.ServerMessages.GQL_ERROR
import suwayomi.tachidesk.graphql.server.subscriptions.SubscriptionOperationMessage.ServerMessages.GQL_NEXT
import suwayomi.tachidesk.graphql.server.toGraphQLContext
import suwayomi.tachidesk.graphql.types.AuthMode
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.JavalinSetup.getAttributeOrSet
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.InvalidAccessTokenException
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.bearerToken
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.convertValue
import tools.jackson.module.kotlin.readValue
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Implementation of the `graphql-transport-ws` protocol defined by Denis Badurina
 * https://github.com/enisdenjo/graphql-ws/blob/master/PROTOCOL.md
 * ported for Javalin
 */
class ApolloSubscriptionProtocolHandler internal constructor(
    private val contextFactory: TachideskGraphQLContextFactory,
    private val subscriptionHandler: GraphQLSubscriptionHandler,
    private val objectMapper: ObjectMapper,
    private val identityService: IdentityService = Injekt.get(),
    private val sessionState: ApolloSubscriptionSessionState = ApolloSubscriptionSessionState(),
    private val authMode: () -> AuthMode = { serverConfig.authMode.value },
) {
    companion object {
        private const val OPERATION_ID_FINGERPRINT_LENGTH = 12
    }

    private val logger = KotlinLogging.logger {}
    private val pongMessage = SubscriptionOperationMessage(type = GQL_PONG.type)
    private val basicConnectionErrorMessage = SubscriptionOperationMessage(type = GQL_ERROR.type)
    private val acknowledgeMessage = SubscriptionOperationMessage(GQL_CONNECTION_ACK.type)

    fun handleMessage(context: WsMessageContext): Flow<SubscriptionOperationMessage> {
        val operationMessage = convertToMessageOrNull(context.message()) ?: return flowOf(basicConnectionErrorMessage)

        if (operationMessage.type != GQL_PING.type) {
            logger.debug {
                "GraphQL subscription client message type=${safeMessageType(operationMessage.type)} " +
                    "operationId=${operationIdFingerprint(operationMessage.id)}"
            }
        }

        return try {
            when (operationMessage.type) {
                GQL_CONNECTION_INIT.type -> onInit(operationMessage, context)
                GQL_SUBSCRIBE.type -> startSubscription(operationMessage, context)
                GQL_COMPLETE.type -> onComplete(operationMessage, context)
                GQL_PING.type -> onPing()
                GQL_PONG.type -> emptyFlow()
                else -> onUnknownOperation(operationMessage, context)
            }
        } catch (exception: Exception) {
            onException(exception)
        }
    }

    fun handleDisconnect(context: WsContext) {
        onDisconnect(context)
    }

    fun launchMessage(
        context: WsMessageContext,
        flow: Flow<*>,
    ) {
        sessionState.launchInSession(context, flow)
    }

    private fun convertToMessageOrNull(payload: String): SubscriptionOperationMessage? =
        try {
            objectMapper.readValue(payload)
        } catch (exception: Exception) {
            logger.error(exception) { "Error parsing the subscription message" }
            null
        }

    private fun startSubscription(
        operationMessage: SubscriptionOperationMessage,
        context: WsContext,
    ): Flow<SubscriptionOperationMessage> {
        if (operationMessage.id == null) {
            logger.error { "GraphQL subscription operation id is required" }
            return flowOf(basicConnectionErrorMessage)
        }

        when (sessionState.reserveOperation(context, operationMessage.id)) {
            ApolloSubscriptionSessionState.ReservationResult.NOT_INITIALIZED -> {
                sessionState.terminateSession(context, CloseStatus(4401, "Unauthorized"))
                return emptyFlow()
            }

            ApolloSubscriptionSessionState.ReservationResult.DUPLICATE -> {
                sessionState.terminateSession(context, CloseStatus(4409, "Subscriber for ${operationMessage.id} already exists"))
                logger.info { "Already subscribed to operation ${operationMessage.id} for session ${context.sessionId()}" }
                return emptyFlow()
            }

            ApolloSubscriptionSessionState.ReservationResult.CLOSED -> {
                return emptyFlow()
            }

            ApolloSubscriptionSessionState.ReservationResult.RESERVED -> {
                Unit
            }
        }

        var prepared = false
        try {
            val graphQLContext = sessionState.getGraphQLContext(context)
            if (!revalidateSession(context, graphQLContext)) return emptyFlow()
            val payload = operationMessage.payload
            if (payload == null) {
                logger.error { "GraphQL subscription payload was null instead of a GraphQLRequest object" }
                return flowOf(SubscriptionOperationMessage(type = GQL_ERROR.type, id = operationMessage.id))
            }
            val request = objectMapper.convertValue<GraphQLRequest>(payload)
            var hasErrors = false
            val result =
                subscriptionHandler
                    .executeSubscription(request, graphQLContext)
                    .takeWhile { revalidateSession(context, graphQLContext) }
                    .map {
                        if (it.errors?.isNotEmpty() == true) {
                            hasErrors = true
                            SubscriptionOperationMessage(type = GQL_ERROR.type, id = operationMessage.id, payload = it.errors)
                        } else {
                            SubscriptionOperationMessage(type = GQL_NEXT.type, id = operationMessage.id, payload = it)
                        }
                    }.onCompletion {
                        val job = currentCoroutineContext().job
                        sessionState.finishOperation(context, operationMessage.id, job)
                        if (it == null && !hasErrors) {
                            emitAll(flowOf(SubscriptionOperationMessage(type = GQL_COMPLETE.type, id = operationMessage.id)))
                        }
                    }.onStart {
                        sessionState.attachReservedOperation(context, operationMessage.id, currentCoroutineContext().job)
                    }
            prepared = true
            return result
        } catch (exception: Exception) {
            logger.error(exception) { "Error running graphql subscription" }
            return flowOf(SubscriptionOperationMessage(type = GQL_ERROR.type, id = operationMessage.id))
        } finally {
            if (!prepared) sessionState.releaseReservation(context, operationMessage.id)
        }
    }

    private fun onInit(
        operationMessage: SubscriptionOperationMessage,
        context: WsContext,
    ): Flow<SubscriptionOperationMessage> {
        @Suppress("UNCHECKED_CAST")
        val payload = operationMessage.payload as? Map<String, Any?>
        val token = payload?.let { it[Header.AUTHORIZATION] as? String }
        val existingUser = context.getAttributeOrSet(Attribute.TachideskUser) { UserType.Visitor }
        val user = resolveConnectionInitUser(existingUser, token, authMode(), identityService)
        val graphQLContext = createContext(user, context)
        return when (sessionState.initialize(context, graphQLContext)) {
            ApolloSubscriptionSessionState.InitializationResult.INITIALIZED -> {
                context.attribute(Attribute.TachideskUser.name, user)
                flowOf(acknowledgeMessage)
            }

            ApolloSubscriptionSessionState.InitializationResult.ALREADY_INITIALIZED -> {
                sessionState.terminateSession(context, CloseStatus(4429, "Too many initialization requests"))
                emptyFlow()
            }

            ApolloSubscriptionSessionState.InitializationResult.CLOSED -> {
                emptyFlow()
            }
        }
    }

    /**
     * Generate the context and save it for all future messages.
     */
    private fun createContext(
        user: UserType,
        context: WsContext,
    ): graphql.GraphQLContext =
        runBlocking {
            contextFactory.generateContextMap(user, context).toGraphQLContext()
        }

    /**
     * Called with the publisher has completed on its own.
     */
    private fun onComplete(
        operationMessage: SubscriptionOperationMessage,
        context: WsContext,
    ): Flow<SubscriptionOperationMessage> {
        sessionState.completeOperation(context, operationMessage.id)
        return emptyFlow()
    }

    private fun onPing(): Flow<SubscriptionOperationMessage> = flowOf(pongMessage)

    private fun onDisconnect(context: WsContext): Flow<SubscriptionOperationMessage> {
        logger.debug { "Session \"${context.sessionId()}\" disconnected" }
        sessionState.terminateSession(context, CloseStatus(1000, "Normal Closure"))
        return emptyFlow()
    }

    private fun onUnknownOperation(
        operationMessage: SubscriptionOperationMessage,
        context: WsContext,
    ): Flow<SubscriptionOperationMessage> {
        logger.debug {
            "Unknown subscription operation type=unknown operationId=${operationIdFingerprint(operationMessage.id)}"
        }
        sessionState.completeOperation(context, operationMessage.id)
        return emptyFlow()
    }

    private fun safeMessageType(type: String): String =
        when (type) {
            GQL_CONNECTION_INIT.type,
            GQL_SUBSCRIBE.type,
            GQL_COMPLETE.type,
            GQL_PING.type,
            GQL_PONG.type,
            -> type

            else -> "unknown"
        }

    private fun operationIdFingerprint(id: String?): String {
        if (id == null) return "none"
        val bytes = id.toByteArray(StandardCharsets.UTF_8)
        return try {
            MessageDigest
                .getInstance("SHA-256")
                .digest(bytes)
                .take(OPERATION_ID_FINGERPRINT_LENGTH / 2)
                .joinToString("") { "%02x".format(it) }
        } finally {
            bytes.fill(0)
        }
    }

    private fun onException(exception: Exception): Flow<SubscriptionOperationMessage> {
        logger.error(exception) { "Error parsing the subscription message" }
        return flowOf(basicConnectionErrorMessage)
    }

    internal fun revalidateSession(
        context: WsContext,
        graphQLContext: graphql.GraphQLContext,
    ): Boolean {
        val user = graphQLContext.getAttribute(Attribute.TachideskUser)
        if (user !is UserType.Authenticated) return true
        return try {
            identityService.revalidateAccessIdentity(user.user)
            true
        } catch (exception: Exception) {
            if (exception !is InvalidAccessTokenException) {
                logger.error(exception) { "Failed to revalidate WebSocket identity" }
            }
            sessionState.terminateSession(context, CloseStatus(4403, "Forbidden"))
            false
        }
    }
}

internal fun resolveConnectionInitUser(
    existingUser: UserType,
    authorization: String?,
    authMode: AuthMode,
    identityService: IdentityService,
): UserType {
    if (existingUser !is UserType.Visitor || authMode != AuthMode.UI_LOGIN) return existingUser
    if (authorization == null) return existingUser
    val token = bearerToken(authorization)
    if (token == null) throw InvalidAccessTokenException()
    return UserType.Authenticated(identityService.verifyAccessIdentity(token))
}
