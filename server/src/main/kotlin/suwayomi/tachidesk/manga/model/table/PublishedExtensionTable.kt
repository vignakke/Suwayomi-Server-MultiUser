package suwayomi.tachidesk.manga.model.table

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import suwayomi.tachidesk.server.user.model.table.UserTable

object PublishedExtensionTable : Table("published_extension") {
    val extension = reference("extension_id", ExtensionTable, ReferenceOption.CASCADE)
    val publishedAt = long("published_at")
    val publishedBy = reference("published_by", UserTable, ReferenceOption.RESTRICT)

    override val primaryKey = PrimaryKey(extension)
}
