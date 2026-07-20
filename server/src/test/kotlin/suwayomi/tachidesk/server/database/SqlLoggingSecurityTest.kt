package suwayomi.tachidesk.server.database

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import ch.qos.logback.classic.Logger
import ch.qos.logback.core.read.ListAppender
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import xyz.nulldev.ts.config.configureExposedSqlLogging
import java.util.UUID

class SqlLoggingSecurityTest {
    @Test
    fun `exposed logging never emits bound secrets`() {
        val exposedLogger = LoggerFactory.getLogger("Exposed") as Logger
        val previousLevel = exposedLogger.level
        val appender = ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().also { it.start() }
        exposedLogger.addAppender(appender)
        val previousDefaultDatabase = TransactionManager.defaultDatabase
        var database: Database? = null
        val secret = "recognizable-argon2-or-refresh-hash"

        try {
            configureExposedSqlLogging()
            val activeDatabase = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", "org.h2.Driver")
            database = activeDatabase
            transaction(activeDatabase) { exec("SELECT ?", listOf(VarCharColumnType() to secret)) { } }

            assertFalse(appender.list.any { it.formattedMessage.contains(secret) })
        } finally {
            exposedLogger.detachAppender(appender)
            exposedLogger.level = previousLevel
            database?.let(TransactionManager::closeAndUnregister)
            TransactionManager.defaultDatabase = previousDefaultDatabase
        }
    }
}
