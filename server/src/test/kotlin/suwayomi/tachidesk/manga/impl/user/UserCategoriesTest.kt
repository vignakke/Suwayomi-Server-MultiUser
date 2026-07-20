package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.model.dataclass.IncludeOrExclude
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryMetaTable
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserMangaTable
import suwayomi.tachidesk.manga.model.table.UserVirtualCategoryMetaTable
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UserCategoriesTest : ApplicationTest() {
    private lateinit var database: Database
    private lateinit var categories: UserCategories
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
            alice = createUser("alice")
            bob = createUser("bob")
            mangaIds = listOf(createManga("first"), createManga("second"))
        }
        categories = UserCategories(database)
    }

    @Test
    fun `definitions metadata and memberships are isolated by authenticated user`() {
        val aliceReading = categories.create(alice, "Reading", default = true)
        val bobReading = categories.create(bob, "Reading", default = true)

        assertEquals(aliceReading.id, bobReading.id)
        categories.setMetas(alice, mapOf(aliceReading.id to mapOf("sortBy" to "TITLE")))
        categories.setMetas(bob, mapOf(bobReading.id to mapOf("sortBy" to "UNREAD")))
        UserLibrary(database).add(alice, mangaIds)
        UserLibrary(database).add(bob, listOf(mangaIds[1]))
        categories.updateMangaCategories(alice, mangaIds, MangaCategoryPatch(addToCategories = listOf(aliceReading.id)))
        categories.updateMangaCategories(bob, listOf(mangaIds[1]), MangaCategoryPatch(addToCategories = listOf(bobReading.id)))

        assertEquals("TITLE", categories.metas(alice, listOf(aliceReading.id)).single().value)
        assertEquals("UNREAD", categories.metas(bob, listOf(bobReading.id)).single().value)
        assertEquals(mangaIds, categories.mangaIds(alice, aliceReading.id))
        assertEquals(listOf(mangaIds[1]), categories.mangaIds(bob, bobReading.id))
        assertEquals(listOf(aliceReading.id), categories.categoryIds(alice, mangaIds[0]))
        assertEquals(emptyList<Int>(), categories.categoryIds(bob, mangaIds[0]))
    }

    @Test
    fun `foreign category ids are not visible or mutable`() {
        val aliceCategory = categories.create(alice, "Alice only")
        val bobCategory = categories.create(bob, "Bob first")
        val bobForeignId = categories.create(bob, "Bob only").id
        assertEquals(aliceCategory.id, bobCategory.id)

        assertNull(categories.get(alice, bobForeignId))
        assertEquals(emptyList<UserCategory>(), categories.update(alice, listOf(bobForeignId), UserCategoryPatch(name = "stolen")))
        assertNull(categories.delete(alice, bobForeignId))
        assertThrows(IllegalArgumentException::class.java) {
            categories.updateMangaCategories(alice, mangaIds, MangaCategoryPatch(addToCategories = listOf(bobForeignId)))
        }

        assertEquals("Bob only", categories.get(bob, bobForeignId)?.name)
        assertEquals(emptyList<Int>(), categories.categoryIds(alice, mangaIds[0]))
        assertEquals(2, categories.list(bob).count { it.id != UserCategories.DEFAULT_CATEGORY_ID })
    }

    @Test
    fun `default and ordering are deterministic under concurrent create reorder and delete`() {
        val first = categories.create(alice, "First", default = true)
        val second = categories.create(alice, "Second")
        val ready = CountDownLatch(3)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(3)
        try {
            val operations =
                listOf(
                    executor.submit {
                        ready.countDown()
                        start.await()
                        categories.create(alice, "Third", order = 1, default = true)
                    },
                    executor.submit {
                        ready.countDown()
                        start.await()
                        categories.reorder(alice, second.id, 1)
                    },
                    executor.submit {
                        ready.countDown()
                        start.await()
                        categories.delete(alice, first.id)
                    },
                )
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            operations.forEach { it.get(15, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        val result = categories.list(alice)
        assertEquals(listOf(0, 1, 2), result.map { it.order })
        assertEquals(1, result.count { it.default })
        assertTrue(result.single { it.default }.name in setOf("Default", "Third"))
        assertFalse(result.any { it.name == "First" })
    }

    @Test
    fun `category settings can be updated without changing another user`() {
        val aliceCategory = categories.create(alice, "Settings")
        val bobCategory = categories.create(bob, "Settings")

        categories.update(
            alice,
            listOf(aliceCategory.id),
            UserCategoryPatch(
                includeInUpdate = IncludeOrExclude.INCLUDE,
                includeInDownload = IncludeOrExclude.EXCLUDE,
            ),
        )

        assertEquals(IncludeOrExclude.INCLUDE, categories.get(alice, aliceCategory.id)?.includeInUpdate)
        assertEquals(IncludeOrExclude.EXCLUDE, categories.get(alice, aliceCategory.id)?.includeInDownload)
        assertEquals(IncludeOrExclude.UNSET, categories.get(bob, bobCategory.id)?.includeInUpdate)
        assertEquals(IncludeOrExclude.UNSET, categories.get(bob, bobCategory.id)?.includeInDownload)
    }

    @Test
    fun `category zero is virtual and means own uncategorized library manga`() {
        val aliceCategory = categories.create(alice, "Alice")
        categories.create(bob, "Bob")
        transaction(database) {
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
        categories.updateMangaCategories(
            alice,
            listOf(mangaIds[0]),
            MangaCategoryPatch(addToCategories = listOf(aliceCategory.id)),
        )

        assertEquals(listOf(aliceCategory.id), categories.categoryIds(alice, mangaIds[0]))
        assertEquals(listOf(UserCategories.DEFAULT_CATEGORY_ID), categories.categoryIds(bob, mangaIds[0]))
        assertEquals(listOf(mangaIds[1]), categories.mangaIds(alice, UserCategories.DEFAULT_CATEGORY_ID))
        assertEquals(mangaIds, categories.mangaIds(bob, UserCategories.DEFAULT_CATEGORY_ID))
        transaction(database) {
            assertFalse(UserCategoryTable.selectAll().any { it[UserCategoryTable.id] == UserCategories.DEFAULT_CATEGORY_ID })
        }
    }

    @Test
    fun `category assignment validates tenant library membership before insert`() {
        val category = categories.create(alice, "Reading")

        val error =
            assertThrows(IllegalArgumentException::class.java) {
                categories.updateMangaCategories(
                    alice,
                    listOf(mangaIds.first()),
                    MangaCategoryPatch(addToCategories = listOf(category.id)),
                )
            }

        assertEquals("Manga must belong to the user's library", error.message)
    }

    @Test
    fun `adding library manga assigns the owners real default category or virtual fallback`() {
        val aliceDefault = categories.create(alice, "Automatic", default = true)
        categories.create(bob, "Not default")
        val library = UserLibrary(database)

        library.add(alice, listOf(mangaIds[0]))
        library.add(bob, listOf(mangaIds[1]))

        assertEquals(listOf(aliceDefault.id), categories.categoryIds(alice, mangaIds[0]))
        assertEquals(listOf(UserCategories.DEFAULT_CATEGORY_ID), categories.categoryIds(bob, mangaIds[1]))
    }

    @Test
    fun `library insertion waits for concurrent default replacement`() {
        val originalDefault = categories.create(alice, "Original", default = true)
        val replacementDefault = categories.create(alice, "Replacement")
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
                            .where { UserTable.id eq alice.id }
                            .forUpdate()
                            .single()
                        replacementLocked.countDown()
                        replaceDefault.await()
                        UserCategoryTable.update({ UserCategoryTable.user eq alice.id }) {
                            it[isDefault] = false
                            it[defaultMarker] = null
                        }
                        UserCategoryTable.update({
                            (UserCategoryTable.user eq alice.id) and (UserCategoryTable.id eq replacementDefault.id)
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
                    UserLibrary(database).add(alice, listOf(mangaIds.first()))
                    insertionFinished.countDown()
                }
            assertTrue(insertionStarted.await(5, TimeUnit.SECONDS))
            assertFalse(insertionFinished.await(200, TimeUnit.MILLISECONDS))
            replaceDefault.countDown()
            replacement.get(5, TimeUnit.SECONDS)
            insertion.get(5, TimeUnit.SECONDS)
        } finally {
            replaceDefault.countDown()
            executor.shutdownNow()
        }

        assertEquals(listOf(replacementDefault.id), categories.categoryIds(alice, mangaIds.first()))
        assertFalse(categories.categoryIds(alice, mangaIds.first()).contains(originalDefault.id))
    }

    @Test
    fun `virtual metadata is separate from real metadata and orphan ids are rejected`() {
        val real = categories.create(alice, "Real")

        categories.setMetas(
            alice,
            mapOf(
                UserCategories.DEFAULT_CATEGORY_ID to mapOf("sortBy" to "UNREAD"),
                real.id to mapOf("sortBy" to "TITLE"),
            ),
        )

        assertEquals(
            mapOf(UserCategories.DEFAULT_CATEGORY_ID to "UNREAD", real.id to "TITLE"),
            categories.metas(alice, listOf(UserCategories.DEFAULT_CATEGORY_ID, real.id)).associate { it.categoryId to it.value },
        )
        transaction(database) {
            assertEquals(1, UserVirtualCategoryMetaTable.selectAll().count())
            assertEquals(1, UserCategoryMetaTable.selectAll().count())
        }
        assertThrows(IllegalArgumentException::class.java) {
            categories.setMetas(alice, mapOf(Int.MAX_VALUE to mapOf("sortBy" to "INVALID")))
        }
    }

    @Test
    fun `bulk default update selects one category and virtual default is fallback`() {
        val first = categories.create(alice, "First")
        val second = categories.create(alice, "Second")

        categories.update(alice, listOf(first.id, second.id), UserCategoryPatch(default = true))

        assertEquals(listOf(second.id), categories.list(alice).filter { it.default }.map { it.id })
        categories.update(alice, listOf(second.id), UserCategoryPatch(default = false))
        assertEquals(listOf(UserCategories.DEFAULT_CATEGORY_ID), categories.list(alice).filter { it.default }.map { it.id })
    }

    private fun createUser(username: String): AuthenticatedUser {
        val id =
            UserTable.insertAndGetId {
                it[normalizedUsername] = username
                it[passwordHash] = "hash"
                it[role] = UserRole.USER
                it[status] = UserStatus.ENABLED
                it[createdAt] = 1L
                it[updatedAt] = 1L
            }
        return AuthenticatedUser(id.value, UserRole.USER, "$username-session")
    }

    private fun createManga(urlValue: String): Int =
        MangaTable
            .insertAndGetId {
                it[url] = urlValue
                it[title] = urlValue
                it[sourceReference] = 1L
                it[memo] = "{}"
            }.value
}
