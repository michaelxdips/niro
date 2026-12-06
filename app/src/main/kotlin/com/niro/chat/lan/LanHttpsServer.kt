package com.niro.chat.lan

import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLServerSocketFactory

/** Lifecycle the controller needs: start returns the bound port, or throws. */
interface LanServer {
    fun start(): Int
    fun stop()
}

/**
 * The listener.
 *
 * `java.net.ServerSocket` plus `SSLServerSocketFactory` is the platform API that exists on Android
 * (the `com.sun.net.httpserver` package does not ship on the device), so the server is a plain
 * accept loop with a small worker pool. Every connection is `Connection: close`, which keeps the
 * state machine trivial and gives each request a fresh TLS session. The HTTP semantics live in
 * [LanHttpHandler]; this class only frames bytes.
 */
class LanHttpsServer(
    private val handler: LanHttpHandler,
    private val port: Int = 0,
    private val bindAddress: InetAddress? = null,
    private val tls: LanTls = LanTls.create(),
    private val maxConnections: Int = 4,
    private val socketTimeoutMs: Int = 15_000,
) : LanServer {

    private val threadFactory = ThreadFactory { runnable ->
        Thread(runnable, "niro-lan-worker").apply { isDaemon = true }
    }

    private val executor = Executors.newFixedThreadPool(maxConnections, threadFactory)

    @Volatile
    private var serverSocket: SSLServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    var boundPort: Int = 0
        private set

    fun tlsFingerprint(): String = tls.fingerprintSha256()

    override fun start(): Int {
        check(serverSocket == null) { "the LAN server is already running" }
        val socket = tls.serverSocketFactory().createServerSocket() as SSLServerSocket
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(bindAddress, port), 16)
            // A one second accept timeout is what makes stop() prompt without a second socket to interrupt.
            socket.soTimeout = 1_000
            socket.needClientAuth = false
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
        serverSocket = socket
        boundPort = socket.localPort
        acceptThread = Thread({ acceptLoop(socket) }, "niro-lan-accept").apply {
            isDaemon = true
            start()
        }
        return boundPort
    }

    override fun stop() {
        val socket = serverSocket ?: return
        serverSocket = null
        runCatching { socket.close() }
        acceptThread?.join(1_500)
        acceptThread = null
        executor.shutdownNow()
        boundPort = 0
    }

    private fun acceptLoop(socket: SSLServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                break
            }
            try {
                executor.execute { serve(client) }
            } catch (_: RejectedExecutionException) {
                runCatching { client.close() }
                break
            }
        }
    }

    private fun serve(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = socketTimeoutMs
                val input = socket.getInputStream()
                val headerBlock = readHeaderBlock(input) ?: return
                val contentLength = contentLengthOf(headerBlock)
                val overLimit = contentLength > LanHttpParser.MAX_BODY_BYTES
                val body = if (overLimit) "" else readBody(input, contentLength)
                val remote = socket.inetAddress?.hostAddress ?: "unknown"
                val response = when (val parsed = LanHttpParser.parse(headerBlock, body, remote, overLimit)) {
                    is LanParseResult.Parsed -> handler.handle(parsed.request)
                    is LanParseResult.Malformed -> LanHttpResponse(
                        status = parsed.status,
                        contentType = "text/plain; charset=utf-8",
                        body = parsed.reason,
                    )
                }
                write(socket, response)
            } catch (_: IOException) {
                // A dropped connection is not an error: the browser closed the tab.
            } catch (_: Exception) {
                // A handler bug must not take the accept loop down; the request ends without a body.
                runCatching {
                    write(socket, LanHttpResponse(500, body = "Internal error"))
                }
            }
        }
    }

    /** Reads until the blank line, byte by byte, bounded by [LanHttpParser.MAX_HEADER_BYTES]. */
    private fun readHeaderBlock(input: InputStream): String? {
        val buffer = ByteArray(LanHttpParser.MAX_HEADER_BYTES + 4)
        var length = 0
        while (length < buffer.size) {
            val next = input.read()
            if (next < 0) return null
            buffer[length++] = next.toByte()
            if (length >= 4 &&
                buffer[length - 4] == '\r'.code.toByte() &&
                buffer[length - 3] == '\n'.code.toByte() &&
                buffer[length - 2] == '\r'.code.toByte() &&
                buffer[length - 1] == '\n'.code.toByte()
            ) {
                return String(buffer, 0, length - 4, Charsets.UTF_8)
            }
        }
        return null
    }

    private fun contentLengthOf(headerBlock: String): Int {
        headerBlock.split("\r\n").forEach { line ->
            val index = line.indexOf(':')
            if (index > 0 && line.substring(0, index).trim().equals("Content-Length", ignoreCase = true)) {
                val value = line.substring(index + 1).trim().toLongOrNull() ?: return 0
                return if (value <= 0) 0 else value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        return 0
    }

    private fun readBody(input: InputStream, contentLength: Int): String {
        if (contentLength <= 0) return ""
        val bytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val count = input.read(bytes, read, contentLength - read)
            if (count < 0) break
            read += count
        }
        return String(bytes, 0, read, Charsets.UTF_8)
    }

    private fun write(socket: Socket, response: LanHttpResponse) {
        val body = response.body.toByteArray(Charsets.UTF_8)
        val head = StringBuilder(256)
        head.append("HTTP/1.1 ").append(response.status).append(' ')
            .append(reason(response.status)).append("\r\n")
        head.append("Content-Type: ").append(response.contentType).append("\r\n")
        response.headers.forEach { (name, value) ->
            head.append(name).append(": ").append(value).append("\r\n")
        }
        head.append("Content-Length: ").append(body.size).append("\r\n")
        head.append("Connection: close\r\n\r\n")
        val output = socket.getOutputStream()
        output.write(head.toString().toByteArray(Charsets.UTF_8))
        if (response.status != 204 && response.status != 304) output.write(body)
        output.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        303 -> "See Other"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        415 -> "Unsupported Media Type"
        429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        505 -> "HTTP Version Not Supported"
        else -> "Response"
    }
}

/** Where the LAN URL points. Read-only inspection of the device's own interfaces. */
object LanAddress {

    /** Every non-loopback, non-link-local IPv4 address, interface order preserved. */
    fun localIpv4(): List<String> {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
        return interfaces
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { nif -> runCatching { nif.inetAddresses.toList() }.getOrDefault(emptyList()) }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    }

    fun primary(): String? = localIpv4().firstOrNull()

    fun url(port: Int): String = "https://${primary() ?: "127.0.0.1"}:$port"
}
