package suwayomi.tachidesk.graphql.server.subscriptions

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.core.read.ListAppender
import com.expediagroup.graphql.server.types.GraphQLResponse
import graphql.GraphQLContext
import io.javalin.websocket.WsContext
import io.javalin.websocket.WsMessageContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.eclipse.jetty.websocket.core.CloseStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import suwayomi.tachidesk.global.impl.util.Jwt
import suwayomi.tachidesk.graphql.server.TachideskGraphQLContextFactory
import suwayomi.tachidesk.graphql.types.AuthMode
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.InvalidAccessTokenException
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.model.table.UserRole
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class ApolloAuthenticationTest {
    @Test
    fun `same operation id is isolated by websocket session`() =
        runBlocking {
            val state = ApolloSubscriptionSessionState()
            val firstContext = context("session-1")
            val secondContext = context("session-2")
            val operation = SubscriptionOperationMessage(type = "subscribe", id = "shared-operation")
            val firstJob = Job()
            val secondJob = Job()

            state.saveOperation(firstContext, operation, firstJob)
            state.saveOperation(secondContext, operation, secondJob)

            assertTrue(state.doesOperationExist(firstContext, operation))
            assertTrue(state.doesOperationExist(secondContext, operation))
            assertEquals(2, state.activeOperationCount())

            state.completeOperation(firstContext, operation.id)

            assertTrue(firstJob.isCancelled)
            assertFalse(secondJob.isCancelled)
            assertFalse(state.doesOperationExist(firstContext, operation))
            assertTrue(state.doesOperationExist(secondContext, operation))
        }

    @Test
    fun `terminating one session cannot cancel another sessions matching operation id`() {
        val state = ApolloSubscriptionSessionState()
        val firstContext = context("session-1")
        val secondContext = context("session-2")
        val operation = SubscriptionOperationMessage(type = "subscribe", id = "shared-operation")
        val firstJob = Job()
        val secondJob = Job()
        state.saveOperation(firstContext, operation, firstJob)
        state.saveOperation(secondContext, operation, secondJob)

        state.terminateSession(firstContext, CloseStatus(4403, "Forbidden"))

        assertTrue(firstJob.isCancelled)
        assertFalse(secondJob.isCancelled)
        assertTrue(state.doesOperationExist(secondContext, operation))
    }

    @Test
    fun `connection init cannot upgrade visitor in basic or simple modes`() {
        val service = serviceWithoutDatabase()

        assertTrue(resolveConnectionInitUser(UserType.Visitor, null, AuthMode.BASIC_AUTH, service) is UserType.Visitor)
        assertTrue(resolveConnectionInitUser(UserType.Visitor, null, AuthMode.SIMPLE_LOGIN, service) is UserType.Visitor)
    }

    @Test
    fun `subscribe before connection init closes only that session with 4401`() =
        runBlocking {
            val subscriptionHandler = mockk<GraphQLSubscriptionHandler>(relaxed = true)
            val handler =
                ApolloSubscriptionProtocolHandler(
                    TachideskGraphQLContextFactory(),
                    subscriptionHandler,
                    jacksonObjectMapper(),
                    mockk<IdentityService>(),
                    authMode = { AuthMode.UI_LOGIN },
                )
            val context =
                messageContext(
                    "session-1",
                    """{"id":"operation-1","type":"subscribe","payload":{"query":"{ __typename }"}}""",
                )

            assertTrue(handler.handleMessage(context).toList().isEmpty())

            verify { context.closeSession(match<CloseStatus> { it.code == 4401 }) }
            verify(exactly = 0) { subscriptionHandler.executeSubscription(any(), any()) }
        }

    @Test
    fun `repeated connection init closes only that session with 4429`() =
        runBlocking {
            val handler =
                ApolloSubscriptionProtocolHandler(
                    TachideskGraphQLContextFactory(),
                    mockk<GraphQLSubscriptionHandler>(),
                    jacksonObjectMapper(),
                    mockk<IdentityService>(),
                    authMode = { AuthMode.BASIC_AUTH },
                )
            val context = messageContext("session-1", """{"type":"connection_init"}""")

            assertEquals(
                "connection_ack",
                handler
                    .handleMessage(context)
                    .toList()
                    .single()
                    .type,
            )
            assertTrue(handler.handleMessage(context).toList().isEmpty())

            verify { context.closeSession(match<CloseStatus> { it.code == 4429 }) }
        }

    @Test
    fun `failed connection init authentication can be retried`() =
        runBlocking {
            val service = mockk<IdentityService>()
            val identity = AuthenticatedUser(1, UserRole.USER, UUID.randomUUID().toString())
            every { service.verifyAccessIdentity("token") } throws InvalidAccessTokenException() andThen identity
            val handler = handler(service = service, authMode = AuthMode.UI_LOGIN)
            val context = messageContext("session-1", init("token"))

            assertEquals(
                "error",
                handler
                    .handleMessage(context)
                    .toList()
                    .single()
                    .type,
            )
            assertEquals(
                "connection_ack",
                handler
                    .handleMessage(context)
                    .toList()
                    .single()
                    .type,
            )

            verify(exactly = 0) { context.closeSession(any<CloseStatus>()) }
        }

    @Test
    fun `malformed subscription payload releases operation id`() =
        runBlocking {
            val subscriptionHandler = mockk<GraphQLSubscriptionHandler>()
            every { subscriptionHandler.executeSubscription(any(), any()) } returns
                flowOf(GraphQLResponse<Any?>(data = mapOf("ok" to true)))
            val handler = handler(subscriptionHandler = subscriptionHandler)
            val context = messageContext("session-1", "")
            initialize(handler, context)

            every { context.message() } returns """{"id":"operation-1","type":"subscribe","payload":42}"""
            assertEquals(
                "error",
                handler
                    .handleMessage(context)
                    .toList()
                    .single()
                    .type,
            )

            every { context.message() } returns subscribe()
            assertEquals(listOf("next", "complete"), handler.handleMessage(context).toList().map { it.type })
            verify(exactly = 1) { subscriptionHandler.executeSubscription(any(), any()) }
        }

    @Test
    fun `synchronous execution failure releases operation id`() =
        runBlocking {
            val subscriptionHandler = mockk<GraphQLSubscriptionHandler>()
            every { subscriptionHandler.executeSubscription(any(), any()) } throws IllegalStateException("failed") andThen
                flowOf(GraphQLResponse<Any?>(data = mapOf("ok" to true)))
            val handler = handler(subscriptionHandler = subscriptionHandler)
            val context = messageContext("session-1", "")
            initialize(handler, context)
            every { context.message() } returns subscribe()

            assertEquals(
                "error",
                handler
                    .handleMessage(context)
                    .toList()
                    .single()
                    .type,
            )
            assertEquals(listOf("next", "complete"), handler.handleMessage(context).toList().map { it.type })
            verify(exactly = 2) { subscriptionHandler.executeSubscription(any(), any()) }
        }

    @Test
    fun `concurrent duplicate subscription executes once and closes with 4409`() =
        runBlocking {
            val subscriptionHandler = mockk<GraphQLSubscriptionHandler>()
            every { subscriptionHandler.executeSubscription(any(), any()) } returns
                flowOf(GraphQLResponse<Any?>(data = mapOf("ok" to true)))
            val handler = handler(subscriptionHandler = subscriptionHandler)
            val context = messageContext("session-1", "")
            initialize(handler, context)
            every { context.message() } returns subscribe()

            List(2) { async(Dispatchers.Default) { handler.handleMessage(context) } }.awaitAll()

            verify(exactly = 1) { subscriptionHandler.executeSubscription(any(), any()) }
            verify(exactly = 1) { context.closeSession(match<CloseStatus> { it.code == 4409 }) }
        }

    @Test
    fun `subscribe versus disconnect never leaves or attaches an operation after close`() =
        runBlocking {
            repeat(200) { iteration ->
                val state = ApolloSubscriptionSessionState()
                val context = context("session-$iteration")
                assertEquals(
                    ApolloSubscriptionSessionState.InitializationResult.INITIALIZED,
                    state.initialize(context, GraphQLContext.of(emptyMap<Any, Any>())),
                )
                val job = Job()
                val reservation = AtomicReference<ApolloSubscriptionSessionState.ReservationResult>()

                listOf(
                    async(Dispatchers.Default) {
                        reservation.set(state.reserveOperation(context, "operation-1"))
                        if (reservation.get() == ApolloSubscriptionSessionState.ReservationResult.RESERVED) {
                            state.attachReservedOperation(context, "operation-1", job)
                        }
                    },
                    async(Dispatchers.Default) { state.terminateSession(context, CloseStatus(1000, "Normal Closure")) },
                ).awaitAll()

                assertEquals(0, state.activeOperationCount())
                if (reservation.get() == ApolloSubscriptionSessionState.ReservationResult.RESERVED) assertTrue(job.isCancelled)
            }
        }

    @Test
    fun `revoked websocket identity terminates session and active operation`() {
        val service = mockk<IdentityService>()
        val identity = AuthenticatedUser(1, UserRole.USER, UUID.randomUUID().toString())
        every { service.revalidateAccessIdentity(identity) } throws InvalidAccessTokenException()
        val state = ApolloSubscriptionSessionState()
        val handler =
            ApolloSubscriptionProtocolHandler(
                TachideskGraphQLContextFactory(),
                mockk<GraphQLSubscriptionHandler>(),
                jacksonObjectMapper(),
                service,
                state,
            )
        val context = context("session-1")
        val operation = SubscriptionOperationMessage(type = "subscribe", id = "operation-1")
        val job = Job()
        state.saveOperation(context, operation, job)
        val graphQLContext = GraphQLContext.of(mapOf<Any, Any>(Attribute.TachideskUser to UserType.Authenticated(identity)))

        assertFalse(handler.revalidateSession(context, graphQLContext))

        assertTrue(job.isCancelled)
        verify { context.closeSession(match<CloseStatus> { it.code == 4403 }) }
    }

    @Test
    fun `unknown websocket message logs only bounded safe metadata`() {
        val secret = "recognizable-ws-secret-token"
        val logger = LoggerFactory.getLogger(ApolloSubscriptionProtocolHandler::class.java) as Logger
        val previousLevel = logger.level
        val mockLogger = LoggerFactory.getLogger("io.mockk") as Logger
        val previousMockLevel = mockLogger.level
        val appender = ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start() }
        logger.level = Level.DEBUG
        mockLogger.level = Level.OFF
        logger.addAppender(appender)
        val context =
            mockk<WsMessageContext>(relaxed = true).also {
                every { it.sessionId() } returns "session-1"
                every { it.message() } returns
                    "{\"type\":\"unknown\\nmalicious\",\"id\":\"operation\\n$secret\",\"payload\":{\"token\":\"$secret\"}}"
            }
        val handler =
            ApolloSubscriptionProtocolHandler(
                mockk<TachideskGraphQLContextFactory>(),
                mockk<GraphQLSubscriptionHandler>(),
                jacksonObjectMapper(),
                mockk<IdentityService>(),
            )

        try {
            handler.handleMessage(context)

            val messages = appender.list.map { it.formattedMessage }
            assertTrue(messages.any { it.contains("type=unknown") && it.contains("operationId=") })
            assertFalse(messages.any { it.contains(secret) })
            assertTrue(messages.all { it.length <= 256 })
        } finally {
            logger.detachAppender(appender)
            logger.level = previousLevel
            mockLogger.level = previousMockLevel
        }
    }

    private fun context(sessionId: String): WsContext =
        mockk<WsContext>(relaxed = true).also {
            every { it.sessionId() } returns sessionId
        }

    private fun messageContext(
        sessionId: String,
        message: String,
    ): WsMessageContext {
        val attributes = mutableMapOf<String, Any>()
        return mockk<WsMessageContext>(relaxed = true).also {
            every { it.sessionId() } returns sessionId
            every { it.message() } returns message
            every { it.attribute<Any>(any()) } answers { attributes[firstArg()] }
            every { it.attribute(any(), any()) } answers { attributes[firstArg()] = secondArg() }
        }
    }

    private fun handler(
        service: IdentityService = mockk(),
        subscriptionHandler: GraphQLSubscriptionHandler = mockk(relaxed = true),
        authMode: AuthMode = AuthMode.BASIC_AUTH,
    ) = ApolloSubscriptionProtocolHandler(
        TachideskGraphQLContextFactory(),
        subscriptionHandler,
        jacksonObjectMapper(),
        service,
        authMode = { authMode },
    )

    private suspend fun initialize(
        handler: ApolloSubscriptionProtocolHandler,
        context: WsMessageContext,
    ) {
        every { context.message() } returns """{"type":"connection_init"}"""
        assertEquals(
            "connection_ack",
            handler
                .handleMessage(context)
                .toList()
                .single()
                .type,
        )
    }

    private fun init(token: String): String = """{"type":"connection_init","payload":{"Authorization":"Bearer $token"}}"""

    private fun subscribe(): String = """{"id":"operation-1","type":"subscribe","payload":{"query":"{ __typename }"}}"""

    private fun serviceWithoutDatabase(): IdentityService {
        val clock = Clock.fixed(Instant.parse("2026-07-19T12:00:00Z"), ZoneOffset.UTC)
        return IdentityService(
            jwt = Jwt.AccessTokenCodec("01234567890123456789012345678901", "test", 5.minutes, clock),
            clock = clock,
            refreshTokenExpiry = 30.days,
        )
    }
}
