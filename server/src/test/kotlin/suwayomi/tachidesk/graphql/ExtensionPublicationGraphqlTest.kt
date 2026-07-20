package suwayomi.tachidesk.graphql

import com.expediagroup.graphql.generator.SchemaGeneratorConfig
import com.expediagroup.graphql.generator.TopLevelObject
import com.expediagroup.graphql.generator.toSchema
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.AsyncExecutionStrategy
import org.dataloader.DataLoaderRegistry
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.ExperimentalKeywordApi
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.mutations.ExtensionMutation
import suwayomi.tachidesk.graphql.mutations.ExtensionStoreMutation
import suwayomi.tachidesk.graphql.mutations.MangaMutation
import suwayomi.tachidesk.graphql.mutations.SourceMutation
import suwayomi.tachidesk.graphql.queries.ExtensionQuery
import suwayomi.tachidesk.graphql.queries.SourceQuery
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks
import suwayomi.tachidesk.graphql.server.TachideskDataLoaderRegistryFactory
import suwayomi.tachidesk.graphql.server.TachideskGraphQLServer
import suwayomi.tachidesk.manga.impl.util.source.GetSource.registerSource
import suwayomi.tachidesk.manga.impl.util.source.GetSource.unregisterSource
import suwayomi.tachidesk.manga.impl.util.source.StubSource
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.SourceTable
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.AuthenticatedUser
import suwayomi.tachidesk.server.user.UserType
import suwayomi.tachidesk.server.user.model.table.UserRole
import suwayomi.tachidesk.server.user.model.table.UserStatus
import suwayomi.tachidesk.server.user.model.table.UserTable
import suwayomi.tachidesk.test.ApplicationTest
import java.util.UUID

class ExtensionPublicationGraphqlTest : ApplicationTest() {
    private lateinit var graphQL: GraphQL
    private lateinit var admin: AuthenticatedUser
    private lateinit var alice: AuthenticatedUser
    private lateinit var bob: AuthenticatedUser
    private val publishedSourceId = 7001L
    private val privateSourceId = 7002L

    @BeforeEach
    @OptIn(ExperimentalKeywordApi::class)
    fun createFixture() {
        val database =
            Database.connect(
                "jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
                databaseConfig = DatabaseConfig { preserveKeywordCasing = false },
            )
        assertTrue(databaseUp(database))
        transaction(database) {
            admin = createUser("admin", UserRole.ADMIN)
            alice = createUser("alice", UserRole.USER)
            bob = createUser("bob", UserRole.USER)
            createExtension("ext.published", true, publishedSourceId)
            createExtension("ext.private", true, privateSourceId)
            createExtension("ext.available", false, null)
        }
        registerSource(publishedSourceId to FakeSource(publishedSourceId, "published"))
        registerSource(privateSourceId to FakeSource(privateSourceId, "private"))

        val schema =
            toSchema(
                SchemaGeneratorConfig(
                    supportedPackages = listOf("suwayomi.tachidesk.graphql"),
                    hooks = CustomSchemaGeneratorHooks(),
                ),
                queries = listOf(TopLevelObject(ExtensionQuery()), TopLevelObject(SourceQuery())),
                mutations =
                    listOf(
                        TopLevelObject(ExtensionMutation()),
                        TopLevelObject(ExtensionStoreMutation()),
                        TopLevelObject(MangaMutation()),
                        TopLevelObject(SourceMutation()),
                    ),
            )
        graphQL =
            GraphQL
                .newGraphQL(schema)
                .queryExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .mutationExecutionStrategy(AsyncExecutionStrategy(TachideskGraphQLServer.exceptionHandler))
                .build()
    }

    @AfterEach
    fun unregisterSources() {
        unregisterSource(publishedSourceId)
        unregisterSource(privateSourceId)
    }

    @Test
    fun `publication controls extension source and search access for both users without stale loaders`() {
        val adminRegistry = registry(admin)
        val aliceRegistry = registry(alice)
        val bobRegistry = registry(bob)
        val listQuery = "query { extensions { nodes { pkgName isInstalled isPublished } totalCount } sources { nodes { id } totalCount } }"

        assertEquals(3, execute(admin, listQuery, adminRegistry).path<Int>("extensions", "totalCount"))
        listOf(alice to aliceRegistry, bob to bobRegistry).forEach { (user, registry) ->
            val hidden = execute(user, listQuery, registry)
            assertSuccess(hidden)
            assertEquals(0, hidden.path<Int>("extensions", "totalCount"))
            assertEquals(0, hidden.path<Int>("sources", "totalCount"))
            assertFalse(execute(user, "query { extension(pkgName: \"ext.private\") { pkgName } }", registry).errors.isEmpty())
            assertFalse(execute(user, "query { source(id: \"$privateSourceId\") { id } }", registry).errors.isEmpty())
            assertFalse(execute(user, search(privateSourceId), registry).errors.isEmpty())
        }

        val publish =
            execute(
                admin,
                "mutation { publishExtensions(input: { ids: [\"ext.published\"] }) { extensions { pkgName isPublished } } }",
                adminRegistry,
            )
        assertSuccess(publish)
        assertEquals(true, publish.path<Boolean>("publishExtensions", "extensions", 0, "isPublished"))

        listOf(alice, bob).forEach { user ->
            val visible = execute(user, listQuery, registry(user))
            assertSuccess(visible)
            assertEquals(listOf("ext.published"), visible.path<List<Map<String, Any?>>>("extensions", "nodes").map { it["pkgName"] })
            assertEquals(listOf(publishedSourceId.toString()), visible.path<List<Map<String, Any?>>>("sources", "nodes").map { it["id"] })
            assertSuccess(execute(user, search(publishedSourceId), registry(user)))
        }
        val searchResult = execute(alice, search(publishedSourceId), registry(alice))
        val mangaId = searchResult.path<List<Map<String, Any?>>>("fetchSourceManga", "mangas").single()["id"]

        val userMutation =
            execute(
                alice,
                "mutation { updateExtension(input: { id: \"ext.available\", patch: { install: true } }) { extension { pkgName } } }",
                registry(alice),
            )
        assertFalse(userMutation.errors.isEmpty())
        assertFalse(
            execute(
                alice,
                "mutation { publishExtensions(input: { ids: [\"ext.private\"] }) { extensions { pkgName } } }",
                registry(alice),
            ).errors.isEmpty(),
        )
        assertFalse(
            execute(
                alice,
                "mutation { addExtensionStore(input: { indexUrl: \"https://invalid.example/index.min.json\" }) " +
                    "{ extensionStore { name } } }",
                registry(alice),
            ).errors.isEmpty(),
        )

        val unpublish =
            execute(
                admin,
                "mutation { unpublishExtensions(input: { ids: [\"ext.published\"] }) { extensions { pkgName isPublished } } }",
                adminRegistry,
            )
        assertSuccess(unpublish)
        assertEquals(false, unpublish.path<Boolean>("unpublishExtensions", "extensions", 0, "isPublished"))
        val hiddenAgain = execute(alice, listQuery, registry(alice))
        assertSuccess(hiddenAgain)
        assertEquals(0, hiddenAgain.path<Int>("extensions", "totalCount"))
        assertEquals(0, hiddenAgain.path<Int>("sources", "totalCount"))
        assertFalse(
            execute(
                alice,
                "mutation { fetchManga(input: { id: $mangaId }) { manga { id } } }",
                registry(alice),
            ).errors.isEmpty(),
        )
    }

    @Test
    fun `last used source is isolated per user`() {
        assertSuccess(
            execute(
                admin,
                "mutation { publishExtensions(input: { ids: [\"ext.published\", \"ext.private\"] }) { extensions { pkgName } } }",
                registry(admin),
            ),
        )

        assertSuccess(
            execute(
                alice,
                "mutation { setLastUsedSource(input: { sourceId: \"$publishedSourceId\" }) }",
                registry(alice),
            ),
        )
        assertSuccess(
            execute(
                bob,
                "mutation { setLastUsedSource(input: { sourceId: \"$privateSourceId\" }) }",
                registry(bob),
            ),
        )

        assertEquals(
            publishedSourceId.toString(),
            execute(alice, "query { lastUsedSourceId }", registry(alice)).path<String>("lastUsedSourceId"),
        )
        assertEquals(
            privateSourceId.toString(),
            execute(bob, "query { lastUsedSourceId }", registry(bob)).path<String>("lastUsedSourceId"),
        )
    }

    private fun search(sourceId: Long) =
        "mutation { fetchSourceManga(input: { source: \"$sourceId\", type: SEARCH, page: 1, query: \"x\" }) " +
            "{ mangas { id title } } }"

    private fun registry(user: AuthenticatedUser): DataLoaderRegistry =
        TachideskDataLoaderRegistryFactory.create().generate(
            graphql.GraphQLContext.of(contextMap(user)),
        )

    private fun execute(
        user: AuthenticatedUser,
        operation: String,
        registry: DataLoaderRegistry,
    ): ExecutionResult =
        graphQL.execute(
            ExecutionInput
                .newExecutionInput()
                .query(operation)
                .graphQLContext(contextMap(user))
                .dataLoaderRegistry(registry)
                .build(),
        )

    private fun contextMap(user: AuthenticatedUser) = mapOf<Any, Any>(Attribute.TachideskUser to UserType.Authenticated(user))

    private fun assertSuccess(result: ExecutionResult) = assertEquals(emptyList<Any>(), result.errors)

    @Suppress("UNCHECKED_CAST")
    private fun <T> ExecutionResult.path(vararg path: Any): T {
        var value: Any? = getData<Map<String, Any?>>()
        path.forEach { key -> value = if (key is Int) (value as List<Any?>)[key] else (value as Map<String, Any?>)[key] }
        return value as T
    }

    private fun createUser(
        username: String,
        roleValue: UserRole,
    ): AuthenticatedUser {
        val id =
            UserTable
                .insertAndGetId {
                    it[normalizedUsername] = username
                    it[passwordHash] = "hash"
                    it[role] = roleValue
                    it[status] = UserStatus.ENABLED
                    it[createdAt] = 1L
                    it[updatedAt] = 1L
                }.value
        return AuthenticatedUser(id, roleValue, "$username-session")
    }

    private fun createExtension(
        pkgName: String,
        installed: Boolean,
        sourceId: Long?,
    ) {
        val extensionId =
            ExtensionTable.insertAndGetId {
                it[apkName] = "$pkgName.apk"
                it[name] = pkgName
                it[ExtensionTable.pkgName] = pkgName
                it[versionName] = "1.0"
                it[versionCode] = 1
                it[extensionLib] = "1.0"
                it[lang] = "en"
                it[contentWarning] = 0
                it[isInstalled] = installed
            }
        sourceId?.let { id ->
            SourceTable.insert {
                it[SourceTable.id] = id
                it[name] = pkgName
                it[lang] = "en"
                it[extension] = extensionId
            }
        }
    }

    private class FakeSource(
        id: Long,
        private val mangaTitle: String,
    ) : StubSource(id) {
        override suspend fun getSearchManga(
            page: Int,
            query: String,
            filters: FilterList,
        ): MangasPage =
            MangasPage(
                listOf(
                    SManga.create().apply {
                        url = "/$mangaTitle"
                        title = mangaTitle
                    },
                ),
                false,
            )
    }
}
