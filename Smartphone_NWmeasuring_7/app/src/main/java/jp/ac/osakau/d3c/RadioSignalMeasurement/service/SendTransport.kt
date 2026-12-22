package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.DeviceCredentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.PrintWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The two wire formats. No Android dependencies, so unit tests can run them. */
object SendTransport {
    const val CONNECT_TIMEOUT_MS = 3000
    const val HTTP_PATH = "data"

    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    /**
     * Raw socket: one TCP connection per record, the JSON followed by CRLF and a
     * newline (unchanged from version 6). Blocking; closing [socket] from
     * another thread aborts it.
     *
     * @return the local address the record was sent from
     */
    fun sendRaw(socket: Socket, address: InetAddress, port: Int, json: String): String? =
        socket.use {
            it.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            val local = it.localAddress?.hostAddress
            val writer = PrintWriter(it.getOutputStream(), true)
            writer.println(json + "\r\n")
            // PrintWriter swallows I/O errors; ask for them.
            if (writer.checkError()) throw IOException("write failed")
            local
        }

    /** Adds X-Device-Id and Authorization when [c] is set; otherwise leaves [b] alone. */
    fun withCredentials(b: Request.Builder, c: DeviceCredentials): Request.Builder {
        if (c.isSet) {
            b.header("X-Device-Id", c.deviceId)
            b.header("Authorization", "Bearer ${c.key}")
        }
        return b
    }

    fun httpUrl(host: String, port: Int): HttpUrl =
        HttpUrl.Builder().scheme("http").host(host).port(port).addPathSegment(HTTP_PATH).build()

    /** HTTP: POST /data with one JSON object as the body. Any non-2xx reply is an error. */
    suspend fun postHttp(
        client: OkHttpClient,
        url: HttpUrl,
        json: String,
        credentials: DeviceCredentials = DeviceCredentials()
    ) {
        // Bytes rather than String, so the content type is sent exactly as set.
        val request = withCredentials(Request.Builder().url(url), credentials)
            .post(json.toByteArray(Charsets.UTF_8).toRequestBody(JSON_TYPE))
            .build()
        val call = client.newCall(request)
        suspendCancellableCoroutine<Unit> { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (it.isSuccessful) continuation.resume(Unit)
                        else continuation.resumeWithException(IOException(
                            if (it.code == 401) "HTTP 401 (check Device ID and key)" else "HTTP ${it.code}"
                        ))
                    }
                }
            })
        }
    }
}
