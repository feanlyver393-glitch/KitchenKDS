package com.kitchenkds.net

import android.util.Log
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class TcpServerState(
    val isListening: Boolean = false,
    val port: Int = 9100,
    val localIp: String? = null,
    val totalBytes: Long = 0L,
    val lastClientIp: String? = null,
    val lastReceivedAtMs: Long = 0L,
    val error: String? = null
)

/**
 * 局域网 TCP 热敏小票接收服务（默认端口 9100）
 * - onBytes: 收到原始字节流（已做 copyOf，可安全投入共享串行管线）
 * - onClientEof: 客户端发送完数据并断开时触发（用于立即 flush 缓冲区残留帧）
 * - log: 可接入工程现有诊断日志器，默认输出到 Logcat
 */
class TcpPrintServer(
    private val onBytes: (ByteArray) -> Unit,
    private val onClientEof: () -> Unit,
    private val onStateChanged: (TcpServerState) -> Unit = {},
    private val log: (level: Char, tag: String, msg: String) -> Unit = { level, tag, msg ->
        when (level) {
            'E' -> Log.e(tag, msg)
            'W' -> Log.w(tag, msg)
            else -> Log.d(tag, msg)
        }
    }
) {
    companion object {
        private const val TAG = "TcpServer"
        private const val READ_BUFFER_SIZE = 4096
        private const val RETRY_DELAY_MS = 3000L

        fun getLocalIpv4Address(): String? {
            return try {
                val candidates = mutableListOf<Pair<String, String>>()
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addresses = iface.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val addr = addresses.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val host = addr.hostAddress ?: continue
                            candidates += iface.name.lowercase() to host
                        }
                    }
                }
                candidates.firstOrNull { it.first.startsWith("wlan") }?.second
                    ?: candidates.firstOrNull { it.first.startsWith("eth") }?.second
                    ?: candidates.firstOrNull()?.second
            } catch (_: Exception) {
                null
            }
        }
    }

    private val running = AtomicBoolean(false)
    private val totalBytes = AtomicLong(0L)
    private val clientSockets = CopyOnWriteArraySet<Socket>()
    private val stateLock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var currentPort: Int = 9100

    @Volatile
    private var state: TcpServerState = TcpServerState()

    private var acceptThread: Thread? = null

    fun currentState(): TcpServerState = state

    fun start(port: Int) {
        val safePort = port.coerceIn(1024, 65535)
        if (running.get() && currentPort == safePort) return
        if (running.get()) {
            stop()
        }
        currentPort = safePort
        running.set(true)
        updateState {
            it.copy(
                isListening = false,
                port = safePort,
                localIp = getLocalIpv4Address(),
                error = null
            )
        }
        acceptThread = Thread({ acceptLoop(safePort) }, "TcpPrintServer-$safePort").apply {
            isDaemon = true
            start()
        }
    }

    fun refreshLocalIp() {
        updateState { it.copy(localIp = getLocalIpv4Address()) }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        } finally {
            serverSocket = null
        }
        clientSockets.forEach { sock ->
            try {
                sock.close()
            } catch (_: IOException) {
            }
        }
        clientSockets.clear()
        acceptThread?.interrupt()
        acceptThread = null
        updateState { it.copy(isListening = false, error = null) }
        log('D', TAG, "stopped")
    }

    private fun acceptLoop(port: Int) {
        while (running.get()) {
            var ss: ServerSocket? = null
            try {
                ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", port))
                }
                serverSocket = ss
                updateState {
                    it.copy(
                        isListening = true,
                        port = port,
                        localIp = getLocalIpv4Address(),
                        error = null
                    )
                }
                log('D', TAG, "listening on port=$port")
                while (running.get()) {
                    val client = ss.accept()
                    clientSockets.add(client)
                    Thread({ handleClient(client) }, "TcpClient-" + (client.inetAddress?.hostAddress ?: "?")).apply {
                        isDaemon = true
                        start()
                    }
                }
            } catch (t: Throwable) {
                if (!running.get()) break
                val msg = t.message ?: t.javaClass.simpleName
                log('E', TAG, "accept error: $msg")
                updateState { it.copy(isListening = false, error = msg) }
                try {
                    ss?.close()
                } catch (_: IOException) {
                }
                serverSocket = null
                try {
                    Thread.sleep(RETRY_DELAY_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        log('D', TAG, "accept loop exit port=$port")
    }

    private fun handleClient(client: Socket) {
        val ip = try {
            client.inetAddress?.hostAddress ?: "?"
        } catch (_: Throwable) {
            "?"
        }
        log('D', TAG, "client connected ip=$ip")
        try {
            val input = client.getInputStream()
            val buf = ByteArray(READ_BUFFER_SIZE)
            while (running.get()) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                val copy = buf.copyOf(n)
                val total = totalBytes.addAndGet(n.toLong())
                updateState {
                    it.copy(
                        totalBytes = total,
                        lastClientIp = ip,
                        lastReceivedAtMs = System.currentTimeMillis()
                    )
                }
                try {
                    onBytes(copy)
                } catch (t: Throwable) {
                    log('E', TAG, "onBytes error: " + t.message)
                }
            }
            log('D', TAG, "client eof ip=$ip")
        } catch (t: Throwable) {
            if (running.get()) {
                log('W', TAG, "client read error ip=$ip: " + t.message)
            }
        } finally {
            clientSockets.remove(client)
            try {
                client.close()
            } catch (_: IOException) {
            }
            try {
                onClientEof()
            } catch (t: Throwable) {
                log('W', TAG, "onClientEof error: " + t.message)
            }
            log('D', TAG, "client closed ip=$ip")
        }
    }

    private fun updateState(transform: (TcpServerState) -> TcpServerState) {
        val next = synchronized(stateLock) {
            val n = transform(state)
            state = n
            n
        }
        try {
            onStateChanged(next)
        } catch (_: Throwable) {
        }
    }
}
