package dev.player.tv

/** "Episode 2" before "Episode 10", like Finder's sort. */
fun naturalCompare(a: String, b: String): Int = compareNaturalParts(naturalParts(a), naturalParts(b))

private val naturalPattern = Regex("\\d+|\\D+")

/** "S01E10.mkv" → "s", "01", "e", "10", ".mkv": what [naturalCompare] compares, worked out once per name. */
internal fun naturalParts(s: String): List<String> = naturalPattern.findAll(s.lowercase()).map { it.value }.toList()

/** Sorted as [naturalCompare] would, splitting each name once instead of on every comparison. */
fun <T> List<T>.sortedNaturally(name: (T) -> String): List<T> =
    map { it to naturalParts(name(it)) }.sortedWith { x, y -> compareNaturalParts(x.second, y.second) }.map { it.first }

internal fun compareNaturalParts(pa: List<String>, pb: List<String>): Int {
    for (i in 0 until minOf(pa.size, pb.size)) {
        val x = pa[i]
        val y = pb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) {
            x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 } ?: x.trimStart('0').compareTo(y.trimStart('0'))
        } else x.compareTo(y)
        if (c != 0) return c
    }
    return pa.size.compareTo(pb.size)
}
