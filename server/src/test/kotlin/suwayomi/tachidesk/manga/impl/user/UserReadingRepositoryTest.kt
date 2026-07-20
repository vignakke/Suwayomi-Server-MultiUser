package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.github.oshai.kotlinlogging.KotlinLogging
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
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
import suwayomi.tachidesk.manga.impl.chapter.updateChapterPersistence
import suwayomi.tachidesk.manga.impl.user.UserChapterStateRemapper.remapAllUsers
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class UserReadingRepositoryTest : ApplicationTest() {
    private lateinit var database: Database
    private lateinit var clock: MutableClock
    private lateinit var alice: AuthenticatedUser
    private lateinit var bob: AuthenticatedUser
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
        clock = MutableClock(Instant.ofEpochSecond(1_000))
        transaction(database) {
            alice = createUser("alice")
            bob = createUser("bob")
            mangaIds = listOf(createManga("first"), createManga("second"))
            chapterIds =
                listOf(
                    createChapter(mangaIds[0], "first-1", 10),
                    createChapter(mangaIds[0], "first-2", 3),
                )
        }
    }

    @Test
    fun `library membership is isolated and preserves its first insertion timestamp`() {
        val library = UserLibrary(database, clock)

        library.add(alice, mangaIds)
        clock.advanceSeconds(50)
        library.add(alice, listOf(mangaIds[0]))
        library.add(bob, listOf(mangaIds[0]))

        assertEquals(mangaIds, library.list(alice).map { it.mangaId })
        assertEquals(1_000L, library.memberships(alice, mangaIds).getValue(mangaIds[0]).inLibraryAt)
        assertEquals(1_050L, library.memberships(bob, mangaIds).getValue(mangaIds[0]).inLibraryAt)
        library.remove(alice, listOf(mangaIds[0]))
        assertFalse(library.contains(alice, mangaIds[0]))
        assertTrue(library.contains(bob, mangaIds[0]))
        clock.advanceSeconds(50)
        library.add(alice, listOf(mangaIds[0]))
        assertEquals(1_100L, library.memberships(alice, mangaIds).getValue(mangaIds[0]).inLibraryAt)

        transaction(database) {
            assertFalse(MangaTable.selectAll().where { MangaTable.id eq mangaIds[0] }.single()[MangaTable.inLibrary])
        }
    }

    @Test
    fun `absent chapter state defaults and batch updates clamp progress with exact timestamps`() {
        val states = UserChapterState(database, clock)

        assertEquals(ChapterState(chapterIds[0]), states.get(alice, chapterIds[0]))
        assertEquals(chapterIds.toSet(), states.get(alice, chapterIds).keys)
        states.update(
            alice,
            chapterIds,
            ChapterStatePatch(isRead = true, isBookmarked = true, lastPageRead = 99),
        )

        val updated = states.get(alice, chapterIds)
        assertEquals(10, updated.getValue(chapterIds[0]).lastPageRead)
        assertEquals(3, updated.getValue(chapterIds[1]).lastPageRead)
        assertEquals(1_000L, updated.getValue(chapterIds[0]).lastReadAt)
        assertEquals(1_000L, updated.getValue(chapterIds[0]).updatedAt)
        assertEquals(ChapterState(chapterIds[0]), states.get(bob, chapterIds[0]))

        clock.advanceSeconds(50)
        states.update(alice, listOf(chapterIds[0]), ChapterStatePatch(isBookmarked = false))
        val bookmarkOnly = states.get(alice, chapterIds[0])
        assertEquals(1_000L, bookmarkOnly.lastReadAt)
        assertEquals(1_050L, bookmarkOnly.updatedAt)
        clock.advanceSeconds(50)
        states.update(alice, listOf(chapterIds[0]), ChapterStatePatch(lastPageRead = -5))
        val negativeProgress = states.get(alice, chapterIds[0])
        assertEquals(0, negativeProgress.lastPageRead)
        assertEquals(1_100L, negativeProgress.lastReadAt)

        transaction(database) {
            val legacy = ChapterTable.selectAll().where { ChapterTable.id eq chapterIds[0] }.single()
            assertFalse(legacy[ChapterTable.isRead])
            assertFalse(legacy[ChapterTable.isBookmarked])
            assertEquals(0, legacy[ChapterTable.lastPageRead])
            assertEquals(0L, legacy[ChapterTable.lastReadAt])
        }
    }

    @Test
    fun `empty patch and unknown chapters create no state rows`() {
        val states = UserChapterState(database, clock)

        assertEquals(emptyMap<Int, ChapterState>(), states.update(alice, chapterIds, ChapterStatePatch()))
        assertEquals(emptyMap<Int, ChapterState>(), states.update(alice, listOf(Int.MAX_VALUE), ChapterStatePatch(isRead = true)))

        transaction(database) {
            assertEquals(0, UserChapterStateTable.selectAll().count())
        }
    }

    @Test
    fun `chapter created after validation cannot enter state update without its lock`() {
        val states = UserChapterState(database, clock)
        val unknownId = 1_000_000
        val workerThread = AtomicReference<Thread>()
        val workerStarted = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val update =
                CatalogStateLocks.withLocks(listOf(mangaIds[0]), listOf(chapterIds[0])) {
                    val future =
                        executor.submit<Map<Int, ChapterState>> {
                            workerThread.set(Thread.currentThread())
                            workerStarted.countDown()
                            states.update(alice, listOf(chapterIds[0], unknownId), ChapterStatePatch(isRead = true))
                        }
                    assertTrue(workerStarted.await(5, TimeUnit.SECONDS))
                    assertTrue(awaitingCatalogLock(workerThread.get()))
                    transaction(database) {
                        ChapterTable.insert {
                            it[id] = EntityID(unknownId, ChapterTable)
                            it[url] = "created-after-validation"
                            it[name] = "created-after-validation"
                            it[sourceOrder] = 0
                            it[manga] = mangaIds[1]
                            it[pageCount] = 1
                            it[memo] = "{}"
                        }
                    }
                    future
                }

            assertEquals(setOf(chapterIds[0]), update.get(5, TimeUnit.SECONDS).keys)
            transaction(database) {
                assertEquals(
                    0,
                    UserChapterStateTable.selectAll().count { it[UserChapterStateTable.chapter].value == unknownId },
                )
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `large unknown chapter IDs do not grow catalog lock storage`() {
        val initialSize = lockStorageSize("chapterLocks")

        CatalogStateLocks.withLocks(emptyList(), (1_000_000..1_000_127).toList()) {}

        assertEquals(initialSize, lockStorageSize("chapterLocks"))
    }

    @Test
    fun `catalog locks serialize callers for the same chapter`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondAttempting = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first =
                executor.submit {
                    CatalogStateLocks.withLocks(emptyList(), listOf(chapterIds[0])) {
                        firstEntered.countDown()
                        releaseFirst.await()
                    }
                }
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            val second =
                executor.submit {
                    secondAttempting.countDown()
                    CatalogStateLocks.withLocks(emptyList(), listOf(chapterIds[0])) {
                        secondEntered.countDown()
                    }
                }
            assertTrue(secondAttempting.await(5, TimeUnit.SECONDS))
            assertFalse(secondEntered.await(200, TimeUnit.MILLISECONDS))
            releaseFirst.countDown()
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
            assertTrue(secondEntered.await(5, TimeUnit.SECONDS))
        } finally {
            releaseFirst.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `concurrent users updating one chapter retain separate rows`() {
        val states = UserChapterState(database, clock)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val updates =
                listOf(
                    executor.submit {
                        ready.countDown()
                        start.await()
                        states.update(alice, listOf(chapterIds[0]), ChapterStatePatch(isRead = true, lastPageRead = 8))
                    },
                    executor.submit {
                        ready.countDown()
                        start.await()
                        states.update(bob, listOf(chapterIds[0]), ChapterStatePatch(isBookmarked = true, lastPageRead = 2))
                    },
                )
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            updates.forEach { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(8, states.get(alice, chapterIds[0]).lastPageRead)
        assertTrue(states.get(alice, chapterIds[0]).isRead)
        assertEquals(2, states.get(bob, chapterIds[0]).lastPageRead)
        assertTrue(states.get(bob, chapterIds[0]).isBookmarked)
        transaction(database) {
            assertEquals(2, UserChapterStateTable.selectAll().count())
        }
    }

    private fun lockStorageSize(fieldName: String): Int {
        val field = CatalogStateLocks.javaClass.getDeclaredField(fieldName).apply { isAccessible = true }
        return when (val storage = field.get(CatalogStateLocks)) {
            is Map<*, *> -> storage.size
            is Array<*> -> storage.size
            else -> error("Unsupported lock storage: ${storage.javaClass.name}")
        }
    }

    private fun awaitingCatalogLock(thread: Thread): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (thread.state == Thread.State.WAITING &&
                thread.stackTrace.any { it.className == CatalogStateLocks::class.java.name }
            ) {
                return true
            }
            Thread.sleep(1)
        }
        return false
    }

    @Test
    fun `concurrent disjoint patches for one user preserve both fields`() {
        val states = UserChapterState(database, clock)

        repeat(20) {
            transaction(database) {
                UserChapterStateTable.deleteWhere {
                    (UserChapterStateTable.user eq alice.id) and (UserChapterStateTable.chapter eq chapterIds[0])
                }
            }
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val updates =
                    listOf(
                        executor.submit {
                            ready.countDown()
                            start.await()
                            states.update(alice, listOf(chapterIds[0]), ChapterStatePatch(isRead = true))
                        },
                        executor.submit {
                            ready.countDown()
                            start.await()
                            states.update(alice, listOf(chapterIds[0]), ChapterStatePatch(isBookmarked = true))
                        },
                    )
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                updates.forEach { it.get(15, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }

            val state = states.get(alice, chapterIds[0])
            assertTrue(state.isRead)
            assertTrue(state.isBookmarked)
        }
    }

    @Test
    fun `download persistence updates shared catalog without clamping legacy progress`() {
        transaction(database) {
            ChapterTable.update({ ChapterTable.id eq chapterIds[0] }) {
                it[isDownloaded] = true
                it[pageCount] = 10
                it[lastPageRead] = 9
            }
        }

        updateChapterPersistence(chapterIds[0], true, 10, 4, 9, KotlinLogging.logger("test"))

        transaction(database) {
            val chapter = ChapterTable.selectAll().where { ChapterTable.id eq chapterIds[0] }.single()
            assertEquals(4, chapter[ChapterTable.pageCount])
            assertEquals(9, chapter[ChapterTable.lastPageRead])
        }
    }

    @Test
    fun `chapter state remap keeps newer conflicts and explicit catalog deletion cascades old rows`() {
        val states = UserChapterState(database, clock)
        states.update(alice, listOf(chapterIds[0]), ChapterStatePatch(isRead = true, lastPageRead = 8))
        states.update(bob, listOf(chapterIds[0]), ChapterStatePatch(isBookmarked = true, lastPageRead = 2))
        val replacementId = transaction(database) { createChapter(mangaIds[0], "replacement", 10) }
        transaction(database) {
            UserChapterStateTable.insert {
                it[user] = alice.id
                it[chapter] = replacementId
                it[isBookmarked] = true
                it[lastPageRead] = 4
                it[lastReadAt] = 2_000L
                it[updatedAt] = 2_000L
            }
            remapAllUsers(chapterIds[0], replacementId)
            ChapterTable.deleteWhere { ChapterTable.id eq chapterIds[0] }
        }

        val aliceReplacement = states.get(alice, replacementId)
        assertFalse(aliceReplacement.isRead)
        assertTrue(aliceReplacement.isBookmarked)
        assertEquals(4, aliceReplacement.lastPageRead)
        val bobReplacement = states.get(bob, replacementId)
        assertFalse(bobReplacement.isRead)
        assertTrue(bobReplacement.isBookmarked)
        assertEquals(2, bobReplacement.lastPageRead)
        transaction(database) {
            assertEquals(0, UserChapterStateTable.selectAll().count { it[UserChapterStateTable.chapter].value == chapterIds[0] })
        }
    }

    private fun createUser(username: String): AuthenticatedUser {
        val id =
            UserTable
                .insertAndGetId {
                    it[normalizedUsername] = username
                    it[passwordHash] = "hash"
                    it[role] = UserRole.USER
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = 1L
                    it[updatedAt] = 1L
                }.value
        return AuthenticatedUser(id, UserRole.USER, "session-$username")
    }

    private fun createManga(value: String): Int =
        MangaTable
            .insertAndGetId {
                it[url] = value
                it[title] = value
                it[sourceReference] = 1L
                it[memo] = "{}"
            }.value

    private fun createChapter(
        mangaId: Int,
        value: String,
        pageCountValue: Int,
    ): Int =
        ChapterTable
            .insertAndGetId {
                it[url] = value
                it[name] = value
                it[sourceOrder] = chapterIdsOrZero()
                it[manga] = mangaId
                it[pageCount] = pageCountValue
                it[memo] = "{}"
            }.value

    private fun chapterIdsOrZero(): Int = if (::chapterIds.isInitialized) chapterIds.size else 0

    private class MutableClock(
        private var current: Instant,
    ) : Clock() {
        fun advanceSeconds(seconds: Long) {
            current = current.plusSeconds(seconds)
        }

        override fun instant(): Instant = current

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }
}
