package procwatch.cli

import kotlinx.coroutines.runBlocking
import procwatch.MonitorOptions
import procwatch.ProcWatch
import procwatch.ProcWatchException
import procwatch.ProcessReport
import procwatch.SystemReport
import procwatch.formatBytes
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val USAGE = """procwatch — live resource usage of a process

Usage: procwatch [PID] [options]

  PID               process to watch (default: procwatch itself)
  -i, --interval MS refresh interval in milliseconds (default 1000)
  -t, --threads     show the busiest threads
  -n, --count N     stop after N reports
      --once        print a single report and exit (same as -n 1)
      --plain       do not clear the screen between reports
  -h, --help        show this help
"""

private class Args(
    val pid: Int,
    val interval: Duration,
    val threads: Boolean,
    val count: Int?,
    val plain: Boolean,
)

private fun parseArgs(args: Array<String>): Args {
    var pid: Int? = null
    var interval = 1000L
    var threads = false
    var count: Int? = null
    var plain = false
    var i = 0
    fun value(): String = args.getOrNull(++i) ?: fail("missing value for ${args[i - 1]}")
    while (i < args.size) {
        when (val arg = args[i]) {
            "-h", "--help" -> { println(USAGE); exitProcess(0) }
            "-i", "--interval" -> interval = value().toLongOrNull()?.takeIf { it > 0 } ?: fail("bad interval")
            "-t", "--threads" -> threads = true
            "-n", "--count" -> count = value().toIntOrNull()?.takeIf { it > 0 } ?: fail("bad count")
            "--once" -> count = 1
            "--plain" -> plain = true
            else -> pid = arg.toIntOrNull()?.takeIf { it > 0 } ?: fail("unknown argument: $arg")
        }
        i++
    }
    return Args(pid ?: ProcWatch.currentPid, interval.milliseconds, threads, count, plain)
}

private fun fail(message: String): Nothing {
    println("procwatch: $message\n\n$USAGE")
    exitProcess(2)
}

fun main(args: Array<String>) {
    val options = parseArgs(args)
    val info = ProcWatch.systemInfo()
    val header = "${info.osName} ${info.osVersion} · ${info.cpuModel ?: info.architecture} · " +
        "${info.logicalCores} cores · ${formatBytes(info.totalMemoryBytes)} RAM"
    try {
        runBlocking {
            var shown = 0
            ProcWatch.watch(
                options.pid,
                MonitorOptions(interval = options.interval, collectThreads = options.threads),
            ).collect { report ->
                if (!options.plain) print("\u001b[H\u001b[2J")
                println(header)
                println(render(report, options.threads))
                shown++
                if (options.count != null && shown >= options.count) exitProcess(0)
            }
            println("Process ${options.pid} has exited.")
        }
    } catch (e: ProcWatchException) {
        println("procwatch: ${e.message}")
        exitProcess(1)
    }
}

private fun render(r: ProcessReport, showThreads: Boolean): String = buildString {
    val p = r.info
    appendLine()
    appendLine("PID ${p.pid}  ${p.name}  [${p.state}]  parent ${p.parentPid}  uid ${p.userId}")
    p.executablePath?.let { appendLine("  exe   $it") }
    p.arguments?.takeIf { it.size > 1 }?.let { args -> appendLine("  args  " + args.drop(1).joinToString(" ").replace('\n', ' ').take(160)) }
    appendLine("  started ${p.startTime}  (window ${r.elapsed.inWholeMilliseconds} ms)")
    appendLine()

    val c = r.cpu
    appendLine(
        "CPU      ${pct(c.usagePercent)}  user ${pct(c.userPercent)}  sys ${pct(c.systemPercent)}" +
            "  = ${pct(c.normalizedPercent)} of machine   time ${duration(c.totalTime)}",
    )
    val m = r.memory
    append("Memory   RSS ${formatBytes(m.residentBytes)} (${pct(m.percentOfTotal)} of RAM)")
    m.footprintBytes?.let { append("  footprint ${formatBytes(it)}") }
    m.peakBytes?.let { append("  peak ${formatBytes(it)}") }
    m.swapBytes?.let { append("  swap ${formatBytes(it)}") }
    appendLine("  virtual ${formatBytes(m.virtualBytes)}")
    r.disk?.let {
        appendLine(
            "Disk     read ${formatBytes(it.read.perSecond.roundToLong())}/s (${formatBytes(it.read.total)})" +
                "  write ${formatBytes(it.written.perSecond.roundToLong())}/s (${formatBytes(it.written.total)})",
        )
    } ?: appendLine("Disk     n/a (access denied)")
    append("Threads  ${r.threadCount}")
    r.openFileDescriptors?.let { append("   FDs $it") }
    r.contextSwitches?.let { append("   ctx-sw ${it.perSecond.roundToLong()}/s") }
    r.pageFaults?.let { append("   faults ${it.perSecond.roundToLong()}/s") }
    appendLine()

    r.network?.let { net ->
        appendLine(
            "Sockets  ${net.socketCount} total  tcp ${net.tcp.size} (listen ${net.listening.size}, " +
                "established ${net.established.size})  udp ${net.udp.size}",
        )
        net.connections.take(8).forEach { appendLine("  $it") }
        if (net.connections.size > 8) appendLine("  … ${net.connections.size - 8} more")
    }

    if (showThreads) {
        r.threads?.sortedByDescending { it.usagePercent }?.take(8)?.let { threads ->
            appendLine()
            appendLine("Top threads")
            threads.forEach { t ->
                val core = t.lastCpu?.let { " cpu$it" } ?: ""
                appendLine("  ${t.id.toString().padStart(9)} ${pct(t.usagePercent)} ${t.state.name.padEnd(9)}$core ${t.name ?: ""}")
            }
        }
    }

    r.system?.let { appendSystem(it) }
}

private fun StringBuilder.appendSystem(s: SystemReport) {
    appendLine()
    val cpu = s.cpu
    append("SYSTEM   CPU ${pct(cpu.usagePercent)}  user ${pct(cpu.userPercent)}  sys ${pct(cpu.systemPercent)}")
    cpu.ioWaitPercent?.let { append("  iowait ${pct(it)}") }
    appendLine(
        "   load ${fixed(s.loadAverage.oneMinute)} ${fixed(s.loadAverage.fiveMinutes)} ${fixed(s.loadAverage.fifteenMinutes)}" +
            "   up ${duration(s.uptime)}",
    )
    cpu.cores.chunked(4).forEach { row ->
        appendLine(row.joinToString("  ") { core -> "cpu${core.index.toString().padEnd(2)} ${bar(core.usagePercent)} ${pct(core.usagePercent)}" })
    }
    val mem = s.memory
    appendLine(
        "Memory   used ${formatBytes(mem.usedBytes)} / ${formatBytes(mem.totalBytes)} (${pct(mem.usagePercent)})" +
            "  available ${formatBytes(mem.availableBytes)}  cached ${formatBytes(mem.cachedBytes)}" +
            "  swap ${formatBytes(mem.swap.usedBytes)} / ${formatBytes(mem.swap.totalBytes)}",
    )
    val net = s.network
    append("Network  ↓ ${formatBytes(net.received.perSecond.roundToLong())}/s  ↑ ${formatBytes(net.sent.perSecond.roundToLong())}/s")
    val busiest = net.interfaces.filter { it.isUp && !it.isLoopback }
        .sortedByDescending { it.received.perSecond + it.sent.perSecond }
        .take(3)
    if (busiest.isNotEmpty()) {
        append("   ")
        append(busiest.joinToString("  ") { "${it.name} ↓${formatBytes(it.received.perSecond.roundToLong())}/s ↑${formatBytes(it.sent.perSecond.roundToLong())}/s" })
    }
    appendLine()
    val disk = ProcWatch.diskSpace("/")
    appendLine("Disk /   free ${formatBytes(disk.availableBytes)} of ${formatBytes(disk.totalBytes)} (${pct(disk.usagePercent)} used)")
}

private fun bar(percent: Double, width: Int = 10): String {
    val filled = (percent / 100.0 * width).roundToInt().coerceIn(0, width)
    return "[" + "|".repeat(filled) + " ".repeat(width - filled) + "]"
}

private fun fixed(value: Double, decimals: Int = 2): String {
    var factor = 1L
    repeat(decimals) { factor *= 10 }
    val scaled = (value * factor).roundToLong()
    return "${scaled / factor}.${(scaled % factor).toString().padStart(decimals, '0')}"
}

private fun pct(value: Double): String = (fixed(value, 1) + "%").padStart(6)

private fun duration(d: Duration): String {
    val total = d.inWholeSeconds
    val days = total / 86_400
    val hours = total % 86_400 / 3600
    val minutes = total % 3600 / 60
    val seconds = total % 60
    return when {
        days > 0 -> "${days}d ${hours}h ${minutes}m"
        hours > 0 -> "${hours}h ${minutes}m ${seconds}s"
        minutes > 0 -> "${minutes}m ${seconds}s"
        else -> "${fixed(d.inWholeMilliseconds / 1000.0, 2)}s"
    }
}
