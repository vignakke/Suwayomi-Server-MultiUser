@file:Suppress("RedundantNullableReturnType", "unused")

package suwayomi.tachidesk.graphql.mutations

import graphql.schema.DataFetchingEnvironment
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.ClientSafeGraphQLException
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.types.CategoryMetaType
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.graphql.types.MangaType
import suwayomi.tachidesk.graphql.types.MetaInput
import suwayomi.tachidesk.graphql.types.toMangaTypes
import suwayomi.tachidesk.manga.impl.user.MangaCategoryPatch
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.impl.user.UserCategoryPatch
import suwayomi.tachidesk.manga.model.dataclass.IncludeOrExclude
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.server.user.AuthenticatedUser

class CategoryMutation {
    private val categories = UserCategories()

    data class SetCategoryMetaInput(
        val clientMutationId: String? = null,
        val meta: CategoryMetaType,
    )

    data class SetCategoryMetaPayload(
        val clientMutationId: String?,
        val meta: CategoryMetaType,
    )

    @RequireAuth
    fun setCategoryMeta(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: SetCategoryMetaInput,
    ): SetCategoryMetaPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val updated = categories.setMetas(user, mapOf(input.meta.categoryId to mapOf(input.meta.key to input.meta.value)))
        CategoryType.clearMetaCache(listOf(input.meta.categoryId), dataFetchingEnvironment)
        val meta = updated.singleOrNull { it.categoryId == input.meta.categoryId && it.key == input.meta.key } ?: notFound()
        return SetCategoryMetaPayload(input.clientMutationId, CategoryMetaType(meta))
    }

    data class DeleteCategoryMetaInput(
        val clientMutationId: String? = null,
        val categoryId: Int,
        val key: String,
    )

    data class DeleteCategoryMetaPayload(
        val clientMutationId: String?,
        val meta: CategoryMetaType?,
        val category: CategoryType,
    )

    @RequireAuth
    fun deleteCategoryMeta(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: DeleteCategoryMetaInput,
    ): DeleteCategoryMetaPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val category = categories.get(user, input.categoryId) ?: notFound()
        val deleted = categories.deleteMetas(user, listOf(input.categoryId), listOf(input.key)).singleOrNull()
        CategoryType.clearMetaCache(listOf(input.categoryId), dataFetchingEnvironment)
        return DeleteCategoryMetaPayload(input.clientMutationId, deleted?.let(::CategoryMetaType), CategoryType(category))
    }

    data class SetCategoryMetasItem(
        val categoryIds: List<Int>,
        val metas: List<MetaInput>,
    )

    data class SetCategoryMetasInput(
        val clientMutationId: String? = null,
        val items: List<SetCategoryMetasItem>,
    )

    data class SetCategoryMetasPayload(
        val clientMutationId: String?,
        val metas: List<CategoryMetaType>,
        val categories: List<CategoryType>,
    )

    @RequireAuth
    fun setCategoryMetas(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: SetCategoryMetasInput,
    ): SetCategoryMetasPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val byCategory =
            input.items
                .flatMap { item -> item.categoryIds.map { it to item.metas.associate { meta -> meta.key to meta.value } } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, values) -> values.reduce { left, right -> left + right } }
        requireOwned(user, byCategory.keys)
        val metas = categories.setMetas(user, byCategory).map(::CategoryMetaType)
        CategoryType.clearMetaCache(byCategory.keys, dataFetchingEnvironment)
        val updatedCategories = byCategory.keys.mapNotNull { categories.get(user, it) }.map(::CategoryType)
        return SetCategoryMetasPayload(input.clientMutationId, metas, updatedCategories)
    }

    data class DeleteCategoryMetasItem(
        val categoryIds: List<Int>,
        val keys: List<String>? = null,
        val prefixes: List<String>? = null,
    )

    data class DeleteCategoryMetasInput(
        val clientMutationId: String? = null,
        val items: List<DeleteCategoryMetasItem>,
    )

    data class DeleteCategoryMetasPayload(
        val clientMutationId: String?,
        val metas: List<CategoryMetaType>,
        val categories: List<CategoryType>,
    )

    @RequireAuth
    fun deleteCategoryMetas(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: DeleteCategoryMetasInput,
    ): DeleteCategoryMetasPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        input.items.forEach { require(!it.keys.isNullOrEmpty() || !it.prefixes.isNullOrEmpty()) }
        requireOwned(user, input.items.flatMap { it.categoryIds })
        val deleted =
            input.items.flatMap {
                categories.deleteMetas(user, it.categoryIds, it.keys.orEmpty(), it.prefixes.orEmpty())
            }
        val categoryIds = input.items.flatMap { it.categoryIds }.distinct()
        CategoryType.clearMetaCache(categoryIds, dataFetchingEnvironment)
        return DeleteCategoryMetasPayload(
            input.clientMutationId,
            deleted.map(::CategoryMetaType),
            categoryIds.mapNotNull { categories.get(user, it) }.map(::CategoryType),
        )
    }

    data class UpdateCategoryPatch(
        val name: String? = null,
        val default: Boolean? = null,
        val includeInUpdate: IncludeOrExclude? = null,
        val includeInDownload: IncludeOrExclude? = null,
    )

    data class UpdateCategoryPayload(
        val clientMutationId: String?,
        val category: CategoryType,
    )

    data class UpdateCategoryInput(
        val clientMutationId: String? = null,
        val id: Int,
        val patch: UpdateCategoryPatch,
    )

    data class UpdateCategoriesPayload(
        val clientMutationId: String?,
        val categories: List<CategoryType>,
    )

    data class UpdateCategoriesInput(
        val clientMutationId: String? = null,
        val ids: List<Int>,
        val patch: UpdateCategoryPatch,
    )

    private fun UpdateCategoryPatch.toUserPatch() = UserCategoryPatch(name, default, includeInUpdate, includeInDownload)

    @RequireAuth
    fun updateCategory(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateCategoryInput,
    ): UpdateCategoryPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val category = categories.update(user, listOf(input.id), input.patch.toUserPatch()).singleOrNull() ?: notFound()
        CategoryType.clearCategoryCache(categories.list(user).map { it.id }, dataFetchingEnvironment)
        return UpdateCategoryPayload(input.clientMutationId, CategoryType(category))
    }

    @RequireAuth
    fun updateCategories(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateCategoriesInput,
    ): UpdateCategoriesPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        requireOwned(user, input.ids)
        val updated = categories.update(user, input.ids, input.patch.toUserPatch()).map(::CategoryType)
        CategoryType.clearCategoryCache(categories.list(user).map { it.id }, dataFetchingEnvironment)
        return UpdateCategoriesPayload(
            input.clientMutationId,
            updated,
        )
    }

    data class UpdateCategoryOrderPayload(
        val clientMutationId: String?,
        val categories: List<CategoryType>,
    )

    data class UpdateCategoryOrderInput(
        val clientMutationId: String? = null,
        val id: Int,
        val position: Int,
    )

    @RequireAuth
    fun updateCategoryOrder(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateCategoryOrderInput,
    ): UpdateCategoryOrderPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        requireOwned(user, listOf(input.id))
        val reordered = categories.reorder(user, input.id, input.position).map(::CategoryType)
        CategoryType.clearCategoryCache(reordered.map { it.id }, dataFetchingEnvironment)
        return UpdateCategoryOrderPayload(input.clientMutationId, reordered)
    }

    data class CreateCategoryInput(
        val clientMutationId: String? = null,
        val name: String,
        val order: Int? = null,
        val default: Boolean? = null,
        val includeInUpdate: IncludeOrExclude? = null,
        val includeInDownload: IncludeOrExclude? = null,
    )

    data class CreateCategoryPayload(
        val clientMutationId: String?,
        val category: CategoryType,
    )

    @RequireAuth
    fun createCategory(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: CreateCategoryInput,
    ): CreateCategoryPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val category =
            categories.create(
                user,
                input.name,
                input.order,
                input.default ?: false,
                input.includeInUpdate ?: IncludeOrExclude.UNSET,
                input.includeInDownload ?: IncludeOrExclude.UNSET,
            )
        CategoryType.clearCategoryCache(categories.list(user).map { it.id }, dataFetchingEnvironment)
        return CreateCategoryPayload(input.clientMutationId, CategoryType(category))
    }

    data class DeleteCategoryInput(
        val clientMutationId: String? = null,
        val categoryId: Int,
    )

    data class DeleteCategoryPayload(
        val clientMutationId: String?,
        val category: CategoryType?,
        val mangas: List<MangaType>,
    )

    @RequireAuth
    fun deleteCategory(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: DeleteCategoryInput,
    ): DeleteCategoryPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        val deleted = categories.delete(user, input.categoryId) ?: notFound()
        CategoryType.clearCategoryCache(categories.list(user).map { it.id } + input.categoryId, dataFetchingEnvironment)
        CategoryType.clearMetaCache(listOf(input.categoryId), dataFetchingEnvironment)
        CategoryType.clearMembershipCache(deleted.mangaIds, dataFetchingEnvironment)
        val mangas =
            transaction {
                MangaTable
                    .selectAll()
                    .where { MangaTable.id inList deleted.mangaIds }
                    .toList()
                    .toMangaTypes(user)
            }
        return DeleteCategoryPayload(input.clientMutationId, CategoryType(deleted.category), mangas)
    }

    data class UpdateMangaCategoriesPatch(
        val clearCategories: Boolean? = null,
        val addToCategories: List<Int>? = null,
        val removeFromCategories: List<Int>? = null,
    )

    data class UpdateMangaCategoriesPayload(
        val clientMutationId: String?,
        val manga: MangaType,
    )

    data class UpdateMangaCategoriesInput(
        val clientMutationId: String? = null,
        val id: Int,
        val patch: UpdateMangaCategoriesPatch,
    )

    data class UpdateMangasCategoriesPayload(
        val clientMutationId: String?,
        val mangas: List<MangaType>,
    )

    data class UpdateMangasCategoriesInput(
        val clientMutationId: String? = null,
        val ids: List<Int>,
        val patch: UpdateMangaCategoriesPatch,
    )

    private fun UpdateMangaCategoriesPatch.toUserPatch() =
        MangaCategoryPatch(clearCategories == true, addToCategories.orEmpty(), removeFromCategories.orEmpty())

    private fun requireOwned(
        user: AuthenticatedUser,
        ids: Collection<Int>,
    ) {
        if (ids.distinct().any { categories.get(user, it) == null }) notFound()
    }

    private fun notFound(): Nothing = throw ClientSafeGraphQLException("Category not found", "NOT_FOUND")

    @RequireAuth
    fun updateMangaCategories(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateMangaCategoriesInput,
    ): UpdateMangaCategoriesPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        requireOwned(user, input.patch.addToCategories.orEmpty() + input.patch.removeFromCategories.orEmpty())
        categories.updateMangaCategories(user, listOf(input.id), input.patch.toUserPatch())
        CategoryType.clearMembershipCache(listOf(input.id), dataFetchingEnvironment)
        val manga =
            transaction {
                MangaTable
                    .selectAll()
                    .where { MangaTable.id eq input.id }
                    .toList()
                    .toMangaTypes(user)
                    .single()
            }
        return UpdateMangaCategoriesPayload(input.clientMutationId, manga)
    }

    @RequireAuth
    fun updateMangasCategories(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: UpdateMangasCategoriesInput,
    ): UpdateMangasCategoriesPayload? {
        val user = dataFetchingEnvironment.graphQlContext.authenticatedUser()
        requireOwned(user, input.patch.addToCategories.orEmpty() + input.patch.removeFromCategories.orEmpty())
        categories.updateMangaCategories(user, input.ids, input.patch.toUserPatch())
        CategoryType.clearMembershipCache(input.ids, dataFetchingEnvironment)
        val mangas =
            transaction {
                MangaTable
                    .selectAll()
                    .where { MangaTable.id inList input.ids }
                    .toList()
                    .toMangaTypes(user)
            }
        return UpdateMangasCategoriesPayload(input.clientMutationId, mangas)
    }
}
