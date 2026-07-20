package suwayomi.tachidesk.manga.model.table

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import suwayomi.tachidesk.manga.model.dataclass.IncludeOrExclude
import suwayomi.tachidesk.server.user.model.table.UserTable

object UserDefaultCategoryTable : Table("user_default_category") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val includeInUpdate = integer("include_in_update").default(IncludeOrExclude.EXCLUDE.value)
    val includeInDownload = integer("include_in_download").default(IncludeOrExclude.UNSET.value)

    override val primaryKey = PrimaryKey(user)
}
