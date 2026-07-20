/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.types

import graphql.schema.DataFetchingEnvironment
import org.jetbrains.exposed.v1.core.ResultRow
import suwayomi.tachidesk.graphql.dataLoaders.clearPersonalDataLoader
import suwayomi.tachidesk.graphql.dataLoaders.clearPersonalDataLoaderKeys
import suwayomi.tachidesk.graphql.dataLoaders.getPersonalValueFromDataLoader
import suwayomi.tachidesk.graphql.server.primitives.Cursor
import suwayomi.tachidesk.graphql.server.primitives.Edge
import suwayomi.tachidesk.graphql.server.primitives.Node
import suwayomi.tachidesk.graphql.server.primitives.NodeList
import suwayomi.tachidesk.graphql.server.primitives.PageInfo
import suwayomi.tachidesk.manga.impl.user.UserCategory
import suwayomi.tachidesk.manga.model.dataclass.CategoryDataClass
import suwayomi.tachidesk.manga.model.dataclass.IncludeOrExclude
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import java.util.concurrent.CompletableFuture

class CategoryType(
    val id: Int,
    val order: Int,
    val name: String,
    val default: Boolean,
    val includeInUpdate: IncludeOrExclude,
    val includeInDownload: IncludeOrExclude,
) : Node {
    companion object {
        fun clearCategoryCache(
            categoryIds: Collection<Int>,
            dataFetchingEnvironment: DataFetchingEnvironment,
        ) {
            categoryIds.distinct().forEach { id -> dataFetchingEnvironment.clearPersonalDataLoader<Int>("CategoryDataLoader", id) }
            dataFetchingEnvironment.clearPersonalDataLoaderKeys<List<Int>, CategoryNodeList>("CategoryForIdsDataLoader") { ids ->
                ids.any { it in categoryIds }
            }
        }

        fun clearMetaCache(
            categoryIds: Collection<Int>,
            dataFetchingEnvironment: DataFetchingEnvironment,
        ) = categoryIds.distinct().forEach { id -> dataFetchingEnvironment.clearPersonalDataLoader<Int>("CategoryMetaDataLoader", id) }

        fun clearMembershipCache(
            mangaIds: Collection<Int>,
            dataFetchingEnvironment: DataFetchingEnvironment,
        ) {
            mangaIds.distinct().forEach { id -> dataFetchingEnvironment.clearPersonalDataLoader<Int>("CategoriesForMangaDataLoader", id) }
            dataFetchingEnvironment.clearPersonalDataLoaderKeys<Int, MangaNodeList>("MangaForCategoryDataLoader")
        }
    }

    constructor(row: ResultRow) : this(
        row[UserCategoryTable.id],
        row[UserCategoryTable.order],
        row[UserCategoryTable.name],
        row[UserCategoryTable.isDefault],
        IncludeOrExclude.fromValue(row[UserCategoryTable.includeInUpdate]),
        IncludeOrExclude.fromValue(row[UserCategoryTable.includeInDownload]),
    )

    constructor(category: UserCategory) : this(
        category.id,
        category.order,
        category.name,
        category.default,
        category.includeInUpdate,
        category.includeInDownload,
    )

    constructor(dataClass: CategoryDataClass) : this(
        dataClass.id,
        dataClass.order,
        dataClass.name,
        dataClass.default,
        dataClass.includeInUpdate,
        dataClass.includeInDownload,
    )

    fun mangas(dataFetchingEnvironment: DataFetchingEnvironment): CompletableFuture<MangaNodeList> =
        dataFetchingEnvironment.getPersonalValueFromDataLoader("MangaForCategoryDataLoader", id)

    fun meta(dataFetchingEnvironment: DataFetchingEnvironment): CompletableFuture<List<CategoryMetaType>> =
        dataFetchingEnvironment.getPersonalValueFromDataLoader("CategoryMetaDataLoader", id)
}

data class CategoryNodeList(
    override val nodes: List<CategoryType>,
    override val edges: List<CategoryEdge>,
    override val pageInfo: PageInfo,
    override val totalCount: Int,
) : NodeList() {
    data class CategoryEdge(
        override val cursor: Cursor,
        override val node: CategoryType,
    ) : Edge()

    companion object {
        fun List<CategoryType>.toNodeList(): CategoryNodeList =
            CategoryNodeList(
                nodes = this,
                edges = getEdges(),
                pageInfo =
                    PageInfo(
                        hasNextPage = false,
                        hasPreviousPage = false,
                        startCursor = Cursor(0.toString()),
                        endCursor = Cursor(lastIndex.toString()),
                    ),
                totalCount = size,
            )

        private fun List<CategoryType>.getEdges(): List<CategoryEdge> {
            if (isEmpty()) return emptyList()
            return listOf(
                CategoryEdge(
                    cursor = Cursor("0"),
                    node = first(),
                ),
                CategoryEdge(
                    cursor = Cursor(lastIndex.toString()),
                    node = last(),
                ),
            )
        }
    }
}
