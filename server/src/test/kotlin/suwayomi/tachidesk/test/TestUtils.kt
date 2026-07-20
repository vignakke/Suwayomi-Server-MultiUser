package suwayomi.tachidesk.test

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import ch.qos.logback.classic.Level
import eu.kanade.tachiyomi.source.model.SManga
import io.github.oshai.kotlinlogging.DelegatingKLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import org.jetbrains.exposed.v1.core.dao.id.IdTable
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.Logger
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.manga.model.table.SourceTable
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserRole

fun setLoggingEnabled(enabled: Boolean = true) {
    val logger = ((KotlinLogging.logger(Logger.ROOT_LOGGER_NAME) as DelegatingKLogger<*>).underlyingLogger as ch.qos.logback.classic.Logger)
    logger.level =
        if (enabled) {
            Level.DEBUG
        } else {
            Level.ERROR
        }
}

const val BASE_PATH = "build/tmp/TestDesk"

fun createLibraryManga(_title: String): Int =
    transaction {
        MangaTable
            .insertAndGetId {
                it[title] = _title
                it[url] = _title
                it[sourceReference] = 1
                it[inLibrary] = true
            }.value
    }

fun createSMangas(count: Int): List<SManga> =
    (0 until count).map {
        SManga.create().apply {
            title = "Manga $it"
            url = "https://$title"
        }
    }

fun createChapters(
    mangaId: Int,
    amount: Int,
    read: Boolean,
    start: Int = 1,
) {
    val list = listOf((0 until amount)).flatten().map { it + start }
    transaction {
        ChapterTable
            .batchInsert(list) {
                this[ChapterTable.url] = "$it"
                this[ChapterTable.name] = "$it"
                this[ChapterTable.sourceOrder] = it
                this[ChapterTable.isRead] = read
                this[ChapterTable.manga] = mangaId
                this[ChapterTable.memo] = "{}"
            }
    }
}

fun clearTables(vararg tables: IdTable<*>) {
    transaction {
        for (table in tables) {
            table.deleteAll()
        }
    }
}

fun JdbcTransaction.installAndPublishTestExtension(
    admin: AuthenticatedUser,
    pkgName: String,
    vararg sourceIds: Long,
) {
    require(admin.role == UserRole.ADMIN)
    val extension =
        ExtensionTable.insertAndGetId {
            it[apkName] = "$pkgName.apk"
            it[name] = pkgName
            it[ExtensionTable.pkgName] = pkgName
            it[versionName] = "1.0"
            it[versionCode] = 1
            it[extensionLib] = "1.0"
            it[lang] = "en"
            it[contentWarning] = 0
            it[isInstalled] = true
        }
    sourceIds.forEach { sourceId ->
        SourceTable.insert {
            it[id] = sourceId
            it[name] = "$pkgName-$sourceId"
            it[lang] = "en"
            it[SourceTable.extension] = extension
        }
    }
    PublishedExtensionTable.insert {
        it[PublishedExtensionTable.extension] = extension
        it[publishedAt] = 1L
        it[publishedBy] = admin.id
    }
}
