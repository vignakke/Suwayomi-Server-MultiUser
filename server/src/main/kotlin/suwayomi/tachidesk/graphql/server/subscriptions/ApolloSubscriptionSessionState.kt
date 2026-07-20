/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.server.subscriptions

import graphql.GraphQLContext
import io.javalin.websocket.WsContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.eclipse.jetty.websocket.core.CloseStatus
import suwayomi.tachidesk.graphql.server.toGraphQLContext
import java.util.concurrent.ConcurrentHashMap

internal class ApolloSubscriptionSessionState {
    internal enum class InitializationResult {
        INITIALIZED,
        ALREADY_INITIALIZED,
        CLOSED,
    }

    internal enum class ReservationResult {
        RESERVED,
        NOT_INITIALIZED,
        DUPLICATE,
        CLOSED,
    }

    private class Session {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val operations = mutableMapOf<String, Job?>()
        var graphQLContext: GraphQLContext? = null
        var initialized = false
        var closed = false
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    private fun session(context: WsContext): Session = sessions.computeIfAbsent(context.sessionId()) { Session() }

    fun initialize(
        context: WsContext,
        graphQLContext: GraphQLContext,
    ): InitializationResult {
        val session = session(context)
        return synchronized(session) {
            when {
                session.closed -> {
                    InitializationResult.CLOSED
                }

                session.initialized -> {
                    InitializationResult.ALREADY_INITIALIZED
                }

                else -> {
                    session.graphQLContext = graphQLContext
                    session.initialized = true
                    InitializationResult.INITIALIZED
                }
            }
        }
    }

    fun reserveOperation(
        context: WsContext,
        operationId: String,
    ): ReservationResult {
        val session = session(context)
        return synchronized(session) {
            when {
                session.closed -> {
                    ReservationResult.CLOSED
                }

                !session.initialized -> {
                    ReservationResult.NOT_INITIALIZED
                }

                session.operations.containsKey(operationId) -> {
                    ReservationResult.DUPLICATE
                }

                else -> {
                    session.operations[operationId] = null
                    ReservationResult.RESERVED
                }
            }
        }
    }

    fun getGraphQLContext(context: WsContext): GraphQLContext {
        val session = session(context)
        return synchronized(session) {
            session.graphQLContext ?: emptyMap<Any, Any>().toGraphQLContext()
        }
    }

    fun attachReservedOperation(
        context: WsContext,
        operationId: String,
        subscription: Job,
    ) {
        val session = session(context)
        val attached =
            synchronized(session) {
                if (session.closed || !session.operations.containsKey(operationId)) {
                    false
                } else {
                    session.operations[operationId] = subscription
                    true
                }
            }
        if (!attached) subscription.cancel()
    }

    fun releaseReservation(
        context: WsContext,
        operationId: String,
    ) {
        val session = session(context)
        synchronized(session) {
            if (session.operations[operationId] == null) session.operations.remove(operationId)
        }
    }

    fun finishOperation(
        context: WsContext,
        operationId: String,
        subscription: Job,
    ) {
        val session = session(context)
        synchronized(session) {
            if (session.operations[operationId] === subscription) session.operations.remove(operationId)
        }
    }

    fun completeOperation(
        context: WsContext,
        operationId: String?,
    ) {
        if (operationId == null) return
        val session = session(context)
        val operation = synchronized(session) { session.operations.remove(operationId) }
        operation?.cancel()
    }

    fun launchInSession(
        context: WsContext,
        flow: Flow<*>,
    ): Job? {
        val session = session(context)
        return synchronized(session) {
            if (session.closed) return@synchronized null
            session.scope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }
        }
    }

    fun terminateSession(
        context: WsContext,
        code: CloseStatus,
    ) {
        val session = session(context)
        var operations = emptyList<Job>()
        val shouldClose =
            synchronized(session) {
                if (session.closed) {
                    false
                } else {
                    session.closed = true
                    session.initialized = false
                    session.graphQLContext = null
                    operations = session.operations.values.filterNotNull()
                    session.operations.clear()
                    session.scope.cancel()
                    true
                }
            }
        operations.forEach(Job::cancel)
        if (shouldClose) context.closeSession(code)
    }

    internal fun saveOperation(
        context: WsContext,
        operationMessage: SubscriptionOperationMessage,
        subscription: Job,
    ) {
        val operationId = operationMessage.id ?: return
        val session = session(context)
        synchronized(session) { session.operations[operationId] = subscription }
    }

    internal fun doesOperationExist(
        context: WsContext,
        operationMessage: SubscriptionOperationMessage,
    ): Boolean {
        val operationId = operationMessage.id ?: return false
        val session = session(context)
        return synchronized(session) { session.operations.containsKey(operationId) }
    }

    internal fun activeOperationCount(): Int = sessions.values.sumOf { session -> synchronized(session) { session.operations.size } }
}
