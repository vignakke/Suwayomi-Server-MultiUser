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
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.AsyncExecutionStrategy
import io.javalin.websocket.WsContext
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.dataLoaders.PersonalDataLoaderKey
import suwayomi.tachidesk.graphql.queries.CategoryQuery
import suwayomi.tachidesk.graphql.queries.ChapterQuery
import suwayomi.tachidesk.graphql.queries.MangaQuery
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks
import suwayomi.tachidesk.graphql.server.TachideskDataLoaderRegistryFactory
import suwayomi.tachidesk.graphql.server.TachideskGraphQLContextFactory
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer
import suwayomi.tachidesk.graphql.server.toGraphQLContext
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.graphql.types.ChapterType
import suwayomi.tachidesk.graphql.types.MangaType
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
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

class MultiUserCacheIsolationTest : ApplicationTest() {
    @Test
    @OptIn(ExperimentalKeywordApi::class)
    fun `category manga and chapter loader caches are isolated by operation context`() {
        val database =
            Database.connect(
                "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
                databaseConfig = DatabaseConfig { preserveKeywordCasing = false },
            )
        assertTrue(databaseUp(database))
        lateinit var alice: AuthenticatedUser
        lateinit var bob: AuthenticatedUser
        var mangaId = 0
        var chapterId = 0
        transaction(database) {
            val admin = createUser("admin", UserRole.ADMIN)
            alice = createUser("alice")
            bob = createUser("bob")
            installAndPublishTestExtension(admin, "test.cache-isolation", 1L)
            mangaId = createManga()
            chapterId = createChapter(mangaId)
            UserMangaTable.insert {
                it[user] = alice.id
                it[manga] = mangaId
            }
            UserChapterStateTable.insert {
                it[user] = alice.id
                it[chapter] = chapterId
                it[isRead] = true
                it[lastPageRead] = 7
            }
        }
        val categories = UserCategories(database)
        val aliceCategory = categories.create(alice, "Alice")
        val bobCategory = categories.create(bob, "Bob")
        assertEquals(aliceCategory.id, bobCategory.id)

        val aliceRegistry = registry(alice)
        val aliceCategoryFuture =
            requireNotNull(aliceRegistry.getDataLoader<PersonalDataLoaderKey<Int>, CategoryType>("CategoryDataLoader"))
                .load(PersonalDataLoaderKey(alice, aliceCategory.id))
        val bobCategoryFuture =
            requireNotNull(aliceRegistry.getDataLoader<PersonalDataLoaderKey<Int>, CategoryType>("CategoryDataLoader"))
                .load(PersonalDataLoaderKey(bob, bobCategory.id))
        val aliceMangaFuture =
            requireNotNull(aliceRegistry.getDataLoader<PersonalDataLoaderKey<Int>, MangaType>("MangaDataLoader"))
                .load(PersonalDataLoaderKey(alice, mangaId))
        val bobMangaFuture =
            requireNotNull(aliceRegistry.getDataLoader<PersonalDataLoaderKey<Int>, MangaType>("MangaDataLoader"))
                .load(PersonalDataLoaderKey(bob, mangaId))
        val aliceChapterFuture =
            requireNotNull(aliceRegistry.getDataLoader<PersonalDataLoaderKey<Int>, ChapterType>("ChapterDataLoader"))
                .load(PersonalDataLoaderKey(alice, chapterId))
        val bobChapterFuture =
            requireNotNull(aliceRegistry.getDataLoader<PersonalDataLoaderKey<Int>, ChapterType>("ChapterDataLoader"))
                .load(PersonalDataLoaderKey(bob, chapterId))
        aliceRegistry.dispatchAll()

        assertEquals("Alice", aliceCategoryFuture.get().name)
        assertEquals("Bob", bobCategoryFuture.get().name)
        assertTrue(aliceMangaFuture.get().inLibrary)
        assertFalse(bobMangaFuture.get().inLibrary)
        assertEquals(7, aliceChapterFuture.get().lastPageRead)
        assertEquals(0, bobChapterFuture.get().lastPageRead)

        val schema =
            toSchema(
                SchemaGeneratorConfig(
                    supportedPackages = listOf("suwayomi.tachidesk.graphql"),
                    hooks = CustomSchemaGeneratorHooks(),
                ),
                queries = listOf(TopLevelObject(CategoryQuery()), TopLevelObject(MangaQuery()), TopLevelObject(ChapterQuery())),
            )
        val graphQL =
            GraphQL
                .newGraphQL(schema)
                .queryExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .build()
        val query =
            """
            query {
                category(id: ${aliceCategory.id}) { name }
                manga(id: $mangaId) { inLibrary }
                chapter(id: $chapterId) { lastPageRead }
            }
            """.trimIndent()
        val aliceResult = executeWebSocket(graphQL, alice, query, "shared-operation")
        val bobResult = executeWebSocket(graphQL, bob, query, "shared-operation")
        assertEquals("Alice", aliceResult["category"].asMap()["name"])
        assertEquals("Bob", bobResult["category"].asMap()["name"])
        assertEquals(true, aliceResult["manga"].asMap()["inLibrary"])
        assertEquals(false, bobResult["manga"].asMap()["inLibrary"])
        assertEquals(7, aliceResult["chapter"].asMap()["lastPageRead"])
        assertEquals(0, bobResult["chapter"].asMap()["lastPageRead"])
    }

    private fun registry(user: AuthenticatedUser) =
        GraphQLContext
            .newContext()
            .of(mapOf<Any, Any>(Attribute.TachideskUser to UserType.Authenticated(user)))
            .build()
            .let { TachideskDataLoaderRegistryFactory.create().generate(it) }

    private fun executeWebSocket(
        graphQL: GraphQL,
        user: AuthenticatedUser,
        query: String,
        operationId: String,
    ): Map<String, Any?> {
        val ws = mockk<WsContext>(relaxed = true)
        every { ws.sessionId() } returns "${user.id}-$operationId"
        val contextMap = TachideskGraphQLContextFactory().generateContextMap(UserType.Authenticated(user), ws)
        val context = contextMap.toGraphQLContext()
        return graphQL
            .execute(
                ExecutionInput
                    .newExecutionInput()
                    .query(query)
                    .operationName(null)
                    .graphQLContext(contextMap)
                    .dataLoaderRegistry(TachideskDataLoaderRegistryFactory.create().generate(context))
                    .build(),
            ).getData()
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.asMap() = this as Map<String, Any?>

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

    private fun createChapter(mangaId: Int): Int =
        ChapterTable
            .insertAndGetId {
                it[url] = "chapter"
                it[name] = "chapter"
                it[sourceOrder] = 1
                it[manga] = mangaId
                it[pageCount] = 10
                it[memo] = "{}"
            }.value
}
