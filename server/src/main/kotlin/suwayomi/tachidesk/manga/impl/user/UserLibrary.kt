package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchUpsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserTable
import java.time.Clock

data class LibraryMembership(
    val mangaId: Int,
    val inLibraryAt: Long,
    val createdAt: Long,
)

class UserLibrary(
    private val database: Database? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun list(user: AuthenticatedUser): List<LibraryMembership> =
        tx {
            UserMangaTable
                .selectAll()
                .where { UserMangaTable.user eq user.id }
                .orderBy(UserMangaTable.inLibraryAt to SortOrder.ASC, UserMangaTable.manga to SortOrder.ASC)
                .map(::toMembership)
        }

    fun contains(
        user: AuthenticatedUser,
        mangaId: Int,
    ): Boolean = memberships(user, listOf(mangaId)).containsKey(mangaId)

    fun memberships(
        user: AuthenticatedUser,
        mangaIds: Collection<Int>,
    ): Map<Int, LibraryMembership> {
        val distinctIds = mangaIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()
        return tx {
            UserMangaTable
                .selectAll()
                .where { (UserMangaTable.user eq user.id) and (UserMangaTable.manga inList distinctIds) }
                .associate { row -> row[UserMangaTable.manga].value to toMembership(row) }
        }
    }

    fun add(
        user: AuthenticatedUser,
        mangaIds: Collection<Int>,
    ): Map<Int, LibraryMembership> {
        val distinctIds = mangaIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()
        val now = clock.instant().epochSecond
        tx {
            UserTable
                .selectAll()
                .where { UserTable.id eq user.id }
                .forUpdate()
                .single()
            val existingIds =
                UserMangaTable
                    .selectAll()
                    .where { (UserMangaTable.user eq user.id) and (UserMangaTable.manga inList distinctIds) }
                    .mapTo(mutableSetOf()) { it[UserMangaTable.manga].value }
            UserMangaTable.batchUpsert(
                distinctIds,
                UserMangaTable.user,
                UserMangaTable.manga,
                onUpdate = {
                    it[UserMangaTable.user] = insertValue(UserMangaTable.user)
                },
                shouldReturnGeneratedValues = false,
            ) { mangaId ->
                this[UserMangaTable.user] = user.id
                this[UserMangaTable.manga] = mangaId
                this[UserMangaTable.inLibraryAt] = now
                this[UserMangaTable.createdAt] = now
            }
            val defaultCategoryId =
                UserCategoryTable
                    .selectAll()
                    .where { (UserCategoryTable.user eq user.id) and (UserCategoryTable.isDefault eq true) }
                    .firstOrNull()
                    ?.get(UserCategoryTable.id)
            if (defaultCategoryId != null) {
                UserCategoryMangaTable.batchUpsert(
                    distinctIds.filterNot { it in existingIds },
                    UserCategoryMangaTable.user,
                    UserCategoryMangaTable.category,
                    UserCategoryMangaTable.manga,
                    shouldReturnGeneratedValues = false,
                ) { mangaId ->
                    this[UserCategoryMangaTable.user] = user.id
                    this[UserCategoryMangaTable.category] = defaultCategoryId
                    this[UserCategoryMangaTable.manga] = mangaId
                }
            }
        }
        return memberships(user, distinctIds)
    }

    fun remove(
        user: AuthenticatedUser,
        mangaIds: Collection<Int>,
    ): Int {
        val distinctIds = mangaIds.distinct()
        if (distinctIds.isEmpty()) return 0
        return tx {
            UserMangaTable.deleteWhere {
                (UserMangaTable.user eq user.id) and (UserMangaTable.manga inList distinctIds)
            }
        }
    }

    private fun toMembership(row: org.jetbrains.exposed.v1.core.ResultRow): LibraryMembership =
        LibraryMembership(
            mangaId = row[UserMangaTable.manga].value,
            inLibraryAt = row[UserMangaTable.inLibraryAt],
            createdAt = row[UserMangaTable.createdAt],
        )

    private fun <T> tx(block: JdbcTransaction.() -> T): T =
        if (database == null) transaction(statement = block) else transaction(database, statement = block)
}
