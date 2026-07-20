package suwayomi.tachidesk.manga.impl.backup.proto.handlers

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.impl.Category
import suwayomi.tachidesk.manga.impl.Category.modifyCategoriesMetas
import suwayomi.tachidesk.manga.impl.backup.BackupFlags
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupCategory
import suwayomi.tachidesk.manga.impl.legacyCategoryWriteDisabled
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.manga.model.table.toDataClass
import suwayomi.tachidesk.server.database.dbTransaction

object BackupCategoryHandler {
    fun backup(flags: BackupFlags): List<BackupCategory> =
        dbTransaction {
            val categories =
                CategoryTable
                    .selectAll()
                    .orderBy(CategoryTable.order to SortOrder.ASC)
                    .map { CategoryTable.toDataClass(it) }

            val categoryToMeta =
                if (flags.includeClientData) {
                    Category.getCategoriesMetaMaps(categories.map { it.id })
                } else {
                    emptyMap()
                }

            categories.map {
                BackupCategory(
                    it.name,
                    it.order,
                    0, // not supported in Tachidesk
                    it.version,
                    it.uid,
                    it.lastModifiedAt,
                ).apply {
                    this.meta = categoryToMeta[it.id] ?: emptyMap()
                }
            }
        }

    fun restore(backupCategories: List<BackupCategory>): Map<Int, Int> = legacyCategoryWriteDisabled()
}
