package com.v2ray.ang.service

import android.os.SystemClock
import android.util.Log
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.MockedStatic
import org.mockito.Mockito
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CustomPayloadSocksProxyTest {

    private var logMock: MockedStatic<Log>? = null
    private var clockMock: MockedStatic<SystemClock>? = null

    @Before
    fun setUp() {
        logMock = Mockito.mockStatic(Log::class.java).apply {
            `when`<Int> { Log.d(anyString(), anyString()) }.thenReturn(0)
            `when`<Int> { Log.w(anyString(), anyString()) }.thenReturn(0)
            `when`<Int> {
                Log.w(anyString(), anyString(), Mockito.any(Throwable::class.java))
            }.thenReturn(0)
            `when`<Int> {
                Log.e(anyString(), anyString(), Mockito.any(Throwable::class.java))
            }.thenReturn(0)
        }
        clockMock = Mockito.mockStatic(SystemClock::class.java).apply {
            `when`<Long> { SystemClock.elapsedRealtime() }.thenReturn(1_000L)
        }
    }

    @After
    fun tearDown() {
        CustomPayloadSocksProxy.stop()
        clockMock?.close()
        logMock?.close()
    }

    @Test
    fun bufferedHeaderReadPreservesTrailingPayloadBytes() {
        val upstreamServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        try {
            val trailingBytes = "HELLO-TRAILING-PAYLOAD-12345".toByteArray(StandardCharsets.UTF_8)
            val serverTask = executor.submit {
                upstreamServer.accept().use { upstream ->
                    val input = upstream.getInputStream()
                    val headerBuf = ByteArray(1024)
                    input.read(headerBuf)
                    val response = ByteArrayOutputStream().apply {
                        write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                        write(trailingBytes)
                    }.toByteArray()
                    upstream.getOutputStream().apply {
                        write(response)
                        flush()
                    }
                    upstream.shutdownOutput()
                }
            }

            val profile = createProfile(upstreamServer.localPort)
            val proxyPort = CustomPayloadSocksProxy.start(profile) { true }

            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5_000
                performSocks5Connect(client, "example.com", 443)
                val received = client.getInputStream().readBytes()
                assertArrayEquals(trailingBytes, received)
            }
            serverTask.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
            upstreamServer.close()
        }
    }

    @Test
    fun clientHalfCloseDrainsFullServerResponse() {
        val upstreamServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        try {
            val expectedResponse = "PART1-AFTER-HALF-CLOSE-PART2".toByteArray(StandardCharsets.UTF_8)
            val serverTask = executor.submit {
                upstreamServer.accept().use { upstream ->
                    val input = upstream.getInputStream()
                    val buf = ByteArray(1024)
                    input.read(buf)
                    upstream.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                        flush()
                    }
                    // Wait until client finishes sending its request and half-closes.
                    while (input.read(buf) != -1) {
                        // drain
                    }
                    upstream.getOutputStream().apply {
                        write(expectedResponse)
                        flush()
                    }
                    upstream.shutdownOutput()
                }
            }

            val profile = createProfile(upstreamServer.localPort)
            val proxyPort = CustomPayloadSocksProxy.start(profile) { true }

            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5_000
                performSocks5Connect(client, "example.com", 443)
                client.getOutputStream().apply {
                    write("PING".toByteArray(StandardCharsets.UTF_8))
                    flush()
                }
                client.shutdownOutput()

                val received = client.getInputStream().readBytes()
                assertArrayEquals(expectedResponse, received)
            }
            serverTask.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
            upstreamServer.close()
        }
    }

    @Test
    fun nonSuccessHttpStatusReturnsSocksFailureReply() {
        val upstreamServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        try {
            val serverTask = executor.submit {
                upstreamServer.accept().use { upstream ->
                    upstream.getInputStream().read(ByteArray(1024))
                    upstream.getOutputStream().apply {
                        write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                        flush()
                    }
                }
            }

            val profile = createProfile(upstreamServer.localPort)
            val proxyPort = CustomPayloadSocksProxy.start(profile) { true }

            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5_000
                val replyCode = performSocks5ConnectRaw(client, "example.com", 443)
                assertNotEquals(0, replyCode)
            }
            serverTask.get(5, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
            upstreamServer.close()
        }
    }

    private fun createProfile(upstreamPort: Int): ProfileItem =
        ProfileItem.create(EConfigType.VLESS).apply {
            server = "127.0.0.1"
            serverPort = upstreamPort.toString()
            proxyEndpoint = "127.0.0.1:$upstreamPort"
            customPayload = "CONNECT [host_port] HTTP/1.1[crlf]Host: [host][crlf][crlf]"
        }

    private fun performSocks5Connect(socket: Socket, host: String, port: Int) {
        val reply = performSocks5ConnectRaw(socket, host, port)
        assertEquals(0, reply)
    }

    private fun performSocks5ConnectRaw(socket: Socket, host: String, port: Int): Int {
        val out = socket.getOutputStream()
        val input = DataInputStream(socket.getInputStream())

        // Greeting: version 5, 1 auth method (no auth = 0)
        out.write(byteArrayOf(5, 1, 0))
        out.flush()
        val greeting = ByteArray(2)
        input.readFully(greeting)
        assertEquals(5, greeting[0].toInt())
        assertEquals(0, greeting[1].toInt())

        // CONNECT request (domain name type = 3)
        val hostBytes = host.toByteArray(StandardCharsets.UTF_8)
        val req = ByteArrayOutputStream().apply {
            write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
            write(hostBytes)
            write((port shr 8) and 0xFF)
            write(port and 0xFF)
        }.toByteArray()
        out.write(req)
        out.flush()

        val reply = ByteArray(10)
        input.readFully(reply)
        assertEquals(5, reply[0].toInt())
        return reply[1].toInt() and 0xFF
    }
}
