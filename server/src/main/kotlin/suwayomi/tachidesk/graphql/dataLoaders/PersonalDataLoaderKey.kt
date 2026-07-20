package suwayomi.tachidesk.graphql.dataLoaders

import com.expediagroup.graphql.server.extensions.getValueFromDataLoader
import graphql.schema.DataFetchingEnvironment
import suwayomi.tachidesk.graphql.cache.CustomCacheMap
import suwayomi.tachidesk.graphql.server.authenticatedUser
import suwayomi.tachidesk.server.user.AuthenticatedUser
import java.util.concurrent.CompletableFuture

data class PersonalDataLoaderKey<T>(
    val user: AuthenticatedUser,
    val value: T,
) {
    val userId: Int = user.id
}

fun <T> DataFetchingEnvironment.personalKey(value: T) = PersonalDataLoaderKey(graphQlContext.authenticatedUser(), value)

fun <K, V> DataFetchingEnvironment.getPersonalValueFromDataLoader(
    name: String,
    value: K,
): CompletableFuture<V> = getValueFromDataLoader(name, personalKey(value))

fun <K> DataFetchingEnvironment.clearPersonalDataLoader(
    name: String,
    value: K,
) {
    getDataLoader<PersonalDataLoaderKey<K>, Any>(name)?.clear(personalKey(value))
}

fun <K, V : Any> DataFetchingEnvironment.clearPersonalDataLoaderKeys(
    name: String,
    predicate: (K) -> Boolean = { true },
) {
    val dataLoader = getDataLoader<PersonalDataLoaderKey<K>, V>(name) ?: return

    @Suppress("UNCHECKED_CAST")
    val cache = dataLoader.cacheMap as? CustomCacheMap<PersonalDataLoaderKey<K>, V> ?: return
    val userId = graphQlContext.authenticatedUser().id
    cache
        .getKeys()
        .filter { it.userId == userId && predicate(it.value) }
        .forEach(dataLoader::clear)
}
