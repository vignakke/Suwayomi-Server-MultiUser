package suwayomi.tachidesk.manga.impl

class LegacyCategoryWriteDisabledException :
    UnsupportedOperationException(
        "Legacy category state is read-only after multi-user migration",
    )

internal fun legacyCategoryWriteDisabled(): Nothing = throw LegacyCategoryWriteDisabledException()
