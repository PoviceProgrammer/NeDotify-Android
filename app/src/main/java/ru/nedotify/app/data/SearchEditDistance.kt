package ru.nedotify.app.data

import kotlin.math.abs

/** Optimal string alignment distance, including adjacent transpositions, within a fixed edit budget. */
internal fun boundedDamerauDistance(a: String, b: String, limit: Int): Int {
    if (a == b) return 0
    val overflow = limit + 1
    if (abs(a.length - b.length) > limit) return overflow
    if (a.isEmpty() || b.isEmpty()) return maxOf(a.length, b.length)
    var older = IntArray(b.length + 1)
    var previous = IntArray(b.length + 1) { it.coerceAtMost(overflow) }
    var current = IntArray(b.length + 1)
    for (i in 1..a.length) {
        val start = maxOf(1, i - limit)
        val end = minOf(b.length, i + limit)
        current[start - 1] = if (start == 1) i.coerceAtMost(overflow) else overflow
        for (j in start..end) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var distance = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost, overflow)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                distance = minOf(distance, older[j - 2] + 1)
            }
            current[j] = distance
        }
        if (end < b.length) current[end + 1] = overflow
        val reusable = older
        older = previous
        previous = current
        current = reusable
    }
    return previous[b.length]
}
