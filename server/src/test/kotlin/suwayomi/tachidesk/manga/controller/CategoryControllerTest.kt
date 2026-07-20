package suwayomi.tachidesk.manga.controller

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.impl.Category
import suwayomi.tachidesk.manga.impl.LegacyCategoryWriteDisabledException
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.clearTables

class CategoryControllerTest : ApplicationTest() {
    @Test
    fun categoryReorder() {
        clearTables(
            CategoryTable,
        )
        assertThrows(LegacyCategoryWriteDisabledException::class.java) { Category.createCategory("foo") }
        assertEquals(0, Category.getCategoryList().size)
    }

    @AfterEach
    internal fun tearDown() {
        clearTables(
            CategoryTable,
        )
    }
}
