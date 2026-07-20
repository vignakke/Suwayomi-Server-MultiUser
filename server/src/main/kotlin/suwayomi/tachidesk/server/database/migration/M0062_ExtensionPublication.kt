package suwayomi.tachidesk.server.database.migration

import de.neonew.exposed.migrations.helpers.AddTableMigration
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable

@Suppress("ClassName", "unused")
class M0062_ExtensionPublication : AddTableMigration() {
    private class ExtensionTable : IntIdTable("extension")

    private class UserTable : IntIdTable("user_account")

    private class PublishedExtensionTable(
        extensionTable: ExtensionTable,
        userTable: UserTable,
    ) : Table("published_extension") {
        val extension = reference("extension_id", extensionTable, ReferenceOption.CASCADE)
        val publishedAt = long("published_at")
        val publishedBy = reference("published_by", userTable, ReferenceOption.RESTRICT)

        override val primaryKey = PrimaryKey(extension)
    }

    override val tables: Array<Table>
        get() = arrayOf(PublishedExtensionTable(ExtensionTable(), UserTable()))
}
