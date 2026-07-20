@file:Suppress("RedundantNullableReturnType", "unused")

package suwayomi.tachidesk.graphql.mutations

import com.expediagroup.graphql.generator.annotations.GraphQLDeprecated
import graphql.schema.DataFetchingEnvironment
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.jetbrains.exposed.v1.core.LikePattern
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.BatchUpdateStatement
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.statements.toExecutable
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.server.requireAdmin
import suwayomi.tachidesk.graphql.types.ChapterMetaType
import suwayomi.tachidesk.graphql.types.ChapterType
import suwayomi.tachidesk.graphql.types.MetaInput
import suwayomi.tachidesk.graphql.types.SyncConflictInfoType
import suwayomi.tachidesk.graphql.types.toChapterTypes
import suwayomi.tachidesk.manga.impl.Chapter
import suwayomi.tachidesk.manga.impl.Manga
import suwayomi.tachidesk.manga.impl.chapter.getChapterDownloadReadyById
import suwayomi.tachidesk.manga.impl.sync.KoreaderSyncService
import suwayomi.tachidesk.manga.impl.user.ChapterStatePatch
import suwayomi.tachidesk.manga.impl.user.UserChapterState
import suwayomi.tachidesk.manga.model.table.ChapterMetaTable
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.server.JavalinSetup.future
import suwayomi.tachidesk.server.user.ExtensionAccessPolicy
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.CompletableFuture

/**
 * TODO Mutations
 * - Download
 * - Delete download
 */
class ChapterMutation {
    data class UpdateChapterPatch(
        val isBookmarked: Boolean? = null,
        val isRead: Boolean? = null,
        val lastPageRead: Int? = null,
    )

    data class UpdateChapterPayload(
        val clientMutationId: String?,
        val chapter: ChapterType,
    )

    data class UpdateChapterInput(
        val clientMutationId: String? = null,
        val id: Int,
        val patch: UpdateChapterPatch,
    )

    data class UpdateChaptersPayload(
        val clientMutationId: String?,
        val chapters: List<ChapterType>,
    )

    data class UpdateChaptersInput(
        val clientMutationId: String? = null,
        val ids: List<Int>,
        val patch: UpdateChapterPatch,
    )

    private fun updateChapters(
        user: suwayomi.tachidesk.server.user.AuthenticatedUser,
        ids: List<Int>,
        patch: UpdateChapterPatch,
    ) {
        if (ids.isEmpty()) {
            return
        }

        UserChapterState().update(
            user,
            ids,
            ChapterStatePatch(patch.isRead, patch.isBookmarked, patch.lastPageRead),
        )
    }

    @RequireAuth
    fun updateChapter(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateChapterInput,
    ): UpdateChapterPayload? {
        val (clientMutationId, id, patch) = input

        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        updateChapters(user, listOf(id), patch)

        val chapter =
            transaction {
                ChapterTable
                    .selectAll()
                    .where { ChapterTable.id eq id }
                    .toList()
                    .toChapterTypes(user)
                    .first()
            }
        ChapterType.clearCacheFor(chapter.id, chapter.mangaId, dataFetchingEnvironment)

        return UpdateChapterPayload(
            clientMutationId = clientMutationId,
            chapter = chapter,
        )
    }

    @RequireAuth
    fun updateChapters(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateChaptersInput,
    ): UpdateChaptersPayload? {
        val (clientMutationId, ids, patch) = input

        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        updateChapters(user, ids, patch)

        val chapters =
            transaction {
                ChapterTable
                    .selectAll()
                    .where { ChapterTable.id inList ids }
                    .toList()
                    .toChapterTypes(user)
            }
        chapters.forEach { ChapterType.clearCacheFor(it.id, it.mangaId, dataFetchingEnvironment) }

        return UpdateChaptersPayload(
            clientMutationId = clientMutationId,
            chapters = chapters,
        )
    }

    data class FetchChaptersInput(
        val clientMutationId: String? = null,
        val mangaId: Int,
    )

    data class FetchChaptersPayload(
        val clientMutationId: String?,
        val chapters: List<ChapterType>,
    )

    @RequireAuth
    @GraphQLDeprecated("Deprecated in Tachiyomix 1.6", ReplaceWith("fetchMangaAndChapters"))
    fun fetchChapters(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: FetchChaptersInput,
    ): CompletableFuture<FetchChaptersPayload?> {
        val (clientMutationId, mangaId) = input
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        ExtensionAccessPolicy.requireMangaAccess(user, mangaId)

        return future {
            Manga.updateMangaAndChapters(mangaId, updateManga = false)

            val chapters =
                transaction {
                    ChapterTable
                        .selectAll()
                        .where { ChapterTable.manga eq mangaId }
                        .orderBy(ChapterTable.sourceOrder)
                        .toList()
                        .toChapterTypes(user)
                }

            FetchChaptersPayload(
                clientMutationId = clientMutationId,
                chapters = chapters,
            )
        }
    }

    data class SetChapterMetaInput(
        val clientMutationId: String? = null,
        val meta: ChapterMetaType,
    )

    data class SetChapterMetaPayload(
        val clientMutationId: String?,
        val meta: ChapterMetaType,
    )

    @RequireAuth
    fun setChapterMeta(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: SetChapterMetaInput,
    ): SetChapterMetaPayload? {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, meta) = input

        Chapter.modifyChapterMeta(meta.chapterId, meta.key, meta.value)

        return SetChapterMetaPayload(clientMutationId, meta)
    }

    data class DeleteChapterMetaInput(
        val clientMutationId: String? = null,
        val chapterId: Int,
        val key: String,
    )

    data class DeleteChapterMetaPayload(
        val clientMutationId: String?,
        val meta: ChapterMetaType?,
        val chapter: ChapterType,
    )

    @RequireAuth
    fun deleteChapterMeta(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: DeleteChapterMetaInput,
    ): DeleteChapterMetaPayload? {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, chapterId, key) = input
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()

        val (meta, chapter) =
            transaction {
                val meta =
                    ChapterMetaTable
                        .selectAll()
                        .where { (ChapterMetaTable.ref eq chapterId) and (ChapterMetaTable.key eq key) }
                        .firstOrNull()

                ChapterMetaTable.deleteWhere { (ChapterMetaTable.ref eq chapterId) and (ChapterMetaTable.key eq key) }

                val chapter =
                    transaction {
                        ChapterTable
                            .selectAll()
                            .where { ChapterTable.id eq chapterId }
                            .toList()
                            .toChapterTypes(user)
                            .first()
                    }

                if (meta != null) {
                    ChapterMetaType(meta)
                } else {
                    null
                } to chapter
            }

        return DeleteChapterMetaPayload(clientMutationId, meta, chapter)
    }

    data class SetChapterMetasItem(
        val chapterIds: List<Int>,
        val metas: List<MetaInput>,
    )

    data class SetChapterMetasInput(
        val clientMutationId: String? = null,
        val items: List<SetChapterMetasItem>,
    )

    data class SetChapterMetasPayload(
        val clientMutationId: String?,
        val metas: List<ChapterMetaType>,
        val chapters: List<ChapterType>,
    )

    @RequireAuth
    fun setChapterMetas(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: SetChapterMetasInput,
    ): SetChapterMetasPayload? {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, items) = input
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()

        val metaByChapterId =
            items
                .flatMap { item ->
                    val metaMap = item.metas.associate { it.key to it.value }
                    item.chapterIds.map { chapterId -> chapterId to metaMap }
                }.groupBy({ it.first }, { it.second })
                .mapValues { (_, maps) -> maps.reduce { acc, map -> acc + map } }

        Chapter.modifyChaptersMetas(metaByChapterId)

        val allChapterIds = metaByChapterId.keys
        val allMetaKeys = metaByChapterId.values.flatMap { it.keys }.distinct()

        val (updatedMetas, chapters) =
            transaction {
                val updatedMetas =
                    ChapterMetaTable
                        .selectAll()
                        .where { (ChapterMetaTable.ref inList allChapterIds) and (ChapterMetaTable.key inList allMetaKeys) }
                        .map { ChapterMetaType(it) }

                val chapters =
                    ChapterTable
                        .selectAll()
                        .where { ChapterTable.id inList allChapterIds }
                        .toList()
                        .toChapterTypes(user)
                        .distinctBy { it.id }

                updatedMetas to chapters
            }

        return SetChapterMetasPayload(clientMutationId, updatedMetas, chapters)
    }

    data class DeleteChapterMetasItem(
        val chapterIds: List<Int>,
        val keys: List<String>? = null,
        val prefixes: List<String>? = null,
    )

    data class DeleteChapterMetasInput(
        val clientMutationId: String? = null,
        val items: List<DeleteChapterMetasItem>,
    )

    data class DeleteChapterMetasPayload(
        val clientMutationId: String?,
        val metas: List<ChapterMetaType>,
        val chapters: List<ChapterType>,
    )

    @RequireAuth
    fun deleteChapterMetas(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: DeleteChapterMetasInput,
    ): DeleteChapterMetasPayload? {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, items) = input
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()

        items.forEach { item ->
            require(!item.keys.isNullOrEmpty() || !item.prefixes.isNullOrEmpty()) {
                "Either 'keys' or 'prefixes' must be provided for each item"
            }
        }

        val (allDeletedMetas, allChapterIds) =
            transaction {
                val deletedMetas = mutableListOf<ChapterMetaType>()
                val chapterIds = mutableSetOf<Int>()

                items.forEach { item ->
                    val keyCondition: Op<Boolean>? =
                        item.keys?.takeIf { it.isNotEmpty() }?.let { ChapterMetaTable.key inList it }

                    val prefixCondition: Op<Boolean>? =
                        item.prefixes
                            ?.filter { it.isNotEmpty() }
                            ?.map { (ChapterMetaTable.key like LikePattern("$it%")) as Op<Boolean> }
                            ?.reduceOrNull { acc, op -> acc or op }

                    val metaKeyCondition =
                        if (keyCondition != null && prefixCondition != null) {
                            keyCondition or prefixCondition
                        } else {
                            keyCondition ?: prefixCondition!!
                        }

                    val condition = (ChapterMetaTable.ref inList item.chapterIds) and metaKeyCondition

                    deletedMetas +=
                        ChapterMetaTable
                            .selectAll()
                            .where { condition }
                            .map { ChapterMetaType(it) }

                    ChapterMetaTable.deleteWhere { condition }
                    chapterIds += item.chapterIds
                }

                deletedMetas to chapterIds
            }

        val chapters =
            transaction {
                ChapterTable
                    .selectAll()
                    .where { ChapterTable.id inList allChapterIds }
                    .toList()
                    .toChapterTypes(user)
                    .distinctBy { it.id }
            }

        return DeleteChapterMetasPayload(clientMutationId, allDeletedMetas, chapters)
    }

    data class FetchChapterPagesInput(
        val clientMutationId: String? = null,
        val chapterId: Int,
        val format: String? = null,
    ) {
        fun toParams(): Map<String, String> =
            buildMap {
                if (!format.isNullOrBlank()) {
                    put("format", format)
                }
            }
    }

    data class FetchChapterPagesPayload(
        val clientMutationId: String?,
        val pages: List<String>,
        val chapter: ChapterType,
        val syncConflict: SyncConflictInfoType?,
    )

    @RequireAuth
    fun fetchChapterPages(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: FetchChapterPagesInput,
    ): CompletableFuture<FetchChapterPagesPayload?> {
        val (clientMutationId, chapterId) = input
        val paramsMap = input.toParams()
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        ExtensionAccessPolicy.requireChapterAccess(user, chapterId)

        return future {
            val chapter = getChapterDownloadReadyById(chapterId)
            val state = UserChapterState().get(user, chapterId)

            val params =
                buildString {
                    if (paramsMap.isNotEmpty()) {
                        append("?")
                        paramsMap.entries.forEach { entry ->
                            if (length > 1) {
                                append("&")
                            }
                            append(entry.key)
                            append("=")
                            append(URLEncoder.encode(entry.value, Charsets.UTF_8))
                        }
                    }
                }

            FetchChapterPagesPayload(
                clientMutationId = clientMutationId,
                pages =
                    List(chapter.pageCount) { index ->
                        "/api/v1/manga/${chapter.mangaId}/chapter/${chapter.index}/page/${index}$params"
                    },
                chapter = ChapterType(chapter, state),
                syncConflict = null,
            )
        }
    }
}
