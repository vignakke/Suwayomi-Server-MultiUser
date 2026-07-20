package suwayomi.tachidesk.server.database

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.CategoryMetaTable
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMetaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.manga.model.table.UserVirtualCategoryMetaTable
import suwayomi.tachidesk.server.bootstrapLegacyAdminAndState
import suwayomi.tachidesk.server.user.IdentityService
import suwayomi.tachidesk.server.user.model.table.LegacyUserStateMigrationTable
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

class LegacyUserStateMigratorTest : ApplicationTest() {
    private lateinit var database: Database

    @BeforeEach
    @OptIn(ExperimentalKeywordApi::class)
    fun createSchema() {
        database =
            Database.connect(
                "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
                databaseConfig = DatabaseConfig { preserveKeywordCasing = false },
            )
        assertTrue(databaseUp(database))
    }

    @Test
    fun `copies every meaningful legacy state exactly and is idempotent`() {
        val fixture = createRepresentativeLegacyState()
        val migrator = LegacyUserStateMigrator(database, FIXED_CLOCK)

        assertEquals(LegacyUserStateMigrationResult.COMPLETED, migrator.migrate())

        transaction(database) {
            assertEquals(2, UserMangaTable.selectAll().count())
            val libraryByManga = UserMangaTable.selectAll().associateBy { it[UserMangaTable.manga].value }
            assertEquals(111L, libraryByManga.getValue(fixture.firstLibraryManga)[UserMangaTable.inLibraryAt])
            assertEquals(111L, libraryByManga.getValue(fixture.firstLibraryManga)[UserMangaTable.createdAt])
            assertEquals(333L, libraryByManga.getValue(fixture.secondLibraryManga)[UserMangaTable.inLibraryAt])

            assertEquals(4, UserChapterStateTable.selectAll().count())
            val states = UserChapterStateTable.selectAll().associateBy { it[UserChapterStateTable.chapter].value }
            assertTrue(states.getValue(fixture.readChapter)[UserChapterStateTable.isRead])
            assertTrue(states.getValue(fixture.bookmarkedChapter)[UserChapterStateTable.isBookmarked])
            assertEquals(7, states.getValue(fixture.progressChapter)[UserChapterStateTable.lastPageRead])
            val unreadHistory = states.getValue(fixture.unreadHistoryChapter)
            assertFalse(unreadHistory[UserChapterStateTable.isRead])
            assertEquals(444L, unreadHistory[UserChapterStateTable.lastReadAt])
            assertFalse(states.containsKey(fixture.emptyChapter))

            assertEquals(CategoryTable.selectAll().count() - 1, UserCategoryTable.selectAll().count())
            val reading = UserCategoryTable.selectAll().single { it[UserCategoryTable.name] == "Reading" }
            assertEquals(4, reading[UserCategoryTable.order])
            assertTrue(reading[UserCategoryTable.isDefault])
            assertEquals(1, reading[UserCategoryTable.includeInUpdate])
            assertEquals(2, reading[UserCategoryTable.includeInDownload])
            assertEquals(2, UserCategoryMangaTable.selectAll().count())
            val categoryMeta = UserCategoryMetaTable.selectAll().single()
            assertEquals("sortBy", categoryMeta[UserCategoryMetaTable.key])
            assertEquals("TITLE", categoryMeta[UserCategoryMetaTable.value])
            val virtualMeta = UserVirtualCategoryMetaTable.selectAll().single()
            assertEquals("displayMode", virtualMeta[UserVirtualCategoryMetaTable.key])
            assertEquals("COMPACT", virtualMeta[UserVirtualCategoryMetaTable.value])
            assertEquals(1, LegacyUserStateMigrationTable.selectAll().count())
            val marker = LegacyUserStateMigrationTable.selectAll().single()
            assertEquals(fixture.adminId, marker[LegacyUserStateMigrationTable.completedBy])
            assertEquals(FIXED_NOW, marker[LegacyUserStateMigrationTable.completedAt])

            assertEquals(3, MangaTable.selectAll().count())
            assertEquals(5, ChapterTable.selectAll().count())
            assertEquals(2, MangaTable.selectAll().count { it[MangaTable.inLibrary] })
        }

        assertEquals(LegacyUserStateMigrationResult.ALREADY_COMPLETED, migrator.migrate())
        transaction(database) {
            assertEquals(2, UserMangaTable.selectAll().count())
            assertEquals(4, UserChapterStateTable.selectAll().count())
            assertEquals(CategoryTable.selectAll().count() - 1, UserCategoryTable.selectAll().count())
            assertEquals(2, UserCategoryMangaTable.selectAll().count())
            assertEquals(1, UserCategoryMetaTable.selectAll().count())
        }
    }

    @Test
    fun `does not mark complete without an enabled administrator`() {
        createManga("library", true, 100L)

        assertEquals(
            LegacyUserStateMigrationResult.NO_ADMIN,
            LegacyUserStateMigrator(database, FIXED_CLOCK).migrate(),
        )

        transaction(database) {
            assertEquals(0, UserMangaTable.selectAll().count())
            assertEquals(0, LegacyUserStateMigrationTable.selectAll().count())
        }
    }

    @Test
    fun `startup helper migrates state only after administrator bootstrap`() {
        val mangaId = createManga("legacy-library", true, 123L)
        val password = "legacy password".toCharArray()

        try {
            bootstrapLegacyAdminAndState(
                IdentityService(database),
                LegacyUserStateMigrator(database, FIXED_CLOCK),
                "legacy-admin",
                password,
            )
        } finally {
            password.fill('\u0000')
        }

        transaction(database) {
            assertEquals(1, UserTable.selectAll().count())
            assertEquals(UserRole.ADMIN, UserTable.selectAll().single()[UserTable.role])
            assertEquals(mangaId, UserMangaTable.selectAll().single()[UserMangaTable.manga])
            assertEquals(1, LegacyUserStateMigrationTable.selectAll().count())
        }
    }

    @Test
    fun `existing personal rows win and legacy category membership merges deterministically`() {
        val fixture = createRepresentativeLegacyState()
        transaction(database) {
            UserMangaTable.insert {
                it[user] = fixture.adminId
                it[manga] = fixture.firstLibraryManga
                it[inLibraryAt] = 999L
                it[createdAt] = 999L
            }
            UserChapterStateTable.insert {
                it[user] = fixture.adminId
                it[chapter] = fixture.readChapter
                it[isRead] = false
                it[isBookmarked] = true
                it[lastPageRead] = 99
                it[lastReadAt] = 999L
                it[updatedAt] = 999L
            }
            val categoryId = 17
            UserCategoryTable.insert {
                it[user] = fixture.adminId
                it[id] = categoryId
                it[name] = "Reading"
                it[order] = 99
                it[isDefault] = false
                it[includeInUpdate] = 2
                it[includeInDownload] = 1
            }
            UserCategoryMangaTable.insert {
                it[user] = fixture.adminId
                it[category] = categoryId
                it[manga] = fixture.firstLibraryManga
            }
        }

        assertEquals(
            LegacyUserStateMigrationResult.COMPLETED,
            LegacyUserStateMigrator(database, FIXED_CLOCK).migrate(),
        )

        transaction(database) {
            val library =
                UserMangaTable.selectAll().single {
                    it[UserMangaTable.manga].value == fixture.firstLibraryManga
                }
            assertEquals(999L, library[UserMangaTable.inLibraryAt])
            val state =
                UserChapterStateTable.selectAll().single {
                    it[UserChapterStateTable.chapter].value == fixture.readChapter
                }
            assertFalse(state[UserChapterStateTable.isRead])
            assertTrue(state[UserChapterStateTable.isBookmarked])
            assertEquals(99, state[UserChapterStateTable.lastPageRead])
            assertEquals(999L, state[UserChapterStateTable.updatedAt])
            val category = UserCategoryTable.selectAll().single { it[UserCategoryTable.name] == "Reading" }
            assertEquals(99, category[UserCategoryTable.order])
            assertEquals(2, category[UserCategoryTable.includeInUpdate])
            assertEquals(2, UserCategoryMangaTable.selectAll().count())
        }
    }

    @Test
    fun `concurrent calls produce one copy and one durable marker`() {
        createRepresentativeLegacyState()
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val results =
            try {
                List(2) {
                    executor.submit<LegacyUserStateMigrationResult> {
                        ready.countDown()
                        start.await()
                        LegacyUserStateMigrator(database, FIXED_CLOCK).migrate()
                    }
                }.also {
                    assertTrue(ready.await(5, TimeUnit.SECONDS))
                    start.countDown()
                }.map { it.get(20, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }

        assertEquals(1, results.count { it == LegacyUserStateMigrationResult.COMPLETED })
        assertEquals(1, results.count { it == LegacyUserStateMigrationResult.ALREADY_COMPLETED })
        transaction(database) {
            assertEquals(2, UserMangaTable.selectAll().count())
            assertEquals(4, UserChapterStateTable.selectAll().count())
            assertEquals(1, LegacyUserStateMigrationTable.selectAll().count())
        }
    }

    @Test
    fun `copy failure rolls back personal rows and completion marker`() {
        createRepresentativeLegacyState()
        val failingClock =
            object : Clock() {
                override fun getZone(): ZoneId = ZoneOffset.UTC

                override fun withZone(zone: ZoneId): Clock = this

                override fun instant(): Instant = error("injected completion failure")
            }

        assertThrows(IllegalStateException::class.java) {
            LegacyUserStateMigrator(database, failingClock).migrate()
        }

        transaction(database) {
            assertEquals(0, UserMangaTable.selectAll().count())
            assertEquals(0, UserChapterStateTable.selectAll().count())
            assertEquals(0, UserCategoryTable.selectAll().count())
            assertEquals(0, UserCategoryMangaTable.selectAll().count())
            assertEquals(0, LegacyUserStateMigrationTable.selectAll().count())
        }
    }

    private fun createRepresentativeLegacyState(): LegacyFixture {
        val adminId = createUser("admin", UserRole.ADMIN)
        val firstLibraryManga = createManga("library-one", true, 111L)
        createManga("catalog-only", false, 222L)
        val secondLibraryManga = createManga("library-two", true, 333L)
        val readChapter = createChapter(firstLibraryManga, "read", isRead = true)
        val bookmarkedChapter = createChapter(firstLibraryManga, "bookmark", isBookmarked = true)
        val progressChapter = createChapter(firstLibraryManga, "progress", lastPageRead = 7)
        val unreadHistoryChapter = createChapter(secondLibraryManga, "history", lastReadAt = 444L)
        val emptyChapter = createChapter(secondLibraryManga, "empty")
        transaction(database) {
            val readingCategory =
                CategoryTable.insertAndGetId {
                    it[name] = "Reading"
                    it[order] = 4
                    it[isDefault] = true
                    it[includeInUpdate] = 1
                    it[includeInDownload] = 2
                }
            CategoryMangaTable.insert {
                it[category] = readingCategory
                it[manga] = firstLibraryManga
            }
            CategoryMetaTable.insert {
                it[ref] = readingCategory
                it[key] = "sortBy"
                it[value] = "TITLE"
            }
            CategoryMetaTable.insert {
                it[ref] = EntityID(0, CategoryTable)
                it[key] = "displayMode"
                it[value] = "COMPACT"
            }
            CategoryMangaTable.insert {
                it[category] = readingCategory
                it[manga] = secondLibraryManga
            }
        }
        return LegacyFixture(
            adminId.value,
            firstLibraryManga.value,
            secondLibraryManga.value,
            readChapter.value,
            bookmarkedChapter.value,
            progressChapter.value,
            unreadHistoryChapter.value,
            emptyChapter.value,
        )
    }

    private fun createUser(
        username: String,
        role: UserRole,
    ): EntityID<Int> =
        transaction(database) {
            UserTable.insertAndGetId {
                it[normalizedUsername] = username
                it[passwordHash] = "hash"
                it[UserTable.role] = role
                it[status] = UserStatus.ENABLED
                it[createdAt] = 1L
                it[updatedAt] = 1L
            }
        }

    private fun createManga(
        urlValue: String,
        inLibrary: Boolean,
        inLibraryAt: Long,
    ): EntityID<Int> =
        transaction(database) {
            MangaTable.insertAndGetId {
                it[url] = urlValue
                it[title] = urlValue
                it[sourceReference] = 1L
                it[MangaTable.inLibrary] = inLibrary
                it[MangaTable.inLibraryAt] = inLibraryAt
                it[memo] = "{}"
            }
        }

    private fun createChapter(
        mangaId: EntityID<Int>,
        urlValue: String,
        isRead: Boolean = false,
        isBookmarked: Boolean = false,
        lastPageRead: Int = 0,
        lastReadAt: Long = 0,
    ): EntityID<Int> =
        transaction(database) {
            ChapterTable.insertAndGetId {
                it[url] = urlValue
                it[name] = urlValue
                it[sourceOrder] = 1
                it[manga] = mangaId
                it[ChapterTable.isRead] = isRead
                it[ChapterTable.isBookmarked] = isBookmarked
                it[ChapterTable.lastPageRead] = lastPageRead
                it[ChapterTable.lastReadAt] = lastReadAt
                it[memo] = "{}"
            }
        }

    private data class LegacyFixture(
        val adminId: Int,
        val firstLibraryManga: Int,
        val secondLibraryManga: Int,
        val readChapter: Int,
        val bookmarkedChapter: Int,
        val progressChapter: Int,
        val unreadHistoryChapter: Int,
        val emptyChapter: Int,
    )

    private companion object {
        const val FIXED_NOW = 1_721_390_400_000L
        val FIXED_CLOCK: Clock = Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC)
    }
}
