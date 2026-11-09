package procwatch.internal

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.closedir
import platform.posix.errno
import platform.posix.open
import platform.posix.opendir
import platform.posix.read
import platform.posix.readdir
import platform.posix.readlink

/** A failed system call on [path]; [code] is the `errno` value. */
internal class PosixException(val code: Int, val path: String) : Exception("$path: ${errorText(code)}")

/**
 * Reads a whole file. procfs files report size 0, so the file is read until EOF
 * instead of trusting `stat`.
 */
internal fun readText(path: String): String {
    val fd = open(path, O_RDONLY or O_CLOEXEC)
    if (fd < 0) throw PosixException(errno, path)
    try {
        var buffer = ByteArray(8192)
        var size = 0
        while (true) {
            if (size == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
            val target = buffer
            val n = target.usePinned { read(fd, it.addressOf(size), (target.size - size).convert()) }
            if (n < 0) {
                val code = errno
                if (code == EINTR) continue
                throw PosixException(code, path)
            }
            if (n == 0L) break
            size += n.toInt()
        }
        return buffer.decodeToString(0, size)
    } finally {
        close(fd)
    }
}

internal fun readTextOrNull(path: String): String? = try {
    readText(path)
} catch (_: PosixException) {
    null
}

internal fun readLink(path: String): String? = memScoped {
    val capacity = 4096
    val buffer = allocArray<ByteVar>(capacity)
    val n = readlink(path, buffer, capacity.convert())
    if (n < 0) null else buffer.readBytes(n.toInt()).decodeToString()
}

/** Entry names of a directory, without `.` and `..`. */
internal fun listDir(path: String): List<String> {
    val dir = opendir(path) ?: throw PosixException(errno, path)
    try {
        val names = ArrayList<String>()
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name != "." && name != "..") names += name
        }
        return names
    } finally {
        closedir(dir)
    }
}
