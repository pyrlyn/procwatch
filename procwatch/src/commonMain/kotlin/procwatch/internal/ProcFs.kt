package procwatch.internal

import procwatch.AddressFamily
import procwatch.RunState
import procwatch.SocketConnection
import procwatch.TcpState
import procwatch.TransportProtocol

/**
 * Pure parsers for Linux procfs text files. They live in common code so they can be unit-tested
 * on any host; only the Linux backend calls them in production.
 */
internal object ProcFs {

    /** Selected fields of `/proc/<pid>/stat` and `/proc/<pid>/task/<tid>/stat`. */
    class Stat(
        val name: String,
        val state: Char,
        val parentPid: Int,
        val minorFaults: Long,
        val majorFaults: Long,
        val userTicks: Long,
        val systemTicks: Long,
        val threadCount: Int,
        val startTicks: Long,
        val virtualBytes: Long,
        val residentPages: Long,
        val processor: Int?,
    )

    /**
     * Parses a `stat` line. The command name is enclosed in parentheses and may itself contain
     * spaces and parentheses, so fields are counted from the *last* `)`.
     */
    fun parseStat(text: String): Stat {
        val open = text.indexOf('(')
        val close = text.lastIndexOf(')')
        require(open in 0..<close) { "malformed stat: $text" }
        val name = text.substring(open + 1, close)
        // fields[0] is field #3 (state) of proc(5).
        val fields = text.substring(close + 1).trim().split(' ')
        require(fields.size >= 22) { "malformed stat: too few fields" }
        fun long(field: Int) = fields[field - 3].toLong()
        return Stat(
            name = name,
            state = fields[0].first(),
            parentPid = long(4).toInt(),
            minorFaults = long(10),
            majorFaults = long(12),
            userTicks = long(14),
            systemTicks = long(15),
            threadCount = long(20).toInt(),
            startTicks = long(22),
            virtualBytes = long(23),
            residentPages = long(24),
            processor = fields.getOrNull(39 - 3)?.toIntOrNull(),
        )
    }

    fun runState(code: Char): RunState = when (code) {
        'R' -> RunState.RUNNING
        'S' -> RunState.SLEEPING
        'D' -> RunState.UNINTERRUPTIBLE
        'T', 't' -> RunState.STOPPED
        'Z', 'X', 'x' -> RunState.ZOMBIE
        'I' -> RunState.IDLE
        else -> RunState.UNKNOWN
    }

    /** `Key:   value` files such as `/proc/<pid>/status`, `/proc/<pid>/io`, `/proc/meminfo`. */
    fun parseKeyValues(text: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (line in text.lineSequence()) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            result[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
        }
        return result
    }

    /** `1234 kB` → bytes; a bare number is returned as is. */
    fun bytes(values: Map<String, String>, key: String): Long? {
        val raw = values[key] ?: return null
        val parts = raw.split(' ', '\t').filter { it.isNotEmpty() }
        val number = parts.firstOrNull()?.toLongOrNull() ?: return null
        return if (parts.getOrNull(1).equals("kB", ignoreCase = true)) number * 1024 else number
    }

    /** First number of a multi-value line, e.g. the real UID in `Uid: 1000 1000 1000 1000`. */
    fun firstNumber(values: Map<String, String>, key: String): Long? =
        values[key]?.split(' ', '\t')?.firstOrNull { it.isNotEmpty() }?.toLongOrNull()

    /** `/etc/os-release`: `KEY=value` or `KEY="quoted value"` lines. */
    fun parseOsRelease(text: String): Map<String, String> = text.lineSequence()
        .filter { '=' in it && !it.startsWith('#') }
        .associate { line ->
            val key = line.substringBefore('=').trim()
            val value = line.substringAfter('=').trim().removeSurrounding("\"").removeSurrounding("'")
            key to value
        }

    /** `model name` from `/proc/cpuinfo` (x86, some ARM kernels), else `null`. */
    fun cpuModel(cpuInfo: String): String? = cpuInfo.lineSequence()
        .firstOrNull { it.startsWith("model name") }
        ?.substringAfter(':')?.trim()?.ifEmpty { null }

    /** Distinct `(physical id, core id)` pairs in `/proc/cpuinfo`, or `null` when the kernel omits them. */
    fun physicalCores(cpuInfo: String): Int? {
        val cores = HashSet<Pair<String, String>>()
        for (block in cpuInfo.split("\n\n")) {
            val values = parseKeyValues(block)
            val core = values["core id"] ?: continue
            cores += (values["physical id"] ?: "0") to core
        }
        return cores.size.takeIf { it > 0 }
    }

    /** `/proc/<pid>/cmdline`: NUL-separated arguments. */
    fun parseCmdline(text: String): List<String> = text.split('\u0000').dropLastWhile { it.isEmpty() }

    /** @property coreIds the `N` of the `cpuN` line behind the entry of [cores] at the same position. */
    class CpuStat(val total: CpuTicks, val coreIds: List<Int>, val cores: List<CpuTicks>, val bootTimeSeconds: Long?)

    /** `/proc/stat`: the aggregate `cpu` line, one `cpuN` line per online core, and `btime`. */
    fun parseCpuStat(text: String): CpuStat {
        var total: CpuTicks? = null
        val cores = ArrayList<Pair<Int, CpuTicks>>()
        var bootTime: Long? = null
        for (line in text.lineSequence()) {
            if (line.startsWith("cpu")) {
                val parts = line.split(' ').filter { it.isNotEmpty() }
                val values = parts.drop(1).map { it.toLongOrNull() ?: 0L }
                fun v(i: Int) = values.getOrElse(i) { 0L }
                // user nice system idle iowait irq softirq steal (guest time is already in user)
                val ticks = CpuTicks(v(0), v(1), v(2), v(3), v(4), v(5), v(6), v(7))
                val index = parts[0].removePrefix("cpu")
                if (index.isEmpty()) total = ticks else index.toIntOrNull()?.let { cores += it to ticks }
            } else if (line.startsWith("btime")) {
                bootTime = line.substringAfter(' ').trim().toLongOrNull()
            }
        }
        cores.sortBy { it.first }
        return CpuStat(total ?: CpuTicks(0, 0, 0, 0), cores.map { it.first }, cores.map { it.second }, bootTime)
    }

    class NetDevRow(
        val name: String,
        val rxBytes: Long,
        val rxPackets: Long,
        val rxErrors: Long,
        val txBytes: Long,
        val txPackets: Long,
        val txErrors: Long,
    )

    /** `/proc/net/dev`: two header lines, then `iface: rx(8 columns) tx(8 columns)`. */
    fun parseNetDev(text: String): List<NetDevRow> = text.lineSequence().mapNotNull { line ->
        val colon = line.indexOf(':')
        if (colon < 0) return@mapNotNull null
        val name = line.substring(0, colon).trim()
        val v = line.substring(colon + 1).split(' ').filter { it.isNotEmpty() }.map { it.toLongOrNull() ?: 0L }
        if (v.size < 16) return@mapNotNull null
        NetDevRow(name, rxBytes = v[0], rxPackets = v[1], rxErrors = v[2], txBytes = v[8], txPackets = v[9], txErrors = v[10])
    }.toList()

    /**
     * `/proc/<pid>/net/{tcp,tcp6,udp,udp6}`. Only rows whose socket inode is in [inodes] are returned.
     * Addresses are hex-encoded 32-bit words in host byte order, hence [littleEndian].
     */
    fun parseSockets(
        text: String,
        protocol: TransportProtocol,
        family: AddressFamily,
        inodes: Set<Long>,
        littleEndian: Boolean = true,
    ): List<SocketConnection> {
        val result = ArrayList<SocketConnection>()
        for (line in text.lineSequence().drop(1)) {
            val f = line.split(' ').filter { it.isNotEmpty() }
            if (f.size < 10) continue
            val inode = f[9].toLongOrNull() ?: continue
            if (inode !in inodes) continue
            val (localAddress, localPort) = decodeEndpoint(f[1], littleEndian) ?: continue
            val (remoteAddress, remotePort) = decodeEndpoint(f[2], littleEndian) ?: continue
            val connected = remotePort != 0
            result += SocketConnection(
                protocol = protocol,
                family = family,
                localAddress = localAddress,
                localPort = localPort,
                remoteAddress = if (connected) remoteAddress else null,
                remotePort = if (connected) remotePort else null,
                state = if (protocol == TransportProtocol.TCP) tcpState(f[3].toIntOrNull(16) ?: -1) else null,
            )
        }
        return result
    }

    /** Linux `tcp_states.h` numbering. */
    fun tcpState(code: Int): TcpState = when (code) {
        0x01 -> TcpState.ESTABLISHED
        0x02 -> TcpState.SYN_SENT
        0x03 -> TcpState.SYN_RECEIVED
        0x04 -> TcpState.FIN_WAIT_1
        0x05 -> TcpState.FIN_WAIT_2
        0x06 -> TcpState.TIME_WAIT
        0x07 -> TcpState.CLOSED
        0x08 -> TcpState.CLOSE_WAIT
        0x09 -> TcpState.LAST_ACK
        0x0A -> TcpState.LISTEN
        0x0B -> TcpState.CLOSING
        else -> TcpState.UNKNOWN
    }

    /** `0100007F:1F90` → `127.0.0.1` to `8080`. */
    private fun decodeEndpoint(hex: String, littleEndian: Boolean): Pair<String, Int>? {
        val colon = hex.indexOf(':')
        if (colon < 0) return null
        val port = hex.substring(colon + 1).toIntOrNull(16) ?: return null
        val addressHex = hex.substring(0, colon)
        if (addressHex.length != 8 && addressHex.length != 32) return null
        val bytes = ByteArray(addressHex.length / 2)
        for (word in 0 until addressHex.length / 8) {
            val value = addressHex.substring(word * 8, word * 8 + 8).toLongOrNull(16) ?: return null
            for (i in 0 until 4) {
                val shift = if (littleEndian) i * 8 else (3 - i) * 8
                bytes[word * 4 + i] = (value shr shift).toByte()
            }
        }
        return formatIp(bytes) to port
    }
}

/** Formats a 4-byte IPv4 or 16-byte IPv6 address (RFC 5952 compression, IPv4-mapped as `::ffff:a.b.c.d`). */
internal fun formatIp(bytes: ByteArray): String {
    fun u(i: Int) = bytes[i].toInt() and 0xFF
    if (bytes.size == 4) return "${u(0)}.${u(1)}.${u(2)}.${u(3)}"
    require(bytes.size == 16) { "IP address must have 4 or 16 bytes, had ${bytes.size}" }

    val isV4Mapped = (0 until 10).all { bytes[it] == 0.toByte() } && u(10) == 0xFF && u(11) == 0xFF
    if (isV4Mapped) return "::ffff:${u(12)}.${u(13)}.${u(14)}.${u(15)}"

    val groups = IntArray(8) { (u(it * 2) shl 8) or u(it * 2 + 1) }
    // Longest run of zero groups (length >= 2) is replaced by "::".
    var bestStart = -1
    var bestLength = 0
    var i = 0
    while (i < 8) {
        if (groups[i] != 0) { i++; continue }
        val start = i
        while (i < 8 && groups[i] == 0) i++
        if (i - start > bestLength) { bestStart = start; bestLength = i - start }
    }
    if (bestLength < 2) bestStart = -1

    return buildString {
        var g = 0
        while (g < 8) {
            if (g == bestStart) {
                append("::")
                g += bestLength
                continue
            }
            if (isNotEmpty() && !endsWith(':')) append(':')
            append(groups[g].toString(16))
            g++
        }
    }
}
