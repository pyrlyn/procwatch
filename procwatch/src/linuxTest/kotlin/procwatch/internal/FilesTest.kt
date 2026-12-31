package procwatch.internal

import platform.posix.getpid
import platform.posix.symlink
import platform.posix.unlink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FilesTest {
    private val link = "/tmp/procwatch-readlink-${getpid()}"

    @AfterTest
    fun removeLink() {
        unlink(link)
    }

    @Test
    fun readLinkReturnsTargetsThatFillTheBufferWhole() {
        // Around the first buffer (8 bytes) and the doubled ones; 4095 is the longest target Linux allows.
        for (length in listOf(1, 7, 8, 9, 16, 17, 4095)) {
            val target = "/".padEnd(length, 'x')
            unlink(link)
            assertEquals(0, symlink(target, link))
            assertEquals(target, readLink(link, initialCapacity = 8), "target of $length bytes")
            assertEquals(target, readLink(link), "target of $length bytes")
        }
    }

    @Test
    fun readLinkOfAMissingFileIsNull() {
        assertNull(readLink("$link-missing"))
    }
}
