package procwatch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.isActive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Tests against the real operating system, measuring this test process and children it starts. */
class LiveTest {
    private val self = ProcWatch.currentPid

    @Test
    fun measuresTheCurrentProcess() = runBlocking {
        // Linux counts CPU time in whole ticks of 10 ms, separately for user and kernel mode, so a process
        // that has just started may still show zero. 50 ms is more than one tick of either kind.
        useCpuTime(50.milliseconds)
        val report = ProcWatch.measure(self, MonitorOptions(interval = 200.milliseconds, collectThreads = true))
        assertEquals(self, report.pid)
        assertTrue(report.info.name.isNotEmpty(), "empty name")
        assertTrue(report.info.executablePath?.isNotEmpty() ?: true, "empty executable path")
        assertTrue(report.info.state != RunState.ZOMBIE, "state ${report.info.state}")
        val memory = report.memory
        assertTrue(memory.residentBytes > 0, "resident ${memory.residentBytes}")
        assertTrue(
            memory.virtualBytes >= memory.residentBytes,
            "virtual ${memory.virtualBytes}, resident ${memory.residentBytes}",
        )
        assertTrue(report.cpu.totalTime.isPositive(), "CPU time ${report.cpu.totalTime}")
        assertTrue(report.threadCount >= 1, "threads ${report.threadCount}")
        assertEquals(report.threadCount.toDouble(), assertNotNull(report.threads).size.toDouble(), report.threadCount * 0.5)
        assertTrue(assertNotNull(report.openFileDescriptors) >= 3, "descriptors ${report.openFileDescriptors}")
        assertTrue(report.elapsed >= 150.milliseconds, "elapsed ${report.elapsed}")

        val system = assertNotNull(report.system)
        assertEquals(ProcWatch.systemInfo().logicalCores, system.cpu.cores.size)
        assertTrue(system.cpu.usagePercent in 0.0..100.0, "machine CPU ${system.cpu.usagePercent}")
        assertTrue(system.memory.totalBytes > 0, "total memory ${system.memory.totalBytes}")
        assertTrue(system.memory.availableBytes in 0..system.memory.totalBytes, "memory ${system.memory}")
        assertTrue(system.uptime.isPositive(), "uptime ${system.uptime}")
        assertTrue(system.network.interfaces.any { it.isLoopback }, "interfaces ${system.network.interfaces}")
        assertTrue(report.summary().startsWith("pid $self "), report.summary())
    }

    @Test
    fun detectsCpuBurn() = runBlocking {
        val burner = launch(Dispatchers.IO) {
            var x = 0L
            val start = TimeSource.Monotonic.markNow()
            while (isActive && start.elapsedNow() < 5.seconds) x += x xor 31
            if (x == 42L) println(x)
        }
        try {
            val report = ProcWatch.measure(self, MonitorOptions(interval = 500.milliseconds, collectSystem = false))
            // Lenient: the machine running the tests may be heavily loaded.
            assertTrue(report.cpu.usagePercent > 10.0, "cpu ${report.cpu.usagePercent}")
            assertTrue(report.cpu.normalizedPercent <= report.cpu.usagePercent)
        } finally {
            burner.cancel()
        }
    }

    @Test
    fun seesItsOwnListeningSocket() = runBlocking {
        TcpListener().use { listener ->
            val report = ProcWatch.measure(self, MonitorOptions(interval = 100.milliseconds, collectSystem = false))
            val network = assertNotNull(report.network)
            val socket = network.listening.firstOrNull { it.localPort == listener.port }
            assertNotNull(socket, "port ${listener.port} not in ${network.connections}")
            assertEquals("127.0.0.1", socket.localAddress)
            assertEquals(TransportProtocol.TCP, socket.protocol)
        }
    }

    @Test
    fun unknownPidIsNotFound() = runBlocking {
        assertFailsWith<ProcessNotFoundException> { ProcWatch.measure(Int.MAX_VALUE) }
        assertFailsWith<ProcessNotFoundException> { ProcWatch.monitor(Int.MAX_VALUE) }
        assertTrue(!ProcWatch.isAlive(Int.MAX_VALUE))
    }

    @Test
    fun invalidArgumentsAreRejected() {
        assertFailsWith<IllegalArgumentException> { ProcWatch.watch(0) }
        assertFailsWith<IllegalArgumentException> { ProcWatch.monitor(-1) }
        assertFailsWith<IllegalArgumentException> { MonitorOptions(interval = 0.seconds) }
        assertFailsWith<IllegalArgumentException> { ProcWatch.watchSystem(-(1.seconds)) }
    }

    @Test
    fun systemInfoAndDiskSpace() {
        val info = ProcWatch.systemInfo()
        assertTrue(info.logicalCores >= 1)
        assertTrue(info.totalMemoryBytes > 0)
        assertTrue(info.pageSize >= 4096)
        assertTrue(info.kernelVersion.isNotEmpty())
        assertTrue(info.architecture.isNotEmpty())

        val disk = ProcWatch.diskSpace("/")
        assertTrue(disk.totalBytes > 0)
        assertTrue(disk.availableBytes <= disk.freeBytes)
        assertTrue(disk.freeBytes <= disk.totalBytes)
        assertFailsWith<ProcWatchException> { ProcWatch.diskSpace("/definitely/not/here") }
    }

    @Test
    fun watchEmitsAtTheRequestedInterval() = runBlocking {
        val start = TimeSource.Monotonic.markNow()
        val reports = withTimeout(10.seconds) {
            ProcWatch.watch(self, MonitorOptions(interval = 100.milliseconds, collectSystem = false)).take(3).toList()
        }
        assertEquals(3, reports.size)
        assertTrue(start.elapsedNow() >= 250.milliseconds)
        assertTrue(reports.zipWithNext().all { (a, b) -> b.timestamp >= a.timestamp })
    }

    @Test
    fun watchCompletesWhenTheProcessExits() = runBlocking {
        val pid = spawnSleep(1)
        assertTrue(ProcWatch.isAlive(pid), "sleep $pid is not alive")
        val reports = withTimeout(15.seconds) {
            ProcWatch.watch(pid, MonitorOptions(interval = 200.milliseconds, collectSystem = false)).toList()
        }
        assertTrue(reports.isNotEmpty(), "no reports")
        assertTrue(reports.all { it.pid == pid && it.info.name.contains("sleep") }, "reports ${reports.map { it.summary() }}")
        assertTrue(!ProcWatch.isAlive(pid), "sleep $pid is still alive")
        val monitor = runCatching { ProcWatch.monitor(pid) }
        assertTrue(monitor.exceptionOrNull() is ProcessNotFoundException, "monitor $monitor")
    }

    @Test
    fun zombieIsNotAlive() = runBlocking<Unit> {
        ZombieProcess().use { zombie ->
            withTimeout(10.seconds) {
                while (ProcWatch.isAlive(zombie.pid)) kotlinx.coroutines.delay(20)
            }
            assertTrue(zombie.exists(), "process ${zombie.pid} was reaped, so this was no zombie")
            assertFailsWith<ProcessNotFoundException> { ProcWatch.monitor(zombie.pid) }
        }
    }

    @Test
    fun monitorAndSystemMonitorPull() = runBlocking {
        val monitor = ProcWatch.monitor(self, MonitorOptions(collectSystem = false))
        assertEquals(self, monitor.pid)
        kotlinx.coroutines.delay(100)
        assertEquals(self, monitor.sample().pid)

        val system = ProcWatch.systemMonitor()
        kotlinx.coroutines.delay(100)
        assertTrue(system.sample().cpu.cores.isNotEmpty())

        val measured = ProcWatch.measureSystem(100.milliseconds)
        assertTrue(measured.elapsed >= 90.milliseconds)
    }
}
