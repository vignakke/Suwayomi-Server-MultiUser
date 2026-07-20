package suwayomi.tachidesk.server.database.migration

import de.neonew.exposed.migrations.helpers.AddTableMigration
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable

@Suppress("ClassName", "unused")
class M0063_UserSourceState : AddTableMigration() {
    private class UserTable : IntIdTable("user_account")

    private class UserSourceStateTable(
        userTable: UserTable,
    ) : Table("user_source_state") {
        val user = reference("user_id", userTable, ReferenceOption.CASCADE)
        val lastUsedSource = long("last_used_source_id").nullable()

        override val primaryKey = PrimaryKey(user)
    }

    override val tables: Array<Table>
        get() = arrayOf(UserSourceStateTable(UserTable()))
}
