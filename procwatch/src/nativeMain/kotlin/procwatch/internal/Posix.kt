package procwatch.internal

import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.EPERM
import platform.posix.errno
import platform.posix.getloadavg
import platform.posix.getpid
import platform.posix.kill
import platform.posix.strerror
import platform.posix.uname
import platform.posix.utsname
import procwatch.LoadAverage

internal fun posixCurrentPid(): Int = getpid()

/** `kill(pid, 0)` succeeds, or fails with EPERM, for every existing process. */
internal fun posixProcessExists(pid: Int): Boolean = pid > 0 && (kill(pid, 0) == 0 || errno == EPERM)

internal fun posixLoadAverage(): LoadAverage = memScoped {
    val values = allocArray<DoubleVar>(3)
    if (getloadavg(values, 3) != 3) return LoadAverage(0.0, 0.0, 0.0)
    LoadAverage(values[0], values[1], values[2])
}

internal class Uname(val sysname: String, val nodename: String, val release: String, val machine: String)

internal fun posixUname(): Uname = memScoped {
    val u = alloc<utsname>()
    if (uname(u.ptr) != 0) return Uname("", "", "", "")
    Uname(u.sysname.toKString(), u.nodename.toKString(), u.release.toKString(), u.machine.toKString())
}

internal fun errorText(code: Int): String = strerror(code)?.toKString() ?: "errno $code"
