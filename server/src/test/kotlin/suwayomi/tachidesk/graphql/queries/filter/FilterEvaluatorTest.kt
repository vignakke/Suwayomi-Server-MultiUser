package suwayomi.tachidesk.graphql.queries.filter

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FilterEvaluatorTest {
    @Test
    fun `not equal all and any match canonical inverse semantics`() {
        assertTrue(IntFilter(notEqualToAll = listOf(1, 2)).matchesComparable(1))
        assertFalse(IntFilter(notEqualToAny = listOf(1, 2)).matchesComparable(1))
    }

    @Test
    fun `all and any string operators match canonical grouping`() {
        assertTrue(StringFilter(includesAll = listOf("a", "b")).matchesString("abc"))
        assertFalse(StringFilter(includesAll = listOf("a", "z")).matchesString("abc"))
        assertTrue(StringFilter(startsWithAny = listOf("z", "ab")).matchesString("abc"))
        assertTrue(StringFilter(notEndsWithAll = listOf("z", "bc")).matchesString("abc"))
        assertFalse(StringFilter(notEndsWithAny = listOf("z", "bc")).matchesString("abc"))
    }

    @Test
    fun `nested or widens own predicates and not is applied last`() {
        data class ValueFilter(
            val own: Boolean,
            override val and: List<ValueFilter>? = null,
            override val or: List<ValueFilter>? = null,
            override val not: ValueFilter? = null,
        ) : Filter<ValueFilter> {
            override fun getOpList() = emptyList<org.jetbrains.exposed.v1.core.Op<Boolean>>()
        }

        val widened = ValueFilter(own = false, or = listOf(ValueFilter(own = true)))
        val negated = ValueFilter(own = true, not = ValueFilter(own = true))

        assertTrue(widened.matchesFilter(ValueFilter::own))
        assertFalse(negated.matchesFilter(ValueFilter::own))
    }
}
