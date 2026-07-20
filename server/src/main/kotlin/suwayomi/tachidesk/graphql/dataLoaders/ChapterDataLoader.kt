/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.dataLoaders

import com.expediagroup.graphql.dataloader.KotlinDataLoader
import graphql.GraphQLContext
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.jetbrains.exposed.v1.core.Slf4jSqlDebugLogger
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.types.ChapterNodeList
import suwayomi.tachidesk.graphql.types.ChapterNodeList.Companion.toNodeList
import suwayomi.tachidesk.graphql.types.ChapterType
import suwayomi.tachidesk.graphql.types.toChapterTypes
import suwayomi.tachidesk.manga.impl.user.UserChapterState
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.server.JavalinSetup.future
import suwayomi.tachidesk.server.user.ExtensionAccessPolicy

class ChapterDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "ChapterDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val byKey = mutableMapOf<PersonalDataLoaderKey<Int>, ChapterType>()
                    keys.groupBy { it.user }.forEach { (user, userKeys) ->
                        val query = ChapterTable.selectAll().where { ChapterTable.id inList userKeys.map { it.value } }
                        ExtensionAccessPolicy.chapterAccess(user)?.let { access -> query.andWhere { access } }
                        query
                            .toList()
                            .toChapterTypes(user)
                            .associateBy { it.id }
                            .let { chapters -> userKeys.forEach { key -> chapters[key.value]?.let { byKey[key] = it } } }
                    }
                    keys.map(byKey::get)
                }
            }
        }
}

class ChaptersForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterNodeList> {
    override val dataLoaderName = "ChaptersForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterNodeList> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val byKey = mutableMapOf<PersonalDataLoaderKey<Int>, ChapterNodeList>()
                    keys.groupBy { it.user }.forEach { (user, userKeys) ->
                        val query = ChapterTable.selectAll().where { ChapterTable.manga inList userKeys.map { it.value } }
                        ExtensionAccessPolicy.chapterAccess(user)?.let { access -> query.andWhere { access } }
                        query
                            .toList()
                            .toChapterTypes(user)
                            .groupBy { it.mangaId }
                            .let { chapters -> userKeys.forEach { key -> byKey[key] = chapters[key.value].orEmpty().toNodeList() } }
                    }
                    keys.map { byKey.getValue(it) }
                }
            }
        }
}

class DownloadedChapterCountForMangaDataLoader : KotlinDataLoader<Int, Int> {
    override val dataLoaderName = "DownloadedChapterCountForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<Int, Int> =
        DataLoaderFactory.newDataLoader { ids ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val downloadedChapterCountByMangaId =
                        ChapterTable
                            .select(ChapterTable.manga, ChapterTable.isDownloaded.count())
                            .where {
                                (ChapterTable.manga inList ids) and
                                    (ChapterTable.isDownloaded eq true)
                            }.groupBy(ChapterTable.manga)
                            .associate { it[ChapterTable.manga].value to it[ChapterTable.isDownloaded.count()] }
                    ids.map { downloadedChapterCountByMangaId[it]?.toInt() ?: 0 }
                }
            }
        }
}

class UnreadChapterCountForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, Int> {
    override val dataLoaderName = "UnreadChapterCountForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, Int> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val byKey = mutableMapOf<PersonalDataLoaderKey<Int>, Int>()
                    keys.groupBy { it.user }.forEach { (user, userKeys) ->
                        val chaptersByManga =
                            ChapterTable
                                .select(ChapterTable.id, ChapterTable.manga)
                                .where { ChapterTable.manga inList userKeys.map { it.value } }
                                .toList()
                                .groupBy { it[ChapterTable.manga].value }
                        val states = UserChapterState().get(user, chaptersByManga.values.flatten().map { it[ChapterTable.id].value })
                        userKeys.forEach { key ->
                            byKey[key] =
                                chaptersByManga[key.value]
                                    .orEmpty()
                                    .count { row -> states.getValue(row[ChapterTable.id].value).isRead.not() }
                        }
                    }
                    keys.map { byKey.getValue(it) }
                }
            }
        }
}

class BookmarkedChapterCountForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, Int> {
    override val dataLoaderName = "BookmarkedChapterCountForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, Int> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val byKey = mutableMapOf<PersonalDataLoaderKey<Int>, Int>()
                    keys.groupBy { it.user }.forEach { (user, userKeys) ->
                        val chaptersByManga =
                            ChapterTable
                                .select(ChapterTable.id, ChapterTable.manga)
                                .where { ChapterTable.manga inList userKeys.map { it.value } }
                                .toList()
                                .groupBy { it[ChapterTable.manga].value }
                        val states = UserChapterState().get(user, chaptersByManga.values.flatten().map { it[ChapterTable.id].value })
                        userKeys.forEach { key ->
                            byKey[key] =
                                chaptersByManga[key.value]
                                    .orEmpty()
                                    .count { row -> states.getValue(row[ChapterTable.id].value).isBookmarked }
                        }
                    }
                    keys.map { byKey.getValue(it) }
                }
            }
        }
}

class HasDuplicateChaptersForMangaDataLoader : KotlinDataLoader<Int, Boolean> {
    override val dataLoaderName = "HasDuplicateChaptersForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<Int, Boolean> =
        DataLoaderFactory.newDataLoader { ids ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val duplicatedChapterCountByMangaId =
                        ChapterTable
                            .select(ChapterTable.manga, ChapterTable.chapter_number, ChapterTable.chapter_number.count())
                            .where {
                                (
                                    ChapterTable.manga inList
                                        ids
                                ) and
                                    (ChapterTable.chapter_number greaterEq 0f)
                            }.groupBy(ChapterTable.manga, ChapterTable.chapter_number)
                            .having { ChapterTable.chapter_number.count() greater 1 }
                            .associate { it[ChapterTable.manga].value to it[ChapterTable.chapter_number.count()] }

                    ids.map { duplicatedChapterCountByMangaId.contains(it) }
                }
            }
        }
}

class LastReadChapterForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "LastReadChapterForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                loadChapterAggregates(keys) { chapters -> chapters.filter { it.lastReadAt > 0 }.maxByOrNull { it.lastReadAt } }
            }
        }
}

class LatestReadChapterForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "LatestReadChapterForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                loadChapterAggregates(keys) { chapters -> chapters.filter(ChapterType::isRead).maxByOrNull { it.sourceOrder } }
            }
        }
}

class LatestFetchedChapterForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "LatestFetchedChapterForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                loadChapterAggregates(keys) { chapters ->
                    chapters.maxWithOrNull(compareBy<ChapterType> { it.fetchedAt }.thenBy { it.sourceOrder })
                }
            }
        }
}

class LatestUploadedChapterForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "LatestUploadedChapterForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                loadChapterAggregates(keys) { chapters ->
                    chapters.maxWithOrNull(compareBy<ChapterType> { it.uploadDate }.thenBy { it.sourceOrder })
                }
            }
        }
}

class FirstUnreadChapterForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "FirstUnreadChapterForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                loadChapterAggregates(keys) { chapters -> chapters.filterNot(ChapterType::isRead).minByOrNull { it.sourceOrder } }
            }
        }
}

class HighestNumberedChapterForMangaDataLoader : KotlinDataLoader<PersonalDataLoaderKey<Int>, ChapterType> {
    override val dataLoaderName = "HighestNumberedChapterForMangaDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<PersonalDataLoaderKey<Int>, ChapterType> =
        DataLoaderFactory.newDataLoader { keys ->
            future {
                loadChapterAggregates(keys) { chapters -> chapters.filter { it.chapterNumber > 0f }.maxByOrNull { it.chapterNumber } }
            }
        }
}

private fun loadChapterAggregates(
    keys: List<PersonalDataLoaderKey<Int>>,
    selector: (List<ChapterType>) -> ChapterType?,
): List<ChapterType?> =
    transaction {
        addLogger(Slf4jSqlDebugLogger)
        val byKey =
            keys
                .groupBy { it.user }
                .flatMap { (user, userKeys) ->
                    ChapterTable
                        .selectAll()
                        .where { ChapterTable.manga inList userKeys.map { it.value } }
                        .toList()
                        .toChapterTypes(user)
                        .groupBy { it.mangaId }
                        .let { chapters -> userKeys.map { key -> key to selector(chapters[key.value].orEmpty()) } }
                }.toMap()
        keys.map(byKey::get)
    }
