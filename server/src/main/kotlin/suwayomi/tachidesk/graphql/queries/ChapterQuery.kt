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
import org.jetbrains.exposed.v1.core.ExpressionWithColumnType
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.booleanLiteral
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.intLiteral
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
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
import suwayomi.tachidesk.graphql.queries.filter.DoubleFilter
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
import suwayomi.tachidesk.graphql.types.ChapterNodeList
import suwayomi.tachidesk.graphql.types.ChapterType
import suwayomi.tachidesk.graphql.types.toChapterTypes
import suwayomi.tachidesk.graphql.types.toJoinedChapterTypes
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.user.ExtensionAccessPolicy
import java.util.concurrent.CompletableFuture

/**
 * TODO Queries
 * - Filter in library
 * - Get page list?
 */
class ChapterQuery {
    private val isReadExpression = Coalesce(UserChapterStateTable.isRead, booleanLiteral(false))
    private val isBookmarkedExpression = Coalesce(UserChapterStateTable.isBookmarked, booleanLiteral(false))
    private val lastPageReadExpression = Coalesce(UserChapterStateTable.lastPageRead, intLiteral(0))
    private val lastReadAtExpression = Coalesce(UserChapterStateTable.lastReadAt, longLiteral(0))
    private val inLibraryExpression = Case().When(UserMangaTable.manga.isNotNull(), booleanLiteral(true)).Else(false)

    @RequireAuth
    fun chapter(
        dataFetchingEnvironment: DataFetchingEnvironment,
        id: Int,
    ): CompletableFuture<ChapterType> = dataFetchingEnvironment.getPersonalValueFromDataLoader("ChapterDataLoader", id)

    enum class ChapterOrderBy(
        override val column: Expression<*>,
    ) : OrderBy<ChapterType> {
        ID(ChapterTable.id),
        SOURCE_ORDER(ChapterTable.sourceOrder),
        NAME(ChapterTable.name),
        UPLOAD_DATE(ChapterTable.date_upload),
        CHAPTER_NUMBER(ChapterTable.chapter_number),
        LAST_READ_AT(Coalesce(UserChapterStateTable.lastReadAt, longLiteral(0))),
        FETCHED_AT(ChapterTable.fetchedAt),
        ;

        override fun greater(cursor: Cursor): Op<Boolean> =
            when (this) {
                ID -> ChapterTable.id greater cursor.value.toInt()
                SOURCE_ORDER -> greaterNotUnique(ChapterTable.sourceOrder, ChapterTable.id, cursor, String::toInt)
                NAME -> greaterNotUnique(ChapterTable.name, ChapterTable.id, cursor, String::toString)
                UPLOAD_DATE -> greaterNotUnique(ChapterTable.date_upload, ChapterTable.id, cursor, String::toLong)
                CHAPTER_NUMBER -> greaterNotUnique(ChapterTable.chapter_number, ChapterTable.id, cursor, String::toFloat)
                LAST_READ_AT -> greaterNotUnique(column as ExpressionWithColumnType<Long>, ChapterTable.id, cursor, String::toLong)
                FETCHED_AT -> greaterNotUnique(ChapterTable.fetchedAt, ChapterTable.id, cursor, String::toLong)
            }

        override fun less(cursor: Cursor): Op<Boolean> =
            when (this) {
                ID -> ChapterTable.id less cursor.value.toInt()
                SOURCE_ORDER -> lessNotUnique(ChapterTable.sourceOrder, ChapterTable.id, cursor, String::toInt)
                NAME -> lessNotUnique(ChapterTable.name, ChapterTable.id, cursor, String::toString)
                UPLOAD_DATE -> lessNotUnique(ChapterTable.date_upload, ChapterTable.id, cursor, String::toLong)
                CHAPTER_NUMBER -> lessNotUnique(ChapterTable.chapter_number, ChapterTable.id, cursor, String::toFloat)
                LAST_READ_AT -> lessNotUnique(column as ExpressionWithColumnType<Long>, ChapterTable.id, cursor, String::toLong)
                FETCHED_AT -> lessNotUnique(ChapterTable.fetchedAt, ChapterTable.id, cursor, String::toLong)
            }

        override fun asCursor(type: ChapterType): Cursor {
            val value =
                when (this) {
                    ID -> type.id.toString()
                    SOURCE_ORDER -> type.id.toString() + "-" + type.sourceOrder
                    NAME -> type.id.toString() + "-" + type.name
                    UPLOAD_DATE -> type.id.toString() + "-" + type.uploadDate
                    CHAPTER_NUMBER -> type.id.toString() + "-" + type.chapterNumber
                    LAST_READ_AT -> type.id.toString() + "-" + type.lastReadAt
                    FETCHED_AT -> type.id.toString() + "-" + type.fetchedAt
                }
            return Cursor(value)
        }
    }

    data class ChapterOrder(
        override val by: ChapterOrderBy,
        override val byType: SortOrder? = null,
    ) : Order<ChapterOrderBy>

    data class ChapterCondition(
        val id: Int? = null,
        val url: String? = null,
        val name: String? = null,
        val uploadDate: Long? = null,
        val chapterNumber: Float? = null,
        val scanlator: String? = null,
        val mangaId: Int? = null,
        val isRead: Boolean? = null,
        val isBookmarked: Boolean? = null,
        val lastPageRead: Int? = null,
        val lastReadAt: Long? = null,
        val sourceOrder: Int? = null,
        val realUrl: String? = null,
        val fetchedAt: Long? = null,
        val isDownloaded: Boolean? = null,
        val pageCount: Int? = null,
    ) : HasGetOp {
        override fun getOp(): Op<Boolean>? {
            val opAnd = OpAnd()
            opAnd.eq(id, ChapterTable.id)
            opAnd.eq(url, ChapterTable.url)
            opAnd.eq(name, ChapterTable.name)
            opAnd.eq(uploadDate, ChapterTable.date_upload)
            opAnd.eq(chapterNumber, ChapterTable.chapter_number)
            opAnd.eq(scanlator, ChapterTable.scanlator)
            opAnd.eq(mangaId, ChapterTable.manga)
            opAnd.eq(sourceOrder, ChapterTable.sourceOrder)
            opAnd.eq(realUrl, ChapterTable.realUrl)
            opAnd.eq(fetchedAt, ChapterTable.fetchedAt)
            opAnd.eq(isDownloaded, ChapterTable.isDownloaded)
            opAnd.eq(pageCount, ChapterTable.pageCount)

            return opAnd.op
        }

        fun getOp(
            isReadExpression: ExpressionWithColumnType<Boolean>,
            isBookmarkedExpression: ExpressionWithColumnType<Boolean>,
            lastPageReadExpression: ExpressionWithColumnType<Int>,
            lastReadAtExpression: ExpressionWithColumnType<Long>,
        ): Op<Boolean>? =
            combineOps(
                listOfNotNull(
                    getOp(),
                    isRead?.let { isReadExpression eq it },
                    isBookmarked?.let { isBookmarkedExpression eq it },
                    lastPageRead?.let { lastPageReadExpression eq it },
                    lastReadAt?.let { lastReadAtExpression eq it },
                ),
            )
    }

    data class ChapterFilter(
        val id: IntFilter? = null,
        val url: StringFilter? = null,
        val name: StringFilter? = null,
        val uploadDate: LongFilter? = null,
        val chapterNumber: DoubleFilter? = null,
        val scanlator: StringFilter? = null,
        val mangaId: IntFilter? = null,
        val isRead: BooleanFilter? = null,
        val isBookmarked: BooleanFilter? = null,
        val lastPageRead: IntFilter? = null,
        val lastReadAt: LongFilter? = null,
        val sourceOrder: IntFilter? = null,
        val realUrl: StringFilter? = null,
        val fetchedAt: LongFilter? = null,
        val isDownloaded: BooleanFilter? = null,
        val pageCount: IntFilter? = null,
        val inLibrary: BooleanFilter? = null,
        override val and: List<ChapterFilter>? = null,
        override val or: List<ChapterFilter>? = null,
        override val not: ChapterFilter? = null,
    ) : Filter<ChapterFilter> {
        override fun getOpList(): List<Op<Boolean>> =
            listOfNotNull(
                andFilterWithCompareEntity(ChapterTable.id, id),
                andFilterWithCompareString(ChapterTable.url, url),
                andFilterWithCompareString(ChapterTable.name, name),
                andFilterWithCompare(ChapterTable.date_upload, uploadDate),
                andFilterWithCompare(ChapterTable.chapter_number, chapterNumber?.toFloatFilter()),
                andFilterWithCompareString(ChapterTable.scanlator, scanlator),
                andFilterWithCompareEntity(ChapterTable.manga, mangaId),
                andFilterWithCompare(ChapterTable.sourceOrder, sourceOrder),
                andFilterWithCompareString(ChapterTable.realUrl, realUrl),
                andFilterWithCompare(ChapterTable.fetchedAt, fetchedAt),
                andFilterWithCompare(ChapterTable.isDownloaded, isDownloaded),
                andFilterWithCompare(ChapterTable.pageCount, pageCount),
            )

        fun getOp(
            isReadExpression: ExpressionWithColumnType<Boolean>,
            isBookmarkedExpression: ExpressionWithColumnType<Boolean>,
            lastPageReadExpression: ExpressionWithColumnType<Int>,
            lastReadAtExpression: ExpressionWithColumnType<Long>,
            inLibraryExpression: ExpressionWithColumnType<Boolean>,
        ): Op<Boolean>? {
            val own =
                combineOps(
                    getOpList() +
                        listOfNotNull(
                            andFilterWithCompare(isReadExpression, isRead),
                            andFilterWithCompare(isBookmarkedExpression, isBookmarked),
                            andFilterWithCompare(lastPageReadExpression, lastPageRead),
                            andFilterWithCompare(lastReadAtExpression, lastReadAt),
                            andFilterWithCompare(inLibraryExpression, inLibrary),
                        ),
                )

            fun ChapterFilter.contextualOp(): Op<Boolean>? =
                getOp(
                    isReadExpression,
                    isBookmarkedExpression,
                    lastPageReadExpression,
                    lastReadAtExpression,
                    inLibraryExpression,
                )

            var result = own
            and?.mapNotNull(ChapterFilter::contextualOp)?.forEach { other ->
                result = result?.and(other) ?: other
            }
            or?.mapNotNull(ChapterFilter::contextualOp)?.forEach { other ->
                result = result?.or(other) ?: other
            }
            not
                ?.getOp(
                    isReadExpression,
                    isBookmarkedExpression,
                    lastPageReadExpression,
                    lastReadAtExpression,
                    inLibraryExpression,
                )?.let { other ->
                    result = result?.and(not(other)) ?: not(other)
                }
            return result
        }
    }

    @RequireAuth
    fun chapters(
        dataFetchingEnvironment: DataFetchingEnvironment,
        condition: ChapterCondition? = null,
        filter: ChapterFilter? = null,
        @GraphQLDeprecated(
            "Replaced with order",
            replaceWith = ReplaceWith("order"),
        )
        orderBy: ChapterOrderBy? = null,
        @GraphQLDeprecated(
            "Replaced with order",
            replaceWith = ReplaceWith("order"),
        )
        orderByType: SortOrder? = null,
        order: List<ChapterOrder>? = null,
        before: Cursor? = null,
        after: Cursor? = null,
        first: Int? = null,
        last: Int? = null,
        offset: Int? = null,
    ): ChapterNodeList {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val effectiveOrder = order?.firstOrNull() ?: orderBy?.let { ChapterOrder(it, orderByType) } ?: ChapterOrder(ChapterOrderBy.ID)
        val requestedSort = effectiveOrder.byType ?: SortOrder.ASC
        val backwards = last != null
        val queryResults =
            transaction {
                val res =
                    ChapterTable
                        .join(
                            UserChapterStateTable,
                            JoinType.LEFT,
                            ChapterTable.id,
                            UserChapterStateTable.chapter,
                            additionalConstraint = { UserChapterStateTable.user eq user.id },
                        ).leftJoin(MangaTable)
                        .join(
                            UserMangaTable,
                            JoinType.LEFT,
                            MangaTable.id,
                            UserMangaTable.manga,
                            additionalConstraint = { UserMangaTable.user eq user.id },
                        ).select(ChapterTable.columns + UserChapterStateTable.columns + UserMangaTable.columns)

                ExtensionAccessPolicy.chapterAccess(user)?.let { access -> res.andWhere { access } }

                condition
                    ?.getOp(isReadExpression, isBookmarkedExpression, lastPageReadExpression, lastReadAtExpression)
                    ?.let { res.andWhere { it } }
                filter
                    ?.getOp(isReadExpression, isBookmarkedExpression, lastPageReadExpression, lastReadAtExpression, inLibraryExpression)
                    ?.let { res.andWhere { it } }

                val total = res.count()

                res.applyBeforeAfter(
                    before = before,
                    after = after,
                    orderBy = effectiveOrder.by,
                    orderByType = requestedSort,
                )

                val sqlSort = requestedSort.maybeSwap(if (backwards) true else null)
                res.orderBy(effectiveOrder.by.column to sqlSort)
                if (effectiveOrder.by != ChapterOrderBy.ID) {
                    res.orderBy(ChapterTable.id to sqlSort)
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

        val getAsCursor: (ChapterType) -> Cursor = effectiveOrder.by::asCursor

        val resultsAsType = queryResults.results.toJoinedChapterTypes()

        return ChapterNodeList(
            resultsAsType,
            if (resultsAsType.isEmpty()) {
                emptyList()
            } else {
                listOfNotNull(
                    resultsAsType.firstOrNull()?.let {
                        ChapterNodeList.ChapterEdge(
                            getAsCursor(it),
                            it,
                        )
                    },
                    resultsAsType.lastOrNull()?.let {
                        ChapterNodeList.ChapterEdge(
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
