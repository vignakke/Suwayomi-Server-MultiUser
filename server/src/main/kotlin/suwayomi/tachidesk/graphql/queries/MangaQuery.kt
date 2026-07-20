/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.queries

import com.expediagroup.graphql.generator.annotations.GraphQLDeprecated
import com.expediagroup.graphql.server.extensions.getValueFromDataLoader
import graphql.schema.DataFetchingEnvironment
import org.jetbrains.exposed.v1.core.Case
import org.jetbrains.exposed.v1.core.Coalesce
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.booleanLiteral
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.longLiteral
import org.jetbrains.exposed.v1.core.not
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.graphql.dataLoaders.getPersonalValueFromDataLoader
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.queries.filter.BooleanFilter
import suwayomi.tachidesk.graphql.queries.filter.ComparableScalarFilter
import suwayomi.tachidesk.graphql.queries.filter.Filter
import suwayomi.tachidesk.graphql.queries.filter.HasGetOp
import suwayomi.tachidesk.graphql.queries.filter.IntFilter
import suwayomi.tachidesk.graphql.queries.filter.LongFilter
import suwayomi.tachidesk.graphql.queries.filter.OpAnd
import suwayomi.tachidesk.graphql.queries.filter.StringFilter
import suwayomi.tachidesk.graphql.queries.filter.andFilterWithCompare
import suwayomi.tachidesk.graphql.queries.filter.andFilterWithCompareEntity
import suwayomi.tachidesk.graphql.queries.filter.andFilterWithCompareString
import suwayomi.tachidesk.graphql.queries.filter.applyOps
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.server.primitives.Cursor
import suwayomi.tachidesk.graphql.server.primitives.Order
import suwayomi.tachidesk.graphql.server.primitives.OrderBy
import suwayomi.tachidesk.graphql.server.primitives.PageInfo
import suwayomi.tachidesk.graphql.server.primitives.PaginatedQueryResults
import suwayomi.tachidesk.graphql.server.primitives.QueryResults
import suwayomi.tachidesk.graphql.server.primitives.applyBeforeAfter
import suwayomi.tachidesk.graphql.server.primitives.greaterNotUnique
import suwayomi.tachidesk.graphql.server.primitives.lessNotUnique
import suwayomi.tachidesk.graphql.server.primitives.maybeSwap
import suwayomi.tachidesk.graphql.types.MangaNodeList
import suwayomi.tachidesk.graphql.types.MangaType
import suwayomi.tachidesk.graphql.types.toJoinedMangaTypes
import suwayomi.tachidesk.graphql.types.toMangaTypes
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.MangaStatus
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.user.ExtensionAccessPolicy
import java.util.concurrent.CompletableFuture

class MangaQuery {
    private val inLibraryExpression = Case().When(UserMangaTable.manga.isNotNull(), booleanLiteral(true)).Else(false)
    private val inLibraryAtExpression = Coalesce(UserMangaTable.inLibraryAt, longLiteral(0))

    @RequireAuth
    fun manga(
        dataFetchingEnvironment: DataFetchingEnvironment,
        id: Int,
    ): CompletableFuture<MangaType> = dataFetchingEnvironment.getPersonalValueFromDataLoader("MangaDataLoader", id)

    enum class MangaOrderBy(
        override val column: Expression<*>,
    ) : OrderBy<MangaType> {
        ID(MangaTable.id),
        TITLE(MangaTable.title),
        IN_LIBRARY_AT(Coalesce(UserMangaTable.inLibraryAt, longLiteral(0))),
        LAST_FETCHED_AT(MangaTable.lastFetchedAt),
        ;

        override fun greater(cursor: Cursor): Op<Boolean> =
            when (this) {
                ID -> {
                    MangaTable.id greater cursor.value.toInt()
                }

                TITLE -> {
                    greaterNotUnique(MangaTable.title, MangaTable.id, cursor, String::toString)
                }

                IN_LIBRARY_AT -> {
                    greaterNotUnique(
                        column as org.jetbrains.exposed.v1.core.ExpressionWithColumnType<Long>,
                        MangaTable.id,
                        cursor,
                        String::toLong,
                    )
                }

                LAST_FETCHED_AT -> {
                    greaterNotUnique(MangaTable.lastFetchedAt, MangaTable.id, cursor, String::toLong)
                }
            }

        override fun less(cursor: Cursor): Op<Boolean> =
            when (this) {
                ID -> {
                    MangaTable.id less cursor.value.toInt()
                }

                TITLE -> {
                    lessNotUnique(MangaTable.title, MangaTable.id, cursor, String::toString)
                }

                IN_LIBRARY_AT -> {
                    lessNotUnique(
                        column as org.jetbrains.exposed.v1.core.ExpressionWithColumnType<Long>,
                        MangaTable.id,
                        cursor,
                        String::toLong,
                    )
                }

                LAST_FETCHED_AT -> {
                    lessNotUnique(MangaTable.lastFetchedAt, MangaTable.id, cursor, String::toLong)
                }
            }

        override fun asCursor(type: MangaType): Cursor {
            val value =
                when (this) {
                    ID -> type.id.toString()
                    TITLE -> type.id.toString() + "-" + type.title
                    IN_LIBRARY_AT -> type.id.toString() + "-" + type.inLibraryAt.toString()
                    LAST_FETCHED_AT -> type.id.toString() + "-" + type.lastFetchedAt.toString()
                }
            return Cursor(value)
        }
    }

    data class MangaOrder(
        override val by: MangaOrderBy,
        override val byType: SortOrder? = null,
    ) : Order<MangaOrderBy>

    data class MangaCondition(
        val id: Int? = null,
        val sourceId: Long? = null,
        val url: String? = null,
        val title: String? = null,
        val thumbnailUrl: String? = null,
        val initialized: Boolean? = null,
        val artist: String? = null,
        val author: String? = null,
        val description: String? = null,
        val genre: List<String>? = null,
        val status: MangaStatus? = null,
        val inLibrary: Boolean? = null,
        val inLibraryAt: Long? = null,
        val realUrl: String? = null,
        val lastFetchedAt: Long? = null,
        val chaptersLastFetchedAt: Long? = null,
        val categoryIds: List<Int>? = null,
    ) : HasGetOp {
        override fun getOp(): Op<Boolean>? = getOp(includeCategory = true)

        fun getOp(includeCategory: Boolean): Op<Boolean>? {
            val opAnd = OpAnd()
            opAnd.eq(id, MangaTable.id)
            opAnd.eq(sourceId, MangaTable.sourceReference)
            opAnd.eq(url, MangaTable.url)
            opAnd.eq(title, MangaTable.title)
            opAnd.eq(thumbnailUrl, MangaTable.thumbnail_url)
            opAnd.eq(initialized, MangaTable.initialized)
            opAnd.eq(artist, MangaTable.artist)
            opAnd.eq(author, MangaTable.author)
            opAnd.eq(description, MangaTable.description)
            opAnd.andWhereAll(genre) { MangaTable.genre like "%$it%" }
            opAnd.eq(status?.value, MangaTable.status)
            opAnd.eq(realUrl, MangaTable.realUrl)
            opAnd.eq(lastFetchedAt, MangaTable.lastFetchedAt)
            opAnd.eq(chaptersLastFetchedAt, MangaTable.chaptersLastFetchedAt)
            if (includeCategory) opAnd.andWhere(categoryIds) { UserCategoryMangaTable.category inList it }

            return opAnd.op
        }

        fun getOp(
            inLibraryExpression: org.jetbrains.exposed.v1.core.ExpressionWithColumnType<Boolean>,
            inLibraryAtExpression: org.jetbrains.exposed.v1.core.ExpressionWithColumnType<Long>,
            includeCategory: Boolean = true,
        ): Op<Boolean>? =
            combineOps(
                listOfNotNull(
                    getOp(includeCategory),
                    inLibrary?.let { inLibraryExpression eq it },
                    inLibraryAt?.let { inLibraryAtExpression eq it },
                ),
            )
    }

    data class MangaStatusFilter(
        override val isNull: Boolean? = null,
        override val equalTo: MangaStatus? = null,
        override val notEqualTo: MangaStatus? = null,
        override val notEqualToAll: List<MangaStatus>? = null,
        override val notEqualToAny: List<MangaStatus>? = null,
        override val distinctFrom: MangaStatus? = null,
        override val distinctFromAll: List<MangaStatus>? = null,
        override val distinctFromAny: List<MangaStatus>? = null,
        override val notDistinctFrom: MangaStatus? = null,
        override val `in`: List<MangaStatus>? = null,
        override val notIn: List<MangaStatus>? = null,
        override val lessThan: MangaStatus? = null,
        override val lessThanOrEqualTo: MangaStatus? = null,
        override val greaterThan: MangaStatus? = null,
        override val greaterThanOrEqualTo: MangaStatus? = null,
    ) : ComparableScalarFilter<MangaStatus> {
        fun asIntFilter() =
            IntFilter(
                equalTo = equalTo?.value,
                notEqualTo = notEqualTo?.value,
                notEqualToAll = notEqualToAll?.map { it.value },
                notEqualToAny = notEqualToAny?.map { it.value },
                distinctFrom = distinctFrom?.value,
                distinctFromAll = distinctFromAll?.map { it.value },
                distinctFromAny = distinctFromAny?.map { it.value },
                notDistinctFrom = notDistinctFrom?.value,
                `in` = `in`?.map { it.value },
                notIn = notIn?.map { it.value },
                lessThan = lessThan?.value,
                lessThanOrEqualTo = lessThanOrEqualTo?.value,
                greaterThan = greaterThan?.value,
                greaterThanOrEqualTo = greaterThanOrEqualTo?.value,
            )
    }

    data class MangaFilter(
        val id: IntFilter? = null,
        val sourceId: LongFilter? = null,
        val url: StringFilter? = null,
        val title: StringFilter? = null,
        val thumbnailUrl: StringFilter? = null,
        val initialized: BooleanFilter? = null,
        val artist: StringFilter? = null,
        val author: StringFilter? = null,
        val description: StringFilter? = null,
        val genre: StringFilter? = null,
        val status: MangaStatusFilter? = null,
        val inLibrary: BooleanFilter? = null,
        val inLibraryAt: LongFilter? = null,
        val realUrl: StringFilter? = null,
        val lastFetchedAt: LongFilter? = null,
        val chaptersLastFetchedAt: LongFilter? = null,
        val categoryId: IntFilter? = null,
        override val and: List<MangaFilter>? = null,
        override val or: List<MangaFilter>? = null,
        override val not: MangaFilter? = null,
    ) : Filter<MangaFilter> {
        override fun getOpList(): List<Op<Boolean>> = getOpList(includeCategory = true)

        fun getOpList(includeCategory: Boolean): List<Op<Boolean>> =
            listOfNotNull(
                andFilterWithCompareEntity(MangaTable.id, id),
                andFilterWithCompare(MangaTable.sourceReference, sourceId),
                andFilterWithCompareString(MangaTable.url, url),
                andFilterWithCompareString(MangaTable.title, title),
                andFilterWithCompareString(MangaTable.thumbnail_url, thumbnailUrl),
                andFilterWithCompare(MangaTable.initialized, initialized),
                andFilterWithCompareString(MangaTable.artist, artist),
                andFilterWithCompareString(MangaTable.author, author),
                andFilterWithCompareString(MangaTable.description, description),
                andFilterWithCompareString(MangaTable.genre, genre),
                andFilterWithCompare(MangaTable.status, status?.asIntFilter()),
                andFilterWithCompareString(MangaTable.realUrl, realUrl),
                andFilterWithCompare(MangaTable.lastFetchedAt, lastFetchedAt),
                andFilterWithCompare(MangaTable.chaptersLastFetchedAt, chaptersLastFetchedAt),
                if (includeCategory) andFilterWithCompare(UserCategoryMangaTable.category, categoryId) else null,
            )

        fun getOp(
            inLibraryExpression: org.jetbrains.exposed.v1.core.ExpressionWithColumnType<Boolean>,
            inLibraryAtExpression: org.jetbrains.exposed.v1.core.ExpressionWithColumnType<Long>,
        ): Op<Boolean>? {
            val own =
                combineOps(
                    getOpList(includeCategory = false) +
                        listOfNotNull(
                            andFilterWithCompare(inLibraryExpression, inLibrary),
                            andFilterWithCompare(inLibraryAtExpression, inLibraryAt),
                        ),
                )
            var result = own
            and?.mapNotNull { it.getOp(inLibraryExpression, inLibraryAtExpression) }?.forEach { other ->
                result = result?.and(other) ?: other
            }
            or?.mapNotNull { it.getOp(inLibraryExpression, inLibraryAtExpression) }?.forEach { other ->
                result = result?.or(other) ?: other
            }
            not?.getOp(inLibraryExpression, inLibraryAtExpression)?.let { other ->
                result = result?.and(not(other)) ?: not(other)
            }
            return result
        }
    }

    @RequireAuth
    fun mangas(
        dataFetchingEnvironment: DataFetchingEnvironment,
        condition: MangaCondition? = null,
        filter: MangaFilter? = null,
        @GraphQLDeprecated(
            "Replaced with order",
            replaceWith = ReplaceWith("order"),
        )
        orderBy: MangaOrderBy? = null,
        @GraphQLDeprecated(
            "Replaced with order",
            replaceWith = ReplaceWith("order"),
        )
        orderByType: SortOrder? = null,
        order: List<MangaOrder>? = null,
        before: Cursor? = null,
        after: Cursor? = null,
        first: Int? = null,
        last: Int? = null,
        offset: Int? = null,
    ): MangaNodeList {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val effectiveOrder = order?.firstOrNull() ?: orderBy?.let { MangaOrder(it, orderByType) } ?: MangaOrder(MangaOrderBy.ID)
        val requestedSort = effectiveOrder.byType ?: SortOrder.ASC
        val backwards = last != null
        val queryResults =
            transaction {
                val mangaIdsQuery =
                    MangaTable
                        .join(
                            UserCategoryMangaTable,
                            JoinType.LEFT,
                            MangaTable.id,
                            UserCategoryMangaTable.manga,
                            additionalConstraint = { UserCategoryMangaTable.user eq user.id },
                        ).join(
                            UserMangaTable,
                            JoinType.LEFT,
                            MangaTable.id,
                            UserMangaTable.manga,
                            additionalConstraint = { UserMangaTable.user eq user.id },
                        ).select(MangaTable.id)
                        .withDistinct()

                ExtensionAccessPolicy.mangaAccess(user)?.let { access -> mangaIdsQuery.andWhere { access } }

                condition?.let {
                    val baseOp = it.getOp(inLibraryExpression, inLibraryAtExpression, includeCategory = false)
                    val personalOp =
                        it.categoryIds?.let { categoryIds ->
                            val uncategorized =
                                if (0 in categoryIds) UserCategories().mangaIds(user, 0) else emptyList()
                            val explicit = categoryIds.filter { categoryId -> categoryId != 0 }
                            when {
                                explicit.isEmpty() -> {
                                    MangaTable.id inList uncategorized
                                }

                                uncategorized.isEmpty() -> {
                                    UserCategoryMangaTable.category inList explicit
                                }

                                else -> {
                                    (MangaTable.id inList uncategorized) or
                                        (UserCategoryMangaTable.category inList explicit)
                                }
                            }
                        }
                    listOfNotNull(baseOp, personalOp).reduceOrNull { left, right -> left and right }?.let { op ->
                        mangaIdsQuery.andWhere { op }
                    }
                }
                filter?.let {
                    val op = it.getOp(inLibraryExpression, inLibraryAtExpression)
                    val categoryId = it.categoryId?.equalTo
                    if (categoryId == 0) {
                        val ids = UserCategories().mangaIds(user, 0)
                        val categoryOp = MangaTable.id inList ids
                        mangaIdsQuery.andWhere { op?.and(categoryOp) ?: categoryOp }
                    } else if (categoryId != null) {
                        val categoryOp = UserCategoryMangaTable.category eq categoryId
                        mangaIdsQuery.andWhere { op?.and(categoryOp) ?: categoryOp }
                    } else if (op != null) {
                        mangaIdsQuery.andWhere { op }
                    }
                }

                val res =
                    MangaTable
                        .join(
                            UserMangaTable,
                            JoinType.LEFT,
                            MangaTable.id,
                            UserMangaTable.manga,
                            additionalConstraint = { UserMangaTable.user eq user.id },
                        ).selectAll()
                        .where { MangaTable.id inSubQuery mangaIdsQuery }

                val total = res.count()

                res.applyBeforeAfter(
                    before = before,
                    after = after,
                    orderBy = effectiveOrder.by,
                    orderByType = requestedSort,
                )

                val sqlSort = requestedSort.maybeSwap(if (backwards) true else null)
                res.orderBy(effectiveOrder.by.column to sqlSort)
                if (effectiveOrder.by != MangaOrderBy.ID) {
                    res.orderBy(MangaTable.id to sqlSort)
                }

                val requestedSize = first ?: last
                if (requestedSize != null) res.limit(requestedSize + 1)
                if (first != null && offset != null) res.offset(offset.toLong())

                val fetched = res.toList()
                val hasExtra = requestedSize != null && fetched.size > requestedSize
                val pageRows = (if (hasExtra) fetched.dropLast(1) else fetched).let { if (backwards) it.reversed() else it }
                PaginatedQueryResults(
                    total = total,
                    results = pageRows,
                    hasNextPage = if (backwards) before != null else hasExtra,
                    hasPreviousPage = if (backwards) hasExtra else after != null || (offset ?: 0) > 0,
                )
            }

        val getAsCursor: (MangaType) -> Cursor = effectiveOrder.by::asCursor

        val resultsAsType = queryResults.results.toJoinedMangaTypes()

        return MangaNodeList(
            resultsAsType,
            if (resultsAsType.isEmpty()) {
                emptyList()
            } else {
                listOfNotNull(
                    resultsAsType.firstOrNull()?.let {
                        MangaNodeList.MangaEdge(
                            getAsCursor(it),
                            it,
                        )
                    },
                    resultsAsType.lastOrNull()?.let {
                        MangaNodeList.MangaEdge(
                            getAsCursor(it),
                            it,
                        )
                    },
                )
            },
            pageInfo =
                PageInfo(
                    hasNextPage = queryResults.hasNextPage,
                    hasPreviousPage = queryResults.hasPreviousPage,
                    startCursor = resultsAsType.firstOrNull()?.let { getAsCursor(it) },
                    endCursor = resultsAsType.lastOrNull()?.let { getAsCursor(it) },
                ),
            totalCount = queryResults.total.toInt(),
        )
    }

    companion object {
        private fun combineOps(
            ops: List<Op<Boolean>>,
            useOr: Boolean = false,
        ): Op<Boolean>? = ops.reduceOrNull { left, right -> if (useOr) left or right else left and right }
    }
}
