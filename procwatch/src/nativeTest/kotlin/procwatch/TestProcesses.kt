package procwatch

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.SIGTERM
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.clock
import platform.posix.close
import platform.posix.fgets
import platform.posix.getsockname
import platform.posix.kill
import platform.posix.listen
import platform.posix.memset
import platform.posix.pclose
import platform.posix.popen
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

/**
 * Starts `sleep [seconds]` in the background through `/bin/sh` and returns its PID.
 * The shell exits immediately, so the sleeper is re-parented to init, which reaps it.
 */
internal fun spawnSleep(seconds: Int): Int {
    val pipe = popen("sleep $seconds >/dev/null 2>&1 & echo \$!", "r") ?: error("popen failed")
    try {
        val line = memScoped {
            val buffer = allocArray<ByteVar>(64)
            fgets(buffer, 64, pipe)?.toKString()
        }
        return line?.trim()?.toIntOrNull() ?: error("could not read pid: $line")
    } finally {
        pclose(pipe)
    }
}

/**
 * A child that exits after a second and stays a zombie: the shell that started it has by then become
 * another `sleep`, which never waits for children. Closing ends that `sleep`, and init reaps the zombie.
 */
internal class ZombieProcess : AutoCloseable {
    private val pipe = popen("sleep 1 >/dev/null 2>&1 & echo \$\$ \$!; exec sleep 60 >/dev/null 2>&1", "r")
        ?: error("popen failed")
    private val parent: Int
    val pid: Int

    init {
        val line = memScoped {
            val buffer = allocArray<ByteVar>(64)
            fgets(buffer, 64, pipe)?.toKString()
        }
        val pids = line.orEmpty().trim().split(' ').mapNotNull { it.toIntOrNull() }
        check(pids.size == 2) { "could not read pids: $line" }
        parent = pids[0]
        pid = pids[1]
    }

    /** Whether the kernel still knows the PID; true for a zombie. */
    fun exists(): Boolean = kill(pid, 0) == 0

    override fun close() {
        kill(parent, SIGTERM)
        pclose(pipe)
    }
}

/** Keeps the CPU busy until this process has used [time] of it since it started. */
internal fun useCpuTime(time: Duration) {
    // POSIX sets CLOCKS_PER_SEC to one million, so clock() counts microseconds.
    while (clock().convert<Long>().microseconds < time) { /* The calls are the load. */ }
}

/** A TCP socket listening on 127.0.0.1 at an ephemeral port. */
internal class TcpListener : AutoCloseable {
    val fd: Int = socket(AF_INET, SOCK_STREAM, 0)
    val port: Int

    init {
        check(fd >= 0) { "socket failed" }
        port = memScoped {
            val address = alloc<sockaddr_in>()
            memset(address.ptr, 0, sizeOf<sockaddr_in>().convert())
            address.sin_family = AF_INET.convert()
            address.sin_port = 0u.convert()
            address.sin_addr.s_addr = 0x0100007Fu // 127.0.0.1 in network byte order on little-endian hosts
            check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
            check(listen(fd, 1) == 0) { "listen failed" }
            val length = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
            check(getsockname(fd, address.ptr.reinterpret(), length.ptr) == 0) { "getsockname failed" }
            val raw = address.sin_port.toInt()
            ((raw and 0xFF) shl 8) or ((raw shr 8) and 0xFF)
        }
    }

    override fun close() {
        close(fd)
    }
}
