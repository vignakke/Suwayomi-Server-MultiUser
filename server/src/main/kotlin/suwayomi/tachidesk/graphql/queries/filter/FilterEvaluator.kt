package suwayomi.tachidesk.graphql.queries.filter

import java.util.Locale

fun <T : Filter<T>> T.matchesFilter(own: (T) -> Boolean?): Boolean = evaluateFilter(own) ?: true

private fun <T : Filter<T>> T.evaluateFilter(own: (T) -> Boolean?): Boolean? {
    var result = own(this)
    and?.forEach { child -> child.evaluateFilter(own)?.let { result = result?.and(it) ?: it } }
    or?.forEach { child -> child.evaluateFilter(own)?.let { result = result?.or(it) ?: it } }
    not?.evaluateFilter(own)?.let { result = result?.and(!it) ?: !it }
    return result
}

fun <T : Comparable<T>> ComparableScalarFilter<T>.matchesComparable(value: T): Boolean =
    (isNull != true) &&
        (equalTo == null || value == equalTo) &&
        (notEqualTo == null || value != notEqualTo) &&
        (notEqualToAll.isNullOrEmpty() || notEqualToAll.orEmpty().any { value != it }) &&
        (notEqualToAny.isNullOrEmpty() || notEqualToAny.orEmpty().all { value != it }) &&
        (distinctFrom == null || value != distinctFrom) &&
        (distinctFromAll.isNullOrEmpty() || distinctFromAll.orEmpty().all { value != it }) &&
        (distinctFromAny.isNullOrEmpty() || distinctFromAny.orEmpty().any { value != it }) &&
        (notDistinctFrom == null || value == notDistinctFrom) &&
        (`in`.isNullOrEmpty() || value in `in`.orEmpty()) &&
        (notIn.isNullOrEmpty() || value !in notIn.orEmpty()) &&
        (lessThan?.let { value < it } != false) &&
        (lessThanOrEqualTo?.let { value <= it } != false) &&
        (greaterThan?.let { value > it } != false) &&
        (greaterThanOrEqualTo?.let { value >= it } != false)

fun StringFilter.matchesString(value: String): Boolean {
    fun matches(
        default: String?,
        all: List<String>?,
        any: List<String>?,
        predicate: (String) -> Boolean,
    ): Boolean =
        (default?.let(predicate) != false) &&
            (all.isNullOrEmpty() || all.all(predicate)) &&
            (any.isNullOrEmpty() || any.any(predicate))

    fun matchesNot(
        default: String?,
        all: List<String>?,
        any: List<String>?,
        predicate: (String) -> Boolean,
    ): Boolean =
        (default?.let { !predicate(it) } != false) &&
            (all.isNullOrEmpty() || all.any { !predicate(it) }) &&
            (any.isNullOrEmpty() || any.all { !predicate(it) })

    val upper = value.uppercase(Locale.ROOT)
    return matchesComparable(value) &&
        matches(includes, includesAll, includesAny) { sqlLike(value, "%$it%", false) } &&
        matchesNot(notIncludes, notIncludesAll, notIncludesAny) { sqlLike(value, "%$it%", false) } &&
        matches(includesInsensitive, includesInsensitiveAll, includesInsensitiveAny) { sqlLike(value, "%$it%", true) } &&
        matchesNot(notIncludesInsensitive, notIncludesInsensitiveAll, notIncludesInsensitiveAny) {
            sqlLike(value, "%$it%", true)
        } &&
        matches(startsWith, startsWithAll, startsWithAny) { sqlLike(value, "$it%", false) } &&
        matchesNot(notStartsWith, notStartsWithAll, notStartsWithAny) { sqlLike(value, "$it%", false) } &&
        matches(startsWithInsensitive, startsWithInsensitiveAll, startsWithInsensitiveAny) {
            sqlLike(value, "$it%", true)
        } &&
        matchesNot(notStartsWithInsensitive, notStartsWithInsensitiveAll, notStartsWithInsensitiveAny) {
            sqlLike(value, "$it%", true)
        } &&
        matches(endsWith, endsWithAll, endsWithAny) { sqlLike(value, "%$it", false) } &&
        matchesNot(notEndsWith, notEndsWithAll, notEndsWithAny) { sqlLike(value, "%$it", false) } &&
        matches(endsWithInsensitive, endsWithInsensitiveAll, endsWithInsensitiveAny) { sqlLike(value, "%$it", true) } &&
        matchesNot(notEndsWithInsensitive, notEndsWithInsensitiveAll, notEndsWithInsensitiveAny) {
            sqlLike(value, "%$it", true)
        } &&
        matches(like, likeAll, likeAny) { sqlLike(value, it, false) } &&
        matchesNot(notLike, notLikeAll, notLikeAny) { sqlLike(value, it, false) } &&
        matches(likeInsensitive, likeInsensitiveAll, likeInsensitiveAny) { sqlLike(value, it, true) } &&
        matchesNot(notLikeInsensitive, notLikeInsensitiveAll, notLikeInsensitiveAny) { sqlLike(value, it, true) } &&
        matches(distinctFromInsensitive, distinctFromInsensitiveAll, distinctFromInsensitiveAny) {
            upper != it.uppercase(Locale.ROOT)
        } &&
        (notDistinctFromInsensitive == null || upper == notDistinctFromInsensitive.uppercase(Locale.ROOT)) &&
        (inInsensitive.isNullOrEmpty() || inInsensitive.any { upper == it.uppercase(Locale.ROOT) }) &&
        (notInInsensitive.isNullOrEmpty() || notInInsensitive.none { upper == it.uppercase(Locale.ROOT) }) &&
        (lessThanInsensitive?.let { upper < it.uppercase(Locale.ROOT) } != false) &&
        (lessThanOrEqualToInsensitive?.let { upper <= it.uppercase(Locale.ROOT) } != false) &&
        (greaterThanInsensitive?.let { upper > it.uppercase(Locale.ROOT) } != false) &&
        (greaterThanOrEqualToInsensitive?.let { upper >= it.uppercase(Locale.ROOT) } != false)
}

private fun sqlLike(
    value: String,
    pattern: String,
    ignoreCase: Boolean,
): Boolean {
    val regex =
        buildString {
            append('^')
            pattern.forEach { char ->
                when (char) {
                    '%' -> append("[\\s\\S]*")
                    '_' -> append("[\\s\\S]")
                    else -> append(Regex.escape(char.toString()))
                }
            }
            append('$')
        }
    return Regex(regex, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()).matches(value)
}
