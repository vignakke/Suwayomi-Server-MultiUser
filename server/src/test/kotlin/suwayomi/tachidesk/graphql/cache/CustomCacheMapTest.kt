package suwayomi.tachidesk.graphql.cache

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

class CustomCacheMapTest {
    @Test
    fun `atomic insertion returns only a previously cached future`() {
        val cache = CustomCacheMap<String, String>()
        val first = CompletableFuture<String>()
        val duplicate = CompletableFuture<String>()

        assertNull(cache.putIfAbsentAtomically("key", first))
        assertSame(first, cache.putIfAbsentAtomically("key", duplicate))
        assertSame(first, cache.get("key"))
    }
}
