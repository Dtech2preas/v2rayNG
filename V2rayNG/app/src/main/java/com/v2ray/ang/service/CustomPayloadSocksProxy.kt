package com.v2ray.ang.service

import android.os.SystemClock
import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.util.ProxyEndpoint
import com.v2ray.ang.util.ProxyPayload
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object CustomPayloadSocksProxy {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val RESPONSE_TIMEOUT_MS = 10_000
    private const val HALF_CLOSE_DRAIN_MS = 5_000L
    private const val MAX_RESPONSE_HEADER_BYTES = 32 * 1024
    private const val HEADER_BUFFER_SIZE = 8 * 1024
    private const val RELAY_BUFFER_SIZE = 16 * 1024
    private const val MAX_HANDLER_THREADS = 32
    private const val MAX_RELAY_THREADS = 32
    private const val THREAD_KEEP_ALIVE_SEC = 30L
    private const val SOCKS_VERSION = 5

    private val HTTP_STATUS_CODE_REGEX = Regex("^HTTP/\\d(?:\\.\\d)?\\s+(\\d{3})\\b")
    private val SENSITIVE_HEADER_REGEX = Regex(
        "(?i)^(authorization|proxy-authorization|cookie|set-cookie|.*(token|secret|password|api[-_]?key).*)$"
    )
    private val relayBuffer = ThreadLocal.withInitial { ByteArray(RELAY_BUFFER_SIZE) }

    @Volatile
    private var currentSession: Session? = null

    @Synchronized
    fun start(profile: ProfileItem, protectSocket: (Socket) -> Boolean): Int {
        stop()
        val payload = profile.customPayload?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Custom payload is empty")
        val endpoint = ProxyPayload.parseEndpoint(profile.proxyEndpoint)
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val session = Session(profile, payload, endpoint, protectSocket, server)
        currentSession = session
        Thread({ acceptConnections(session) }, "custom-payload-socks")
            .apply { isDaemon = true; start() }
        return server.localPort
    }

    @Synchronized
    fun stop() {
        val session = currentSession ?: return
        currentSession = null
        session.running.set(false)
        runCatching { session.server.close() }
        session.sockets.forEach { runCatching { it.close() } }
        session.handlerWorkers.shutdownNow()
        session.relayWorkers.shutdownNow()
    }

    private fun acceptConnections(session: Session) {
        while (session.running.get()) {
            try {
                val client = session.server.accept()
                if (!session.running.get()) {
                    client.close()
                    return
                }
                session.sockets.add(client)
                try {
                    session.handlerWorkers.execute { handleConnection(client, session) }
                } catch (e: RejectedExecutionException) {
                    Log.w(AppConfig.TAG, "Custom payload proxy saturated; rejecting connection", e)
                    session.sockets.remove(client)
                    runCatching { client.close() }
                }
            } catch (e: IOException) {
                if (session.running.get()) {
                    Log.e(AppConfig.TAG, "Custom payload proxy accept failed", e)
                }
                return
            }
        }
    }

    private fun handleConnection(client: Socket, session: Session) {
        var remote: Socket? = null
        var socksReplySent = false
        var dialTarget: String? = null
        var dialStartedAt = 0L
        try {
            client.soTimeout = RESPONSE_TIMEOUT_MS
            runCatching { client.tcpNoDelay = true }
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val version = input.readUnsignedByte()
            val methodCount = input.readUnsignedByte()
            val methods = ByteArray(methodCount)
            input.readFully(methods)
            if (version != SOCKS_VERSION || methods.none { it.toInt() == 0 }) {
                output.write(byteArrayOf(SOCKS_VERSION.toByte(), 0xff.toByte()))
                return
            }
            output.write(byteArrayOf(SOCKS_VERSION.toByte(), 0))

            val requestVersion = input.readUnsignedByte()
            val command = input.readUnsignedByte()
            input.readUnsignedByte()
            val addressType = input.readUnsignedByte()
            if (requestVersion != SOCKS_VERSION || command != 1) {
                sendSocksReply(output, 7)
                socksReplySent = true
                return
            }
            val destinationHost = readDestinationHost(input, addressType)
            val destinationPort = input.readUnsignedShort()
            if (destinationPort == 0) {
                sendSocksReply(output, 1)
                socksReplySent = true
                return
            }

            val targetHost = session.profile.sni?.takeIf { it.isNotBlank() }
                ?: session.profile.host?.substringBefore(',')?.takeIf { it.isNotBlank() }
                ?: destinationHost
            val targetPort = session.profile.serverPort?.takeIf { it.isNotBlank() }
                ?: destinationPort.toString()
            val connectAddress = session.endpoint?.host ?: destinationHost
            val connectPort = session.endpoint?.port ?: destinationPort

            val upstream = Socket()
            remote = upstream
            session.sockets.add(upstream)
            dialTarget = formatHostPort(connectAddress, connectPort)
            dialStartedAt = SystemClock.elapsedRealtime()
            if (!session.protectSocket(upstream)) {
                throw IOException("Unable to protect custom payload upstream socket")
            }
            upstream.connect(
                InetSocketAddress(connectAddress, connectPort),
                CONNECT_TIMEOUT_MS
            )
            upstream.soTimeout = RESPONSE_TIMEOUT_MS
            runCatching { upstream.tcpNoDelay = true }
            if (BuildConfig.DEBUG) {
                Log.d(
                    AppConfig.DEBUG_TAG,
                    "Dial connected target=${formatHostPort(upstream.inetAddress.hostAddress.orEmpty(), connectPort)} elapsedMs=${SystemClock.elapsedRealtime() - dialStartedAt}"
                )
            }
            val expandedPayload = ProxyPayload.expand(
                session.payload,
                targetHost,
                targetPort
            )
            if (BuildConfig.DEBUG) {
                Log.d(AppConfig.DEBUG_TAG, "Expanded payload preview:\r\n${sanitizePayloadForLog(expandedPayload)}")
            }
            upstream.getOutputStream().apply {
                write(expandedPayload.toByteArray(StandardCharsets.ISO_8859_1))
                flush()
            }

            val remoteInput = BufferedInputStream(upstream.getInputStream(), HEADER_BUFFER_SIZE)
            val responseHeader = readResponseHeader(remoteInput)
            val statusLine = responseHeader.lineSequence().firstOrNull().orEmpty()
            if (BuildConfig.DEBUG) {
                Log.d(AppConfig.DEBUG_TAG, "Upstream HTTP status line: $statusLine")
            }
            if (!isSuccessfulUpgradeOrConnect(responseHeader)) {
                sendSocksReply(output, 1)
                socksReplySent = true
                throw IOException("Custom payload received a non-success HTTP response: $statusLine")
            }

            upstream.soTimeout = 0
            client.soTimeout = 0
            sendSocksReply(output, 0)
            socksReplySent = true
            relay(client, upstream, remoteInput, session)
        } catch (e: IOException) {
            if (BuildConfig.DEBUG && dialStartedAt > 0L) {
                Log.w(
                    AppConfig.DEBUG_TAG,
                    "Dial/HTTP exchange target=${dialTarget ?: "unknown"} elapsedMs=${SystemClock.elapsedRealtime() - dialStartedAt} error=${e.javaClass.simpleName}: ${e.message}",
                    e
                )
            }
            Log.w(AppConfig.TAG, "Custom payload proxy connection failed", e)
            if (!socksReplySent) {
                runCatching { sendSocksReply(client.getOutputStream(), 1) }
            }
        } catch (e: IllegalArgumentException) {
            Log.w(AppConfig.TAG, "Invalid custom payload proxy request", e)
            if (!socksReplySent) {
                runCatching { sendSocksReply(client.getOutputStream(), 1) }
            }
        } finally {
            session.sockets.remove(client)
            remote?.let { session.sockets.remove(it) }
            runCatching { client.close() }
            runCatching { remote?.close() }
        }
    }

    private fun readDestinationHost(input: DataInputStream, addressType: Int): String {
        return when (addressType) {
            1 -> {
                val address = ByteArray(4)
                input.readFully(address)
                InetAddress.getByAddress(address).hostAddress
            }
            3 -> {
                val length = input.readUnsignedByte()
                require(length > 0) { "Empty SOCKS5 destination host" }
                val address = ByteArray(length)
                input.readFully(address)
                String(address, StandardCharsets.UTF_8)
            }
            4 -> {
                val address = ByteArray(16)
                input.readFully(address)
                InetAddress.getByAddress(address).hostAddress
            }
            else -> throw IllegalArgumentException("Unsupported SOCKS5 address type")
        }
    }

    private fun readResponseHeader(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        var matched = 0
        val terminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (bytes.size() < MAX_RESPONSE_HEADER_BYTES) {
            val value = input.read()
            if (value < 0) throw IOException("Upstream closed before completing the HTTP response header")
            bytes.write(value)
            if (value.toByte() == terminator[matched]) {
                matched++
                if (matched == terminator.size) {
                    return bytes.toString(StandardCharsets.ISO_8859_1.name())
                }
            } else {
                matched = if (value.toByte() == terminator[0]) 1 else 0
            }
        }
        throw IOException("Upstream HTTP response header exceeded the size limit")
    }

    private fun isSuccessfulUpgradeOrConnect(responseHeader: String): Boolean {
        val statusCode = HTTP_STATUS_CODE_REGEX
            .find(responseHeader.lineSequence().firstOrNull().orEmpty())
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: return false
        return statusCode in 200..299 || statusCode == 101
    }

    private fun sendSocksReply(output: java.io.OutputStream, reply: Int) {
        output.write(
            byteArrayOf(
                SOCKS_VERSION.toByte(),
                reply.toByte(),
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0
            )
        )
        output.flush()
    }

    private fun relay(client: Socket, remote: Socket, remoteInput: InputStream, session: Session) {
        val remoteToClient = session.relayWorkers.submit<Unit> {
            try {
                copyStream(remoteInput, client.getOutputStream())
                runCatching { client.shutdownOutput() }
            } catch (e: IOException) {
                runCatching { client.close() }
                runCatching { remote.close() }
                throw e
            }
        }
        try {
            try {
                copyStream(client.getInputStream(), remote.getOutputStream())
                runCatching { remote.shutdownOutput() }
            } catch (e: IOException) {
                runCatching { client.close() }
                runCatching { remote.close() }
                throw e
            }
            remoteToClient.get(HALF_CLOSE_DRAIN_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            Log.w(AppConfig.TAG, "Custom payload stream half-close drain timed out", e)
            remoteToClient.cancel(true)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            remoteToClient.cancel(true)
        } catch (e: Exception) {
            Log.w(AppConfig.TAG, "Custom payload stream relay ended", e)
        } finally {
            runCatching { client.close() }
            runCatching { remote.close() }
        }
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buffer = relayBuffer.get()!!
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
        output.flush()
    }

    private fun formatHostPort(host: String, port: Int): String {
        val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        return "$formattedHost:$port"
    }

    private fun sanitizePayloadForLog(payload: String): String {
        return payload.replace("\r\n", "\n").replace('\r', '\n').lines().joinToString("\\r\\n") { line ->
            val separator = line.indexOf(':')
            val headerName = if (separator > 0) line.substring(0, separator).trim() else ""
            if (SENSITIVE_HEADER_REGEX.matches(headerName)) {
                "${line.substring(0, separator + 1)} <redacted>"
            } else {
                line
            }
        }
    }

    private fun newBoundedExecutor(maxThreads: Int, prefix: String): ThreadPoolExecutor {
        val threadIndex = AtomicInteger(1)
        val factory = ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${threadIndex.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        return ThreadPoolExecutor(
            maxThreads,
            maxThreads,
            THREAD_KEEP_ALIVE_SEC,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(maxThreads * 2),
            factory,
            ThreadPoolExecutor.AbortPolicy()
        ).apply {
            allowCoreThreadTimeOut(true)
        }
    }

    private class Session(
        val profile: ProfileItem,
        val payload: String,
        val endpoint: ProxyEndpoint?,
        val protectSocket: (Socket) -> Boolean,
        val server: ServerSocket
    ) {
        val running = AtomicBoolean(true)
        val sockets = ConcurrentHashMap.newKeySet<Socket>()
        val handlerWorkers = newBoundedExecutor(MAX_HANDLER_THREADS, "custom-payload-handler")
        val relayWorkers = newBoundedExecutor(MAX_RELAY_THREADS, "custom-payload-relay")
    }
}
