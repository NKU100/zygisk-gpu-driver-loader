package io.github.nku100.webui.ui.screen.drivers

internal fun shouldLoadNext(boundary: Int?, lastVisible: Int?): Boolean =
    boundary != null && (boundary == 0 || lastVisible != null && boundary - lastVisible - 1 <= 5)

internal fun releaseAnchor(previous: List<Long>, first: Int, current: List<Long>): Int? {
    if (current.isEmpty()) return null
    if (first !in previous.indices) return 0
    val positions = current.withIndex().associate { it.value to it.index }
    positions[previous[first]]?.let { return it }
    for (distance in 1..previous.size) {
        positions[previous.getOrNull(first + distance)]?.let { return it }
        positions[previous.getOrNull(first - distance)]?.let { return it }
    }
    return 0
}
