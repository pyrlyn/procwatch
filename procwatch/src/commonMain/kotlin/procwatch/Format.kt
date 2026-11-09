package procwatch

import kotlin.math.abs
import kotlin.math.roundToLong

private val BYTE_UNITS = arrayOf("B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB")

/**
 * Formats a byte count with binary (IEC) units: `512 B`, `1.5 KiB`, `3.2 GiB`.
 *
 * @param bytes number of bytes; negative values keep their sign.
 * @param decimals digits after the decimal point for values of 1 KiB and above.
 */
public fun formatBytes(bytes: Long, decimals: Int = 1): String {
    require(decimals >= 0) { "decimals must be >= 0, was $decimals" }
    val magnitude = if (bytes == Long.MIN_VALUE) Long.MAX_VALUE else abs(bytes)
    if (magnitude < 1024) return "$bytes B"
    var value = magnitude.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < BYTE_UNITS.lastIndex) {
        value /= 1024.0
        unit++
    }
    val sign = if (bytes < 0) "-" else ""
    return "$sign${value.formatFixed(decimals)} ${BYTE_UNITS[unit]}"
}

/** Kotlin/Native has no `String.format`; this renders a double with a fixed number of decimals. */
internal fun Double.formatFixed(decimals: Int): String {
    if (isNaN()) return "NaN"
    if (isInfinite()) return if (this > 0) "Inf" else "-Inf"
    var factor = 1L
    repeat(decimals) { factor *= 10 }
    val scaled = (abs(this) * factor).roundToLong()
    val integer = scaled / factor
    val sign = if (this < 0 && scaled != 0L) "-" else ""
    if (decimals == 0) return "$sign$integer"
    val fraction = (scaled % factor).toString().padStart(decimals, '0')
    return "$sign$integer.$fraction"
}
