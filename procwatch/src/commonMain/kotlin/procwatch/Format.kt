package procwatch

import kotlin.math.abs
import kotlin.math.pow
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
    var text = value.formatFixed(decimals)
    // Rounding can push the mantissa up to 1024 (e.g. 1 MiB - 1 byte -> "1024.0 KiB").
    // Use the next unit in that case.
    if (unit < BYTE_UNITS.lastIndex && roundsToAtLeast1024(text)) {
        value /= 1024.0
        unit++
        text = value.formatFixed(decimals)
    }
    val sign = if (bytes < 0) "-" else ""
    return "$sign$text ${BYTE_UNITS[unit]}"
}

private fun roundsToAtLeast1024(text: String): Boolean =
    (text.substringBefore('.').toLongOrNull() ?: 0L) >= 1024L

/** Largest number of decimals for which 10^decimals fits in a Long. */
private const val MAX_FIXED_DECIMALS = 18

/** Scaled values must stay below this, or `roundToLong` saturates at Long.MAX_VALUE (~9.22e18). */
private const val MAX_SCALED = 9.0e18

/** Kotlin/Native has no `String.format`; this renders a double with a fixed number of decimals. */
internal fun Double.formatFixed(decimals: Int): String {
    if (isNaN()) return "NaN"
    if (isInfinite()) return if (this > 0) "Inf" else "-Inf"
    // Both the factor 10^digits and the scaled value |x| * 10^digits must fit in a Long. Drop
    // decimals until they do and pad with zeros: those digits are beyond a Double's precision.
    val magnitude = abs(this)
    var digits = minOf(decimals, MAX_FIXED_DECIMALS)
    while (digits > 0 && magnitude * 10.0.pow(digits) >= MAX_SCALED) digits--
    var factor = 1L
    repeat(digits) { factor *= 10 }
    val scaled = (magnitude * factor).roundToLong()
    val integer = scaled / factor
    val sign = if (this < 0 && scaled != 0L) "-" else ""
    if (decimals == 0) return "$sign$integer"
    val fraction = if (digits == 0) "" else (scaled % factor).toString().padStart(digits, '0')
    return "$sign$integer.$fraction" + "0".repeat(decimals - digits)
}
