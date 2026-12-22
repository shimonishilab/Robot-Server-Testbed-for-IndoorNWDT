package jp.ac.osakau.d3c.RadioSignalMeasurement

import jp.ac.osakau.d3c.RadioSignalMeasurement.service.QosProbe
import org.junit.Assert.assertNotNull
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.DeviceCredentials
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.ServerTarget
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.SendTransport
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class SendTransportTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val json = """{"deviceIp":"10.0.0.2","networkType":"LTE","note":"日本"}"""

    @Test
    fun rawSocketSendsJsonLine() {
        ServerSocket(0, 1, loopback).use { server ->
            var received = ""
            val reader = thread {
                server.accept().use { received = it.getInputStream().readBytes().decodeToString() }
            }
            val local = SendTransport.sendRaw(Socket(), loopback, server.localPort, json)
            reader.join(5000)
            assertEquals("127.0.0.1", local)
            assertEquals(json + "\r\n" + System.lineSeparator(), received)
        }
    }

    @Test
    fun httpPostsJsonObjectToData() {
        val (head, body) = exchange("200 OK")
        assertEquals("POST /data HTTP/1.1", head.first())
        assertTrue(head.any { it.equals("Content-Type: application/json; charset=utf-8", true) })
        assertTrue(head.any { it.equals("Content-Length: ${json.toByteArray().size}", true) })
        assertEquals(json, body)
    }

    @Test
    fun httpSendsDeviceIdAndKeyWhenSet() {
        val (head, _) = exchange("200 OK", DeviceCredentials("phone01", "k".repeat(32)))
        assertTrue(head.contains("X-Device-Id: phone01"))
        assertTrue(head.contains("Authorization: Bearer " + "k".repeat(32)))
    }

    @Test
    fun httpSendsNoKeyHeadersWhenUnset() {
        val (head, _) = exchange("200 OK")
        assertFalse(head.any { it.startsWith("X-Device-Id", true) || it.startsWith("Authorization", true) })
    }

    @Test
    fun credentialValidation() {
        assertTrue(DeviceCredentials.isUsable("", ""))
        assertTrue(DeviceCredentials.isUsable("phone-01.a_b", "x".repeat(16)))
        assertFalse(DeviceCredentials.isUsable("phone01", ""))
        assertFalse(DeviceCredentials.isUsable("", "x".repeat(32)))
        assertFalse(DeviceCredentials.isUsable("phone01", "short"))
        assertFalse(DeviceCredentials.isUsable("phone 01", "x".repeat(32)))
    }

    @Test
    fun credentialsFromServerQrCode() {
        val key = "N2PAumKZe477mNQdUS9jPORMqZdxHX9R"
        assertEquals(
            DeviceCredentials("phone01", key),
            DeviceCredentials.fromQr("nwmeasure://device?id=phone01&key=$key")
        )
        assertEquals(  // order and surrounding whitespace don't matter
            DeviceCredentials("a.b-c_1", key),
            DeviceCredentials.fromQr(" nwmeasure://device?key=$key&id=a.b-c_1\n")
        )
        listOf(
            "", "https://example.com", "nwmeasure://device?id=phone01",
            "nwmeasure://device?id=phone 01&key=$key", "nwmeasure://device?id=phone01&key=short",
            "nwmeasure://other?id=phone01&key=$key"
        ).forEach { assertNull(it, DeviceCredentials.fromQr(it)) }
    }

    @Test(expected = IOException::class)
    fun httpErrorStatusFails() {
        exchange("400 Bad Request")
    }

    @Test
    fun hostAndPortValidation() {
        listOf("192.168.0.188", "host.example.com", "robot_1", "fe80::1", "2001:db8::2")
            .forEach { assertTrue(it, ServerTarget.isValidHost(it)) }
        listOf("", "http://host", "host:50000", "host/data", "a b")
            .forEach { assertFalse(it, ServerTarget.isValidHost(it)) }
        assertEquals(50000, ServerTarget.parsePort(" 50000 "))
        listOf("", "0", "65536", "x").forEach { assertNull(ServerTarget.parsePort(it)) }
    }

    @Test
    fun serverBoxParsing() {
        assertEquals(ServerTarget("133.1.74.10", 50000), ServerTarget.parse(" 133.1.74.10:50000 "))
        assertEquals(ServerTarget("host.example.com", 8080), ServerTarget.parse("host.example.com:8080"))
        listOf("", "133.1.74.10", "host:", ":50000", "host:0", "host:65536", "host:x",
            "http://host:50000", "host:50000/data", "a b:50000", "fe80::1", "[fe80::1]:9000")
            .forEach { assertNull(it, ServerTarget.parse(it)) }
        assertEquals(
            listOf("133.1.74.10:50000", "192.168.0.30:50000", "10.10.10.1:50000"),
            ServerTarget.PRESETS.map { it.toText() }
        )
        // What the box shows round-trips.
        val t = ServerTarget("10.10.10.1", 50000)
        assertEquals("10.10.10.1:50000", t.toText())
        assertEquals(t, ServerTarget.parse(t.toText()))
    }

    @Test
    fun probePresets() {
        assertEquals(
            listOf("133.1.74.10:8080", "192.168.0.30:8080", "1.1.1.1:443", "8.8.8.8:443"),
            QosProbe.PING_PRESETS
        )
        assertEquals(QosProbe.PING_PRESETS.first(), QosProbe.DEFAULT_TARGET)
        assertEquals(listOf("133.1.74.10:8080", "192.168.0.30:8080"), QosProbe.SERVER_PRESETS)
        assertEquals(QosProbe.SERVER_PRESETS.first(), QosProbe.DEFAULT_SERVER)
        (QosProbe.PING_PRESETS + QosProbe.SERVER_PRESETS).forEach {
            assertNotNull(it, QosProbe.parseTarget(it))
        }
        // A typed ping target without a port still means 443.
        assertEquals("example.com" to 443, QosProbe.parseTarget("example.com"))
    }

    /** One POST against a one-shot server; returns the request's head lines and body. */
    private fun exchange(
        status: String,
        credentials: DeviceCredentials = DeviceCredentials()
    ): Pair<List<String>, String> {
        ServerSocket(0, 1, loopback).use { server ->
            val head = mutableListOf<String>()
            var body = ""
            val worker = thread {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    while (true) {
                        val line = input.line()
                        if (line.isEmpty()) break
                        head += line
                    }
                    val length = head.first { it.startsWith("Content-Length", true) }
                        .substringAfter(':').trim().toInt()
                    val bytes = ByteArray(length)
                    var read = 0
                    while (read < length) read += input.read(bytes, read, length - read)
                    body = bytes.decodeToString()
                    socket.getOutputStream().write(
                        "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                    )
                }
            }
            val client = OkHttpClient()
            try {
                runBlocking {
                    SendTransport.postHttp(
                        client, SendTransport.httpUrl("127.0.0.1", server.localPort), json, credentials
                    )
                }
            } finally {
                worker.join(5000)
                client.connectionPool.evictAll()
            }
            return head to body
        }
    }

    private fun InputStream.line(): String {
        val out = StringBuilder()
        while (true) {
            val c = read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) out.append(c.toChar())
        }
        return out.toString()
    }
}
