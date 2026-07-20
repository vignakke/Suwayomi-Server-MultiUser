package suwayomi.tachidesk.graphql.server

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.core.read.ListAppender
import graphql.execution.DataFetcherExceptionHandlerParameters
import graphql.execution.ResultPath
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import suwayomi.tachidesk.server.user.AuthenticationException
import suwayomi.tachidesk.server.user.ForbiddenException
import suwayomi.tachidesk.server.user.UnauthorizedException

class GraphQLExceptionSanitizationTest {
    @Test
    fun `unexpected exception is generic and excludes stack details`() {
        val clientError = TachideskGraphQLServer.clientError(IllegalStateException("database password leaked"))

        assertEquals("Internal server error", clientError.message)
        assertEquals("INTERNAL_SERVER_ERROR", clientError.code)
        assertFalse(clientError.message.contains("database"))
    }

    @Test
    fun `authentication and authorization exceptions have stable client semantics`() {
        assertEquals("UNAUTHENTICATED", TachideskGraphQLServer.clientError(AuthenticationException()).code)
        assertEquals("UNAUTHORIZED", TachideskGraphQLServer.clientError(UnauthorizedException()).code)
        assertEquals("FORBIDDEN", TachideskGraphQLServer.clientError(ForbiddenException()).code)
    }

    @Test
    fun `arbitrary illegal argument detail is sanitized`() {
        val clientError = TachideskGraphQLServer.clientError(IllegalArgumentException("sensitive-internal-detail"))

        assertEquals("Invalid request", clientError.message)
        assertEquals("BAD_REQUEST", clientError.code)
        assertFalse(clientError.message.contains("sensitive-internal-detail"))
    }

    @Test
    fun `explicit client safe validation message is preserved`() {
        val clientError = TachideskGraphQLServer.clientError(ClientSafeGraphQLException("Page size must be positive"))

        assertEquals("Page size must be positive", clientError.message)
        assertEquals("BAD_REQUEST", clientError.code)
    }

    @Test
    fun `expected GraphQL failures do not log error stacks or secrets`() {
        val secret = "recognizable-graphql-secret"
        val logger = LoggerFactory.getLogger(TachideskGraphQLServer::class.java) as Logger
        val previousLevel = logger.level
        val mockLogger = LoggerFactory.getLogger("io.mockk") as Logger
        val previousMockLevel = mockLogger.level
        val appender = ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start() }
        logger.level = Level.DEBUG
        mockLogger.level = Level.OFF
        logger.addAppender(appender)

        try {
            handle(ClientSafeGraphQLException("Invalid request $secret"))
            handle(AuthenticationException())

            assertFalse(appender.list.any { it.level == Level.ERROR })
            assertFalse(appender.list.any { it.formattedMessage.contains(secret) })
            assertTrue(appender.list.all { it.throwableProxy == null })
        } finally {
            logger.detachAppender(appender)
            logger.level = previousLevel
            mockLogger.level = previousMockLevel
        }
    }

    @Test
    fun `unexpected GraphQL failures log error with stack`() {
        val logger = LoggerFactory.getLogger(TachideskGraphQLServer::class.java) as Logger
        val appender = ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)

        try {
            handle(IllegalStateException("unexpected-server-failure"))

            assertTrue(appender.list.any { it.level == Level.ERROR && it.throwableProxy != null })
        } finally {
            logger.detachAppender(appender)
        }
    }

    private fun handle(exception: Throwable) {
        val parameters = mockk<DataFetcherExceptionHandlerParameters>()
        every { parameters.exception } returns exception
        every { parameters.sourceLocation } returns null
        every { parameters.path } returns ResultPath.rootPath()
        TachideskGraphQLServer.exceptionHandler.handleException(parameters).get()
    }
}
