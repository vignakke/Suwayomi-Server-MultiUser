package suwayomi.tachidesk.graphql.queries

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.queries.CategoryQuery.CategoryFilter
import suwayomi.tachidesk.graphql.queries.filter.BooleanFilter
import suwayomi.tachidesk.graphql.queries.filter.IntFilter
import suwayomi.tachidesk.graphql.queries.filter.StringFilter
import suwayomi.tachidesk.graphql.queries.filter.applyOps
import suwayomi.tachidesk.graphql.types.CategoryType
import suwayomi.tachidesk.manga.impl.user.UserCategories
import suwayomi.tachidesk.manga.model.table.UserCategoryTable
import suwayomi.tachidesk.manga.model.table.UserDefaultCategoryTable
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import java.util.UUID

class CategoryFilterEvaluatorTest {
    private lateinit var database: Database
    private lateinit var user: AuthenticatedUser

    @BeforeEach
    @OptIn(ExperimentalKeywordApi::class)
    fun createFixture() {
        database =
            Database.connect(
                "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
                databaseConfig = DatabaseConfig { preserveKeywordCasing = false },
            )
        transaction(database) {
            SchemaUtils.create(UserTable, UserCategoryTable, UserDefaultCategoryTable)
            val userId =
                UserTable
                    .insertAndGetId {
                        it[normalizedUsername] = "filter-user"
                        it[passwordHash] = "hash"
                        it[role] = UserRole.USER
                        it[status] = UserStatus.ENABLED
                        it[createdAt] = 1L
                        it[updatedAt] = 1L
                    }.value
            user = AuthenticatedUser(userId, UserRole.USER, "filter-session")

            insertCategory(0, 0, "Default", true)
            insertCategory(1, 1, "Alpha_One", false)
            insertCategory(2, 2, "beta%Two", false)
            insertCategory(3, 3, "Gamma", false)
        }
    }

    @Test
    fun `in-memory category filters match canonical SQL for persisted and virtual categories`() {
        val intFilters =
            listOf(
                "isNull true" to IntFilter(isNull = true),
                "isNull false" to IntFilter(isNull = false),
                "equalTo" to IntFilter(equalTo = 0),
                "notEqualTo" to IntFilter(notEqualTo = 0),
                "notEqualToAll" to IntFilter(notEqualToAll = listOf(0, 1)),
                "notEqualToAny" to IntFilter(notEqualToAny = listOf(0, 1)),
                "distinctFrom" to IntFilter(distinctFrom = 0),
                "distinctFromAll" to IntFilter(distinctFromAll = listOf(0, 1)),
                "distinctFromAny" to IntFilter(distinctFromAny = listOf(0, 1)),
                "notDistinctFrom" to IntFilter(notDistinctFrom = 0),
                "in" to IntFilter(`in` = listOf(0, 2)),
                "notIn" to IntFilter(notIn = listOf(0, 2)),
                "lessThan" to IntFilter(lessThan = 2),
                "lessThanOrEqualTo" to IntFilter(lessThanOrEqualTo = 2),
                "greaterThan" to IntFilter(greaterThan = 1),
                "greaterThanOrEqualTo" to IntFilter(greaterThanOrEqualTo = 1),
            )
        val booleanFilters =
            listOf(
                "isNull true" to BooleanFilter(isNull = true),
                "isNull false" to BooleanFilter(isNull = false),
                "equalTo" to BooleanFilter(equalTo = true),
                "notEqualTo" to BooleanFilter(notEqualTo = true),
                "notEqualToAll" to BooleanFilter(notEqualToAll = listOf(true, false)),
                "notEqualToAny" to BooleanFilter(notEqualToAny = listOf(true, false)),
                "distinctFrom" to BooleanFilter(distinctFrom = true),
                "distinctFromAll" to BooleanFilter(distinctFromAll = listOf(true, false)),
                "distinctFromAny" to BooleanFilter(distinctFromAny = listOf(true, false)),
                "notDistinctFrom" to BooleanFilter(notDistinctFrom = true),
                "in" to BooleanFilter(`in` = listOf(true)),
                "notIn" to BooleanFilter(notIn = listOf(true)),
                "lessThan" to BooleanFilter(lessThan = true),
                "lessThanOrEqualTo" to BooleanFilter(lessThanOrEqualTo = false),
                "greaterThan" to BooleanFilter(greaterThan = false),
                "greaterThanOrEqualTo" to BooleanFilter(greaterThanOrEqualTo = true),
            )
        val stringFilters = stringFilters()
        val cases =
            buildList {
                intFilters.forEach { (name, filter) ->
                    add("id $name" to CategoryFilter(id = filter))
                    add("order $name" to CategoryFilter(order = filter))
                }
                booleanFilters.forEach { (name, filter) -> add("default $name" to CategoryFilter(default = filter)) }
                stringFilters.forEach { (name, filter) -> add("name $name" to CategoryFilter(name = filter)) }
                add(
                    "nested and-or-not" to
                        CategoryFilter(
                            name = StringFilter(startsWithInsensitive = "a"),
                            or = listOf(CategoryFilter(id = IntFilter(equalTo = 0))),
                            and = listOf(CategoryFilter(order = IntFilter(lessThan = 3))),
                            not = CategoryFilter(default = BooleanFilter(equalTo = false)),
                        ),
                )
                add(
                    "nested empty and-or-not" to
                        CategoryFilter(
                            and = listOf(CategoryFilter()),
                            or = listOf(CategoryFilter(name = StringFilter(equalTo = "Gamma"))),
                            not = CategoryFilter(and = listOf(CategoryFilter())),
                        ),
                )
            }

        cases.forEach { (name, filter) ->
            assertEquals(canonicalIds(filter), inMemoryIds(filter), name)
        }
    }

    private fun stringFilters(): List<Pair<String, StringFilter>> =
        listOf(
            "isNull true" to StringFilter(isNull = true),
            "isNull false" to StringFilter(isNull = false),
            "equalTo" to StringFilter(equalTo = "Default"),
            "notEqualTo" to StringFilter(notEqualTo = "Default"),
            "notEqualToAll" to StringFilter(notEqualToAll = listOf("Default", "Gamma")),
            "notEqualToAny" to StringFilter(notEqualToAny = listOf("Default", "Gamma")),
            "distinctFrom" to StringFilter(distinctFrom = "Default"),
            "distinctFromAll" to StringFilter(distinctFromAll = listOf("Default", "Gamma")),
            "distinctFromAny" to StringFilter(distinctFromAny = listOf("Default", "Gamma")),
            "notDistinctFrom" to StringFilter(notDistinctFrom = "Default"),
            "in" to StringFilter(`in` = listOf("Default", "Gamma")),
            "notIn" to StringFilter(notIn = listOf("Default", "Gamma")),
            "lessThan" to StringFilter(lessThan = "Gamma"),
            "lessThanOrEqualTo" to StringFilter(lessThanOrEqualTo = "Gamma"),
            "greaterThan" to StringFilter(greaterThan = "Default"),
            "greaterThanOrEqualTo" to StringFilter(greaterThanOrEqualTo = "Default"),
            "includes" to StringFilter(includes = "ef"),
            "includesAll" to StringFilter(includesAll = listOf("e", "_")),
            "includesAny" to StringFilter(includesAny = listOf("zz", "%T")),
            "notIncludes" to StringFilter(notIncludes = "ef"),
            "notIncludesAll" to StringFilter(notIncludesAll = listOf("e", "_")),
            "notIncludesAny" to StringFilter(notIncludesAny = listOf("zz", "%T")),
            "includesInsensitive" to StringFilter(includesInsensitive = "EF"),
            "includesInsensitiveAll" to StringFilter(includesInsensitiveAll = listOf("E", "_")),
            "includesInsensitiveAny" to StringFilter(includesInsensitiveAny = listOf("ZZ", "%t")),
            "notIncludesInsensitive" to StringFilter(notIncludesInsensitive = "EF"),
            "notIncludesInsensitiveAll" to StringFilter(notIncludesInsensitiveAll = listOf("E", "_")),
            "notIncludesInsensitiveAny" to StringFilter(notIncludesInsensitiveAny = listOf("ZZ", "%t")),
            "startsWith" to StringFilter(startsWith = "De"),
            "startsWithAll" to StringFilter(startsWithAll = listOf("D", "_e")),
            "startsWithAny" to StringFilter(startsWithAny = listOf("zz", "%ph")),
            "notStartsWith" to StringFilter(notStartsWith = "De"),
            "notStartsWithAll" to StringFilter(notStartsWithAll = listOf("D", "_e")),
            "notStartsWithAny" to StringFilter(notStartsWithAny = listOf("zz", "%ph")),
            "startsWithInsensitive" to StringFilter(startsWithInsensitive = "DE"),
            "startsWithInsensitiveAll" to StringFilter(startsWithInsensitiveAll = listOf("d", "_E")),
            "startsWithInsensitiveAny" to StringFilter(startsWithInsensitiveAny = listOf("ZZ", "%PH")),
            "notStartsWithInsensitive" to StringFilter(notStartsWithInsensitive = "DE"),
            "notStartsWithInsensitiveAll" to StringFilter(notStartsWithInsensitiveAll = listOf("d", "_E")),
            "notStartsWithInsensitiveAny" to StringFilter(notStartsWithInsensitiveAny = listOf("ZZ", "%PH")),
            "endsWith" to StringFilter(endsWith = "ult"),
            "endsWithAll" to StringFilter(endsWithAll = listOf("t", "l_")),
            "endsWithAny" to StringFilter(endsWithAny = listOf("zz", "T_o")),
            "notEndsWith" to StringFilter(notEndsWith = "ult"),
            "notEndsWithAll" to StringFilter(notEndsWithAll = listOf("t", "l_")),
            "notEndsWithAny" to StringFilter(notEndsWithAny = listOf("zz", "T_o")),
            "endsWithInsensitive" to StringFilter(endsWithInsensitive = "ULT"),
            "endsWithInsensitiveAll" to StringFilter(endsWithInsensitiveAll = listOf("T", "L_")),
            "endsWithInsensitiveAny" to StringFilter(endsWithInsensitiveAny = listOf("ZZ", "t_O")),
            "notEndsWithInsensitive" to StringFilter(notEndsWithInsensitive = "ULT"),
            "notEndsWithInsensitiveAll" to StringFilter(notEndsWithInsensitiveAll = listOf("T", "L_")),
            "notEndsWithInsensitiveAny" to StringFilter(notEndsWithInsensitiveAny = listOf("ZZ", "t_O")),
            "like" to StringFilter(like = "D_f%"),
            "likeAll" to StringFilter(likeAll = listOf("%e%", "D%")),
            "likeAny" to StringFilter(likeAny = listOf("no", "%ma")),
            "notLike" to StringFilter(notLike = "D_f%"),
            "notLikeAll" to StringFilter(notLikeAll = listOf("%e%", "D%")),
            "notLikeAny" to StringFilter(notLikeAny = listOf("no", "%ma")),
            "likeInsensitive" to StringFilter(likeInsensitive = "d_F%"),
            "likeInsensitiveAll" to StringFilter(likeInsensitiveAll = listOf("%E%", "d%")),
            "likeInsensitiveAny" to StringFilter(likeInsensitiveAny = listOf("NO", "%MA")),
            "notLikeInsensitive" to StringFilter(notLikeInsensitive = "d_F%"),
            "notLikeInsensitiveAll" to StringFilter(notLikeInsensitiveAll = listOf("%E%", "d%")),
            "notLikeInsensitiveAny" to StringFilter(notLikeInsensitiveAny = listOf("NO", "%MA")),
            "distinctFromInsensitive" to StringFilter(distinctFromInsensitive = "default"),
            "distinctFromInsensitiveAll" to StringFilter(distinctFromInsensitiveAll = listOf("default", "gamma")),
            "distinctFromInsensitiveAny" to StringFilter(distinctFromInsensitiveAny = listOf("default", "gamma")),
            "notDistinctFromInsensitive" to StringFilter(notDistinctFromInsensitive = "default"),
            "inInsensitive" to StringFilter(inInsensitive = listOf("default", "GAMMA")),
            "notInInsensitive" to StringFilter(notInInsensitive = listOf("default", "GAMMA")),
            "lessThanInsensitive" to StringFilter(lessThanInsensitive = "gamma"),
            "lessThanOrEqualToInsensitive" to StringFilter(lessThanOrEqualToInsensitive = "gamma"),
            "greaterThanInsensitive" to StringFilter(greaterThanInsensitive = "default"),
            "greaterThanOrEqualToInsensitive" to StringFilter(greaterThanOrEqualToInsensitive = "default"),
        )

    private fun canonicalIds(filter: CategoryFilter): List<Int> =
        transaction(database) {
            UserCategoryTable
                .selectAll()
                .where { UserCategoryTable.user eq user.id }
                .apply { applyOps(filter) }
                .map { it[UserCategoryTable.id] }
                .sorted()
        }

    private fun inMemoryIds(filter: CategoryFilter): List<Int> =
        UserCategories(database)
            .list(user)
            .map(::CategoryType)
            .filter(filter::matchesCategory)
            .map(CategoryType::id)
            .sorted()

    private fun org.jetbrains.exposed.v1.jdbc.JdbcTransaction.insertCategory(
        id: Int,
        order: Int,
        name: String,
        default: Boolean,
    ) {
        UserCategoryTable.insert {
            it[UserCategoryTable.user] = this@CategoryFilterEvaluatorTest.user.id
            it[UserCategoryTable.id] = id
            it[UserCategoryTable.order] = order
            it[UserCategoryTable.name] = name
            it[isDefault] = default
            it[defaultMarker] = if (default) 1 else null
        }
    }
}
