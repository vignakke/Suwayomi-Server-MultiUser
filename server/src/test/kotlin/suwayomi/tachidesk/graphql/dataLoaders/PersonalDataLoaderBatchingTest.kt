package suwayomi.tachidesk.graphql.dataLoaders

import graphql.GraphQLContext
import org.dataloader.BatchLoader
import org.dataloader.DataLoader
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import suwayomi.tachidesk.graphql.types.CategoryMetaType
import suwayomi.tachidesk.graphql.types.CategoryNodeList
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.graphql.types.ChapterType
import suwayomi.tachidesk.graphql.types.MangaNodeList
import suwayomi.tachidesk.graphql.types.MangaType
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.installAndPublishTestExtension
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class PersonalDataLoaderBatchingTest : ApplicationTest() {
    @Test
    @Timeout(30)
    @OptIn(ExperimentalKeywordApi::class)
    fun `personal loaders use a fixed number of queries per user and isolate mixed batches`() {
        val queryCounter = QueryCounter()
        val database =
            Database.connect(
                "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
                databaseConfig =
                    DatabaseConfig {
                        preserveKeywordCasing = false
                        sqlLogger = queryCounter
                    },
            )
        assertTrue(databaseUp(database))

        lateinit var alice: AuthenticatedUser
        lateinit var bob: AuthenticatedUser
        lateinit var mangaIds: List<Int>
        lateinit var chapterIds: List<Int>
        transaction(database) {
            val admin = createUser("admin", UserRole.ADMIN)
            alice = createUser("alice")
            bob = createUser("bob")
            installAndPublishTestExtension(admin, "test.personal-loaders", 1L, 2L, 3L, 4L)
            mangaIds = (1..4).map { createManga(it) }
            chapterIds = mangaIds.take(3).mapIndexed { index, mangaId -> createChapter(mangaId, index) }

            mangaIds.take(3).forEach { mangaId ->
                addToLibrary(alice, mangaId)
                addToLibrary(bob, mangaId)
            }
            addToLibrary(alice, mangaIds.last())
            chapterIds.forEachIndexed { index, chapterId ->
                UserChapterStateTable.insert {
                    it[user] = alice.id
                    it[chapter] = chapterId
                    it[isRead] = true
                    it[lastReadAt] = (index + 1) * 100L
                }
            }
        }

        val categories = UserCategories(database)
        val aliceCategories = (1..3).map { categories.create(alice, "Alice $it") }
        val bobCategories = (1..3).map { categories.create(bob, "Bob $it") }
        categories.setMetas(alice, aliceCategories.associate { it.id to mapOf("owner" to "alice") })
        categories.setMetas(bob, bobCategories.associate { it.id to mapOf("owner" to "bob") })
        transaction(database) {
            aliceCategories.forEachIndexed { index, category -> addToCategory(alice, category.id, mangaIds[index]) }
            bobCategories.forEachIndexed { index, category -> addToCategory(bob, category.id, mangaIds[2 - index]) }
        }

        val aliceCategoryKeys = aliceCategories.map { PersonalDataLoaderKey(alice, it.id) }
        val bobCategoryKeys = bobCategories.map { PersonalDataLoaderKey(bob, it.id) }
        val aliceMangaKeys = mangaIds.take(3).map { PersonalDataLoaderKey(alice, it) }
        val bobMangaKeys = mangaIds.take(3).map { PersonalDataLoaderKey(bob, it) }

        assertScalesByUsers(queryCounter, { CategoryDataLoader().getDataLoader(context) }, aliceCategoryKeys, bobCategoryKeys)
        assertScalesByUsers(queryCounter, { CategoryMetaDataLoader().getDataLoader(context) }, aliceCategoryKeys, bobCategoryKeys)
        assertScalesByUsers(queryCounter, { CategoriesForMangaDataLoader().getDataLoader(context) }, aliceMangaKeys, bobMangaKeys)
        assertScalesByUsers(queryCounter, { MangaDataLoader().getDataLoader(context) }, aliceMangaKeys, bobMangaKeys)
        assertScalesByUsers(queryCounter, { MangaForCategoryDataLoader().getDataLoader(context) }, aliceCategoryKeys, bobCategoryKeys)
        assertScalesByUsers(
            queryCounter,
            { MangaForSourceDataLoader().getDataLoader(context) },
            mangaIds.take(3).map { PersonalDataLoaderKey(alice, it.toLong()) },
            mangaIds.take(3).map { PersonalDataLoaderKey(bob, it.toLong()) },
        )
        assertScalesByUsers(
            queryCounter,
            { MangaForIdsDataLoader().getDataLoader(context) },
            mangaIds.take(3).map { PersonalDataLoaderKey(alice, listOf(it)) },
            mangaIds.take(3).map { PersonalDataLoaderKey(bob, listOf(it)) },
        )
        val chapterAggregateLoaders =
            listOf(
                LastReadChapterForMangaDataLoader(),
                LatestReadChapterForMangaDataLoader(),
                LatestFetchedChapterForMangaDataLoader(),
                LatestUploadedChapterForMangaDataLoader(),
                FirstUnreadChapterForMangaDataLoader(),
                HighestNumberedChapterForMangaDataLoader(),
            )
        chapterAggregateLoaders.forEach { loader ->
            assertScalesByUsers(queryCounter, { loader.getDataLoader(context) }, aliceMangaKeys, bobMangaKeys)
        }

        assertEquals("Alice 1", load(CategoryDataLoader().getDataLoader(context), aliceCategoryKeys.first()).name)
        assertEquals("Bob 1", load(CategoryDataLoader().getDataLoader(context), bobCategoryKeys.first()).name)
        assertEquals("alice", load(CategoryMetaDataLoader().getDataLoader(context), aliceCategoryKeys.first()).single().value)
        assertEquals("bob", load(CategoryMetaDataLoader().getDataLoader(context), bobCategoryKeys.first()).single().value)
        val aliceMangaCategories = load(CategoriesForMangaDataLoader().getDataLoader(context), aliceMangaKeys[0])
        val bobMangaCategories = load(CategoriesForMangaDataLoader().getDataLoader(context), bobMangaKeys[0])
        assertEquals(aliceCategories[0].id, aliceMangaCategories.nodes.single().id)
        assertEquals(bobCategories[2].id, bobMangaCategories.nodes.single().id)
        val aliceCategoryManga = load(MangaForCategoryDataLoader().getDataLoader(context), aliceCategoryKeys[0])
        val bobCategoryManga = load(MangaForCategoryDataLoader().getDataLoader(context), bobCategoryKeys[0])
        assertEquals(mangaIds[0], aliceCategoryManga.nodes.single().id)
        assertEquals(mangaIds[2], bobCategoryManga.nodes.single().id)
        assertTrue(load(MangaDataLoader().getDataLoader(context), PersonalDataLoaderKey(alice, mangaIds.last())).inLibrary)
        assertEquals(false, load(MangaDataLoader().getDataLoader(context), PersonalDataLoaderKey(bob, mangaIds.last())).inLibrary)
        assertEquals(chapterIds[0], load(LastReadChapterForMangaDataLoader().getDataLoader(context), aliceMangaKeys[0]).id)
        assertNull(load(LastReadChapterForMangaDataLoader().getDataLoader(context), bobMangaKeys[0]))
    }

    private fun <K : Any, V> assertScalesByUsers(
        counter: QueryCounter,
        factory: () -> DataLoader<K, V>,
        firstUserKeys: List<K>,
        secondUserKeys: List<K>,
    ) {
        val oneKey = countQueries(counter, factory(), firstUserKeys.take(1))
        assertEquals(oneKey, countQueries(counter, factory(), firstUserKeys), "query count must not scale with keys")
        assertEquals(
            oneKey * 2,
            countQueries(counter, factory(), firstUserKeys + secondUserKeys),
            "query count must scale only with users",
        )
    }

    private fun <K : Any, V> countQueries(
        counter: QueryCounter,
        loader: DataLoader<K, V>,
        keys: List<K>,
    ): Int {
        counter.reset()
        executeBatch(loader, keys)
        return counter.count.get()
    }

    private fun <K : Any, V> load(
        loader: DataLoader<K, V>,
        key: K,
    ): V = executeBatch(loader, listOf(key)).single()

    @Suppress("UNCHECKED_CAST")
    private fun <K : Any, V> executeBatch(
        loader: DataLoader<K, V>,
        keys: List<K>,
    ): List<V> = (loader.batchLoadFunction as BatchLoader<K, V>).load(keys).toCompletableFuture().get()

    private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.createUser(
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

    private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.createManga(index: Int): Int =
        MangaTable
            .insertAndGetId {
                it[url] = "manga-$index"
                it[title] = "manga-$index"
                it[sourceReference] = index.toLong()
                it[memo] = "{}"
            }.value

    private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.createChapter(
        mangaId: Int,
        index: Int,
    ): Int =
        ChapterTable
            .insertAndGetId {
                it[url] = "chapter-$index"
                it[name] = "chapter-$index"
                it[sourceOrder] = index
                it[manga] = mangaId
                it[pageCount] = 10
                it[memo] = "{}"
            }.value

    private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.addToLibrary(
        user: AuthenticatedUser,
        mangaId: Int,
    ) {
        UserMangaTable.insert {
            it[UserMangaTable.user] = user.id
            it[manga] = mangaId
        }
    }

    private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.addToCategory(
        user: AuthenticatedUser,
        categoryId: Int,
        mangaId: Int,
    ) {
        UserCategoryMangaTable.insert {
            it[UserCategoryMangaTable.user] = user.id
            it[category] = categoryId
            it[manga] = mangaId
        }
    }

    private class QueryCounter : SqlLogger {
        val count = AtomicInteger()

        override fun log(
            context: StatementContext,
            transaction: Transaction,
        ) {
            count.incrementAndGet()
        }

        fun reset() {
            count.set(0)
        }
    }

    private companion object {
        val context: GraphQLContext = GraphQLContext.newContext().build()
    }
}
