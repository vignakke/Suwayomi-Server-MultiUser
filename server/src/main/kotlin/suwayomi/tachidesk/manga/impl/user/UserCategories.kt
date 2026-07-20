package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.model.dataclass.IncludeOrExclude
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMetaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserDefaultCategoryTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.manga.model.table.UserVirtualCategoryMetaTable
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserTable

data class UserCategory(
    val id: Int,
    val order: Int,
    val name: String,
    val default: Boolean,
    val includeInUpdate: IncludeOrExclude,
    val includeInDownload: IncludeOrExclude,
)

data class UserCategoryMeta(
    val categoryId: Int,
    val key: String,
    val value: String,
)

data class UserCategoryPatch(
    val name: String? = null,
    val default: Boolean? = null,
    val includeInUpdate: IncludeOrExclude? = null,
    val includeInDownload: IncludeOrExclude? = null,
)

data class MangaCategoryPatch(
    val clearCategories: Boolean = false,
    val addToCategories: List<Int> = emptyList(),
    val removeFromCategories: List<Int> = emptyList(),
)

data class DeletedUserCategory(
    val category: UserCategory,
    val mangaIds: List<Int>,
)

class UserCategories(
    private val database: Database? = null,
) {
    fun list(user: AuthenticatedUser): List<UserCategory> =
        tx {
            listOf(virtualCategory(user)) + categories(user).map(::toCategory)
        }

    fun get(
        user: AuthenticatedUser,
        id: Int,
    ): UserCategory? =
        tx {
            if (id == DEFAULT_CATEGORY_ID) return@tx virtualCategory(user)
            UserCategoryTable
                .selectAll()
                .where { (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id eq id) }
                .firstOrNull()
                ?.let(::toCategory)
        }

    fun create(
        user: AuthenticatedUser,
        name: String,
        order: Int? = null,
        default: Boolean = false,
        includeInUpdate: IncludeOrExclude = IncludeOrExclude.UNSET,
        includeInDownload: IncludeOrExclude = IncludeOrExclude.UNSET,
    ): UserCategory =
        write(user) {
            require(name.isNotBlank()) { "'name' must not be blank" }
            require(!name.equals(DEFAULT_CATEGORY_NAME, ignoreCase = true)) { "'name' must not be $DEFAULT_CATEGORY_NAME" }
            val current = categories(user)
            require(current.none { it[UserCategoryTable.name] == name }) { "'name' must be unique" }
            val position = order ?: current.size + 1
            require(position in 1..current.size + 1) { "'order' is outside the valid range" }
            if (default) clearDefault(user)
            current
                .filter { it[UserCategoryTable.order] >= position }
                .forEach { row -> setOrder(user, row[UserCategoryTable.id], row[UserCategoryTable.order] + 1) }
            val id = (current.maxOfOrNull { it[UserCategoryTable.id] } ?: DEFAULT_CATEGORY_ID) + 1
            UserCategoryTable.insert {
                it[UserCategoryTable.user] = user.entityId()
                it[UserCategoryTable.id] = id
                it[UserCategoryTable.name] = name
                it[UserCategoryTable.order] = position
                it[isDefault] = default
                it[defaultMarker] = if (default) 1 else null
                it[UserCategoryTable.includeInUpdate] = includeInUpdate.value
                it[UserCategoryTable.includeInDownload] = includeInDownload.value
            }
            category(user, id)
        }

    fun update(
        user: AuthenticatedUser,
        ids: List<Int>,
        patch: UserCategoryPatch,
    ): List<UserCategory> =
        write(user) {
            val ownedIds =
                UserCategoryTable
                    .selectAll()
                    .where { (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id inList ids.distinct()) }
                    .map { it[UserCategoryTable.id] }
            if (DEFAULT_CATEGORY_ID in ids) {
                if (patch.default == true) clearDefault(user)
                if (patch.includeInUpdate != null || patch.includeInDownload != null) {
                    val existing =
                        UserDefaultCategoryTable
                            .selectAll()
                            .where { UserDefaultCategoryTable.user eq user.entityId() }
                            .firstOrNull()
                    UserDefaultCategoryTable.deleteWhere { UserDefaultCategoryTable.user eq user.entityId() }
                    UserDefaultCategoryTable.insert {
                        it[UserDefaultCategoryTable.user] = user.entityId()
                        it[includeInUpdate] =
                            patch.includeInUpdate?.value ?: existing?.get(UserDefaultCategoryTable.includeInUpdate)
                                ?: IncludeOrExclude.EXCLUDE.value
                        it[includeInDownload] =
                            patch.includeInDownload?.value ?: existing?.get(UserDefaultCategoryTable.includeInDownload)
                                ?: IncludeOrExclude.UNSET.value
                    }
                }
            }
            if (patch.name != null && ownedIds.isNotEmpty()) {
                require(ownedIds.size == 1) { "A name can only be assigned to one category" }
                require(ownedIds.single() != DEFAULT_CATEGORY_ID) { "The default category cannot be renamed" }
                require(patch.name.isNotBlank() && !patch.name.equals(DEFAULT_CATEGORY_NAME, true)) { "Invalid category name" }
            }
            val idsToUpdate = if (patch.default == true) ownedIds.takeLast(1) else ownedIds
            if (patch.default == true && idsToUpdate.isNotEmpty()) clearDefault(user)
            if (idsToUpdate.isNotEmpty()) {
                UserCategoryTable.update({
                    (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id inList idsToUpdate)
                }) {
                    patch.name?.let { value -> it[name] = value }
                    patch.default?.let { value -> it[isDefault] = value }
                    patch.default?.let { value -> it[defaultMarker] = if (value) 1 else null }
                    patch.includeInUpdate?.let { value -> it[includeInUpdate] = value.value }
                    patch.includeInDownload?.let { value -> it[includeInDownload] = value.value }
                }
            }
            (if (DEFAULT_CATEGORY_ID in ids) listOf(virtualCategory(user)) else emptyList()) + idsToUpdate.map { category(user, it) }
        }

    fun reorder(
        user: AuthenticatedUser,
        id: Int,
        position: Int,
    ): List<UserCategory> =
        write(user) {
            require(position > 0) { "'position' must be positive" }
            val rows = categories(user)
            val movable = rows.toMutableList()
            val from = movable.indexOfFirst { it[UserCategoryTable.id] == id }
            if (from < 0) return@write listOf(virtualCategory(user)) + rows.map(::toCategory)
            movable.add((position - 1).coerceIn(0, movable.size - 1), movable.removeAt(from))
            movable.forEachIndexed { index, row -> setOrder(user, row[UserCategoryTable.id], index + 1) }
            listOf(virtualCategory(user)) + categories(user).map(::toCategory)
        }

    fun delete(
        user: AuthenticatedUser,
        id: Int,
    ): DeletedUserCategory? =
        write(user) {
            if (id == DEFAULT_CATEGORY_ID) return@write null
            val existing = ownedCategoryRow(user, id) ?: return@write null
            val mangaIds =
                UserCategoryMangaTable
                    .selectAll()
                    .where {
                        (UserCategoryMangaTable.user eq user.entityId()) and (UserCategoryMangaTable.category eq id)
                    }.map { it[UserCategoryMangaTable.manga].value }
            UserCategoryMangaTable.deleteWhere {
                (UserCategoryMangaTable.user eq user.entityId()) and (UserCategoryMangaTable.category eq id)
            }
            UserCategoryTable.deleteWhere {
                (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id eq id)
            }
            UserCategoryMetaTable.deleteWhere {
                (UserCategoryMetaTable.user eq user.entityId()) and (UserCategoryMetaTable.category eq id)
            }
            normalize(user)
            DeletedUserCategory(toCategory(existing), mangaIds)
        }

    fun metas(
        user: AuthenticatedUser,
        categoryIds: List<Int>,
    ): List<UserCategoryMeta> =
        tx {
            val ids = categoryIds.distinct()
            val virtual =
                if (DEFAULT_CATEGORY_ID in ids) {
                    UserVirtualCategoryMetaTable
                        .selectAll()
                        .where { UserVirtualCategoryMetaTable.user eq user.entityId() }
                        .map {
                            UserCategoryMeta(
                                DEFAULT_CATEGORY_ID,
                                it[UserVirtualCategoryMetaTable.key],
                                it[UserVirtualCategoryMetaTable.value],
                            )
                        }
                } else {
                    emptyList()
                }
            val realIds = ids.filter { it != DEFAULT_CATEGORY_ID }
            val real =
                if (realIds.isEmpty()) {
                    emptyList()
                } else {
                    UserCategoryMetaTable
                        .selectAll()
                        .where {
                            (UserCategoryMetaTable.user eq user.entityId()) and
                                (UserCategoryMetaTable.category inList realIds)
                        }.map {
                            UserCategoryMeta(
                                it[UserCategoryMetaTable.category],
                                it[UserCategoryMetaTable.key],
                                it[UserCategoryMetaTable.value],
                            )
                        }
                }
            virtual + real
        }

    fun setMetas(
        user: AuthenticatedUser,
        metaByCategoryId: Map<Int, Map<String, String>>,
    ): List<UserCategoryMeta> =
        write(user) {
            val ownedIds = ownedIds(user, metaByCategoryId.keys) + metaByCategoryId.keys.filter { it == DEFAULT_CATEGORY_ID }
            require(ownedIds.size == metaByCategoryId.size) { "Category must belong to the user" }
            metaByCategoryId.forEach { (categoryId, metas) ->
                metas.forEach { (key, value) ->
                    if (categoryId == DEFAULT_CATEGORY_ID) {
                        UserVirtualCategoryMetaTable.deleteWhere {
                            (UserVirtualCategoryMetaTable.user eq user.entityId()) and (UserVirtualCategoryMetaTable.key eq key)
                        }
                        UserVirtualCategoryMetaTable.insert {
                            it[UserVirtualCategoryMetaTable.user] = user.entityId()
                            it[UserVirtualCategoryMetaTable.key] = key
                            it[UserVirtualCategoryMetaTable.value] = value
                        }
                    } else {
                        UserCategoryMetaTable.deleteWhere {
                            (UserCategoryMetaTable.user eq user.entityId()) and
                                (UserCategoryMetaTable.category eq categoryId) and
                                (UserCategoryMetaTable.key eq key)
                        }
                        UserCategoryMetaTable.insert {
                            it[UserCategoryMetaTable.user] = user.entityId()
                            it[UserCategoryMetaTable.category] = categoryId
                            it[UserCategoryMetaTable.key] = key
                            it[UserCategoryMetaTable.value] = value
                        }
                    }
                }
            }
            metas(user, ownedIds.toList())
        }

    fun deleteMetas(
        user: AuthenticatedUser,
        categoryIds: Collection<Int>,
        keys: Collection<String> = emptyList(),
        prefixes: Collection<String> = emptyList(),
    ): List<UserCategoryMeta> =
        write(user) {
            val ownedIds = ownedIds(user, categoryIds) + categoryIds.filter { it == DEFAULT_CATEGORY_ID }
            require(ownedIds.size == categoryIds.distinct().size) { "Category must belong to the user" }
            val deleted = metas(user, ownedIds.toList()).filter { meta -> meta.key in keys || prefixes.any(meta.key::startsWith) }
            deleted.forEach { meta ->
                if (meta.categoryId == DEFAULT_CATEGORY_ID) {
                    UserVirtualCategoryMetaTable.deleteWhere {
                        (UserVirtualCategoryMetaTable.user eq user.entityId()) and (UserVirtualCategoryMetaTable.key eq meta.key)
                    }
                } else {
                    UserCategoryMetaTable.deleteWhere {
                        (UserCategoryMetaTable.user eq user.entityId()) and
                            (UserCategoryMetaTable.category eq meta.categoryId) and
                            (UserCategoryMetaTable.key eq meta.key)
                    }
                }
            }
            deleted
        }

    fun categoryIds(
        user: AuthenticatedUser,
        mangaId: Int,
    ): List<Int> = categoryIds(user, listOf(mangaId)).getValue(mangaId)

    fun categoryIds(
        user: AuthenticatedUser,
        mangaIds: Collection<Int>,
    ): Map<Int, List<Int>> =
        tx {
            val ids = mangaIds.distinct()
            if (ids.isEmpty()) return@tx emptyMap()
            val explicit =
                UserCategoryMangaTable
                    .selectAll()
                    .where {
                        (UserCategoryMangaTable.user eq user.entityId()) and
                            (UserCategoryMangaTable.manga inList ids)
                    }.orderBy(UserCategoryMangaTable.category to SortOrder.ASC)
                    .groupBy({ it[UserCategoryMangaTable.manga].value }, { it[UserCategoryMangaTable.category] })
            val unassignedIds = ids.filter { explicit[it].isNullOrEmpty() }
            val libraryIds =
                if (unassignedIds.isEmpty()) {
                    emptySet()
                } else {
                    UserMangaTable
                        .selectAll()
                        .where { (UserMangaTable.user eq user.entityId()) and (UserMangaTable.manga inList unassignedIds) }
                        .mapTo(mutableSetOf()) { it[UserMangaTable.manga].value }
                }
            ids.associateWith { id ->
                explicit[id].orEmpty().ifEmpty {
                    if (id in libraryIds) listOf(DEFAULT_CATEGORY_ID) else emptyList()
                }
            }
        }

    fun mangaIds(
        user: AuthenticatedUser,
        categoryId: Int,
    ): List<Int> = mangaIds(user, listOf(categoryId)).getValue(categoryId)

    fun mangaIds(
        user: AuthenticatedUser,
        categoryIds: Collection<Int>,
    ): Map<Int, List<Int>> =
        tx {
            val ids = categoryIds.distinct()
            if (ids.isEmpty()) return@tx emptyMap()
            val realIds = ids.filter { it != DEFAULT_CATEGORY_ID }
            val explicit =
                if (realIds.isEmpty()) {
                    emptyMap()
                } else {
                    UserCategoryMangaTable
                        .selectAll()
                        .where {
                            (UserCategoryMangaTable.user eq user.entityId()) and
                                (UserCategoryMangaTable.category inList realIds)
                        }.groupBy({ it[UserCategoryMangaTable.category] }, { it[UserCategoryMangaTable.manga].value })
                }
            val defaultMangaIds =
                if (DEFAULT_CATEGORY_ID !in ids) {
                    emptyList()
                } else {
                    val assigned =
                        UserCategoryMangaTable
                            .select(UserCategoryMangaTable.manga)
                            .where { UserCategoryMangaTable.user eq user.entityId() }
                            .map { it[UserCategoryMangaTable.manga].value }
                    UserMangaTable
                        .selectAll()
                        .where { UserMangaTable.user eq user.entityId() }
                        .map { it[UserMangaTable.manga].value }
                        .filterNot { it in assigned }
                }
            ids.associateWith { id -> if (id == DEFAULT_CATEGORY_ID) defaultMangaIds else explicit[id].orEmpty() }
        }

    fun updateMangaCategories(
        user: AuthenticatedUser,
        mangaIds: List<Int>,
        patch: MangaCategoryPatch,
    ) {
        write(user) {
            val ids = mangaIds.distinct()
            val requestedAddIds = patch.addToCategories.distinct().filter { it != DEFAULT_CATEGORY_ID }
            val addIds = ownedIds(user, requestedAddIds)
            require(addIds.size == requestedAddIds.size) { "Category must belong to the user" }
            if (addIds.isNotEmpty()) {
                val libraryMangaIds =
                    UserMangaTable
                        .select(UserMangaTable.manga)
                        .where { (UserMangaTable.user eq user.entityId()) and (UserMangaTable.manga inList ids) }
                        .mapTo(mutableSetOf()) { it[UserMangaTable.manga].value }
                require(libraryMangaIds.size == ids.size) { "Manga must belong to the user's library" }
            }
            val removeIds = ownedIds(user, patch.removeFromCategories).filter { it != DEFAULT_CATEGORY_ID }
            if (patch.clearCategories) {
                UserCategoryMangaTable.deleteWhere {
                    (UserCategoryMangaTable.user eq user.entityId()) and (UserCategoryMangaTable.manga inList ids)
                }
            } else if (removeIds.isNotEmpty()) {
                UserCategoryMangaTable.deleteWhere {
                    (UserCategoryMangaTable.user eq user.entityId()) and
                        (UserCategoryMangaTable.manga inList ids) and
                        (UserCategoryMangaTable.category inList removeIds)
                }
            }
            addIds.forEach { categoryId ->
                ids.forEach { mangaId ->
                    val exists =
                        UserCategoryMangaTable
                            .selectAll()
                            .where {
                                (UserCategoryMangaTable.user eq user.entityId()) and
                                    (UserCategoryMangaTable.category eq categoryId) and
                                    (UserCategoryMangaTable.manga eq mangaId)
                            }.any()
                    if (!exists) {
                        UserCategoryMangaTable.insert {
                            it[UserCategoryMangaTable.user] = user.entityId()
                            it[UserCategoryMangaTable.category] = categoryId
                            it[UserCategoryMangaTable.manga] = EntityID(mangaId, MangaTable)
                        }
                    }
                }
            }
        }
    }

    private fun <T> write(
        user: AuthenticatedUser,
        block: JdbcTransaction.() -> T,
    ): T =
        tx {
            UserTable
                .selectAll()
                .where { UserTable.id eq user.entityId() }
                .forUpdate()
                .single()
            block()
        }

    private fun JdbcTransaction.virtualCategory(user: AuthenticatedUser) =
        UserDefaultCategoryTable.selectAll().where { UserDefaultCategoryTable.user eq user.entityId() }.firstOrNull().let { settings ->
            UserCategory(
                id = DEFAULT_CATEGORY_ID,
                order = 0,
                name = DEFAULT_CATEGORY_NAME,
                default = categories(user).none { it[UserCategoryTable.isDefault] },
                includeInUpdate =
                    IncludeOrExclude.fromValue(settings?.get(UserDefaultCategoryTable.includeInUpdate) ?: IncludeOrExclude.EXCLUDE.value),
                includeInDownload =
                    IncludeOrExclude.fromValue(settings?.get(UserDefaultCategoryTable.includeInDownload) ?: IncludeOrExclude.UNSET.value),
            )
        }

    private fun JdbcTransaction.categories(user: AuthenticatedUser) =
        UserCategoryTable
            .selectAll()
            .where { (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id neq DEFAULT_CATEGORY_ID) }
            .orderBy(UserCategoryTable.order to SortOrder.ASC, UserCategoryTable.id to SortOrder.ASC)
            .toList()

    private fun JdbcTransaction.category(
        user: AuthenticatedUser,
        id: Int,
    ) = toCategory(requireNotNull(ownedCategoryRow(user, id)))

    private fun JdbcTransaction.ownedCategoryRow(
        user: AuthenticatedUser,
        id: Int,
    ) = UserCategoryTable
        .selectAll()
        .where { (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id eq id) }
        .firstOrNull()

    private fun JdbcTransaction.ownedIds(
        user: AuthenticatedUser,
        ids: Collection<Int>,
    ): Set<Int> =
        if (ids.isEmpty()) {
            emptySet()
        } else {
            UserCategoryTable
                .select(UserCategoryTable.id)
                .where { (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id inList ids.distinct()) }
                .mapTo(mutableSetOf()) { it[UserCategoryTable.id] }
        }

    private fun JdbcTransaction.clearDefault(user: AuthenticatedUser) {
        UserCategoryTable.update({ UserCategoryTable.user eq user.entityId() }) {
            it[isDefault] = false
            it[defaultMarker] = null
        }
    }

    private fun JdbcTransaction.normalize(user: AuthenticatedUser) {
        categories(user).forEachIndexed { index, row -> setOrder(user, row[UserCategoryTable.id], index + 1) }
    }

    private fun JdbcTransaction.setOrder(
        user: AuthenticatedUser,
        id: Int,
        order: Int,
    ) {
        UserCategoryTable.update({
            (UserCategoryTable.user eq user.entityId()) and (UserCategoryTable.id eq id)
        }) { it[UserCategoryTable.order] = order }
    }

    private fun toCategory(row: org.jetbrains.exposed.v1.core.ResultRow) =
        UserCategory(
            id = row[UserCategoryTable.id],
            order = row[UserCategoryTable.order],
            name = row[UserCategoryTable.name],
            default = row[UserCategoryTable.isDefault],
            includeInUpdate = IncludeOrExclude.fromValue(row[UserCategoryTable.includeInUpdate]),
            includeInDownload = IncludeOrExclude.fromValue(row[UserCategoryTable.includeInDownload]),
        )

    private fun AuthenticatedUser.entityId() = EntityID(id, UserTable)

    private fun <T> tx(block: JdbcTransaction.() -> T): T =
        if (database == null) transaction(statement = block) else transaction(database, statement = block)

    companion object {
        const val DEFAULT_CATEGORY_ID = 0
        const val DEFAULT_CATEGORY_NAME = "Default"
    }
}
