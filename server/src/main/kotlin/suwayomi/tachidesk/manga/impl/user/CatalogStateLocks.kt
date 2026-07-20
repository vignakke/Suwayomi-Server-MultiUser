package suwayomi.tachidesk.manga.impl.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import java.util.concurrent.locks.ReentrantLock

internal object CatalogStateLocks {
    private const val STRIPE_COUNT = 1 shl 10
    private const val STRIPE_MASK = STRIPE_COUNT - 1
    private val mangaLocks = Array(STRIPE_COUNT) { ReentrantLock() }
    private val chapterLocks = Array(STRIPE_COUNT) { ReentrantLock() }

    /** Lock order is ascending manga stripe, then ascending chapter stripe. */
    fun <T> withLocks(
        mangaIds: Collection<Int>,
        chapterIds: Collection<Int>,
        block: () -> T,
    ): T {
        val locks =
            mangaIds
                .map(::stripeIndex)
                .distinct()
                .sorted()
                .map(mangaLocks::get) +
                chapterIds
                    .map(::stripeIndex)
                    .distinct()
                    .sorted()
                    .map(chapterLocks::get)
        locks.forEach(ReentrantLock::lock)
        return try {
            block()
        } finally {
            locks.asReversed().forEach(ReentrantLock::unlock)
        }
    }

    private fun stripeIndex(id: Int): Int = (id xor (id ushr 16)) and STRIPE_MASK
}
