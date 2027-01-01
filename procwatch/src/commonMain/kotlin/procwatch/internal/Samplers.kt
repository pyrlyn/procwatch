package procwatch.internal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import procwatch.CoreUsage
import procwatch.Counter
import procwatch.MonitorOptions
import procwatch.NetworkInterfaceReport
import procwatch.ProcessCpu
import procwatch.ProcessDisk
import procwatch.ProcessInfo
import procwatch.ProcessMemory
import procwatch.ProcessNotFoundException
import procwatch.ProcessReport
import procwatch.SystemCpu
import procwatch.SystemNetwork
import procwatch.SystemReport
import procwatch.ThreadReport
import procwatch.percentOf
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.time.TimeSource

/** Produces a report from the difference between the current and the previous raw sample. */
internal interface Sampler<T : Any> {
    /** Next report, or `null` when the source is gone (process exited). */
    fun next(): T?
}

/**
 * Emits `sampler.next()` every [interval] until it returns `null`. Sampling runs on
 * [Dispatchers.IO]; emission happens in the collector's context. Missed ticks are skipped.
 */
internal fun <T : Any> pollingFlow(interval: Duration, create: () -> Sampler<T>): Flow<T> = flow {
    val sampler = withContext(Dispatchers.IO) { create() }
    var deadline = TimeSource.Monotonic.markNow() + interval
    while (true) {
        val wait = -deadline.elapsedNow()
        if (wait.isPositive()) delay(wait)
        val value = withContext(Dispatchers.IO) { sampler.next() } ?: break
        emit(value)
        deadline += interval
        if (deadline.hasPassedNow()) deadline = TimeSource.Monotonic.markNow() + interval
    }
}

/** Seconds in a window, never zero so that rates stay finite. */
private fun Duration.safeSeconds(): Double = toDouble(DurationUnit.SECONDS).coerceAtLeast(1e-9)

private fun rate(current: Long, previous: Long?, seconds: Double): Double =
    if (previous == null) 0.0 else (current - previous).coerceAtLeast(0).toDouble() / seconds

private fun counter(current: Long?, previous: Long?, seconds: Double): Counter? =
    current?.let { Counter(it, rate(it, previous, seconds)) }

internal class ProcessSampler(
    val pid: Int,
    val options: MonitorOptions,
    private val probe: PlatformProbe,
    private val clock: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : Sampler<ProcessReport> {
    private val cores = probe.logicalCpuCount().coerceAtLeast(1)
    private val totalMemory = probe.totalMemoryBytes()
    private var previousMark = clock.markNow()
    private var previous: RawProcess = probe.readProcess(
        pid,
        includeStatic = true,
        includeThreads = options.collectThreads,
        includeConnections = false,
    )
    private val executablePath = previous.executablePath
    private val arguments = previous.arguments
    private val systemSampler = if (options.collectSystem) SystemSampler(probe, clock) else null
    private var exited = false

    override fun next(): ProcessReport? {
        if (exited) return null
        val mark = clock.markNow()
        val raw = try {
            probe.readProcess(pid, includeStatic = false, options.collectThreads, options.collectConnections)
        } catch (_: ProcessNotFoundException) {
            exited = true
            return null
        }
        val prev = previous
        if (raw.startTimeMillis != prev.startTimeMillis) {
            // Same PID, different start time: the original process exited and the PID was reused.
            exited = true
            return null
        }
        val elapsed = mark - previousMark
        val seconds = elapsed.safeSeconds()
        val windowNanos = seconds * 1e9

        val userPercent = (raw.userNanos - prev.userNanos).coerceAtLeast(0) * 100.0 / windowNanos
        val systemPercent = (raw.systemNanos - prev.systemNanos).coerceAtLeast(0) * 100.0 / windowNanos
        val usagePercent = userPercent + systemPercent

        val report = ProcessReport(
            timestamp = Clock.System.now(),
            elapsed = elapsed,
            info = ProcessInfo(
                pid = raw.pid,
                parentPid = raw.parentPid,
                name = raw.name,
                executablePath = executablePath,
                arguments = arguments,
                userId = raw.userId,
                startTime = Instant.fromEpochMilliseconds(raw.startTimeMillis),
                state = raw.state,
            ),
            cpu = ProcessCpu(
                userTime = raw.userNanos.nanoseconds,
                systemTime = raw.systemNanos.nanoseconds,
                usagePercent = usagePercent,
                userPercent = userPercent,
                systemPercent = systemPercent,
                normalizedPercent = usagePercent / cores,
            ),
            memory = ProcessMemory(
                residentBytes = raw.residentBytes,
                virtualBytes = raw.virtualBytes,
                footprintBytes = raw.footprintBytes,
                peakBytes = raw.peakBytes,
                swapBytes = raw.swapBytes,
                percentOfTotal = percentOf(raw.residentBytes, totalMemory),
            ),
            disk = if (raw.diskReadBytes != null && raw.diskWrittenBytes != null) {
                ProcessDisk(
                    read = Counter(raw.diskReadBytes, rate(raw.diskReadBytes, prev.diskReadBytes, seconds)),
                    written = Counter(raw.diskWrittenBytes, rate(raw.diskWrittenBytes, prev.diskWrittenBytes, seconds)),
                )
            } else {
                null
            },
            threadCount = raw.threadCount,
            threads = raw.threads?.let { threadReports(it, prev.threads, windowNanos) },
            openFileDescriptors = raw.openFileDescriptors,
            contextSwitches = counter(raw.contextSwitches, prev.contextSwitches, seconds),
            pageFaults = counter(raw.pageFaults, prev.pageFaults, seconds),
            network = raw.network,
            system = systemSampler?.next(),
        )
        previous = raw
        previousMark = mark
        return report
    }

    private fun threadReports(current: List<RawThread>, previous: List<RawThread>?, windowNanos: Double): List<ThreadReport> {
        val before = previous?.associateBy { it.id }
        return current.map { thread ->
            val total = thread.userNanos + thread.systemNanos
            val spent = when {
                // No list to compare with: lifetime CPU time is not usage over this window.
                before == null -> 0L
                // A thread missing from the previous list was created during the window.
                else -> total - (before[thread.id]?.let { it.userNanos + it.systemNanos } ?: 0L)
            }
            ThreadReport(
                id = thread.id,
                name = thread.name,
                state = thread.state,
                userTime = thread.userNanos.nanoseconds,
                systemTime = thread.systemNanos.nanoseconds,
                usagePercent = spent.coerceAtLeast(0) * 100.0 / windowNanos,
                lastCpu = thread.lastCpu,
            )
        }
    }
}

internal class SystemSampler(
    private val probe: PlatformProbe,
    private val clock: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : Sampler<SystemReport> {
    private var previousMark = clock.markNow()
    private var previous: RawSystem = probe.readSystem()

    override fun next(): SystemReport {
        val mark = clock.markNow()
        val raw = probe.readSystem()
        val prev = previous
        val elapsed = mark - previousMark
        val seconds = elapsed.safeSeconds()

        // Matched by number: Linux lists online cores only, so positions shift when one goes or returns.
        val previousCores = prev.coreIds.zip(prev.coreTicks).toMap()
        val coreDeltas = raw.coreIds.zip(raw.coreTicks) { id, ticks ->
            ticksDelta(ticks, previousCores[id], raw.tickCounterBits)
        }
        val cores = raw.coreIds.zip(coreDeltas) { id, delta ->
            val b = Breakdown.of(delta)
            CoreUsage(id, b.usage, b.user, b.system, b.idle)
        }
        val total = Breakdown.of(coreDeltas.fold(CpuTicks(0, 0, 0, 0), ::plus))

        val previousInterfaces = prev.interfaces.associateBy { it.name }
        val interfaces = raw.interfaces.map { iface ->
            val old = previousInterfaces[iface.name]
            NetworkInterfaceReport(
                name = iface.name,
                isUp = iface.isUp,
                isLoopback = iface.isLoopback,
                received = Counter(iface.rxBytes, rate(iface.rxBytes, old?.rxBytes, seconds)),
                sent = Counter(iface.txBytes, rate(iface.txBytes, old?.txBytes, seconds)),
                packetsReceived = Counter(iface.rxPackets, rate(iface.rxPackets, old?.rxPackets, seconds)),
                packetsSent = Counter(iface.txPackets, rate(iface.txPackets, old?.txPackets, seconds)),
                receiveErrors = iface.rxErrors,
                sendErrors = iface.txErrors,
            )
        }

        previous = raw
        previousMark = mark
        return SystemReport(
            timestamp = Clock.System.now(),
            elapsed = elapsed,
            cpu = SystemCpu(
                usagePercent = total.usage,
                userPercent = total.user,
                systemPercent = total.system,
                idlePercent = total.idle,
                ioWaitPercent = if (raw.hasIoWait) total.ioWait else null,
                cores = cores,
            ),
            memory = raw.memory,
            loadAverage = raw.loadAverage,
            network = SystemNetwork(interfaces),
            uptime = raw.uptime,
        )
    }

    private class Breakdown(val usage: Double, val user: Double, val system: Double, val idle: Double, val ioWait: Double) {
        companion object {
            fun of(d: CpuTicks): Breakdown {
                val user = d.user + d.nice
                val system = d.system + d.irq + d.softIrq
                val total = (user + system + d.idle + d.ioWait + d.steal).toDouble()
                if (total <= 0.0) return Breakdown(0.0, 0.0, 0.0, 100.0, 0.0)
                val idle = (d.idle + d.ioWait) * 100.0 / total
                return Breakdown(
                    usage = 100.0 - idle,
                    user = user * 100.0 / total,
                    system = system * 100.0 / total,
                    idle = idle,
                    ioWait = d.ioWait * 100.0 / total,
                )
            }
        }
    }
}

/** Per-field difference; zero for a core missing from the previous sample, which has no window yet. */
private fun ticksDelta(current: CpuTicks, previous: CpuTicks?, bits: Int): CpuTicks {
    if (previous == null) return CpuTicks(0, 0, 0, 0)
    fun d(now: Long, before: Long) = tickDelta(now, before, bits)
    return CpuTicks(
        user = d(current.user, previous.user),
        nice = d(current.nice, previous.nice),
        system = d(current.system, previous.system),
        idle = d(current.idle, previous.idle),
        ioWait = d(current.ioWait, previous.ioWait),
        irq = d(current.irq, previous.irq),
        softIrq = d(current.softIrq, previous.softIrq),
        steal = d(current.steal, previous.steal),
    )
}

private fun plus(a: CpuTicks, b: CpuTicks) = CpuTicks(
    a.user + b.user, a.nice + b.nice, a.system + b.system, a.idle + b.idle,
    a.ioWait + b.ioWait, a.irq + b.irq, a.softIrq + b.softIrq, a.steal + b.steal,
)

/** Difference of two monotonically increasing counters, tolerating wrap-around of [bits]-wide counters. */
internal fun tickDelta(current: Long, previous: Long, bits: Int): Long = when {
    current >= previous -> current - previous
    bits < 64 -> current + (1L shl bits) - previous
    else -> 0L
}
