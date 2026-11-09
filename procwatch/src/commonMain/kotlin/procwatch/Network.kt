package procwatch

/**
 * Network activity of a single process.
 *
 * Operating systems do not expose per-process traffic counters to unprivileged programs
 * (that needs eBPF on Linux or the private NetworkStatistics framework on macOS), so this
 * describes the process' *sockets and connections*. Machine-wide throughput per interface is
 * available in [SystemReport.network].
 *
 * @property socketCount number of open sockets of any kind (TCP, UDP, Unix, netlink…).
 * @property connections TCP and UDP sockets over IPv4/IPv6 with their endpoints.
 */
public data class ProcessNetwork(
    val socketCount: Int,
    val connections: List<SocketConnection>,
) {
    /** TCP sockets in the [TcpState.LISTEN] state, i.e. server ports opened by the process. */
    val listening: List<SocketConnection>
        get() = connections.filter { it.state == TcpState.LISTEN }

    /** TCP connections in the [TcpState.ESTABLISHED] state. */
    val established: List<SocketConnection>
        get() = connections.filter { it.state == TcpState.ESTABLISHED }

    /** All TCP sockets. */
    val tcp: List<SocketConnection>
        get() = connections.filter { it.protocol == TransportProtocol.TCP }

    /** All UDP sockets. */
    val udp: List<SocketConnection>
        get() = connections.filter { it.protocol == TransportProtocol.UDP }
}

/**
 * A TCP or UDP socket of a process.
 *
 * @property protocol transport protocol.
 * @property family IP version.
 * @property localAddress local IP address (`0.0.0.0` / `::` when bound to all interfaces).
 * @property localPort local port.
 * @property remoteAddress peer IP address, or `null` when the socket is not connected
 *   (listening TCP sockets, unconnected UDP sockets).
 * @property remotePort peer port, or `null` when the socket is not connected.
 * @property state TCP state, or `null` for UDP.
 */
public data class SocketConnection(
    val protocol: TransportProtocol,
    val family: AddressFamily,
    val localAddress: String,
    val localPort: Int,
    val remoteAddress: String?,
    val remotePort: Int?,
    val state: TcpState?,
) {
    /** For example `TCP 127.0.0.1:8080 -> 10.0.0.5:51234 ESTABLISHED`. */
    override fun toString(): String = buildString {
        append(protocol).append(' ').append(endpoint(localAddress, localPort))
        if (remoteAddress != null && remotePort != null) {
            append(" -> ").append(endpoint(remoteAddress, remotePort))
        }
        state?.let { append(' ').append(it) }
    }

    private fun endpoint(address: String, port: Int): String =
        if (family == AddressFamily.IPV6) "[$address]:$port" else "$address:$port"
}

/** Transport-layer protocol of a [SocketConnection]. */
public enum class TransportProtocol { TCP, UDP }

/** IP version of a [SocketConnection]. */
public enum class AddressFamily { IPV4, IPV6 }

/** TCP connection state (RFC 793). */
public enum class TcpState {
    CLOSED,
    LISTEN,
    SYN_SENT,
    SYN_RECEIVED,
    ESTABLISHED,
    FIN_WAIT_1,
    FIN_WAIT_2,
    CLOSE_WAIT,
    CLOSING,
    LAST_ACK,
    TIME_WAIT,
    UNKNOWN,
}
