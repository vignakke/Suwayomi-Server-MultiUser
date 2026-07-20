package suwayomi.tachidesk.graphql

import com.expediagroup.graphql.generator.SchemaGeneratorConfig
import com.expediagroup.graphql.generator.TopLevelObject
import com.expediagroup.graphql.generator.toSchema
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.AsyncExecutionStrategy
import org.dataloader.DataLoaderRegistry
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.dataLoaders.PersonalDataLoaderKey
import suwayomi.tachidesk.graphql.mutations.CategoryMutation
import suwayomi.tachidesk.graphql.mutations.ChapterMutation
import suwayomi.tachidesk.graphql.mutations.MangaMutation
import suwayomi.tachidesk.graphql.queries.CategoryQuery
import suwayomi.tachidesk.graphql.queries.ChapterQuery
import suwayomi.tachidesk.graphql.queries.MangaQuery
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks
import suwayomi.tachidesk.graphql.server.TachideskDataLoaderRegistryFactory
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer
import suwayomi.tachidesk.graphql.types.CategoryMetaType
import suwayomi.tachidesk.graphql.types.CategoryNodeList
import suwayomi.tachidesk.graphql.types.CategoryNodeList.Companion.toNodeList
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.graphql.types.ChapterType
import suwayomi.tachidesk.graphql.types.MangaNodeList
import suwayomi.tachidesk.graphql.types.MangaNodeList.Companion.toNodeList
import suwayomi.tachidesk.graphql.types.MangaType
import suwayomi.tachidesk.graphql.types.toMangaTypes
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.installAndPublishTestExtension
import java.util.UUID

class PersonalDataLoaderInvalidationGraphqlTest : ApplicationTest() {
    private lateinit var database: Database
    private lateinit var graphQL: GraphQL
    private lateinit var alice: AuthenticatedUser
    private lateinit var bob: AuthenticatedUser
    private var mangaId = 0
    private lateinit var chapterIds: List<Int>

    @BeforeEach
    @OptIn(ExperimentalKeywordApi::class)
    fun createFixture() {
        database =
            Database.connect(
                "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
                databaseConfig = DatabaseConfig { preserveKeywordCasing = false },
            )
        assertTrue(databaseUp(database))
        transaction(database) {
            val admin = createUser("admin", UserRole.ADMIN)
            alice = createUser("alice")
            bob = createUser("bob")
            installAndPublishTestExtension(admin, "test.loader-invalidation", 1L)
            mangaId = createManga()
            chapterIds = listOf(createChapter("first", 1), createChapter("second", 2))
        }
        val schema =
            toSchema(
                SchemaGeneratorConfig(
                    supportedPackages = listOf("suwayomi.tachidesk.graphql"),
                    hooks = CustomSchemaGeneratorHooks(),
                ),
                queries = listOf(TopLevelObject(CategoryQuery()), TopLevelObject(MangaQuery()), TopLevelObject(ChapterQuery())),
                mutations = listOf(TopLevelObject(CategoryMutation()), TopLevelObject(MangaMutation()), TopLevelObject(ChapterMutation())),
            )
        graphQL =
            GraphQL
                .newGraphQL(schema)
                .queryExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .mutationExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .build()
    }

    @Test
    fun `chapter mutation returns fresh chapter counts and last read while preserving bob caches`() {
        val registry = registry(alice)
        val query =
            "query { chapter(id: ${chapterIds[0]}) { isRead lastPageRead } " +
                "manga(id: $mangaId) { unreadCount bookmarkCount lastReadChapter { id lastPageRead } } }"
        assertSuccess(execute(bob, query, registry))
        assertSuccess(execute(alice, query, registry))

        val bobChapter = registry.personalFuture<Int, ChapterType>("ChapterDataLoader", bob, chapterIds[0])
        val bobUnread = registry.personalFuture<Int, Int>("UnreadChapterCountForMangaDataLoader", bob, mangaId)
        val bobLastRead = registry.personalFuture<Int, ChapterType>("LastReadChapterForMangaDataLoader", bob, mangaId)

        val mutation =
            execute(
                alice,
                "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: " +
                    "{ isRead: true, isBookmarked: true, lastPageRead: 4 } }) " +
                    "{ chapter { isRead lastPageRead manga { unreadCount bookmarkCount lastReadChapter { id lastPageRead } } } } }",
                registry,
            )
        assertSuccess(mutation)
        assertEquals(true, mutation.path("updateChapter", "chapter", "isRead"))
        assertEquals(1, mutation.path("updateChapter", "chapter", "manga", "unreadCount"))
        assertEquals(1, mutation.path("updateChapter", "chapter", "manga", "bookmarkCount"))
        assertEquals(chapterIds[0], mutation.path("updateChapter", "chapter", "manga", "lastReadChapter", "id"))
        assertEquals(4, mutation.path("updateChapter", "chapter", "manga", "lastReadChapter", "lastPageRead"))

        assertSame(bobChapter, registry.personalFuture<Int, ChapterType>("ChapterDataLoader", bob, chapterIds[0]))
        assertSame(bobUnread, registry.personalFuture<Int, Int>("UnreadChapterCountForMangaDataLoader", bob, mangaId))
        assertSame(bobLastRead, registry.personalFuture<Int, ChapterType>("LastReadChapterForMangaDataLoader", bob, mangaId))
        val bobResult = execute(bob, query, registry)
        assertSuccess(bobResult)
        assertEquals(false, bobResult.path("chapter", "isRead"))
        assertEquals(2, bobResult.path("manga", "unreadCount"))
        assertEquals(null, bobResult.path<Any?>("manga", "lastReadChapter"))
    }

    @Test
    fun `library and category mutations refresh tenant lists metadata and counts without evicting bob`() {
        val aliceCategory = UserCategories(database).create(alice, "Reading")
        val bobCategory = UserCategories(database).create(bob, "Reading")
        transaction(database) {
            listOf(alice to aliceCategory.id, bob to bobCategory.id).forEach { (user, categoryId) ->
                UserMangaTable.insert {
                    it[UserMangaTable.user] = user.id
                    it[UserMangaTable.manga] = mangaId
                }
                UserCategoryMangaTable.insert {
                    it[UserCategoryMangaTable.user] = user.id
                    it[UserCategoryMangaTable.category] = categoryId
                    it[UserCategoryMangaTable.manga] = mangaId
                }
            }
        }
        val registry = registry(alice)
        val (aliceManga, bobMangaType) =
            transaction(database) {
                val row = MangaTable.selectAll().where { MangaTable.id eq mangaId }.single()
                listOf(row).toMangaTypes(alice).single() to listOf(row).toMangaTypes(bob).single()
            }
        val aliceCategoryType = CategoryType(aliceCategory)
        val bobCategoryType = CategoryType(bobCategory)
        registry.prime("MangaDataLoader", PersonalDataLoaderKey(alice, mangaId), aliceManga)
        registry.prime("MangaDataLoader", PersonalDataLoaderKey(bob, mangaId), bobMangaType)
        registry.prime("MangaForIdsDataLoader", PersonalDataLoaderKey(alice, listOf(mangaId)), listOf(aliceManga).toNodeList())
        registry.prime("MangaForIdsDataLoader", PersonalDataLoaderKey(bob, listOf(mangaId)), listOf(bobMangaType).toNodeList())
        registry.prime("MangaForCategoryDataLoader", PersonalDataLoaderKey(alice, aliceCategory.id), listOf(aliceManga).toNodeList())
        registry.prime("MangaForCategoryDataLoader", PersonalDataLoaderKey(bob, bobCategory.id), listOf(bobMangaType).toNodeList())
        registry.prime("CategoriesForMangaDataLoader", PersonalDataLoaderKey(alice, mangaId), listOf(aliceCategoryType).toNodeList())
        registry.prime("CategoriesForMangaDataLoader", PersonalDataLoaderKey(bob, mangaId), listOf(bobCategoryType).toNodeList())
        registry.prime("CategoryDataLoader", PersonalDataLoaderKey(alice, aliceCategory.id), aliceCategoryType)
        registry.prime("CategoryDataLoader", PersonalDataLoaderKey(bob, bobCategory.id), bobCategoryType)
        registry.prime("CategoryMetaDataLoader", PersonalDataLoaderKey(alice, aliceCategory.id), emptyList<CategoryMetaType>())
        registry.prime("CategoryMetaDataLoader", PersonalDataLoaderKey(bob, bobCategory.id), emptyList<CategoryMetaType>())

        val bobManga = registry.personalFuture<Int, MangaType>("MangaDataLoader", bob, mangaId)
        val mangaForIdsLoader =
            requireNotNull(registry.getDataLoader<PersonalDataLoaderKey<List<Int>>, MangaNodeList>("MangaForIdsDataLoader"))
        val aliceMangaForIds = mangaForIdsLoader.load(PersonalDataLoaderKey(alice, listOf(mangaId)))
        val bobMangaForIds = mangaForIdsLoader.load(PersonalDataLoaderKey(bob, listOf(mangaId)))
        val bobMangaForCategory = registry.personalFuture<Int, MangaNodeList>("MangaForCategoryDataLoader", bob, bobCategory.id)
        val bobCategoriesForManga = registry.personalFuture<Int, CategoryNodeList>("CategoriesForMangaDataLoader", bob, mangaId)
        val bobCategoryLoader = registry.personalFuture<Int, CategoryType>("CategoryDataLoader", bob, bobCategory.id)
        val bobCategoryMeta = registry.personalFuture<Int, List<CategoryMetaType>>("CategoryMetaDataLoader", bob, bobCategory.id)

        val libraryMutation =
            execute(
                alice,
                "mutation { updateManga(input: { id: $mangaId, patch: { inLibrary: false } }) { manga { inLibrary } } }",
                registry,
            )
        assertSuccess(libraryMutation)
        assertEquals(false, libraryMutation.path("updateManga", "manga", "inLibrary"))
        val metaMutation =
            execute(
                alice,
                "mutation { setCategoryMeta(input: { meta: { categoryId: ${aliceCategory.id}, key: \"sortBy\", value: \"TITLE\" } }) " +
                    "{ meta { value } } }",
                registry,
            )
        assertSuccess(metaMutation)
        assertEquals("TITLE", metaMutation.path("setCategoryMeta", "meta", "value"))
        val membershipMutation =
            execute(
                alice,
                "mutation { updateMangaCategories(input: { id: $mangaId, patch: { clearCategories: true } }) " +
                    "{ manga { categories { totalCount } } } }",
                registry,
            )
        assertSuccess(membershipMutation)
        assertEquals(0, membershipMutation.path("updateMangaCategories", "manga", "categories", "totalCount"))
        val categoryMutation =
            execute(
                alice,
                "mutation { updateCategory(input: { id: ${aliceCategory.id}, patch: { name: \"Finished\" } }) " +
                    "{ category { name } } }",
                registry,
            )
        assertSuccess(categoryMutation)
        assertEquals("Finished", categoryMutation.path("updateCategory", "category", "name"))

        assertSame(bobManga, registry.personalFuture<Int, MangaType>("MangaDataLoader", bob, mangaId))
        assertSame(bobMangaForIds, registry.personalFuture<List<Int>, MangaNodeList>("MangaForIdsDataLoader", bob, listOf(mangaId)))
        assertNotSame(aliceMangaForIds, registry.personalFuture<List<Int>, MangaNodeList>("MangaForIdsDataLoader", alice, listOf(mangaId)))
        assertSame(bobMangaForCategory, registry.personalFuture<Int, MangaNodeList>("MangaForCategoryDataLoader", bob, bobCategory.id))
        assertSame(bobCategoriesForManga, registry.personalFuture<Int, CategoryNodeList>("CategoriesForMangaDataLoader", bob, mangaId))
        assertSame(bobCategoryLoader, registry.personalFuture<Int, CategoryType>("CategoryDataLoader", bob, bobCategory.id))
        assertSame(bobCategoryMeta, registry.personalFuture<Int, List<CategoryMetaType>>("CategoryMetaDataLoader", bob, bobCategory.id))
        assertEquals(true, bobManga.get().inLibrary)
        assertEquals(1, bobMangaForCategory.get().totalCount)
        assertEquals("Reading", bobCategoryLoader.get().name)
    }

    private fun registry(user: AuthenticatedUser): DataLoaderRegistry {
        val context = GraphQLContext.newContext().of(contextMap(user)).build()
        return TachideskDataLoaderRegistryFactory.create().generate(context)
    }

    private fun execute(
        user: AuthenticatedUser,
        operation: String,
        registry: DataLoaderRegistry,
    ): ExecutionResult =
        graphQL.execute(
            ExecutionInput
                .newExecutionInput()
                .query(operation)
                .graphQLContext(contextMap(user))
                .dataLoaderRegistry(registry)
                .build(),
        )

    private fun contextMap(user: AuthenticatedUser) = mapOf<Any, Any>(Attribute.TachideskUser to UserType.Authenticated(user))

    private fun <K : Any, V : Any> DataLoaderRegistry.personalFuture(
        name: String,
        user: AuthenticatedUser,
        value: K,
    ) = requireNotNull(getDataLoader<PersonalDataLoaderKey<K>, V>(name)).load(PersonalDataLoaderKey(user, value))

    private fun <K : Any, V : Any> DataLoaderRegistry.prime(
        name: String,
        key: PersonalDataLoaderKey<K>,
        value: V,
    ) = requireNotNull(getDataLoader<PersonalDataLoaderKey<K>, V>(name)).prime(key, value)

    private fun assertSuccess(result: ExecutionResult) = assertEquals(emptyList<Any>(), result.errors)

    @Suppress("UNCHECKED_CAST")
    private fun <T> ExecutionResult.path(vararg names: String): T {
        var value: Any? = getData<Map<String, Any?>>()
        names.forEach { name -> value = (value as Map<String, Any?>)[name] }
        return value as T
    }

    private fun createUser(
        username: String,
        roleValue: UserRole = UserRole.USER,
    ): AuthenticatedUser {
        val id =
            UserTable
                .insertAndGetId {
                    it[normalizedUsername] = username
                    it[passwordHash] = "hash"
                    it[role] = roleValue
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = 1L
                    it[updatedAt] = 1L
                }.value
        return AuthenticatedUser(id, roleValue, "$username-session")
    }

    private fun createManga(): Int =
        MangaTable
            .insertAndGetId {
                it[url] = "manga"
                it[title] = "manga"
                it[sourceReference] = 1L
                it[memo] = "{}"
            }.value

    private fun createChapter(
        name: String,
        order: Int,
    ): Int =
        ChapterTable
            .insertAndGetId {
                it[url] = name
                it[ChapterTable.name] = name
                it[sourceOrder] = order
                it[manga] = mangaId
                it[pageCount] = 10
                it[memo] = "{}"
            }.value
}
