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
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.execution.AsyncExecutionStrategy
import io.mockk.mockk
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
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
import suwayomi.tachidesk.graphql.mutations.ChapterMutation
import suwayomi.tachidesk.graphql.mutations.DownloadMutation
import suwayomi.tachidesk.graphql.mutations.KoreaderSyncMutation
import suwayomi.tachidesk.graphql.mutations.MangaMutation
import suwayomi.tachidesk.graphql.mutations.SourceMutation
import suwayomi.tachidesk.graphql.mutations.UpdateMutation
import suwayomi.tachidesk.graphql.queries.ChapterQuery
import suwayomi.tachidesk.graphql.queries.MangaQuery
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks
import suwayomi.tachidesk.graphql.server.TachideskDataLoaderRegistryFactory
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer
import suwayomi.tachidesk.manga.impl.Chapter
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.database.LegacyUserStateMigrationResult
import suwayomi.tachidesk.server.database.LegacyUserStateMigrator
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.installAndPublishTestExtension
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UserReadingGraphqlTest : ApplicationTest() {
    private lateinit var database: Database
    private lateinit var graphQL: GraphQL
    private lateinit var alice: AuthenticatedUser
    private lateinit var bob: AuthenticatedUser
    private lateinit var admin: AuthenticatedUser
    private lateinit var mangaIds: List<Int>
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
            admin = createUser("admin", UserRole.ADMIN)
            alice = createUser("alice")
            bob = createUser("bob")
            installAndPublishTestExtension(admin, "test.user-reading", 1L)
            mangaIds = listOf(createManga("first"), createManga("second"))
            chapterIds =
                listOf(
                    createChapter(mangaIds[0], "first-1", 0, 10),
                    createChapter(mangaIds[0], "first-2", 1, 10),
                    createChapter(mangaIds[1], "second-1", 0, 4),
                )
        }
        val schema =
            toSchema(
                SchemaGeneratorConfig(
                    supportedPackages = listOf("suwayomi.tachidesk.graphql"),
                    hooks = CustomSchemaGeneratorHooks(),
                ),
                queries = listOf(TopLevelObject(MangaQuery()), TopLevelObject(ChapterQuery())),
                mutations =
                    listOf(
                        TopLevelObject(MangaMutation()),
                        TopLevelObject(ChapterMutation()),
                        TopLevelObject(KoreaderSyncMutation()),
                        TopLevelObject(SourceMutation()),
                        TopLevelObject(DownloadMutation()),
                        TopLevelObject(UpdateMutation()),
                    ),
            )
        graphQL =
            GraphQL
                .newGraphQL(schema)
                .queryExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .mutationExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .build()
    }

    @Test
    fun `single and bulk mutations isolate library progress bookmark and history`() {
        assertSuccess(
            execute(
                alice,
                "mutation { updateManga(input: { id: ${mangaIds[0]}, patch: { inLibrary: true } }) { manga { id inLibrary inLibraryAt } } }",
            ),
        )
        assertSuccess(
            execute(
                bob,
                "mutation { updateManga(input: { id: ${mangaIds[1]}, patch: { inLibrary: true } }) { manga { id inLibrary inLibraryAt } } }",
            ),
        )
        assertSuccess(
            execute(
                alice,
                "mutation { updateChapters(input: { ids: [${chapterIds[0]}, ${chapterIds[1]}], patch: { isRead: true, lastPageRead: 8 } }) { chapters { id isRead lastPageRead lastReadAt } } }",
            ),
        )
        assertSuccess(
            execute(
                bob,
                "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { isBookmarked: true, lastPageRead: 2 } }) { chapter { id isRead isBookmarked lastPageRead lastReadAt } } }",
            ),
        )

        val aliceState =
            execute(
                alice,
                "query { manga(id: ${mangaIds[0]}) { inLibrary unreadCount bookmarkCount lastReadChapter { id lastPageRead } } chapter(id: ${chapterIds[0]}) { isRead isBookmarked lastPageRead lastReadAt } }",
            )
        val bobState =
            execute(
                bob,
                "query { manga(id: ${mangaIds[0]}) { inLibrary unreadCount bookmarkCount lastReadChapter { id lastPageRead } } chapter(id: ${chapterIds[0]}) { isRead isBookmarked lastPageRead lastReadAt } }",
            )
        assertSuccess(aliceState)
        assertSuccess(bobState)
        assertTrue(aliceState.path<Boolean>("manga", "inLibrary"))
        assertEquals(0, aliceState.path<Int>("manga", "unreadCount"))
        assertEquals(0, aliceState.path<Int>("manga", "bookmarkCount"))
        assertTrue(aliceState.path<Boolean>("chapter", "isRead"))
        assertFalse(aliceState.path<Boolean>("chapter", "isBookmarked"))
        assertEquals(8, aliceState.path<Int>("chapter", "lastPageRead"))
        assertFalse(bobState.path<Boolean>("manga", "inLibrary"))
        assertEquals(2, bobState.path<Int>("manga", "unreadCount"))
        assertEquals(1, bobState.path<Int>("manga", "bookmarkCount"))
        assertFalse(bobState.path<Boolean>("chapter", "isRead"))
        assertTrue(bobState.path<Boolean>("chapter", "isBookmarked"))
        assertEquals(2, bobState.path<Int>("chapter", "lastPageRead"))

        assertSuccess(
            execute(alice, "mutation { updateManga(input: { id: ${mangaIds[0]}, patch: { inLibrary: false } }) { manga { inLibrary } } }"),
        )
        assertFalse(execute(alice, "query { manga(id: ${mangaIds[0]}) { inLibrary } }").path<Boolean>("manga", "inLibrary"))
        assertTrue(execute(bob, "query { manga(id: ${mangaIds[1]}) { inLibrary } }").path<Boolean>("manga", "inLibrary"))

        transaction(database) {
            assertEquals(1, UserMangaTable.selectAll().count())
            assertEquals(3, UserChapterStateTable.selectAll().count())
            MangaTable.selectAll().forEach {
                assertFalse(it[MangaTable.inLibrary])
                assertEquals(0L, it[MangaTable.inLibraryAt])
            }
            ChapterTable.selectAll().forEach {
                assertFalse(it[ChapterTable.isRead])
                assertFalse(it[ChapterTable.isBookmarked])
                assertEquals(0, it[ChapterTable.lastPageRead])
                assertEquals(0L, it[ChapterTable.lastReadAt])
            }
        }
    }

    @Test
    fun `personal filters ordering totals and cursors cannot reveal another user`() {
        seedPersonalState()

        val aliceLibrary =
            execute(
                alice,
                "query { mangas(condition: { inLibrary: true }, order: [{ by: IN_LIBRARY_AT, byType: ASC }]) { totalCount nodes { id inLibrary inLibraryAt } edges { cursor } } }",
            )
        val bobLibrary =
            execute(
                bob,
                "query { mangas(filter: { inLibrary: { equalTo: true } }, order: [{ by: IN_LIBRARY_AT, byType: ASC }]) { totalCount nodes { id inLibrary inLibraryAt } } }",
            )
        assertSuccess(aliceLibrary)
        assertSuccess(bobLibrary)
        assertEquals(listOf(mangaIds[0]), aliceLibrary.path<List<Map<String, Int>>>("mangas", "nodes").map { it.getValue("id") })
        assertEquals(listOf(mangaIds[1]), bobLibrary.path<List<Map<String, Int>>>("mangas", "nodes").map { it.getValue("id") })
        assertEquals("100", aliceLibrary.path<List<Map<String, Any>>>("mangas", "nodes").single().getValue("inLibraryAt"))
        assertEquals("200", bobLibrary.path<List<Map<String, Any>>>("mangas", "nodes").single().getValue("inLibraryAt"))

        val aliceRead =
            execute(
                alice,
                "query { chapters(filter: { isRead: { equalTo: true } }, order: [{ by: LAST_READ_AT, byType: DESC }], first: 1) { totalCount nodes { id lastReadAt } edges { cursor } pageInfo { endCursor hasNextPage } } }",
            )
        val bobRead =
            execute(
                bob,
                "query { chapters(filter: { isRead: { equalTo: true } }, order: [{ by: LAST_READ_AT, byType: DESC }], first: 1) { totalCount nodes { id lastReadAt } } }",
            )
        assertSuccess(aliceRead)
        assertSuccess(bobRead)
        assertEquals(2, aliceRead.path<Int>("chapters", "totalCount"))
        assertEquals(1, bobRead.path<Int>("chapters", "totalCount"))
        assertEquals(chapterIds[1], aliceRead.path<List<Map<String, Any>>>("chapters", "nodes").single().getValue("id"))
        assertEquals(chapterIds[2], bobRead.path<List<Map<String, Any>>>("chapters", "nodes").single().getValue("id"))
        val bobReadOrBookmarked =
            execute(
                bob,
                "query { chapters(filter: { isRead: { equalTo: true }, or: [{ isBookmarked: { equalTo: true } }] }) { totalCount nodes { id } } }",
            )
        assertSuccess(bobReadOrBookmarked)
        assertEquals(2, bobReadOrBookmarked.path<Int>("chapters", "totalCount"))

        val cursor = aliceRead.path<String>("chapters", "pageInfo", "endCursor")
        val aliceNext =
            execute(
                alice,
                "query { chapters(filter: { isRead: { equalTo: true } }, order: [{ by: LAST_READ_AT, byType: DESC }], after: \"$cursor\", first: 1) { totalCount nodes { id } } }",
            )
        val bobWithAliceCursor =
            execute(
                bob,
                "query { chapters(filter: { isRead: { equalTo: true } }, order: [{ by: LAST_READ_AT, byType: DESC }], after: \"$cursor\", first: 1) { totalCount nodes { id } } }",
            )
        assertSuccess(aliceNext)
        assertSuccess(bobWithAliceCursor)
        assertEquals(chapterIds[0], aliceNext.path<List<Map<String, Int>>>("chapters", "nodes").single().getValue("id"))
        assertEquals(1, bobWithAliceCursor.path<Int>("chapters", "totalCount"))
        assertEquals(emptyList<Any>(), bobWithAliceCursor.path<List<Any>>("chapters", "nodes"))
    }

    @Test
    fun `absent state defaults and migrated administrator state is projected`() {
        val absent =
            execute(
                bob,
                "query { manga(id: ${mangaIds[0]}) { inLibrary inLibraryAt unreadCount } chapter(id: ${chapterIds[1]}) { isRead isBookmarked lastPageRead lastReadAt } }",
            )
        assertSuccess(absent)
        assertFalse(absent.path<Boolean>("manga", "inLibrary"))
        assertEquals("0", absent.path<String>("manga", "inLibraryAt"))
        assertEquals(2, absent.path<Int>("manga", "unreadCount"))
        assertFalse(absent.path<Boolean>("chapter", "isRead"))
        assertEquals(0, absent.path<Int>("chapter", "lastPageRead"))
        assertEquals("0", absent.path<String>("chapter", "lastReadAt"))

        transaction(database) {
            MangaTable.update({ MangaTable.id eq mangaIds[0] }) {
                it[inLibrary] = true
                it[inLibraryAt] = 123L
            }
            ChapterTable.update({ ChapterTable.id eq chapterIds[0] }) {
                it[chapter_number] = 1f
                it[isRead] = true
                it[lastPageRead] = 7
                it[lastReadAt] = 456L
            }
        }
        assertEquals(
            LegacyUserStateMigrationResult.COMPLETED,
            LegacyUserStateMigrator(database, Clock.fixed(Instant.ofEpochSecond(999), ZoneOffset.UTC)).migrate(),
        )
        val migrated =
            execute(
                admin,
                "query { manga(id: ${mangaIds[0]}) { inLibrary inLibraryAt unreadCount } chapter(id: ${chapterIds[0]}) { isRead lastPageRead lastReadAt } }",
            )
        assertSuccess(migrated)
        assertTrue(migrated.path<Boolean>("manga", "inLibrary"))
        assertEquals("123", migrated.path<String>("manga", "inLibraryAt"))
        assertEquals(1, migrated.path<Int>("manga", "unreadCount"))
        assertTrue(migrated.path<Boolean>("chapter", "isRead"))
        assertEquals(7, migrated.path<Int>("chapter", "lastPageRead"))
        assertEquals("456", migrated.path<String>("chapter", "lastReadAt"))
    }

    @Test
    fun `normal users cannot invoke legacy Koreader profile writes`() {
        val result = execute(alice, "mutation { pullKoSyncProgress(input: { chapterId: ${chapterIds[0]} }) { chapter { id } } }")

        assertEquals(1, result.errors.size)
        assertEquals("Forbidden", result.errors.single().message)
        assertEquals(
            "FORBIDDEN",
            result.errors
                .single()
                .extensions
                ?.get("code"),
        )
        transaction(database) {
            assertEquals(0, ChapterTable.selectAll().single { it[ChapterTable.id].value == chapterIds[0] }[ChapterTable.lastPageRead])
        }
    }

    @Test
    fun `normal users are denied shared manga and chapter catalog mutations while admin remains functional`() {
        val denied =
            listOf(
                "mutation { setMangaMeta(input: { meta: { mangaId: ${mangaIds[0]}, key: \"k\", value: \"v\" } }) { meta { key } } }",
                "mutation { setChapterMeta(input: { meta: { chapterId: ${chapterIds[0]}, key: \"k\", value: \"v\" } }) { meta { key } } }",
                "mutation { deleteDownloadedChapter(input: { id: ${chapterIds[0]} }) { chapters { id } } }",
                "mutation { updateLibraryManga(input: {}) { clientMutationId } }",
            )
        denied.forEach { operation ->
            val result = execute(alice, operation)
            assertEquals(
                "FORBIDDEN",
                result.errors
                    .single()
                    .extensions
                    ?.get("code"),
                result.errors.toString(),
            )
        }

        val adminResult =
            execute(
                admin,
                "mutation { setMangaMeta(input: { meta: { mangaId: ${mangaIds[0]}, key: \"admin\", value: \"ok\" } }) { meta { key value } } }",
            )
        assertSuccess(adminResult)
        assertEquals("ok", adminResult.path<String>("setMangaMeta", "meta", "value"))
    }

    @Test
    fun `relay before first and after last preserve natural order for tied and descending values`() {
        transaction(database) {
            MangaTable.update({ MangaTable.id inList mangaIds }) { it[title] = "same" }
            ChapterTable.update({ ChapterTable.id inList chapterIds }) { it[date_upload] = 100L }
        }
        val mangaPage =
            execute(
                alice,
                "query { mangas(order: [{ by: TITLE, byType: DESC }], first: 2) { nodes { id } pageInfo { startCursor endCursor } } }",
            )
        assertSuccess(mangaPage)
        val mangaEnd = mangaPage.path<String>("mangas", "pageInfo", "endCursor")
        val beforeFirst =
            execute(
                alice,
                "query { mangas(order: [{ by: TITLE, byType: DESC }], before: \"$mangaEnd\", first: 1) { nodes { id } } }",
            )
        assertSuccess(beforeFirst)
        assertEquals(mangaIds.max(), beforeFirst.path<List<Map<String, Int>>>("mangas", "nodes").single().getValue("id"))

        val mangaStart = mangaPage.path<String>("mangas", "pageInfo", "startCursor")
        val afterLast =
            execute(
                alice,
                "query { mangas(order: [{ by: TITLE, byType: DESC }], after: \"$mangaStart\", last: 1) { nodes { id } } }",
            )
        assertSuccess(afterLast)
        assertEquals(mangaIds.min(), afterLast.path<List<Map<String, Int>>>("mangas", "nodes").single().getValue("id"))

        val chapterPage =
            execute(
                alice,
                "query { chapters(order: [{ by: UPLOAD_DATE, byType: DESC }], first: 2) { pageInfo { startCursor endCursor } } }",
            )
        val chapterEnd = chapterPage.path<String>("chapters", "pageInfo", "endCursor")
        val chapterBefore =
            execute(
                alice,
                "query { chapters(order: [{ by: UPLOAD_DATE, byType: DESC }], before: \"$chapterEnd\", first: 1) { nodes { id } } }",
            )
        assertSuccess(chapterBefore)
        assertEquals(chapterIds.max(), chapterBefore.path<List<Map<String, Int>>>("chapters", "nodes").single().getValue("id"))
    }

    @Test
    fun `concurrent GraphQL updates to one chapter retain separate user rows`() {
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val operations =
                listOf(
                    executor.submit<ExecutionResult> {
                        ready.countDown()
                        start.await()
                        execute(
                            alice,
                            "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { isRead: true, lastPageRead: 7 } }) { chapter { id } } }",
                        )
                    },
                    executor.submit<ExecutionResult> {
                        ready.countDown()
                        start.await()
                        execute(
                            bob,
                            "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { isBookmarked: true, lastPageRead: 2 } }) { chapter { id } } }",
                        )
                    },
                )
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            operations.forEach { assertSuccess(it.get(15, TimeUnit.SECONDS)) }
        } finally {
            executor.shutdownNow()
        }

        val aliceChapter = execute(alice, "query { chapter(id: ${chapterIds[0]}) { isRead isBookmarked lastPageRead } }")
        val bobChapter = execute(bob, "query { chapter(id: ${chapterIds[0]}) { isRead isBookmarked lastPageRead } }")
        assertTrue(aliceChapter.path<Boolean>("chapter", "isRead"))
        assertFalse(aliceChapter.path<Boolean>("chapter", "isBookmarked"))
        assertEquals(7, aliceChapter.path<Int>("chapter", "lastPageRead"))
        assertFalse(bobChapter.path<Boolean>("chapter", "isRead"))
        assertTrue(bobChapter.path<Boolean>("chapter", "isBookmarked"))
        assertEquals(2, bobChapter.path<Int>("chapter", "lastPageRead"))
    }

    @Test
    fun `chapter refresh replacement preserves every users state without legacy profile writes`() {
        assertSuccess(
            execute(
                alice,
                "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { isRead: true, lastPageRead: 7 } }) { chapter { id } } }",
            ),
        )
        assertSuccess(
            execute(
                bob,
                "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { isBookmarked: true, lastPageRead: 2 } }) { chapter { id } } }",
            ),
        )
        transaction(database) {
            ChapterTable.update({ ChapterTable.id eq chapterIds[0] }) {
                it[chapter_number] = 1f
                it[isRead] = true
                it[isBookmarked] = true
                it[lastPageRead] = 9
                it[lastReadAt] = 777L
            }
        }
        val manga = transaction(database) { MangaTable.selectAll().where { MangaTable.id eq mangaIds[0] }.single() }
        val replacement =
            SChapter.create().apply {
                url = "first-1-replaced"
                name = "first-1"
                chapter_number = 1f
            }

        Chapter.updateChapterListDatabase(manga, listOf(replacement), mockk<Source>(relaxed = true))

        val replacementId =
            transaction(database) {
                ChapterTable.selectAll().single { it[ChapterTable.url] == "first-1-replaced" }[ChapterTable.id].value
            }
        val aliceState = execute(alice, "query { chapter(id: $replacementId) { isRead isBookmarked lastPageRead } }")
        val bobState = execute(bob, "query { chapter(id: $replacementId) { isRead isBookmarked lastPageRead } }")
        assertTrue(aliceState.path<Boolean>("chapter", "isRead"))
        assertFalse(aliceState.path<Boolean>("chapter", "isBookmarked"))
        assertEquals(7, aliceState.path<Int>("chapter", "lastPageRead"))
        assertFalse(bobState.path<Boolean>("chapter", "isRead"))
        assertTrue(bobState.path<Boolean>("chapter", "isBookmarked"))
        assertEquals(2, bobState.path<Int>("chapter", "lastPageRead"))
        transaction(database) {
            val chapter = ChapterTable.selectAll().where { ChapterTable.id eq replacementId }.single()
            assertTrue(chapter[ChapterTable.isRead])
            assertTrue(chapter[ChapterTable.isBookmarked])
            assertEquals(9, chapter[ChapterTable.lastPageRead])
            assertEquals(777L, chapter[ChapterTable.lastReadAt])
        }
    }

    @Test
    fun `routine refresh retains a missing catalog chapter while user state still references it`() {
        assertSuccess(
            execute(
                alice,
                "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { isRead: true, lastPageRead: 6 } }) { chapter { id } } }",
            ),
        )
        val manga = transaction(database) { MangaTable.selectAll().where { MangaTable.id eq mangaIds[0] }.single() }
        val remaining =
            SChapter.create().apply {
                url = "first-2"
                name = "first-2"
            }

        Chapter.updateChapterListDatabase(manga, listOf(remaining), mockk<Source>(relaxed = true))

        transaction(database) {
            assertTrue(ChapterTable.selectAll().where { ChapterTable.id eq chapterIds[0] }.any())
        }
        val state = execute(alice, "query { chapter(id: ${chapterIds[0]}) { isRead lastPageRead } }")
        assertSuccess(state)
        assertTrue(state.path<Boolean>("chapter", "isRead"))
        assertEquals(6, state.path<Int>("chapter", "lastPageRead"))
    }

    @Test
    fun `progress racing a stable chapter refresh is applied to the surviving chapter`() {
        transaction(database) {
            ChapterTable.update({ ChapterTable.id eq chapterIds[0] }) { it[chapter_number] = 1f }
        }
        val manga = transaction(database) { MangaTable.selectAll().where { MangaTable.id eq mangaIds[0] }.single() }
        val replacement =
            SChapter.create().apply {
                url = "racing-replacement"
                name = "first-1"
                chapter_number = 1f
            }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val refresh =
                executor.submit {
                    Chapter.updateChapterListDatabase(manga, listOf(replacement), mockk<Source>(relaxed = true))
                }
            Thread.sleep(10)
            assertSuccess(
                execute(
                    alice,
                    "mutation { updateChapter(input: { id: ${chapterIds[0]}, patch: { lastPageRead: 9 } }) { chapter { id } } }",
                ),
            )
            refresh.get(15, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        val survivingId =
            transaction(
                database,
            ) { ChapterTable.selectAll().single { it[ChapterTable.url] == "racing-replacement" }[ChapterTable.id].value }
        val state = execute(alice, "query { chapter(id: $survivingId) { lastPageRead } }")
        assertSuccess(state)
        assertEquals(9, state.path<Int>("chapter", "lastPageRead"))
    }

    @Test
    fun `cursor pagination uses one effective default modern deprecated and backward ordering`() {
        transaction(database) {
            MangaTable.update({ MangaTable.id eq mangaIds[0] }) { it[title] = "z-title" }
            MangaTable.update({ MangaTable.id eq mangaIds[1] }) { it[title] = "a-title" }
            ChapterTable.update({ ChapterTable.id eq chapterIds[0] }) { it[date_upload] = 100L }
            ChapterTable.update({ ChapterTable.id eq chapterIds[1] }) { it[date_upload] = 100L }
            ChapterTable.update({ ChapterTable.id eq chapterIds[2] }) { it[date_upload] = 200L }
        }

        assertEquals(mangaIds.sorted(), collectMangaPages("", "first: 1"))
        val titleOrder = listOf(mangaIds[1], mangaIds[0])
        assertEquals(
            titleOrder,
            collectMangaPages("order: [{ by: TITLE, byType: ASC }]", "first: 1"),
        )
        assertEquals(
            titleOrder,
            collectMangaPages("orderBy: TITLE, orderByType: ASC", "first: 1"),
        )
        assertEquals(
            mangaIds.sorted(),
            collectMangaPages("order: [{ by: LAST_FETCHED_AT, byType: ASC }]", "first: 1"),
        )
        val backward =
            execute(
                alice,
                "query { mangas(order: [{ by: TITLE, byType: ASC }], last: 1) { nodes { id } pageInfo { startCursor hasPreviousPage } } }",
            )
        assertSuccess(backward)
        assertEquals(mangaIds[0], backward.path<List<Map<String, Int>>>("mangas", "nodes").single().getValue("id"))
        val defaultBackward = execute(alice, "query { mangas(last: 1) { nodes { id } } }")
        assertSuccess(defaultBackward)
        assertEquals(mangaIds.max(), defaultBackward.path<List<Map<String, Int>>>("mangas", "nodes").single().getValue("id"))
        val deprecatedBackward = execute(alice, "query { mangas(orderBy: TITLE, orderByType: ASC, last: 1) { nodes { id } } }")
        assertSuccess(deprecatedBackward)
        assertEquals(mangaIds[0], deprecatedBackward.path<List<Map<String, Int>>>("mangas", "nodes").single().getValue("id"))

        val uploadOrder = listOf(chapterIds[0], chapterIds[1], chapterIds[2])
        assertEquals(
            uploadOrder,
            collectChapterPages("order: [{ by: UPLOAD_DATE, byType: ASC }]", "first: 1"),
        )
        assertEquals(
            uploadOrder,
            collectChapterPages("orderBy: UPLOAD_DATE, orderByType: ASC", "first: 1"),
        )
        assertEquals(
            uploadOrder.reversed(),
            collectChapterPagesBackwards("order: [{ by: UPLOAD_DATE, byType: ASC }]"),
        )
    }

    private fun collectMangaPages(
        order: String,
        page: String,
    ): List<Int> {
        val ids = mutableListOf<Int>()
        var after: String? = null
        var pageCount = 0
        do {
            assertTrue(++pageCount <= 10, "manga pagination did not terminate")
            val arguments = listOf(order, page, after?.let { "after: \"$it\"" }).filterNotNull().filter(String::isNotBlank).joinToString()
            val result = execute(alice, "query { mangas($arguments) { nodes { id } pageInfo { endCursor hasNextPage } } }")
            assertSuccess(result)
            ids += result.path<List<Map<String, Int>>>("mangas", "nodes").map { it.getValue("id") }
            after = result.path<String?>("mangas", "pageInfo", "endCursor")
        } while (result.path<Boolean>("mangas", "pageInfo", "hasNextPage"))
        return ids
    }

    private fun collectChapterPages(
        order: String,
        page: String,
    ): List<Int> {
        val ids = mutableListOf<Int>()
        var after: String? = null
        var pageCount = 0
        do {
            assertTrue(++pageCount <= 10, "chapter pagination did not terminate")
            val arguments = listOf(order, page, after?.let { "after: \"$it\"" }).filterNotNull().filter(String::isNotBlank).joinToString()
            val result = execute(alice, "query { chapters($arguments) { nodes { id } pageInfo { endCursor hasNextPage } } }")
            assertSuccess(result)
            ids += result.path<List<Map<String, Int>>>("chapters", "nodes").map { it.getValue("id") }
            after = result.path<String?>("chapters", "pageInfo", "endCursor")
        } while (result.path<Boolean>("chapters", "pageInfo", "hasNextPage"))
        return ids
    }

    private fun collectChapterPagesBackwards(order: String): List<Int> {
        val ids = mutableListOf<Int>()
        var before: String? = null
        var pageCount = 0
        do {
            assertTrue(++pageCount <= 10, "backward chapter pagination did not terminate")
            val arguments = listOf(order, "last: 1", before?.let { "before: \"$it\"" }).filterNotNull().joinToString()
            val result = execute(alice, "query { chapters($arguments) { nodes { id } pageInfo { startCursor hasPreviousPage } } }")
            assertSuccess(result)
            ids += result.path<List<Map<String, Int>>>("chapters", "nodes").map { it.getValue("id") }
            before = result.path<String?>("chapters", "pageInfo", "startCursor")
        } while (result.path<Boolean>("chapters", "pageInfo", "hasPreviousPage"))
        return ids
    }

    private fun seedPersonalState() {
        transaction(database) {
            UserMangaTable.insert {
                it[user] = alice.id
                it[manga] = mangaIds[0]
                it[inLibraryAt] = 100L
                it[createdAt] = 100L
            }
            UserMangaTable.insert {
                it[user] = bob.id
                it[manga] = mangaIds[1]
                it[inLibraryAt] = 200L
                it[createdAt] = 200L
            }
            insertState(alice, chapterIds[0], 100L)
            insertState(alice, chapterIds[1], 200L)
            insertState(bob, chapterIds[2], 300L)
            UserChapterStateTable.insert {
                it[user] = bob.id
                it[chapter] = chapterIds[0]
                it[isBookmarked] = true
            }
        }
    }

    private fun insertState(
        user: AuthenticatedUser,
        chapterId: Int,
        lastReadAt: Long,
    ) {
        UserChapterStateTable.insert {
            it[UserChapterStateTable.user] = user.id
            it[chapter] = chapterId
            it[isRead] = true
            it[UserChapterStateTable.lastReadAt] = lastReadAt
            it[updatedAt] = lastReadAt
        }
    }

    private fun execute(
        user: AuthenticatedUser,
        operation: String,
    ): ExecutionResult {
        val contextMap = mapOf<Any, Any>(Attribute.TachideskUser to UserType.Authenticated(user))
        val context =
            GraphQLContext
                .newContext()
                .of(contextMap)
                .build()
        return graphQL.execute(
            ExecutionInput
                .newExecutionInput()
                .query(operation)
                .graphQLContext(contextMap)
                .dataLoaderRegistry(TachideskDataLoaderRegistryFactory.create().generate(context))
                .build(),
        )
    }

    private fun assertSuccess(result: ExecutionResult) {
        assertEquals(emptyList<Any>(), result.errors)
    }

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
        return AuthenticatedUser(id, roleValue, "session-$username")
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

    private fun createChapter(
        mangaId: Int,
        value: String,
        sourceOrderValue: Int,
        pageCountValue: Int,
    ): Int =
        ChapterTable
            .insertAndGetId {
                it[url] = value
                it[name] = value
                it[sourceOrder] = sourceOrderValue
                it[manga] = mangaId
                it[pageCount] = pageCountValue
                it[memo] = "{}"
            }.value
}
