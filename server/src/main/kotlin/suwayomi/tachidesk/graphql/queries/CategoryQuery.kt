/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.queries

import com.expediagroup.graphql.generator.annotations.GraphQLDeprecated
import graphql.schema.DataFetchingEnvironment
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import suwayomi.tachidesk.graphql.dataLoaders.getPersonalValueFromDataLoader
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.queries.filter.BooleanFilter
import suwayomi.tachidesk.graphql.queries.filter.Filter
import suwayomi.tachidesk.graphql.queries.filter.HasGetOp
import suwayomi.tachidesk.graphql.queries.filter.IntFilter
import suwayomi.tachidesk.graphql.queries.filter.OpAnd
import suwayomi.tachidesk.graphql.queries.filter.StringFilter
import suwayomi.tachidesk.graphql.queries.filter.andFilterWithCompare
import suwayomi.tachidesk.graphql.queries.filter.andFilterWithCompareString
import suwayomi.tachidesk.graphql.queries.filter.matchesComparable
import suwayomi.tachidesk.graphql.queries.filter.matchesFilter
import suwayomi.tachidesk.graphql.queries.filter.matchesString
import suwayomi.tachidesk.graphql.server.ClientSafeGraphQLException
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.server.primitives.Cursor
import suwayomi.tachidesk.graphql.server.primitives.Order
import suwayomi.tachidesk.graphql.server.primitives.OrderBy
import suwayomi.tachidesk.graphql.server.primitives.PageInfo
import suwayomi.tachidesk.graphql.types.CategoryNodeList
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import java.util.concurrent.CompletableFuture

class CategoryQuery {
    @RequireAuth
    fun category(
        dataFetchingEnvironment: DataFetchingEnvironment,
        id: Int,
    ): CompletableFuture<CategoryType> = dataFetchingEnvironment.getPersonalValueFromDataLoader("CategoryDataLoader", id)

    enum class CategoryOrderBy(
        override val column: Column<*>,
    ) : OrderBy<CategoryType> {
        ID(UserCategoryTable.id),
        NAME(UserCategoryTable.name),
        ORDER(UserCategoryTable.order),
        ;

        override fun greater(cursor: Cursor): Op<Boolean> =
            when (this) {
                ID -> {
                    UserCategoryTable.id greater cursor.value.toInt()
                }

                NAME -> {
                    val id = cursor.value.substringBefore('-').toInt()
                    val value = cursor.value.substringAfter('-')
                    (UserCategoryTable.name greater value) or
                        ((UserCategoryTable.name eq value) and (UserCategoryTable.id greater id))
                }

                ORDER -> {
                    val id = cursor.value.substringBefore('-').toInt()
                    val value = cursor.value.substringAfter('-').toInt()
                    (UserCategoryTable.order greater value) or
                        ((UserCategoryTable.order eq value) and (UserCategoryTable.id greater id))
                }
            }

        override fun less(cursor: Cursor): Op<Boolean> =
            when (this) {
                ID -> {
                    UserCategoryTable.id less cursor.value.toInt()
                }

                NAME -> {
                    val id = cursor.value.substringBefore('-').toInt()
                    val value = cursor.value.substringAfter('-')
                    (UserCategoryTable.name less value) or
                        ((UserCategoryTable.name eq value) and (UserCategoryTable.id less id))
                }

                ORDER -> {
                    val id = cursor.value.substringBefore('-').toInt()
                    val value = cursor.value.substringAfter('-').toInt()
                    (UserCategoryTable.order less value) or
                        ((UserCategoryTable.order eq value) and (UserCategoryTable.id less id))
                }
            }

        override fun asCursor(type: CategoryType): Cursor {
            val value =
                when (this) {
                    ID -> type.id.toString()
                    NAME -> type.id.toString() + "-" + type.name
                    ORDER -> type.id.toString() + "-" + type.order
                }
            return Cursor(value)
        }
    }

    data class CategoryOrder(
        override val by: CategoryOrderBy,
        override val byType: SortOrder? = null,
    ) : Order<CategoryOrderBy>

    data class CategoryCondition(
        val id: Int? = null,
        val order: Int? = null,
        val name: String? = null,
        val default: Boolean? = null,
    ) : HasGetOp {
        override fun getOp(): Op<Boolean>? {
            val opAnd = OpAnd()
            opAnd.eq(id, UserCategoryTable.id)
            opAnd.eq(order, UserCategoryTable.order)
            opAnd.eq(name, UserCategoryTable.name)
            opAnd.eq(default, UserCategoryTable.isDefault)

            return opAnd.op
        }
    }

    data class CategoryFilter(
        val id: IntFilter? = null,
        val order: IntFilter? = null,
        val name: StringFilter? = null,
        val default: BooleanFilter? = null,
        override val and: List<CategoryFilter>? = null,
        override val or: List<CategoryFilter>? = null,
        override val not: CategoryFilter? = null,
    ) : Filter<CategoryFilter> {
        override fun getOpList(): List<Op<Boolean>> =
            listOfNotNull(
                andFilterWithCompare(UserCategoryTable.id, id),
                andFilterWithCompare(UserCategoryTable.order, order),
                andFilterWithCompareString(UserCategoryTable.name, name),
                andFilterWithCompare(UserCategoryTable.isDefault, default),
            )
    }

    @RequireAuth
    fun categories(
        dataFetchingEnvironment: DataFetchingEnvironment,
        condition: CategoryCondition? = null,
        filter: CategoryFilter? = null,
        @GraphQLDeprecated(
            "Replaced with order",
            replaceWith = ReplaceWith("order"),
        )
        orderBy: CategoryOrderBy? = null,
        @GraphQLDeprecated(
            "Replaced with order",
            replaceWith = ReplaceWith("order"),
        )
        orderByType: SortOrder? = null,
        order: List<CategoryOrder>? = null,
        before: Cursor? = null,
        after: Cursor? = null,
        first: Int? = null,
        last: Int? = null,
        offset: Int? = null,
    ): CategoryNodeList {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val requestedOrder = order.orEmpty() + listOfNotNull(orderBy?.let { CategoryOrder(it, orderByType) })
        if (requestedOrder.size > 1) {
            throw ClientSafeGraphQLException("Only one category order field may be specified")
        }
        val requestedPrimary = requestedOrder.singleOrNull() ?: CategoryOrder(CategoryOrderBy.ID, SortOrder.ASC)
        val effectiveSort = requestedPrimary.byType ?: SortOrder.ASC
        val actualOrder =
            listOf(requestedPrimary.copy(byType = effectiveSort)) +
                listOfNotNull(CategoryOrder(CategoryOrderBy.ID, effectiveSort).takeIf { requestedPrimary.by != CategoryOrderBy.ID })
        val primaryOrder = actualOrder.first()
        val comparator = categoryComparator(actualOrder)
        val allResults =
            UserCategories()
                .list(user)
                .map(::CategoryType)
                .filter { condition?.matches(it) != false && filter?.matchesCategory(it) != false }
                .sortedWith(comparator)
        val total = allResults.size
        var cursorResults = allResults
        after?.let { cursor -> cursorResults = cursorResults.filter { compareToCursor(it, cursor, primaryOrder) > 0 } }
        before?.let { cursor -> cursorResults = cursorResults.filter { compareToCursor(it, cursor, primaryOrder) < 0 } }
        val offsetResults = cursorResults.drop(offset ?: 0)
        val resultsAsType =
            when {
                first != null -> offsetResults.take(first)
                last != null -> offsetResults.takeLast(last)
                else -> offsetResults
            }
        val getAsCursor: (CategoryType) -> Cursor = primaryOrder.by::asCursor
        val firstIndex = resultsAsType.firstOrNull()?.let(allResults::indexOf) ?: -1
        val lastIndex = resultsAsType.lastOrNull()?.let(allResults::indexOf) ?: -1

        return CategoryNodeList(
            resultsAsType,
            if (resultsAsType.isEmpty()) {
                emptyList()
            } else {
                listOfNotNull(
                    resultsAsType.firstOrNull()?.let {
                        CategoryNodeList.CategoryEdge(
                            getAsCursor(it),
                            it,
                        )
                    },
                    resultsAsType.lastOrNull()?.let {
                        CategoryNodeList.CategoryEdge(
                            getAsCursor(it),
                            it,
                        )
                    },
                )
            },
            pageInfo =
                PageInfo(
                    hasNextPage = lastIndex >= 0 && lastIndex < allResults.lastIndex,
                    hasPreviousPage = firstIndex > 0,
                    startCursor = resultsAsType.firstOrNull()?.let { getAsCursor(it) },
                    endCursor = resultsAsType.lastOrNull()?.let { getAsCursor(it) },
                ),
            totalCount = total,
        )
    }

    private fun CategoryCondition.matches(category: CategoryType): Boolean =
        (id == null || id == category.id) &&
            (order == null || order == category.order) &&
            (name == null || name == category.name) &&
            (default == null || default == category.default)

    private fun categoryComparator(order: List<CategoryOrder>): Comparator<CategoryType> =
        Comparator { left, right ->
            order.firstNotNullOfOrNull { item ->
                val compared =
                    when (item.by) {
                        CategoryOrderBy.ID -> left.id.compareTo(right.id)
                        CategoryOrderBy.NAME -> left.name.compareTo(right.name)
                        CategoryOrderBy.ORDER -> left.order.compareTo(right.order)
                    }
                if (compared == 0) {
                    null
                } else if (item.byType == SortOrder.DESC) {
                    -compared
                } else {
                    compared
                }
            } ?: 0
        }

    private fun compareToCursor(
        category: CategoryType,
        cursor: Cursor,
        order: CategoryOrder,
    ): Int {
        val compared =
            when (order.by) {
                CategoryOrderBy.ID -> {
                    category.id.compareTo(cursor.value.toInt())
                }

                CategoryOrderBy.NAME -> {
                    val id = cursor.value.substringBefore('-').toInt()
                    category.name.compareTo(cursor.value.substringAfter('-')).takeIf { it != 0 } ?: category.id.compareTo(id)
                }

                CategoryOrderBy.ORDER -> {
                    val id = cursor.value.substringBefore('-').toInt()
                    category.order.compareTo(cursor.value.substringAfter('-').toInt()).takeIf { it != 0 } ?: category.id.compareTo(id)
                }
            }
        return if (order.byType == SortOrder.DESC) -compared else compared
    }
}

internal fun CategoryQuery.CategoryFilter.matchesCategory(category: CategoryType): Boolean =
    matchesFilter { current ->
        val predicates =
            listOfNotNull(
                current.id?.let { it.matchesComparable(category.id) },
                current.order?.let { it.matchesComparable(category.order) },
                current.name?.let { it.matchesString(category.name) },
                current.default?.let { it.matchesComparable(category.default) },
            )
        predicates.takeIf { it.isNotEmpty() }?.all { it }
    }
