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
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.graphql.types.ExtensionType
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.SourceTable
import suwayomi.tachidesk.server.JavalinSetup.future
import suwayomi.tachidesk.server.user.ExtensionAccessPolicy

class ExtensionDataLoader : KotlinDataLoader<String, ExtensionType> {
    override val dataLoaderName = "ExtensionDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<String, ExtensionType> =
        DataLoaderFactory.newDataLoader { ids ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val query = ExtensionTable.selectAll().where { ExtensionTable.pkgName inList ids }
                    ExtensionAccessPolicy.extensionAccess(graphQLContext.authenticatedUser())?.let { access -> query.andWhere { access } }
                    val extensions =
                        query
                            .map { ExtensionType(it) }
                            .associateBy { it.pkgName }
                    ids.map { extensions[it] }
                }
            }
        }
}

class ExtensionForSourceDataLoader : KotlinDataLoader<Long, ExtensionType> {
    override val dataLoaderName = "ExtensionForSourceDataLoader"

    override fun getDataLoader(graphQLContext: GraphQLContext): DataLoader<Long, ExtensionType> =
        DataLoaderFactory.newDataLoader { ids ->
            future {
                transaction {
                    addLogger(Slf4jSqlDebugLogger)
                    val query =
                        ExtensionTable
                            .innerJoin(SourceTable)
                            .selectAll()
                            .where { SourceTable.id inList ids }
                    ExtensionAccessPolicy.sourceAccess(graphQLContext.authenticatedUser())?.let { access -> query.andWhere { access } }
                    val extensions =
                        query
                            .toList()
                            .map { Triple(it[SourceTable.id].value, it[ExtensionTable.pkgName], it) }
                            .let { triples ->
                                val sources =
                                    buildMap {
                                        triples.forEach {
                                            if (!containsKey(it.second)) {
                                                put(it.second, ExtensionType(it.third))
                                            }
                                        }
                                    }
                                triples.associate {
                                    it.first to sources[it.second]
                                }
                            }
                    ids.map { extensions[it] }
                }
            }
        }
}
