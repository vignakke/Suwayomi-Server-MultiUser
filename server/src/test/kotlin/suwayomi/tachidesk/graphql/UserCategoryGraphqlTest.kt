package suwayomi.tachidesk.graphql

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import com.expediagroup.graphql.generator.SchemaGeneratorConfig
import com.expediagroup.graphql.generator.TopLevelObject
import com.expediagroup.graphql.generator.toSchema
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.AsyncExecutionStrategy
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.mutations.CategoryMutation
import suwayomi.tachidesk.graphql.queries.CategoryQuery
import suwayomi.tachidesk.graphql.queries.MangaQuery
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks
import suwayomi.tachidesk.graphql.server.TachideskDataLoaderRegistryFactory
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.CategoryMetaTable
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMetaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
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

class UserCategoryGraphqlTest : ApplicationTest() {
    private lateinit var database: Database
    private lateinit var graphQL: GraphQL
    private lateinit var alice: AuthenticatedUser
    private lateinit var bob: AuthenticatedUser
    private lateinit var mangaIds: List<Int>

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
            installAndPublishTestExtension(admin, "test.user-categories", 1L)
            mangaIds = listOf(createManga("first"), createManga("second"))
            mangaIds.forEach { mangaId ->
                UserMangaTable.insert {
                    it[user] = alice.id
                    it[manga] = mangaId
                }
                UserMangaTable.insert {
                    it[user] = bob.id
                    it[manga] = mangaId
                }
            }
        }
        val schema =
            toSchema(
                SchemaGeneratorConfig(
                    supportedPackages = listOf("suwayomi.tachidesk.graphql"),
                    hooks = CustomSchemaGeneratorHooks(),
                ),
                queries = listOf(TopLevelObject(CategoryQuery()), TopLevelObject(MangaQuery())),
                mutations = listOf(TopLevelObject(CategoryMutation())),
            )
        graphQL =
            GraphQL
                .newGraphQL(schema)
                .queryExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .mutationExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .build()
    }

    @Test
    fun `category GraphQL is tenant owned end to end`() {
        val aliceCategory = createCategory(alice, "Reading", true)
        val bobCategory = createCategory(bob, "Reading", true)
        assertEquals(aliceCategory, bobCategory)
        val bobForeignCategory = createCategory(bob, "Private", false)

        assertSuccess(
            execute(
                alice,
                """
                mutation {
                    setCategoryMeta(input: {
                        meta: { categoryId: $aliceCategory, key: "sortBy", value: "TITLE" }
                    }) { meta { value } }
                }
                """.trimIndent(),
            ),
        )
        assertSuccess(
            execute(
                bob,
                """
                mutation {
                    setCategoryMeta(input: {
                        meta: { categoryId: $bobCategory, key: "sortBy", value: "UNREAD" }
                    }) { meta { value } }
                }
                """.trimIndent(),
            ),
        )
        assertSuccess(
            execute(
                alice,
                """
                mutation {
                    updateMangaCategories(input: {
                        id: ${mangaIds[0]}, patch: { addToCategories: [$aliceCategory] }
                    }) { manga { id categories { nodes { id } } } }
                }
                """.trimIndent(),
            ),
        )
        assertSuccess(
            execute(
                bob,
                """
                mutation {
                    updateMangaCategories(input: {
                        id: ${mangaIds[1]}, patch: { addToCategories: [$bobCategory] }
                    }) { manga { id categories { nodes { id } } } }
                }
                """.trimIndent(),
            ),
        )

        val categoriesQuery =
            """
            query {
                categories(order: [{ by: ORDER }]) {
                    totalCount
                    nodes { id name default order meta { key value } mangas { totalCount } }
                }
            }
            """.trimIndent()
        val aliceCategories = execute(alice, categoriesQuery)
        val bobCategories = execute(bob, categoriesQuery)
        assertSuccess(aliceCategories)
        assertSuccess(bobCategories)
        assertEquals(listOf("Default", "Reading"), aliceCategories.categoryNames())
        assertEquals(listOf("Default", "Reading", "Private"), bobCategories.categoryNames())
        assertEquals("TITLE", aliceCategories.category("Reading").metaValue())
        assertEquals("UNREAD", bobCategories.category("Reading").metaValue())
        assertEquals(1, aliceCategories.category("Reading").mangaCount())
        assertEquals(1, bobCategories.category("Reading").mangaCount())

        val aliceFilter =
            execute(
                alice,
                "query { mangas(filter: { categoryId: { equalTo: $aliceCategory } }) { totalCount nodes { id } } }",
            )
        val bobFilter =
            execute(
                bob,
                "query { mangas(condition: { categoryIds: [$bobCategory] }) { totalCount nodes { id } } }",
            )
        assertSuccess(aliceFilter)
        assertSuccess(bobFilter)
        assertEquals(listOf(mangaIds[0]), aliceFilter.mangaNodeIds())
        assertEquals(listOf(mangaIds[1]), bobFilter.mangaNodeIds())

        val aliceDefault =
            execute(
                alice,
                "query { category(id: 0) { mangas { totalCount nodes { id categories { nodes { id } } } } } mangas(filter: { categoryId: { equalTo: 0 } }) { totalCount nodes { id } } }",
            )
        val bobDefault =
            execute(
                bob,
                "query { category(id: 0) { mangas { totalCount nodes { id categories { nodes { id } } } } } mangas(filter: { categoryId: { equalTo: 0 } }) { totalCount nodes { id } } }",
            )
        assertSuccess(aliceDefault)
        assertSuccess(bobDefault)
        assertEquals(listOf(mangaIds[1]), aliceDefault.path<List<Map<String, Int>>>("mangas", "nodes").map { it.getValue("id") })
        assertEquals(listOf(mangaIds[0]), bobDefault.path<List<Map<String, Int>>>("mangas", "nodes").map { it.getValue("id") })
        assertEquals(
            listOf(0),
            aliceDefault
                .path<List<Map<String, Any?>>>("category", "mangas", "nodes")
                .single()
                .let { it.getValue("categories") as Map<String, List<Map<String, Int>>> }
                .getValue("nodes")
                .map { it.getValue("id") },
        )

        val guessedRead =
            execute(
                alice,
                "query { category(id: $bobForeignCategory) { id name meta { value } mangas { totalCount } } }",
            )
        val guessedUpdate =
            execute(
                alice,
                "mutation { updateCategory(input: { id: $bobForeignCategory, patch: { name: \"stolen\" } }) { category { id } } }",
            )
        val guessedDelete = execute(alice, "mutation { deleteCategory(input: { categoryId: $bobForeignCategory }) { category { id } } }")
        val guessedBulkUpdate =
            execute(
                alice,
                "mutation { updateCategories(input: { ids: [$aliceCategory, $bobForeignCategory], patch: { default: true } }) { categories { id } } }",
            )
        val guessedReorder =
            execute(
                alice,
                "mutation { updateCategoryOrder(input: { id: $bobForeignCategory, position: 1 }) { categories { id } } }",
            )
        val guessedMembership =
            execute(
                alice,
                "mutation { updateMangaCategories(input: { id: ${mangaIds[1]}, patch: { addToCategories: [$bobForeignCategory] } }) { manga { id } } }",
            )
        assertTrue(guessedRead.errors.isNotEmpty())
        assertTrue(guessedUpdate.errors.isNotEmpty())
        assertTrue(guessedDelete.errors.isNotEmpty())
        assertTrue(guessedBulkUpdate.errors.isNotEmpty())
        assertTrue(guessedReorder.errors.isNotEmpty())
        assertTrue(guessedMembership.errors.isNotEmpty())
        assertTrue(execute(alice, "query { category(id: $aliceCategory) { default } }").path<Boolean>("category", "default"))
        assertEquals("Private", execute(bob, "query { category(id: $bobForeignCategory) { name } }").path("category", "name"))

        assertSuccess(
            execute(
                alice,
                "mutation { deleteCategory(input: { categoryId: $aliceCategory }) { category { name } mangas { id } } }",
            ),
        )
        assertEquals(listOf("Default"), execute(alice, "query { categories { nodes { name } } }").categoryNames())
        assertEquals(
            listOf("Default", "Reading", "Private"),
            execute(bob, "query { categories(order: [{ by: ORDER }]) { nodes { name } } }").categoryNames(),
        )

        transaction(database) {
            assertEquals(1, CategoryTable.selectAll().count())
            assertEquals(0, CategoryMangaTable.selectAll().count())
            assertEquals(0, CategoryMetaTable.selectAll().count())
            assertEquals(2, UserCategoryTable.selectAll().count())
            assertEquals(1, UserCategoryMangaTable.selectAll().count())
            assertEquals(1, UserCategoryMetaTable.selectAll().count())
            assertEquals(2, MangaTable.selectAll().count())
        }
    }

    @Test
    fun `virtual category participates in filtering and pagination before slicing`() {
        val first = createCategory(alice, "First", false)
        createCategory(alice, "Second", false)

        val result =
            execute(
                alice,
                "query { categories(filter: { id: { greaterThan: 0 } }, order: [{ by: ID }], first: 1) " +
                    "{ totalCount nodes { id } pageInfo { hasNextPage hasPreviousPage } } }",
            )

        assertSuccess(result)
        assertEquals(2, result.path<Int>("categories", "totalCount"))
        assertEquals(listOf(first), result.path<List<Map<String, Int>>>("categories", "nodes").map { it.getValue("id") })
        assertTrue(result.path<Boolean>("categories", "pageInfo", "hasNextPage"))
        assertFalse(result.path<Boolean>("categories", "pageInfo", "hasPreviousPage"))
    }

    @Test
    fun `category cursors preserve descending tied order across relay slices`() {
        val first = createCategory(alice, "First", false)
        val second = createCategory(alice, "Second", false)
        val third = createCategory(alice, "Third", false)
        transaction(database) {
            UserCategoryTable.update({ UserCategoryTable.user eq alice.id }) { it[order] = 1 }
        }
        val expected = listOf(third, second, first, 0)
        val order = "order: [{ by: ORDER, byType: DESC }]"

        val page =
            execute(
                alice,
                "query { categories($order, first: 2) { nodes { id } pageInfo { startCursor endCursor hasNextPage hasPreviousPage } } }",
            )
        assertSuccess(page)
        assertEquals(expected.take(2), page.categoryNodeIds())
        assertTrue(page.path<Boolean>("categories", "pageInfo", "hasNextPage"))
        assertFalse(page.path<Boolean>("categories", "pageInfo", "hasPreviousPage"))

        val endCursor = page.path<String>("categories", "pageInfo", "endCursor")
        val beforeFirst =
            execute(
                alice,
                "query { categories($order, before: \"$endCursor\", first: 1) " +
                    "{ nodes { id } pageInfo { hasNextPage hasPreviousPage } } }",
            )
        assertSuccess(beforeFirst)
        assertEquals(listOf(third), beforeFirst.categoryNodeIds())
        assertTrue(beforeFirst.path<Boolean>("categories", "pageInfo", "hasNextPage"))
        assertFalse(beforeFirst.path<Boolean>("categories", "pageInfo", "hasPreviousPage"))

        val startCursor = page.path<String>("categories", "pageInfo", "startCursor")
        val afterLast =
            execute(
                alice,
                "query { categories($order, after: \"$startCursor\", last: 1) " +
                    "{ nodes { id } pageInfo { hasNextPage hasPreviousPage } } }",
            )
        assertSuccess(afterLast)
        assertEquals(listOf(0), afterLast.categoryNodeIds())
        assertFalse(afterLast.path<Boolean>("categories", "pageInfo", "hasNextPage"))
        assertTrue(afterLast.path<Boolean>("categories", "pageInfo", "hasPreviousPage"))

        assertEquals(expected, collectCategoryPages(order))
        assertEquals(expected.reversed(), collectCategoryPagesBackwards(order))
    }

    @Test
    fun `category query rejects multiple explicit orders`() {
        val result = execute(alice, "query { categories(order: [{ by: NAME }, { by: ID }]) { nodes { id } } }")

        assertEquals("Only one category order field may be specified", result.errors.single().message)
        assertEquals(
            "BAD_REQUEST",
            result.errors
                .single()
                .extensions
                ?.get("code"),
        )
    }

    private fun createCategory(
        user: AuthenticatedUser,
        name: String,
        default: Boolean,
    ): Int {
        val result = execute(user, "mutation { createCategory(input: { name: \"$name\", default: $default }) { category { id } } }")
        assertSuccess(result)
        return result.path("createCategory", "category", "id")
    }

    private fun execute(
        user: AuthenticatedUser,
        operation: String,
    ): ExecutionResult {
        val contextMap = mapOf<Any, Any>(Attribute.TachideskUser to UserType.Authenticated(user))
        val context = GraphQLContext.newContext().of(contextMap).build()
        return graphQL.execute(
            ExecutionInput
                .newExecutionInput()
                .query(operation)
                .graphQLContext(contextMap)
                .dataLoaderRegistry(TachideskDataLoaderRegistryFactory.create().generate(context))
                .build(),
        )
    }

    private fun assertSuccess(result: ExecutionResult) = assertEquals(emptyList<Any>(), result.errors)

    @Suppress("UNCHECKED_CAST")
    private fun <T> ExecutionResult.path(vararg names: String): T {
        var value: Any? = getData<Map<String, Any?>>()
        names.forEach { name -> value = (value as Map<String, Any?>)[name] }
        return value as T
    }

    private fun ExecutionResult.categoryNames() = path<List<Map<String, Any?>>>("categories", "nodes").map { it.getValue("name") }

    private fun ExecutionResult.categoryNodeIds() = path<List<Map<String, Int>>>("categories", "nodes").map { it.getValue("id") }

    private fun collectCategoryPages(order: String): List<Int> {
        val ids = mutableListOf<Int>()
        var after: String? = null
        do {
            val arguments = listOf(order, "first: 1", after?.let { "after: \"$it\"" }).filterNotNull().joinToString()
            val result = execute(alice, "query { categories($arguments) { nodes { id } pageInfo { endCursor hasNextPage } } }")
            assertSuccess(result)
            ids += result.categoryNodeIds()
            after = result.path("categories", "pageInfo", "endCursor")
        } while (result.path<Boolean>("categories", "pageInfo", "hasNextPage"))
        return ids
    }

    private fun collectCategoryPagesBackwards(order: String): List<Int> {
        val ids = mutableListOf<Int>()
        var before: String? = null
        do {
            val arguments = listOf(order, "last: 1", before?.let { "before: \"$it\"" }).filterNotNull().joinToString()
            val result = execute(alice, "query { categories($arguments) { nodes { id } pageInfo { startCursor hasPreviousPage } } }")
            assertSuccess(result)
            ids += result.categoryNodeIds()
            before = result.path("categories", "pageInfo", "startCursor")
        } while (result.path<Boolean>("categories", "pageInfo", "hasPreviousPage"))
        return ids
    }

    private fun ExecutionResult.category(name: String) = path<List<Map<String, Any?>>>("categories", "nodes").single { it["name"] == name }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.metaValue() = ((getValue("meta") as List<Map<String, String>>).single())["value"]

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.mangaCount() = (getValue("mangas") as Map<String, Int>).getValue("totalCount")

    private fun ExecutionResult.mangaNodeIds() = path<List<Map<String, Int>>>("mangas", "nodes").map { it.getValue("id") }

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

    private fun createManga(value: String): Int =
        MangaTable
            .insertAndGetId {
                it[url] = value
                it[title] = value
                it[sourceReference] = 1L
                it[initialized] = true
                it[memo] = "{}"
            }.value
}
