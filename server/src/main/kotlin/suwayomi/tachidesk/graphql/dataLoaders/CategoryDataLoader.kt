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
import suwayomi.tachidesk.graphql.cache.CustomCacheMap
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.types.CategoryNodeList
import suwayomi.tachidesk.graphql.types.CategoryNodeList.Companion.toNodeList
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.server.JavalinSetup.future

class CategoryDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, CategoryType> {
    override val dataLoaderName = "CategoryDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, CategoryType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                val categories = UserCategories()
                val byKey =
                    keys
                        .groupBy { it.user }
                        .flatMap { (user, userKeys) ->
                            val byId = categories.list(user).associateBy { it.id }
                            userKeys.mapNotNull { key -> byId[key.value]?.let { key to CategoryType(it) } }
                        }.toMap()
                keys.map(byKey::get)
            }
        }
}

class CategoryForIdsDataLoader : KotlinDataLoader<PersonalDataLoaderKey<List<Int>>, CategoryNodeList> {
    override val dataLoaderName = "CategoryForIdsDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<List<Int>>, CategoryNodeList> =
        DataLoaderFactory.newDataLoader(
            { keys ->
                future {
                    val repository = UserCategories()
                    val categoriesByUser =
                        keys.map { it.user }.distinct().associateWith { repository.list(it).associateBy { item -> item.id } }
                    keys.map { key -> key.value.mapNotNull { categoriesByUser.getValue(key.user)[it]?.let(::CategoryType) }.toNodeList() }
                }
            },
            DataLoaderOptions.newOptions().setCacheMap(CustomCacheMap<PersonalDataLoaderKey<List<Int>>, CategoryNodeList>()).build(),
        )
}

class CategoriesForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, CategoryNodeList> {
    override val dataLoaderName = "CategoriesForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, CategoryNodeList> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                val repository = UserCategories()
                val byKey =
                    keys
                        .groupBy { it.user }
                        .flatMap { (user, userKeys) ->
                            val categories = repository.list(user).associateBy { it.id }
                            val categoryIds = repository.categoryIds(user, userKeys.map { it.value })
                            userKeys.map { key ->
                                key to categoryIds.getValue(key.value).mapNotNull { categories[it]?.let(::CategoryType) }.toNodeList()
                            }
                        }.toMap()
                keys.map { byKey.getValue(it) }
            }
        }
}
