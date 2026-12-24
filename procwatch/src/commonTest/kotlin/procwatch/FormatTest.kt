package procwatch

import kotlin.test.Test
import kotlin.test.assertEquals

class FormatTest {
    @Test
    fun bytes() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1.0 KiB", formatBytes(1024))
        assertEquals("1.5 KiB", formatBytes(1536))
        assertEquals("3.25 GiB", formatBytes(3_489_660_928, decimals = 2))
        assertEquals("-2 MiB", formatBytes(-2L * 1024 * 1024, decimals = 0))
        assertEquals("8.0 EiB", formatBytes(Long.MAX_VALUE))
        assertEquals("-8.0 EiB", formatBytes(Long.MIN_VALUE))
    }

    @Test
    fun roundingUpToTheNextUnitPromotesTheUnit() {
        assertEquals("1.0 MiB", formatBytes(1024L * 1024 - 1))
        assertEquals("1.0 GiB", formatBytes(1024L * 1024 * 1024 - 1))
        assertEquals("1 MiB", formatBytes(1024L * 1024 - 512, decimals = 0))
        assertEquals("-1.0 MiB", formatBytes(-(1024L * 1024 - 1)))
        // Just below the rounding threshold the unit stays the same.
        assertEquals("1023.9 KiB", formatBytes(1024L * 1024 - 60))
        assertEquals("1023.4 KiB", formatBytes(1024L * 1024 - 600))
    }

    @Test
    fun manyDecimalsDoNotOverflowTheScaleFactor() {
        assertEquals("1.5000000000000000000 KiB", formatBytes(1536, decimals = 19))
        assertEquals("1.50000000000000000000 KiB", formatBytes(1536, decimals = 20))
        assertEquals("1.5000000000000000000", 1.5.formatFixed(19))
        assertEquals("-1.250000000000000000000", (-1.25).formatFixed(21))
    }

    @Test
    fun manyDecimalsDoNotOverflowTheScaledValue() {
        // 1023.5 * 10^17 and 10 * 10^18 do not fit in a Long.
        assertEquals("1023.50000000000000000 KiB", formatBytes(1023L * 1024 + 512, decimals = 17))
        assertEquals("10.0000000000000000000 KiB", formatBytes(10L * 1024, decimals = 19))
        assertEquals("9.500000000000000000", 9.5.formatFixed(18))
        assertEquals("-1023.5000000000000000", (-1023.5).formatFixed(16))
    }

    @Test
    fun fixed() {
        assertEquals("3.14", 3.14159.formatFixed(2))
        assertEquals("2.50", 2.5.formatFixed(2))
        assertEquals("-0.5", (-0.5).formatFixed(1))
        assertEquals("0.0", (-0.01).formatFixed(1))
        assertEquals("10", 9.6.formatFixed(0))
        assertEquals("NaN", Double.NaN.formatFixed(2))
        assertEquals("Inf", Double.POSITIVE_INFINITY.formatFixed(2))
    }

    @Test
    fun percentOfZeroIsZero() {
        assertEquals(0.0, percentOf(5, 0))
        assertEquals(25.0, percentOf(1, 4))
    }
}
