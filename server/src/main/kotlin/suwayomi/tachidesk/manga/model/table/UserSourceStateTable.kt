package suwayomi.tachidesk.manga.model.table

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import suwayomi.tachidesk.server.user.model.table.UserTable

object UserSourceStateTable : Table("user_source_state") {
    val user = reference("user_id", UserTable, ReferenceOption.CASCADE)
    val lastUsedSource = long("last_used_source_id").nullable()

    override val primaryKey = PrimaryKey(user)
}
