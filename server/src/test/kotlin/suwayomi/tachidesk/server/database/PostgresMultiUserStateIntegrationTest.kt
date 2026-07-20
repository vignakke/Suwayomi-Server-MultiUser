package suwayomi.tachidesk.server.database

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import de.neonew.exposed.migrations.MigrationsTable
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import io.mockk.mockk
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.Schema
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import suwayomi.tachidesk.graphql.types.DatabaseType
import suwayomi.tachidesk.manga.impl.Chapter
import suwayomi.tachidesk.manga.impl.user.ChapterStatePatch
import suwayomi.tachidesk.manga.impl.user.MangaCategoryPatch
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.impl.user.UserCategoryPatch
import suwayomi.tachidesk.manga.impl.user.UserChapterState
import suwayomi.tachidesk.manga.impl.user.UserChapterStateRemapper.remapAllUsers
import suwayomi.tachidesk.manga.impl.user.UserLibrary
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMetaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserChapterStateTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.LegacyUserStateMigrationTable
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "SUWAYOMI_TEST_POSTGRES_URL", matches = "jdbc:postgresql:.*")
class PostgresMultiUserStateIntegrationTest : ApplicationTest() {
    private lateinit var database: Database

    @BeforeAll
    @OptIn(ExperimentalKeywordApi::class)
    fun connectAndMigrate() {
        serverConfig.databaseType.value = DatabaseType.POSTGRESQL
        database =
            Database.connect(
                url = requireNotNull(System.getenv("SUWAYOMI_TEST_POSTGRES_URL")),
                driver = "org.postgresql.Driver",
                user = requireNotNull(System.getenv("SUWAYOMI_TEST_POSTGRES_USER")),
                password = requireNotNull(System.getenv("SUWAYOMI_TEST_POSTGRES_PASSWORD")),
                databaseConfig =
                    DatabaseConfig {
                        preserveKeywordCasing = false
                        defaultSchema = Schema("suwayomi")
                    },
            )
        transaction(database) {
            exec("DROP SCHEMA IF EXISTS suwayomi CASCADE")
        }
        assertTrue(databaseUp(database))
    }

    @AfterAll
    fun disconnect() {
        transaction(database) { exec("DROP SCHEMA IF EXISTS suwayomi CASCADE") }
        TransactionManager.closeAndUnregister(database)
        serverConfig.databaseType.value = DatabaseType.H2
    }

    @BeforeEach
    fun usePostgresForDefaultDatabaseCalls() {
        TransactionManager.defaultDatabase = database
    }

    @Test
    fun `M0062 publication uniqueness and extension cascade are portable`() {
        val (adminId, extensionId) =
            transaction(database) {
                val adminId =
                    UserTable.insertAndGetId {
                        it[normalizedUsername] = "publication-postgres-admin"
                        it[passwordHash] = "hash"
                        it[role] = UserRole.ADMIN
                        it[status] = UserStatus.ENABLED
                        it[createdAt] = 1L
                        it[updatedAt] = 1L
                    }
                val extensionId =
                    ExtensionTable.insertAndGetId {
                        it[apkName] = "publication-postgres.apk"
                        it[name] = "PostgreSQL publication"
                        it[pkgName] = "publication.postgres"
                        it[extensionLib] = "1.0"
                        it[versionName] = "1"
                        it[versionCode] = 1
                        it[lang] = "en"
                        it[contentWarning] = 0
                        it[isInstalled] = true
                    }
                PublishedExtensionTable.insert {
                    it[extension] = extensionId
                    it[publishedAt] = 1L
                    it[publishedBy] = adminId
                }
                adminId to extensionId
            }
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                PublishedExtensionTable.insert {
                    it[extension] = extensionId
                    it[publishedAt] = 2L
                    it[publishedBy] = adminId
                }
            }
        }
        transaction(database) {
            ExtensionTable.deleteWhere { ExtensionTable.id eq extensionId }
            assertFalse(PublishedExtensionTable.selectAll().any())
            UserTable.deleteWhere { UserTable.id eq adminId }
        }
    }

    @Test
    fun `M0061 constraints concurrent migration cascades and rerun are portable`() {
        val fixture = createFixture()

        val results = concurrentMigrationResults()

        assertEquals(1, results.count { it == LegacyUserStateMigrationResult.COMPLETED })
        assertEquals(1, results.count { it == LegacyUserStateMigrationResult.ALREADY_COMPLETED })
        assertEquals(
            LegacyUserStateMigrationResult.ALREADY_COMPLETED,
            LegacyUserStateMigrator(database).migrate(),
        )
        transaction(database) {
            assertTrue(MigrationsTable.selectAll().any { it[MigrationsTable.id].value == 61 })
            assertTrue(SchemaUtils.listTables().any { it.endsWith("user_chapter_state", ignoreCase = true) })
            assertEquals(1, UserMangaTable.selectAll().count())
            assertEquals(123L, UserMangaTable.selectAll().single()[UserMangaTable.inLibraryAt])
            val state = UserChapterStateTable.selectAll().single()
            assertEquals(false, state[UserChapterStateTable.isRead])
            assertEquals(456L, state[UserChapterStateTable.lastReadAt])
            assertEquals(CategoryTable.selectAll().count() - 1, UserCategoryTable.selectAll().count())
            assertEquals(1, UserCategoryMangaTable.selectAll().count())
            val marker = LegacyUserStateMigrationTable.selectAll().single()
            assertEquals(fixture.adminId.value, marker[LegacyUserStateMigrationTable.completedBy])
            assertNotNull(marker[LegacyUserStateMigrationTable.completedAt])
        }

        transaction(database) {
            UserChapterStateTable.insert {
                it[user] = fixture.otherUserId
                it[chapter] = fixture.zeroPageChapterId
                it[lastPageRead] = 0
            }
        }
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                UserChapterStateTable.insert {
                    it[user] = fixture.otherUserId
                    it[chapter] = fixture.negativePageChapterId
                    it[lastPageRead] = -1
                }
            }
        }
        val migratedCategoryId = fixture.migratedCategoryId()
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                UserCategoryMangaTable.insert {
                    it[user] = fixture.adminId
                    it[category] = migratedCategoryId
                    it[manga] = fixture.mangaId
                }
            }
        }
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                UserCategoryTable.insert {
                    it[user] = EntityID(Int.MAX_VALUE, UserTable)
                    it[id] = Int.MAX_VALUE
                    it[name] = "missing-user"
                }
            }
        }
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                UserCategoryMangaTable.insert {
                    it[user] = fixture.otherUserId
                    it[category] = Int.MAX_VALUE
                    it[manga] = fixture.mangaId
                }
            }
        }

        val otherUser = AuthenticatedUser(fixture.otherUserId.value, UserRole.USER, "postgres-test")
        val administrator = AuthenticatedUser(fixture.adminId.value, UserRole.ADMIN, "postgres-admin")
        val categories = UserCategories(database)
        val library = UserLibrary(database)
        library.add(otherUser, listOf(fixture.mangaId.value))
        val adminShared = categories.create(administrator, "Shared")
        val otherShared = categories.create(otherUser, "Shared")
        categories.setMetas(administrator, mapOf(adminShared.id to mapOf("sortBy" to "TITLE")))
        categories.setMetas(otherUser, mapOf(otherShared.id to mapOf("sortBy" to "UNREAD")))
        categories.updateMangaCategories(
            administrator,
            listOf(fixture.mangaId.value),
            MangaCategoryPatch(addToCategories = listOf(adminShared.id)),
        )
        categories.updateMangaCategories(
            otherUser,
            listOf(fixture.mangaId.value),
            MangaCategoryPatch(addToCategories = listOf(otherShared.id)),
        )
        assertEquals(listOf(fixture.mangaId.value), categories.mangaIds(administrator, adminShared.id))
        assertEquals(listOf(fixture.mangaId.value), categories.mangaIds(otherUser, otherShared.id))
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                UserCategoryTable.insert {
                    it[user] = fixture.otherUserId
                    it[id] = 998
                    it[name] = "Shared"
                }
            }
        }
        transaction(database) {
            UserCategoryTable.insert {
                it[user] = fixture.otherUserId
                it[id] = 999
                it[name] = "Other only"
                it[order] = 99
            }
        }
        assertThrows(ExposedSQLException::class.java) {
            transaction(database) {
                UserCategoryMangaTable.insert {
                    it[user] = fixture.adminId
                    it[category] = 999
                    it[manga] = fixture.mangaId
                }
            }
        }

        val firstDefault = categories.create(otherUser, "First default")
        val secondDefault = categories.create(otherUser, "Second default")
        val categoryReady = CountDownLatch(2)
        val categoryStart = CountDownLatch(1)
        val categoryExecutor = Executors.newFixedThreadPool(2)
        try {
            val operations =
                listOf(
                    categoryExecutor.submit {
                        categoryReady.countDown()
                        categoryStart.await()
                        categories.update(otherUser, listOf(firstDefault.id), UserCategoryPatch(default = true))
                    },
                    categoryExecutor.submit {
                        categoryReady.countDown()
                        categoryStart.await()
                        categories.update(otherUser, listOf(secondDefault.id), UserCategoryPatch(default = true))
                        categories.reorder(otherUser, secondDefault.id, 1)
                    },
                )
            assertTrue(categoryReady.await(5, TimeUnit.SECONDS))
            categoryStart.countDown()
            operations.forEach { it.get(20, TimeUnit.SECONDS) }
        } finally {
            categoryExecutor.shutdownNow()
        }
        val orderedCategories = categories.list(otherUser)
        assertEquals(1, orderedCategories.count { it.default })
        assertEquals(orderedCategories.indices.toList(), orderedCategories.map { it.order })
        categories.delete(administrator, adminShared.id)
        assertEquals(listOf(fixture.mangaId.value), categories.mangaIds(otherUser, otherShared.id))
        assertEquals("UNREAD", categories.metas(otherUser, listOf(otherShared.id)).single().value)
        transaction(database) {
            assertEquals(0, UserCategoryMetaTable.selectAll().count { it[UserCategoryMetaTable.user] == fixture.adminId })
        }

        val firstTimestamp = library.memberships(otherUser, listOf(fixture.mangaId.value)).getValue(fixture.mangaId.value).inLibraryAt
        library.add(otherUser, listOf(fixture.mangaId.value))
        assertEquals(
            firstTimestamp,
            library.memberships(otherUser, listOf(fixture.mangaId.value)).getValue(fixture.mangaId.value).inLibraryAt,
        )
        val states = UserChapterState(database)
        states.update(
            otherUser,
            listOf(fixture.negativePageChapterId.value),
            ChapterStatePatch(isRead = true, isBookmarked = true, lastPageRead = 5),
        )
        val postgresState = states.get(otherUser, fixture.negativePageChapterId.value)
        assertTrue(postgresState.isRead)
        assertTrue(postgresState.isBookmarked)
        assertEquals(0, postgresState.lastPageRead)
        transaction(database) {
            UserChapterStateTable.deleteWhere {
                (UserChapterStateTable.user eq fixture.otherUserId) and
                    (UserChapterStateTable.chapter eq fixture.negativePageChapterId)
            }
        }
        val disjointReady = CountDownLatch(2)
        val disjointStart = CountDownLatch(1)
        val disjointExecutor = Executors.newFixedThreadPool(2)
        try {
            val updates =
                listOf(
                    disjointExecutor.submit {
                        disjointReady.countDown()
                        disjointStart.await()
                        states.update(otherUser, listOf(fixture.negativePageChapterId.value), ChapterStatePatch(isRead = true))
                    },
                    disjointExecutor.submit {
                        disjointReady.countDown()
                        disjointStart.await()
                        states.update(otherUser, listOf(fixture.negativePageChapterId.value), ChapterStatePatch(isBookmarked = true))
                    },
                )
            assertTrue(disjointReady.await(5, TimeUnit.SECONDS))
            disjointStart.countDown()
            updates.forEach { it.get(15, TimeUnit.SECONDS) }
        } finally {
            disjointExecutor.shutdownNow()
        }
        assertTrue(states.get(otherUser, fixture.negativePageChapterId.value).isRead)
        assertTrue(states.get(otherUser, fixture.negativePageChapterId.value).isBookmarked)

        transaction(database) {
            ChapterTable.update({ ChapterTable.id eq fixture.zeroPageChapterId }) {
                it[chapter_number] = 5f
                it[pageCount] = 10
            }
        }
        val mangaRow = transaction(database) { MangaTable.selectAll().where { MangaTable.id eq fixture.mangaId }.single() }
        val refreshedChapter =
            SChapter.create().apply {
                url = "postgres-refreshed"
                name = "PostgreSQL Refreshed"
                chapter_number = 5f
            }
        val raceReady = CountDownLatch(2)
        val raceStart = CountDownLatch(1)
        val raceExecutor = Executors.newFixedThreadPool(2)
        try {
            val refresh =
                raceExecutor.submit {
                    raceReady.countDown()
                    raceStart.await()
                    Chapter.updateChapterListDatabase(mangaRow, listOf(refreshedChapter), mockk<Source>(relaxed = true))
                }
            val progress =
                raceExecutor.submit {
                    raceReady.countDown()
                    raceStart.await()
                    states.update(otherUser, listOf(fixture.zeroPageChapterId.value), ChapterStatePatch(lastPageRead = 8))
                }
            assertTrue(raceReady.await(5, TimeUnit.SECONDS))
            raceStart.countDown()
            refresh.get(20, TimeUnit.SECONDS)
            progress.get(20, TimeUnit.SECONDS)
        } finally {
            raceExecutor.shutdownNow()
        }
        assertEquals(8, states.get(otherUser, fixture.zeroPageChapterId.value).lastPageRead)
        val replacementChapterId =
            transaction(database) {
                ChapterTable.insertAndGetId {
                    it[url] = "replacement-page"
                    it[name] = "Replacement Page"
                    it[sourceOrder] = 4
                    it[manga] = fixture.mangaId
                    it[memo] = "{}"
                }
            }
        transaction(database) {
            remapAllUsers(fixture.negativePageChapterId.value, replacementChapterId.value)
        }
        assertTrue(states.get(otherUser, replacementChapterId.value).isRead)
        transaction(database) {
            ChapterTable.deleteWhere { ChapterTable.id eq replacementChapterId }
        }

        transaction(database) {
            UserTable.deleteWhere { UserTable.id eq fixture.adminId }

            assertEquals(1, UserMangaTable.selectAll().count())
            assertEquals(2, UserChapterStateTable.selectAll().count())
            assertEquals(4, UserCategoryTable.selectAll().count())
            assertEquals(1, UserCategoryMangaTable.selectAll().count())
            assertEquals(1, UserCategoryMetaTable.selectAll().count())
            assertEquals(1, MangaTable.selectAll().count())
            assertEquals(3, ChapterTable.selectAll().count())
            assertEquals(1, LegacyUserStateMigrationTable.selectAll().count())

            UserTable.deleteWhere { UserTable.id eq fixture.otherUserId }
            assertEquals(0, UserMangaTable.selectAll().count())
            assertEquals(0, UserChapterStateTable.selectAll().count())
            assertEquals(0, UserCategoryTable.selectAll().count())
            assertEquals(0, UserCategoryMangaTable.selectAll().count())
            assertEquals(0, UserCategoryMetaTable.selectAll().count())
        }
    }

    @Test
    fun `library insertion waits for concurrent default replacement`() {
        val fixture =
            transaction(database) {
                val userId =
                    UserTable.insertAndGetId {
                        it[normalizedUsername] = "default-race-user"
                        it[passwordHash] = "hash"
                        it[role] = UserRole.USER
                        it[status] = UserStatus.ENABLED
                        it[createdAt] = 1L
                        it[updatedAt] = 1L
                    }
                val mangaId =
                    MangaTable.insertAndGetId {
                        it[url] = "default-race-manga"
                        it[title] = "Default Race Manga"
                        it[sourceReference] = 1L
                        it[memo] = "{}"
                    }
                AuthenticatedUser(userId.value, UserRole.USER, "default-race-session") to mangaId.value
            }
        val (user, mangaId) = fixture
        val categories = UserCategories(database)
        categories.create(user, "Original", default = true)
        val replacementDefault = categories.create(user, "Replacement")
        val replacementLocked = CountDownLatch(1)
        val replaceDefault = CountDownLatch(1)
        val insertionStarted = CountDownLatch(1)
        val insertionFinished = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val replacement =
                executor.submit {
                    transaction(database) {
                        UserTable
                            .selectAll()
                            .where { UserTable.id eq user.id }
                            .forUpdate()
                            .single()
                        replacementLocked.countDown()
                        replaceDefault.await()
                        UserCategoryTable.update({ UserCategoryTable.user eq user.id }) {
                            it[isDefault] = false
                            it[defaultMarker] = null
                        }
                        UserCategoryTable.update({
                            (UserCategoryTable.user eq user.id) and (UserCategoryTable.id eq replacementDefault.id)
                        }) {
                            it[isDefault] = true
                            it[defaultMarker] = 1
                        }
                    }
                }
            assertTrue(replacementLocked.await(5, TimeUnit.SECONDS))
            val insertion =
                executor.submit {
                    insertionStarted.countDown()
                    UserLibrary(database).add(user, listOf(mangaId))
                    insertionFinished.countDown()
                }
            assertTrue(insertionStarted.await(5, TimeUnit.SECONDS))
            assertFalse(insertionFinished.await(200, TimeUnit.MILLISECONDS))
            replaceDefault.countDown()
            replacement.get(10, TimeUnit.SECONDS)
            insertion.get(10, TimeUnit.SECONDS)
        } finally {
            replaceDefault.countDown()
            executor.shutdownNow()
        }

        assertEquals(listOf(replacementDefault.id), categories.categoryIds(user, mangaId))
    }

    private fun createFixture(): PostgresFixture =
        transaction(database) {
            val adminId =
                UserTable.insertAndGetId {
                    it[normalizedUsername] = "admin"
                    it[passwordHash] = "hash"
                    it[role] = UserRole.ADMIN
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = 1L
                    it[updatedAt] = 1L
                }
            val otherUserId =
                UserTable.insertAndGetId {
                    it[normalizedUsername] = "other-user"
                    it[passwordHash] = "hash"
                    it[role] = UserRole.USER
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = 1L
                    it[updatedAt] = 1L
                }
            val mangaId =
                MangaTable.insertAndGetId {
                    it[url] = "postgres-library"
                    it[title] = "PostgreSQL Library"
                    it[sourceReference] = 1L
                    it[inLibrary] = true
                    it[inLibraryAt] = 123L
                    it[memo] = "{}"
                }
            ChapterTable.insertAndGetId {
                it[url] = "postgres-chapter"
                it[name] = "PostgreSQL Chapter"
                it[sourceOrder] = 1
                it[manga] = mangaId
                it[isRead] = false
                it[lastReadAt] = 456L
                it[memo] = "{}"
            }
            val zeroPageChapterId =
                ChapterTable.insertAndGetId {
                    it[url] = "zero-page"
                    it[name] = "Zero Page"
                    it[sourceOrder] = 2
                    it[manga] = mangaId
                    it[memo] = "{}"
                }
            val negativePageChapterId =
                ChapterTable.insertAndGetId {
                    it[url] = "negative-page"
                    it[name] = "Negative Page"
                    it[sourceOrder] = 3
                    it[manga] = mangaId
                    it[memo] = "{}"
                }
            val legacyCategoryId =
                CategoryTable.insertAndGetId {
                    it[name] = "PostgreSQL"
                    it[order] = 2
                    it[includeInUpdate] = 1
                    it[includeInDownload] = 2
                    it[uid] = 100L
                }
            CategoryMangaTable.insert {
                it[category] = legacyCategoryId
                it[manga] = mangaId
            }

            PostgresFixture(adminId, otherUserId, mangaId, zeroPageChapterId, negativePageChapterId)
        }

    private fun concurrentMigrationResults(): List<LegacyUserStateMigrationResult> {
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        return try {
            List(2) {
                executor.submit<LegacyUserStateMigrationResult> {
                    ready.countDown()
                    start.await()
                    LegacyUserStateMigrator(database).migrate()
                }
            }.also {
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
            }.map { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun PostgresFixture.migratedCategoryId(): Int =
        transaction(database) {
            UserCategoryTable.selectAll().single { it[UserCategoryTable.name] == "PostgreSQL" }[UserCategoryTable.id]
        }

    private data class PostgresFixture(
        val adminId: EntityID<Int>,
        val otherUserId: EntityID<Int>,
        val mangaId: EntityID<Int>,
        val zeroPageChapterId: EntityID<Int>,
        val negativePageChapterId: EntityID<Int>,
    )
}
