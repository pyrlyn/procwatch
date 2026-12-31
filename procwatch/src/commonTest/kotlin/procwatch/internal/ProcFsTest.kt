package procwatch.internal

import procwatch.AddressFamily
import procwatch.RunState
import procwatch.TcpState
import procwatch.TransportProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ProcFsTest {
    @Test
    fun statWithParenthesesAndSpacesInName() {
        val line = "4242 (my (weird) app) S 1 4242 4242 0 -1 4194560 1500 0 7 0 250 75 0 0 20 0 6 0 " +
            "123456 104857600 2560 18446744073709551615 1 1 0 0 0 0 0 4096 0 0 0 0 17 3 0 0 0 0 0\n"
        val stat = ProcFs.parseStat(line)
        assertEquals("my (weird) app", stat.name)
        assertEquals('S', stat.state)
        assertEquals(1, stat.parentPid)
        assertEquals(1500, stat.minorFaults)
        assertEquals(7, stat.majorFaults)
        assertEquals(250, stat.userTicks)
        assertEquals(75, stat.systemTicks)
        assertEquals(6, stat.threadCount)
        assertEquals(123456, stat.startTicks)
        assertEquals(104857600, stat.virtualBytes)
        assertEquals(2560, stat.residentPages)
        assertEquals(3, stat.processor)
    }

    @Test
    fun malformedStatIsRejected() {
        assertFailsWith<IllegalArgumentException> { ProcFs.parseStat("garbage") }
        assertFailsWith<IllegalArgumentException> { ProcFs.parseStat("1 (x) S 1 2") }
    }

    @Test
    fun runStates() {
        assertEquals(RunState.RUNNING, ProcFs.runState('R'))
        assertEquals(RunState.UNINTERRUPTIBLE, ProcFs.runState('D'))
        assertEquals(RunState.STOPPED, ProcFs.runState('t'))
        assertEquals(RunState.ZOMBIE, ProcFs.runState('Z'))
        assertEquals(RunState.IDLE, ProcFs.runState('I'))
        assertEquals(RunState.UNKNOWN, ProcFs.runState('?'))
    }

    @Test
    fun keyValuesAndKilobytes() {
        val status = "Name:\tbash\nUid:\t1000\t1000\t1000\t1000\nVmHWM:\t    5120 kB\nThreads:\t1\n"
        val values = ProcFs.parseKeyValues(status)
        assertEquals("bash", values["Name"])
        assertEquals(1000, ProcFs.firstNumber(values, "Uid"))
        assertEquals(5120L * 1024, ProcFs.bytes(values, "VmHWM"))
        assertEquals(1, ProcFs.bytes(values, "Threads"))
        assertNull(ProcFs.bytes(values, "VmSwap"))
    }

    @Test
    fun cmdline() {
        assertEquals(listOf("/bin/sleep", "10"), ProcFs.parseCmdline("/bin/sleep\u000010\u0000"))
        assertEquals(listOf("sh", "", "x"), ProcFs.parseCmdline("sh\u0000\u0000x\u0000"))
        assertEquals(listOf("/bin/sh"), ProcFs.parseCmdline("/bin/sh\u0000"))
        assertEquals(emptyList(), ProcFs.parseCmdline(""))
    }

    @Test
    fun osRelease() {
        val values = ProcFs.parseOsRelease("NAME=\"Ubuntu\"\nVERSION_ID='24.04'\n# comment\nID=ubuntu\n")
        assertEquals("Ubuntu", values["NAME"])
        assertEquals("24.04", values["VERSION_ID"])
        assertEquals("ubuntu", values["ID"])
    }

    @Test
    fun cpuInfo() {
        val text = "processor\t: 0\nmodel name\t: Test CPU\nphysical id\t: 0\ncore id\t: 0\n\n" +
            "processor\t: 1\nmodel name\t: Test CPU\nphysical id\t: 0\ncore id\t: 0\n\n" +
            "processor\t: 2\nmodel name\t: Test CPU\nphysical id\t: 0\ncore id\t: 1\n"
        assertEquals("Test CPU", ProcFs.cpuModel(text))
        assertEquals(2, ProcFs.physicalCores(text))
        assertNull(ProcFs.cpuModel("processor : 0\nBogoMIPS : 50\n"))
        assertNull(ProcFs.physicalCores("processor : 0\n"))
    }

    @Test
    fun cpuStat() {
        val text = """
            cpu  100 5 50 1000 20 1 2 3 0 0
            cpu1 60 3 30 400 10 1 1 2 0 0
            cpu0 40 2 20 600 10 0 1 1 0 0
            intr 12345
            btime 1700000000
        """.trimIndent()
        val stat = ProcFs.parseCpuStat(text)
        assertEquals(100, stat.total.user)
        assertEquals(3, stat.total.steal)
        assertEquals(2, stat.cores.size)
        assertEquals(40, stat.cores[0].user)
        assertEquals(600, stat.cores[0].idle)
        assertEquals(60, stat.cores[1].user)
        assertEquals(1700000000, stat.bootTimeSeconds)
        assertEquals(listOf(0, 1), stat.coreIds)
    }

    @Test
    fun cpuStatKeepsTheNumbersOfOnlineCores() {
        val text = """
            cpu  90 0 0 0 0 0 0 0 0 0
            cpu0 40 0 0 0 0 0 0 0 0 0
            cpu3 30 0 0 0 0 0 0 0 0 0
            cpu10 20 0 0 0 0 0 0 0 0 0
        """.trimIndent()
        val stat = ProcFs.parseCpuStat(text)
        assertEquals(listOf(0, 3, 10), stat.coreIds)
        assertEquals(listOf(40L, 30L, 20L), stat.cores.map { it.user })
    }

    @Test
    fun netDev() {
        val text = """
            Inter-|   Receive                                                |  Transmit
             face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed
                lo:  1000      10    0    0    0     0          0         0     1000      10    0    0    0     0       0          0
              eth0: 987654321  5000    2    0    0     0          0         0 123456789  4000    1    0    0     0       0          0
        """.trimIndent()
        val rows = ProcFs.parseNetDev(text)
        assertEquals(listOf("lo", "eth0"), rows.map { it.name })
        val eth = rows[1]
        assertEquals(987654321, eth.rxBytes)
        assertEquals(5000, eth.rxPackets)
        assertEquals(2, eth.rxErrors)
        assertEquals(123456789, eth.txBytes)
        assertEquals(4000, eth.txPackets)
        assertEquals(1, eth.txErrors)
    }

    private val tcpHeader =
        "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"

    @Test
    fun tcp4Sockets() {
        val text = tcpHeader +
            "   0: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 111 1 0 100 0 0 10 0\n" +
            "   1: 0100007F:1F90 0100007F:C350 01 00000000:00000000 00:00000000 00000000  1000        0 222 1 0 20 4 30 10 -1\n" +
            "   2: 0100007F:0016 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 333 1 0 100 0 0 10 0\n"
        val sockets = ProcFs.parseSockets(text, TransportProtocol.TCP, AddressFamily.IPV4, setOf(111L, 222L))
        assertEquals(2, sockets.size)
        val listener = sockets[0]
        assertEquals("127.0.0.1", listener.localAddress)
        assertEquals(8080, listener.localPort)
        assertNull(listener.remoteAddress)
        assertNull(listener.remotePort)
        assertEquals(TcpState.LISTEN, listener.state)
        val established = sockets[1]
        assertEquals("127.0.0.1", established.remoteAddress)
        assertEquals(50000, established.remotePort)
        assertEquals(TcpState.ESTABLISHED, established.state)
        assertEquals("TCP 127.0.0.1:8080 -> 127.0.0.1:50000 ESTABLISHED", established.toString())
    }

    @Test
    fun bigEndianAddresses() {
        val text = tcpHeader +
            "   0: 7F000001:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 1 1 0 100 0 0 10 0\n"
        val sockets = ProcFs.parseSockets(text, TransportProtocol.TCP, AddressFamily.IPV4, setOf(1L), littleEndian = false)
        assertEquals("127.0.0.1", sockets.single().localAddress)
    }

    @Test
    fun tcp6AndUdpSockets() {
        val tcp6 = tcpHeader +
            "   0: 00000000000000000000000001000000:1F90 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000  1000 0 10 1\n" +
            "   1: 0000000000000000FFFF00000100007F:1F90 0000000000000000FFFF00000100007F:D431 01 00000000:00000000 00:00000000 00000000  1000 0 11 1\n"
        val v6 = ProcFs.parseSockets(tcp6, TransportProtocol.TCP, AddressFamily.IPV6, setOf(10L, 11L))
        assertEquals("::1", v6[0].localAddress)
        assertEquals("TCP [::1]:8080 LISTEN", v6[0].toString())
        assertEquals("::ffff:127.0.0.1", v6[1].localAddress)
        assertEquals(54321, v6[1].remotePort)

        val udp = tcpHeader +
            "  10: 00000000:14E9 00000000:0000 07 00000000:00000000 00:00000000 00000000  1000 0 20 2\n"
        val socket = ProcFs.parseSockets(udp, TransportProtocol.UDP, AddressFamily.IPV4, setOf(20L)).single()
        assertEquals("0.0.0.0", socket.localAddress)
        assertEquals(5353, socket.localPort)
        assertNull(socket.state)
    }

    @Test
    fun ipFormatting() {
        fun v6(vararg groups: Int) = ByteArray(16) { i -> (groups[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }
        assertEquals("10.0.0.255", formatIp(byteArrayOf(10, 0, 0, -1)))
        assertEquals("::", formatIp(ByteArray(16)))
        assertEquals("::1", formatIp(v6(0, 0, 0, 0, 0, 0, 0, 1)))
        assertEquals("2001:db8::1", formatIp(v6(0x2001, 0xdb8, 0, 0, 0, 0, 0, 1)))
        // A single zero group is not compressed; the first of two equal runs wins.
        assertEquals("2001:db8:0:1:1:1:1:1", formatIp(v6(0x2001, 0xdb8, 0, 1, 1, 1, 1, 1)))
        assertEquals("2001:0:0:1::1", formatIp(v6(0x2001, 0, 0, 1, 0, 0, 0, 1)))
        assertEquals("1::2:0:0:3", formatIp(v6(1, 0, 0, 0, 2, 0, 0, 3)))
        assertEquals("fe80::", formatIp(v6(0xfe80, 0, 0, 0, 0, 0, 0, 0)))
        assertEquals("::ffff:192.168.1.10", formatIp(v6(0, 0, 0, 0, 0, 0xffff, 0xc0a8, 0x010a)))
        assertFailsWith<IllegalArgumentException> { formatIp(ByteArray(5)) }
    }
}
