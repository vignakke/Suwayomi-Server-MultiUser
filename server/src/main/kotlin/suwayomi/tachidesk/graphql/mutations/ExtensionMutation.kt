@file:Suppress("RedundantNullableReturnType", "unused")

package suwayomi.tachidesk.graphql.mutations

import eu.kanade.tachiyomi.source.local.LocalSource
import graphql.schema.DataFetchingEnvironment
import io.javalin.http.UploadedFile
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.requireAdmin
import suwayomi.tachidesk.graphql.types.ExtensionStoreType
import suwayomi.tachidesk.graphql.types.ExtensionType
import suwayomi.tachidesk.manga.impl.extension.Extension
import suwayomi.tachidesk.manga.impl.extension.ExtensionsList
import suwayomi.tachidesk.manga.model.table.ExtensionStoreTable
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.server.JavalinSetup.future
import java.util.concurrent.CompletableFuture

class ExtensionMutation {
    data class UpdateExtensionPatch(
        val install: Boolean? = null,
        val update: Boolean? = null,
        val uninstall: Boolean? = null,
    )

    data class UpdateExtensionPayload(
        val clientMutationId: String?,
        val extension: ExtensionType?,
    )

    data class UpdateExtensionInput(
        val clientMutationId: String? = null,
        val id: String,
        val patch: UpdateExtensionPatch,
    )

    data class UpdateExtensionsPayload(
        val clientMutationId: String?,
        val extensions: List<ExtensionType>,
    )

    data class UpdateExtensionsInput(
        val clientMutationId: String? = null,
        val ids: List<String>,
        val patch: UpdateExtensionPatch,
    )

    private suspend fun updateExtensions(
        ids: List<String>,
        patch: UpdateExtensionPatch,
    ) {
        val extensions =
            transaction {
                ExtensionTable
                    .selectAll()
                    .where { ExtensionTable.pkgName inList ids }
                    .map { ExtensionType(it) }
            }

        if (patch.update == true) {
            extensions.filter { it.hasUpdate }.forEach {
                Extension.updateExtension(it.pkgName)
            }
        }

        if (patch.install == true) {
            extensions.filterNot { it.isInstalled }.forEach {
                Extension.installExtension(it.pkgName)
            }
        }

        if (patch.uninstall == true) {
            extensions.filter { it.isInstalled }.forEach {
                Extension.uninstallExtension(it.pkgName)
            }
        }
    }

    @RequireAuth
    fun updateExtension(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateExtensionInput,
    ): CompletableFuture<UpdateExtensionPayload?> {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, id, patch) = input

        return future {
            updateExtensions(listOf(id), patch)

            val extension =
                transaction {
                    ExtensionTable
                        .selectAll()
                        .where { ExtensionTable.pkgName eq id }
                        .firstOrNull()
                        ?.let { ExtensionType(it) }
                }

            UpdateExtensionPayload(
                clientMutationId = clientMutationId,
                extension = extension,
            )
        }
    }

    @RequireAuth
    fun updateExtensions(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateExtensionsInput,
    ): CompletableFuture<UpdateExtensionsPayload?> {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, ids, patch) = input

        return future {
            updateExtensions(ids, patch)

            val extensions =
                transaction {
                    ExtensionTable
                        .selectAll()
                        .where { ExtensionTable.pkgName inList ids }
                        .map { ExtensionType(it) }
                }

            UpdateExtensionsPayload(
                clientMutationId = clientMutationId,
                extensions = extensions,
            )
        }
    }

    data class FetchExtensionsInput(
        val clientMutationId: String? = null,
    )

    data class FetchExtensionsPayload(
        val clientMutationId: String?,
        val extensions: List<ExtensionType>,
        val extensionStores: List<ExtensionStoreType>,
    )

    @RequireAuth
    fun fetchExtensions(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: FetchExtensionsInput,
    ): CompletableFuture<FetchExtensionsPayload?> {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId) = input

        return future {
            ExtensionsList.fetchExtensions()

            val extensions =
                transaction {
                    ExtensionTable
                        .selectAll()
                        .where { ExtensionTable.name neq LocalSource.EXTENSION_NAME }
                        .map { ExtensionType(it) }
                }

            val extensionStores =
                transaction {
                    ExtensionStoreTable
                        .selectAll()
                        .map { ExtensionStoreType(it) }
                }

            FetchExtensionsPayload(
                clientMutationId = clientMutationId,
                extensions = extensions,
                extensionStores = extensionStores,
            )
        }
    }

    data class InstallExternalExtensionInput(
        val clientMutationId: String? = null,
        val extensionFile: UploadedFile,
    )

    data class InstallExternalExtensionPayload(
        val clientMutationId: String?,
        val extension: ExtensionType,
    )

    @RequireAuth
    fun installExternalExtension(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: InstallExternalExtensionInput,
    ): CompletableFuture<InstallExternalExtensionPayload?> {
        dataFetchingEnvironment.requireAdmin()
        val (clientMutationId, extensionFile) = input

        return future {
            val pkgName = Extension.installExternalExtension(extensionFile.content(), extensionFile.filename())

            val dbExtension =
                transaction { ExtensionTable.selectAll().where { ExtensionTable.pkgName eq pkgName }.first() }

            InstallExternalExtensionPayload(
                clientMutationId,
                extension = ExtensionType(dbExtension),
            )
        }
    }

    data class PublishExtensionsInput(
        val clientMutationId: String? = null,
        val ids: List<String>,
    )

    data class PublishExtensionsPayload(
        val clientMutationId: String?,
        val extensions: List<ExtensionType>,
    )

    data class PublishExtensionInput(
        val clientMutationId: String? = null,
        val id: String,
    )

    data class PublishExtensionPayload(
        val clientMutationId: String?,
        val extension: ExtensionType,
    )

    @RequireAuth
    fun publishExtension(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: PublishExtensionInput,
    ): PublishExtensionPayload {
        val result = publishExtensions(dataFetchingEnvironment, PublishExtensionsInput(input.clientMutationId, listOf(input.id)))
        return PublishExtensionPayload(result.clientMutationId, result.extensions.single())
    }

    @RequireAuth
    fun publishExtensions(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: PublishExtensionsInput,
    ): PublishExtensionsPayload {
        val administratorId = dataFetchingEnvironment.requireAdmin()
        val extensions =
            transaction {
                val rows =
                    ExtensionTable
                        .selectAll()
                        .where { (ExtensionTable.pkgName inList input.ids) and (ExtensionTable.isInstalled eq true) }
                        .toList()
                require(rows.size == input.ids.distinct().size) { "Only installed extensions can be published" }
                val publishedIds =
                    PublishedExtensionTable
                        .select(PublishedExtensionTable.extension)
                        .where { PublishedExtensionTable.extension inList rows.map { it[ExtensionTable.id] } }
                        .map { it[PublishedExtensionTable.extension] }
                        .toSet()
                rows.forEach { row ->
                    if (row[ExtensionTable.id] in publishedIds) return@forEach
                    PublishedExtensionTable.insert {
                        it[extension] = row[ExtensionTable.id]
                        it[publishedAt] = System.currentTimeMillis()
                        it[publishedBy] = administratorId
                    }
                }
                rows.map(::ExtensionType)
            }
        clearPublicationLoaders(dataFetchingEnvironment)
        return PublishExtensionsPayload(input.clientMutationId, extensions)
    }

    data class UnpublishExtensionsInput(
        val clientMutationId: String? = null,
        val ids: List<String>,
    )

    @RequireAuth
    fun unpublishExtension(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: PublishExtensionInput,
    ): PublishExtensionPayload {
        val result = unpublishExtensions(dataFetchingEnvironment, UnpublishExtensionsInput(input.clientMutationId, listOf(input.id)))
        return PublishExtensionPayload(result.clientMutationId, result.extensions.single())
    }

    @RequireAuth
    fun unpublishExtensions(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UnpublishExtensionsInput,
    ): PublishExtensionsPayload {
        dataFetchingEnvironment.requireAdmin()
        val extensions =
            transaction {
                val rows = ExtensionTable.selectAll().where { ExtensionTable.pkgName inList input.ids }.toList()
                val extensionIds = rows.map { it[ExtensionTable.id] }
                PublishedExtensionTable.deleteWhere { PublishedExtensionTable.extension inList extensionIds }
                rows.map(::ExtensionType)
            }
        clearPublicationLoaders(dataFetchingEnvironment)
        return PublishExtensionsPayload(input.clientMutationId, extensions)
    }

    private fun clearPublicationLoaders(dataFetchingEnvironment: DataFetchingEnvironment) {
        listOf(
            "ExtensionDataLoader",
            "ExtensionForSourceDataLoader",
            "SourcesForExtensionDataLoader",
            "ExtensionsForExtensionStore",
            "SourceDataLoader",
            "MangaDataLoader",
            "MangaForSourceDataLoader",
            "ChapterDataLoader",
            "ChaptersForMangaDataLoader",
        ).forEach { dataFetchingEnvironment.getDataLoader<Any, Any>(it)?.clearAll() }
    }
}
