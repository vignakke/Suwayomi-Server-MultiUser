package suwayomi.tachidesk.manga.model.table

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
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
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.server.database.databaseUp
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import java.util.UUID

class MultiUserStateSchemaTest : ApplicationTest() {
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
    fun `library and chapter state are unique per user and use legacy defaults`() =
        transaction(database) {
            val userId = createUser("alice")
            val mangaId = createManga("manga")
            val chapterId = createChapter(mangaId, "chapter")

            UserMangaTable.insert {
                it[user] = userId
                it[manga] = mangaId
            }
            val library = UserMangaTable.selectAll().single()
            assertEquals(0L, library[UserMangaTable.inLibraryAt])
            assertEquals(0L, library[UserMangaTable.createdAt])
            assertThrows(ExposedSQLException::class.java) {
                UserMangaTable.insert {
                    it[user] = userId
                    it[manga] = mangaId
                }
            }

            UserChapterStateTable.insert {
                it[user] = userId
                it[chapter] = chapterId
            }
            val state = UserChapterStateTable.selectAll().single()
            assertFalse(state[UserChapterStateTable.isRead])
            assertFalse(state[UserChapterStateTable.isBookmarked])
            assertEquals(0, state[UserChapterStateTable.lastPageRead])
            assertEquals(0L, state[UserChapterStateTable.lastReadAt])
            assertEquals(0L, state[UserChapterStateTable.updatedAt])
            assertThrows(ExposedSQLException::class.java) {
                UserChapterStateTable.insert {
                    it[user] = userId
                    it[chapter] = chapterId
                }
            }
            Unit
        }

    @Test
    fun `personal tables expose indexes for library history ordering and joins`() {
        assertTrue(UserMangaTable.indices.any { it.columns == listOf(UserMangaTable.user, UserMangaTable.inLibraryAt) })
        assertTrue(
            UserChapterStateTable.indices.any {
                it.columns == listOf(UserChapterStateTable.user, UserChapterStateTable.lastReadAt)
            },
        )
        assertTrue(UserChapterStateTable.indices.any { it.columns == listOf(UserChapterStateTable.chapter) })
        assertTrue(UserCategoryTable.indices.any { it.columns == listOf(UserCategoryTable.user, UserCategoryTable.order) })
        assertTrue(UserCategoryMangaTable.indices.any { it.columns == listOf(UserCategoryMangaTable.manga) })
    }

    @Test
    fun `M0061 chapter state accepts zero page and rejects negative page`() =
        transaction(database) {
            assertPageConstraint()
        }

    @Test
    fun `runtime chapter state schema accepts zero page and rejects negative page`() =
        transaction(database) {
            SchemaUtils.drop(UserChapterStateTable)
            SchemaUtils.create(UserChapterStateTable)

            assertPageConstraint()
        }

    @Test
    fun `deleting user cascades personal state and retains catalog rows`() =
        transaction(database) {
            val userId = createUser("alice")
            val mangaId = createManga("manga")
            val chapterId = createChapter(mangaId, "chapter")
            val categoryId = createUserCategory(userId, "Reading", 1)
            UserMangaTable.insert {
                it[user] = userId
                it[manga] = mangaId
            }
            UserChapterStateTable.insert {
                it[user] = userId
                it[chapter] = chapterId
            }
            UserCategoryMangaTable.insert {
                it[user] = userId
                it[category] = categoryId
                it[manga] = mangaId
            }
            UserCategoryMetaTable.insert {
                it[user] = userId
                it[category] = categoryId
                it[key] = "sortBy"
                it[value] = "TITLE"
            }

            UserTable.deleteWhere { UserTable.id eq userId }

            assertEquals(0, UserMangaTable.selectAll().count())
            assertEquals(0, UserChapterStateTable.selectAll().count())
            assertEquals(0, UserCategoryTable.selectAll().count())
            assertEquals(0, UserCategoryMangaTable.selectAll().count())
            assertEquals(0, UserCategoryMetaTable.selectAll().count())
            assertEquals(1, MangaTable.selectAll().count())
            assertEquals(1, ChapterTable.selectAll().count())
        }

    @Test
    fun `category names and memberships are unique within their owner`() =
        transaction(database) {
            val aliceId = createUser("alice")
            val bobId = createUser("bob")
            val mangaId = createManga("manga")
            val aliceCategory = createUserCategory(aliceId, "Reading", 1)
            val alicePrivateCategory = createUserCategory(aliceId, "Private", 2)
            createUserCategory(bobId, "Reading", 1)

            assertThrows(ExposedSQLException::class.java) {
                createUserCategory(aliceId, "Reading", 3)
            }
            assertThrows(ExposedSQLException::class.java) {
                UserCategoryMangaTable.insert {
                    it[user] = bobId
                    it[category] = alicePrivateCategory
                    it[manga] = mangaId
                }
            }

            UserMangaTable.insert {
                it[user] = aliceId
                it[manga] = mangaId
            }
            UserCategoryMangaTable.insert {
                it[user] = aliceId
                it[category] = aliceCategory
                it[manga] = mangaId
            }
            assertThrows(ExposedSQLException::class.java) {
                UserCategoryMangaTable.insert {
                    it[user] = aliceId
                    it[category] = aliceCategory
                    it[manga] = mangaId
                }
            }
            Unit
        }

    @Test
    fun `category membership requires the owners library row and cascades when it is removed`() =
        transaction(database) {
            val aliceId = createUser("membership-alice")
            val bobId = createUser("membership-bob")
            val mangaId = createManga("membership-manga")
            val categoryId = createUserCategory(aliceId, "Reading", 1)

            UserMangaTable.insert {
                it[user] = bobId
                it[manga] = mangaId
            }

            assertThrows(ExposedSQLException::class.java) {
                UserCategoryMangaTable.insert {
                    it[user] = aliceId
                    it[category] = categoryId
                    it[manga] = mangaId
                }
            }

            UserMangaTable.insert {
                it[user] = aliceId
                it[manga] = mangaId
            }
            UserCategoryMangaTable.insert {
                it[user] = aliceId
                it[category] = categoryId
                it[manga] = mangaId
            }

            UserMangaTable.deleteWhere { (UserMangaTable.user eq aliceId) and (UserMangaTable.manga eq mangaId) }

            assertEquals(0, UserCategoryMangaTable.selectAll().count())
            assertEquals(1, UserMangaTable.selectAll().count())
        }

    @Test
    fun `real and virtual category metadata have separate constrained tables`() =
        transaction(database) {
            val userId = createUser("metadata-owner")
            val categoryId = createUserCategory(userId, "Real", 1)

            UserCategoryMetaTable.insert {
                it[user] = userId
                it[category] = categoryId
                it[key] = "sortBy"
                it[value] = "TITLE"
            }
            assertThrows(ExposedSQLException::class.java) {
                UserCategoryMetaTable.insert {
                    it[user] = userId
                    it[category] = UserCategories.DEFAULT_CATEGORY_ID
                    it[key] = "sortBy"
                    it[value] = "UNREAD"
                }
            }
            assertThrows(ExposedSQLException::class.java) {
                UserCategoryMetaTable.insert {
                    it[user] = userId
                    it[category] = Int.MAX_VALUE
                    it[key] = "sortBy"
                    it[value] = "UNREAD"
                }
            }

            UserVirtualCategoryMetaTable.insert {
                it[user] = userId
                it[key] = "sortBy"
                it[value] = "UNREAD"
            }
            assertEquals(1, UserVirtualCategoryMetaTable.selectAll().count())
        }

    private fun createUser(username: String): EntityID<Int> =
        UserTable.insertAndGetId {
            it[normalizedUsername] = username
            it[passwordHash] = "hash"
            it[role] = UserRole.USER
            it[status] = UserStatus.ENABLED
            it[createdAt] = 1L
            it[updatedAt] = 1L
        }

    private fun createManga(urlValue: String): EntityID<Int> =
        MangaTable.insertAndGetId {
            it[url] = urlValue
            it[title] = urlValue
            it[sourceReference] = 1L
            it[memo] = "{}"
        }

    private fun createChapter(
        mangaId: EntityID<Int>,
        urlValue: String,
    ): EntityID<Int> =
        ChapterTable.insertAndGetId {
            it[url] = urlValue
            it[name] = urlValue
            it[sourceOrder] = 1
            it[manga] = mangaId
            it[memo] = "{}"
        }

    private fun createUserCategory(
        userId: EntityID<Int>,
        categoryName: String,
        sortOrder: Int,
    ): Int =
        sortOrder.also { categoryId ->
            UserCategoryTable.insert {
                it[user] = userId
                it[id] = categoryId
                it[name] = categoryName
                it[order] = sortOrder
            }
        }

    private fun assertPageConstraint() {
        val userId = createUser("page-constraint")
        val mangaId = createManga("page-constraint")
        val zeroChapterId = createChapter(mangaId, "zero-page")
        val negativeChapterId = createChapter(mangaId, "negative-page")

        UserChapterStateTable.insert {
            it[user] = userId
            it[chapter] = zeroChapterId
            it[lastPageRead] = 0
        }
        assertThrows(ExposedSQLException::class.java) {
            UserChapterStateTable.insert {
                it[user] = userId
                it[chapter] = negativeChapterId
                it[lastPageRead] = -1
            }
        }
    }
}
