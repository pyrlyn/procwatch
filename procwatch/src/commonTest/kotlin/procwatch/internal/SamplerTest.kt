package procwatch.internal

import procwatch.DiskSpace
import procwatch.LoadAverage
import procwatch.MonitorOptions
import procwatch.ProcessNotFoundException
import procwatch.RunState
import procwatch.SwapUsage
import procwatch.SystemInfo
import procwatch.SystemMemory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TestTimeSource

private const val MIB = 1024L * 1024

/** Probe whose next readings are set by the test. */
private class FakeProbe(private val cores: Int = 4) : PlatformProbe {
    var process: RawProcess? = rawProcess()
    var system: RawSystem = rawSystem(List(cores) { CpuTicks(0, 0, 0, 0) })

    override fun currentPid() = 1
    override fun isAlive(pid: Int) = process != null
    override fun systemInfo(): SystemInfo = error("unused")
    override fun diskSpace(path: String): DiskSpace = error("unused")
    override fun logicalCpuCount() = cores
    override fun totalMemoryBytes() = 1024 * MIB

    override fun readProcess(pid: Int, includeStatic: Boolean, includeThreads: Boolean, includeConnections: Boolean): RawProcess =
        process ?: throw ProcessNotFoundException(pid)

    override fun readSystem() = system
}

private fun rawProcess(
    userNanos: Long = 0,
    systemNanos: Long = 0,
    diskRead: Long? = 0,
    diskWritten: Long? = 0,
    contextSwitches: Long? = 0,
    startTimeMillis: Long = 1_000,
    threads: List<RawThread>? = null,
) = RawProcess(
    pid = 42, parentPid = 1, name = "fake", userId = 501, startTimeMillis = startTimeMillis, state = RunState.RUNNING,
    userNanos = userNanos, systemNanos = systemNanos, residentBytes = 256 * MIB, virtualBytes = 4096 * MIB,
    footprintBytes = null, peakBytes = null, swapBytes = null, diskReadBytes = diskRead, diskWrittenBytes = diskWritten,
    threadCount = threads?.size ?: 1, contextSwitches = contextSwitches, pageFaults = null, openFileDescriptors = 3,
    executablePath = "/bin/fake", arguments = listOf("fake"), threads = threads, network = null,
)

private fun rawSystem(
    cores: List<CpuTicks>,
    interfaces: List<RawInterface> = emptyList(),
    bits: Int = 64,
    coreIds: List<Int> = cores.indices.toList(),
) = RawSystem(
    coreTicks = cores,
    hasIoWait = true,
    tickCounterBits = bits,
    memory = SystemMemory(1024 * MIB, 512 * MIB, 256 * MIB, 128 * MIB, SwapUsage(0, 0)),
    loadAverage = LoadAverage(1.0, 0.5, 0.25),
    interfaces = interfaces,
    uptime = Duration.ZERO,
    coreIds = coreIds,
)

private fun iface(name: String, rx: Long, tx: Long, up: Boolean = true, loopback: Boolean = false) =
    RawInterface(name, up, loopback, rx, tx, rx / 100, tx / 100, 0, 0)

private fun thread(id: Long, cpuNanos: Long) = RawThread(id, "t$id", RunState.RUNNING, cpuNanos, 0, null)

class SamplerTest {
    private val clock = TestTimeSource()
    private val probe = FakeProbe(cores = 4)

    @Test
    fun cpuPercentagesAreRelativeToOneCoreAndNormalizedByCoreCount() {
        val sampler = ProcessSampler(42, MonitorOptions(collectSystem = false), probe, clock)
        clock += 1.seconds
        // 1.5 s user + 0.5 s system in a 1 s window: two cores fully busy.
        probe.process = rawProcess(userNanos = 1_500_000_000, systemNanos = 500_000_000)
        val report = assertNotNull(sampler.next())
        assertEquals(1.seconds, report.elapsed)
        assertEquals(150.0, report.cpu.userPercent, 1e-9)
        assertEquals(50.0, report.cpu.systemPercent, 1e-9)
        assertEquals(200.0, report.cpu.usagePercent, 1e-9)
        assertEquals(50.0, report.cpu.normalizedPercent, 1e-9)
        assertEquals(2.seconds, report.cpu.totalTime)
        assertEquals(25.0, report.memory.percentOfTotal, 1e-9)
        assertEquals("/bin/fake", report.info.executablePath)
        assertEquals(Instant.fromEpochMilliseconds(1_000), report.info.startTime)
        assertNull(report.system)
    }

    @Test
    fun countersBecomeRates() {
        val sampler = ProcessSampler(42, MonitorOptions(collectSystem = false), probe, clock)
        clock += 500.milliseconds
        probe.process = rawProcess(diskRead = 10 * MIB, diskWritten = MIB, contextSwitches = 300)
        val report = assertNotNull(sampler.next())
        val disk = assertNotNull(report.disk)
        assertEquals(10 * MIB, disk.read.total)
        assertEquals(20.0 * MIB, disk.read.perSecond, 1e-6)
        assertEquals(2.0 * MIB, disk.written.perSecond, 1e-6)
        assertEquals(600.0, assertNotNull(report.contextSwitches).perSecond, 1e-9)
        assertNull(report.pageFaults)
    }

    @Test
    fun unreadableDiskCountersGiveNull() {
        probe.process = rawProcess(diskRead = null, diskWritten = null)
        val sampler = ProcessSampler(42, MonitorOptions(collectSystem = false), probe, clock)
        clock += 1.seconds
        assertNull(assertNotNull(sampler.next()).disk)
    }

    @Test
    fun threadUsageIncludesNewThreads() {
        probe.process = rawProcess(threads = listOf(thread(1, 1_000_000_000), thread(2, 0)))
        val sampler = ProcessSampler(42, MonitorOptions(collectThreads = true, collectSystem = false), probe, clock)
        clock += 1.seconds
        probe.process = rawProcess(threads = listOf(thread(1, 1_250_000_000), thread(3, 500_000_000)))
        val threads = assertNotNull(assertNotNull(sampler.next()).threads).associateBy { it.id }
        assertEquals(setOf(1L, 3L), threads.keys)
        assertEquals(25.0, threads.getValue(1).usagePercent, 1e-9)
        assertEquals(50.0, threads.getValue(3).usagePercent, 1e-9)
    }

    @Test
    fun threadsAfterASampleWithoutThreadListShowNoSpike() {
        probe.process = rawProcess(threads = null)
        val sampler = ProcessSampler(42, MonitorOptions(collectThreads = true, collectSystem = false), probe, clock)
        clock += 1.seconds
        // An hour of CPU time, collected long before this one second window.
        probe.process = rawProcess(threads = listOf(thread(1, 3_600_000_000_000)))
        val first = assertNotNull(assertNotNull(sampler.next()).threads).single()
        assertEquals(0.0, first.usagePercent)
        assertEquals(3600.seconds, first.userTime)

        clock += 1.seconds
        probe.process = rawProcess(threads = listOf(thread(1, 3_600_250_000_000)))
        val second = assertNotNull(assertNotNull(sampler.next()).threads).single()
        assertEquals(25.0, second.usagePercent, 1e-9)
    }

    @Test
    fun exitedProcessEndsTheSampler() {
        val sampler = ProcessSampler(42, MonitorOptions(collectSystem = false), probe, clock)
        clock += 1.seconds
        assertNotNull(sampler.next())
        probe.process = null
        assertNull(sampler.next())
        // Stays finished even if a process with this PID shows up again.
        probe.process = rawProcess()
        assertNull(sampler.next())
    }

    @Test
    fun reusedPidEndsTheSampler() {
        val sampler = ProcessSampler(42, MonitorOptions(collectSystem = false), probe, clock)
        clock += 1.seconds
        probe.process = rawProcess(startTimeMillis = 99_000)
        assertNull(sampler.next())
    }

    @Test
    fun systemCpuIsTheSumOfPerCoreDeltas() {
        probe.system = rawSystem(List(4) { CpuTicks(100, 0, 100, 800) })
        val sampler = SystemSampler(probe, clock)
        clock += 1.seconds
        probe.system = rawSystem(
            listOf(
                CpuTicks(200, 0, 100, 800), // 100 % busy
                CpuTicks(150, 0, 150, 900), // 50 %: 25 user + 25 system
                CpuTicks(100, 0, 100, 900), // idle
                CpuTicks(100, 0, 100, 850, ioWait = 50), // idle, half of it waiting for I/O
            ),
        )
        val report = sampler.next()
        val cores = report.cpu.cores
        assertEquals(listOf(100.0, 50.0, 0.0, 0.0), cores.map { it.usagePercent })
        assertEquals(25.0, cores[1].userPercent, 1e-9)
        assertEquals(25.0, cores[1].systemPercent, 1e-9)
        // Weighted by ticks: 200 busy of 500 elapsed.
        assertEquals(40.0, report.cpu.usagePercent, 1e-9)
        assertEquals(60.0, report.cpu.idlePercent, 1e-9)
        assertEquals(10.0, assertNotNull(report.cpu.ioWaitPercent), 1e-9)
        assertEquals(1.0, report.loadAverage.oneMinute)
    }

    @Test
    fun coresAreMatchedByNumberWhenOneGoesOfflineAndReturns() {
        fun core(user: Long, idle: Long) = CpuTicks(user, 0, 0, idle)
        probe.system = rawSystem(listOf(core(1000, 0), core(0, 5000), core(200, 9000)))
        val sampler = SystemSampler(probe, clock)

        // Core 1 goes offline: core 2 is 25 % busy, not compared with core 1.
        clock += 1.seconds
        probe.system = rawSystem(listOf(core(1100, 0), core(225, 9075)), coreIds = listOf(0, 2))
        val without = sampler.next().cpu
        assertEquals(listOf(0, 2), without.cores.map { it.index })
        assertEquals(listOf(100.0, 25.0), without.cores.map { it.usagePercent })
        assertEquals(62.5, without.usagePercent, 1e-9)

        // It returns: core 2 stays 25 % busy; core 1 has no window yet and does not touch the total.
        clock += 1.seconds
        probe.system = rawSystem(listOf(core(1200, 0), core(3000, 5000), core(250, 9150)))
        val back = sampler.next().cpu
        assertEquals(listOf(0, 1, 2), back.cores.map { it.index })
        assertEquals(listOf(100.0, 0.0, 25.0), back.cores.map { it.usagePercent })
        assertEquals(62.5, back.usagePercent, 1e-9)

        clock += 1.seconds
        probe.system = rawSystem(listOf(core(1300, 0), core(3050, 5050), core(275, 9225)))
        assertEquals(listOf(100.0, 50.0, 25.0), sampler.next().cpu.cores.map { it.usagePercent })
    }

    @Test
    fun wrappedThirtyTwoBitTickCountersStayPositive() {
        val nearMax = (1L shl 32) - 50
        probe.system = rawSystem(listOf(CpuTicks(nearMax, 0, 0, 0)), bits = 32)
        val sampler = SystemSampler(probe, clock)
        clock += 1.seconds
        probe.system = rawSystem(listOf(CpuTicks(50, 0, 0, 100)), bits = 32)
        val core = sampler.next().cpu.cores.single()
        assertEquals(50.0, core.usagePercent, 1e-9)
        assertEquals(0L, tickDelta(5, 10, 64))
        assertEquals(15L, tickDelta(5, (1L shl 32) - 10, 32))
    }

    @Test
    fun interfaceRatesAndAggregates() {
        probe.system = rawSystem(
            List(4) { CpuTicks(0, 0, 0, 0) },
            listOf(iface("lo0", 0, 0, loopback = true), iface("en0", 1000, 500), iface("en1", 0, 0, up = false)),
        )
        val sampler = SystemSampler(probe, clock)
        clock += 2.seconds
        probe.system = rawSystem(
            List(4) { CpuTicks(0, 0, 0, 0) },
            listOf(
                iface("lo0", 10_000, 10_000, loopback = true),
                iface("en0", 5000, 2500),
                iface("en1", 9000, 9000, up = false),
                iface("utun9", 400, 200), // appeared during the window: no rate yet
            ),
        )
        val network = sampler.next().network
        val en0 = assertNotNull(network["en0"])
        assertEquals(2000.0, en0.received.perSecond, 1e-9)
        assertEquals(1000.0, en0.sent.perSecond, 1e-9)
        assertEquals(0.0, assertNotNull(network["utun9"]).received.perSecond)
        // Aggregates skip loopback and interfaces that are down.
        assertEquals(5400, network.received.total)
        assertEquals(2000.0, network.received.perSecond, 1e-9)
        assertTrue(network["missing"] == null)
    }
}
