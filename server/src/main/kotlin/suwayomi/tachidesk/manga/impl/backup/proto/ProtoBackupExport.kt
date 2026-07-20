package suwayomi.tachidesk.manga.impl.backup.proto

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import suwayomi.tachidesk.manga.impl.backup.BackupFlags
import java.io.InputStream

object ProtoBackupExport : ProtoBackupBase() {
    fun createBackup(
        @Suppress("UNUSED_PARAMETER") flags: BackupFlags,
    ): InputStream = throw UnsupportedOperationException("Legacy backup export is unavailable in multi-user mode")
}
