/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.dataLoaders

import com.expediagroup.graphql.dataloader.KotlinDataLoader
import graphql.GraphQLContext
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.jetbrains.exposed.v1.core.Slf4jSqlDebugLogger
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.graphql.cache.CustomCacheMap
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.types.MangaNodeList
import suwayomi.tachidesk.graphql.types.MangaNodeList.Companion.toNodeList
import suwayomi.tachidesk.graphql.types.MangaType
import suwayomi.tachidesk.graphql.types.toMangaTypes
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.JavalinSetup.future
import suwayomi.tachidesk.server.user.ExtensionAccessPolicy

class MangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, MangaType> {
    override val dataLoaderName = "MangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, MangaType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val byKey = mutableMapOf<PersonalDataLoaderKey<Int>, MangaType>()
                    keys.groupBy { it.user }.forEach { (user, userKeys) ->
                        val query = MangaTable.selectAll().where { MangaTable.id inList userKeys.map { it.value } }
                        ExtensionAccessPolicy.mangaAccess(user)?.let { access -> query.andWhere { access } }
                        query
                            .toList()
                            .toMangaTypes(user)
                            .associateBy { it.id }
                            .let { manga -> userKeys.forEach { key -> manga[key.value]?.let { byKey[key] = it } } }
                    }
                    keys.map(byKey::get)
                }
            }
        }
}

class MangaForCategoryDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, MangaNodeList> {
    override val dataLoaderName = "MangaForCategoryDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, MangaNodeList> =
        DataLoaderFactory.newDataLoader(
            { keys ->
                future {
                    val repository = UserCategories()
                    val idsByUser =
                        keys.groupBy { it.user }.mapValues { (user, userKeys) ->
                            repository.mangaIds(user, userKeys.map { it.value })
                        }
                    transaction {
                        addLogger(Slf4jSqlDebugLogger)
                        val byKey =
                            keys
                                .groupBy { it.user }
                                .flatMap { (user, userKeys) ->
                                    val idsByCategory = idsByUser.getValue(user)
                                    val ids = idsByCategory.values.flatten().distinct()
                                    val mangaById =
                                        if (ids.isEmpty()) {
                                            emptyMap()
                                        } else {
                                            val query = MangaTable.selectAll().where { MangaTable.id inList ids }
                                            ExtensionAccessPolicy.mangaAccess(user)?.let { access -> query.andWhere { access } }
                                            query
                                                .toList()
                                                .toMangaTypes(user)
                                                .associateBy { it.id }
                                        }
                                    userKeys.map { key ->
                                        key to idsByCategory.getValue(key.value).mapNotNull(mangaById::get).toNodeList()
                                    }
                                }.toMap()
                        keys.map { byKey.getValue(it) }
                    }
                }
            },
            DataLoaderOptions.newOptions().setCacheMap(CustomCacheMap<PersonalDataLoaderKey<Int>, MangaNodeList>()).build(),
        )
}

class MangaForSourceDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Long>, MangaNodeList> {
    override val dataLoaderName = "MangaForSourceDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Long>, MangaNodeList> =
        DataLoaderFactory.newDataLoader(
            { keys ->
                future {
                    transaction {
                        addLogger(Slf4jSqlDebugLogger)
                        val byKey =
                            keys
                                .groupBy { it.user }
                                .flatMap { (user, userKeys) ->
                                    val query = MangaTable.selectAll().where { MangaTable.sourceReference inList userKeys.map { it.value } }
                                    ExtensionAccessPolicy.mangaAccess(user)?.let { access -> query.andWhere { access } }
                                    query
                                        .toList()
                                        .toMangaTypes(user)
                                        .groupBy { it.sourceId }
                                        .let { manga -> userKeys.map { key -> key to manga[key.value].orEmpty().toNodeList() } }
                                }.toMap()
                        keys.map { byKey.getValue(it) }
                    }
                }
            },
            DataLoaderOptions.newOptions().setCacheMap(CustomCacheMap<PersonalDataLoaderKey<Long>, MangaNodeList>()).build(),
        )
}

class MangaForIdsDataLoader : KotlinDataLoader<PersonalDataLoaderKey<List<Int>>, MangaNodeList> {
    override val dataLoaderName = "MangaForIdsDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<List<Int>>, MangaNodeList> =
        DataLoaderFactory.newDataLoader(
            { keys ->
                future {
                    transaction {
                        addLogger(Slf4jSqlDebugLogger)
                        val byKey =
                            keys
                                .groupBy { it.user }
                                .flatMap { (user, userKeys) ->
                                    val ids = userKeys.flatMap { it.value }.distinct()
                                    val mangaById =
                                        if (ids.isEmpty()) {
                                            emptyMap()
                                        } else {
                                            val query = MangaTable.selectAll().where { MangaTable.id inList ids }
                                            ExtensionAccessPolicy.mangaAccess(user)?.let { access -> query.andWhere { access } }
                                            query
                                                .toList()
                                                .toMangaTypes(user)
                                                .associateBy { it.id }
                                        }
                                    userKeys.map { key -> key to key.value.mapNotNull(mangaById::get).toNodeList() }
                                }.toMap()
                        keys.map { byKey.getValue(it) }
                    }
                }
            },
            DataLoaderOptions.newOptions().setCacheMap(CustomCacheMap<PersonalDataLoaderKey<List<Int>>, MangaNodeList>()).build(),
        )
}
