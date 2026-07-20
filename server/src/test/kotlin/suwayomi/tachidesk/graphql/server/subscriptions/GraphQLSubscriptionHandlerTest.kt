package suwayomi.tachidesk.graphql.server.subscriptions

import com.expediagroup.graphql.generator.SchemaGeneratorConfig
import com.expediagroup.graphql.generator.TopLevelObject
import com.expediagroup.graphql.generator.execution.FlowSubscriptionExecutionStrategy
import com.expediagroup.graphql.generator.toSchema
import com.expediagroup.graphql.server.types.GraphQLRequest
import graphql.GraphQL
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.graphql.server.CustomSchemaGeneratorHooks

class GraphQLSubscriptionHandlerTest {
    private val handler =
        GraphQLSubscriptionHandler(
            GraphQL
                .newGraphQL(
                    toSchema(
                        SchemaGeneratorConfig(
                            supportedPackages = listOf("suwayomi.tachidesk.graphql.server.subscriptions"),
                            hooks = CustomSchemaGeneratorHooks(),
                        ),
                        queries = listOf(TopLevelObject(TestQuery())),
                        mutations = listOf(TopLevelObject(TestMutation())),
                        subscriptions = listOf(TopLevelObject(TestSubscription())),
                    ),
                ).subscriptionExecutionStrategy(FlowSubscriptionExecutionStrategy())
                .build(),
        )

    @Test
    fun `query and mutation return one response`() =
        runBlocking {
            val query = handler.executeSubscription(GraphQLRequest(query = "query { value }")).toList()
            val mutation =
                handler
                    .executeSubscription(GraphQLRequest(query = "mutation { setValue(value: \"new\") }"))
                    .toList()

            assertEquals(1, query.size)
            assertEquals(1, mutation.size)
            assertTrue(query.single().errors.isNullOrEmpty())
            assertTrue(mutation.single().errors.isNullOrEmpty())
        }

    @Test
    fun `subscription streams every flow result`() =
        runBlocking {
            val responses = handler.executeSubscription(GraphQLRequest(query = "subscription { values }")).toList()

            assertEquals(2, responses.size)
            assertTrue(responses.all { it.errors.isNullOrEmpty() })
        }

    class TestQuery {
        fun value() = "query"
    }

    class TestMutation {
        fun setValue(value: String) = value
    }

    class TestSubscription {
        fun values(): Flow<String> = flowOf("first", "second")
    }
}
