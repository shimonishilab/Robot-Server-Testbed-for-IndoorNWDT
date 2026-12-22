package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.DeviceCredentials
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.PingNetwork
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.QosInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * One transfer test: [runs] runs of a single direction, [gapSec] seconds between
 * the end of one run and the start of the next.
 */
data class TransferSettings(
    val upload: Boolean,
    val bytes: Long,
    val runs: Int,
    val gapSec: Int,
    // Your own test server; see the protocol in QosProbe's header comment.
    val host: String,
    val port: Int,
    // Sent as X-Device-Id / Authorization; the ping (a bare TCP connect) needs none.
    val credentials: DeviceCredentials = DeviceCredentials()
)

/**
 * Active QoS probe, pinned to one transport. Exactly one kind of probe runs per
 * monitoring session — ping, a download test, or an upload test — never two at
 * once, so one can never disturb another's result.
 *
 * The probe asks ConnectivityManager for a Network of the chosen transport and
 * sends every packet through that Network, so traffic goes out over cellular (or
 * Wi-Fi) regardless of which one the phone considers default. requestNetwork()
 * also asks the OS to keep that transport up, which a passive callback would not.
 *
 *  - Ping ([pingTarget] set): round trip of a TCP handshake to host:port, once
 *    per second, until stopped. ICMP is not used because /system/bin/ping cannot
 *    be tied to a specific Network.
 *  - Transfer ([transfer] set): [TransferSettings.runs] runs of a download or an
 *    upload against your own HTTP server, then the probe ends. One request per
 *    run, any size up to MAX_TRANSFER_MB. The server must implement:
 *        GET  /download?bytes=N  -> 200 with exactly N body bytes
 *        POST /upload            -> read the whole body, then reply 200
 *    Both carry the device ID and key when set (401 = wrong or missing key,
 *    429 = server-side limit reached).
 *
 * Latest results are exposed through [latest]; the sampling loop just reads it.
 */
class QosProbe(
    context: Context,
    private val transport: PingNetwork,
    private val pingTarget: Pair<String, Int>?,
    private val transfer: TransferSettings?,
    private val pingIntervalMs: Long = 1000L
) {
    private val connManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile private var network: Network? = null
    @Volatile private var resolved: Pair<Network, InetAddress>? = null

    private data class PingResult(val rttMs: Double?, val status: String, val atMs: Long)
    private data class XferResult(val mbps: Double?, val bytes: Long, val ms: Long, val status: String, val atMs: Long)

    @Volatile private var lastPing: PingResult? = null
    @Volatile private var lastXfer: XferResult? = null
    @Volatile private var phase: String = ""
    @Volatile private var runIndex: Int = 0

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            Log.i(TAG, "${transport.name} network available: $n")
            network = n
        }

        override fun onLost(n: Network) {
            Log.i(TAG, "${transport.name} network lost: $n")
            if (network == n) network = null
        }
    }

    /** Snapshot for the sampling loop. Fields of a probe that is not running stay at their omitted defaults. */
    fun latest(): QosInfo {
        val now = SystemClock.elapsedRealtime()
        val q = QosInfo(testPhase = phase)
        pingTarget?.let {
            val p = lastPing
            q.pingMs = p?.rttMs
            q.pingStatus = p?.status ?: STATUS_PENDING
            q.pingNetwork = transport.name
            q.pingTarget = "${it.first}:${it.second}"
            q.pingAgeMs = p?.let { r -> now - r.atMs }
        }
        transfer?.let { t ->
            val x = lastXfer
            val status = x?.status ?: STATUS_PENDING
            val age = x?.let { r -> now - r.atMs }
            q.pingNetwork = transport.name
            if (t.upload) {
                q.ulMbps = x?.mbps; q.ulBytes = x?.bytes?.takeIf { it > 0 }
                q.ulMs = x?.ms?.takeIf { it > 0 }; q.ulStatus = status; q.ulAgeMs = age
            } else {
                q.dlMbps = x?.mbps; q.dlBytes = x?.bytes?.takeIf { it > 0 }
                q.dlMs = x?.ms?.takeIf { it > 0 }; q.dlStatus = status; q.dlAgeMs = age
            }
            q.testRun = runIndex.takeIf { it > 0 }
            q.testRuns = t.runs
        }
        return q
    }

    /** Runs until cancelled (ping) or until all runs are done (transfer). Always releases the network request. */
    suspend fun run() {
        val transportType = when (transport) {
            PingNetwork.CELLULAR -> NetworkCapabilities.TRANSPORT_CELLULAR
            PingNetwork.WIFI -> NetworkCapabilities.TRANSPORT_WIFI
        }
        val request = NetworkRequest.Builder()
            .addTransportType(transportType)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            connManager.requestNetwork(request, callback)
            when {
                pingTarget != null -> pingLoop(pingTarget)
                transfer != null -> transferRuns(transfer)
            }
        } finally {
            try {
                connManager.unregisterNetworkCallback(callback)
            } catch (e: Exception) {
                Log.w(TAG, "unregister failed: ${e.message}")
            }
        }
    }

    // ---------------------------------------------------------------- ping

    private suspend fun pingLoop(target: Pair<String, Int>) {
        var next = SystemClock.elapsedRealtime()
        while (coroutineContext.isActive) {
            next += pingIntervalMs
            lastPing = withContext(Dispatchers.IO) { pingOnce(target.first, target.second) }
            val sleep = next - SystemClock.elapsedRealtime()
            if (sleep > 0) delay(sleep) else next = SystemClock.elapsedRealtime()
        }
    }

    private fun pingOnce(host: String, port: Int): PingResult {
        val n = network ?: return PingResult(null, STATUS_NO_NETWORK, SystemClock.elapsedRealtime())
        return try {
            val addr = resolveFor(n, host)
            val socket = n.socketFactory.createSocket()
            try {
                val t0 = System.nanoTime()
                socket.connect(InetSocketAddress(addr, port), CONNECT_TIMEOUT_MS)
                val rtt = (System.nanoTime() - t0) / 1_000_000.0
                PingResult(rtt, STATUS_OK, SystemClock.elapsedRealtime())
            } finally {
                try { socket.close() } catch (_: Exception) {}
            }
        } catch (e: SocketTimeoutException) {
            PingResult(null, STATUS_TIMEOUT, SystemClock.elapsedRealtime())
        } catch (e: java.net.UnknownHostException) {
            resolved = null
            PingResult(null, STATUS_DNS_ERROR, SystemClock.elapsedRealtime())
        } catch (e: Exception) {
            Log.d(TAG, "probe error: ${e.message}")
            PingResult(null, STATUS_ERROR, SystemClock.elapsedRealtime())
        }
    }

    /** Resolve through the chosen Network, once per Network, so DNS time stays out of the RTT. */
    private fun resolveFor(n: Network, host: String): InetAddress {
        resolved?.let { if (it.first == n) return it.second }
        val addr = n.getAllByName(host).first()
        resolved = n to addr
        return addr
    }

    // ------------------------------------------------------------ transfer

    private suspend fun transferRuns(cfg: TransferSettings) {
        for (run in 1..cfg.runs) {
            // Wait for the chosen network to come up (a second or two after Start).
            // That short wait is not a failure: no_network is reported only once it
            // has lasted NETWORK_GRACE_MS, and is withdrawn when the network is up.
            val before = lastXfer
            val waitStart = SystemClock.elapsedRealtime()
            var n = network
            while (n == null && coroutineContext.isActive) {
                val now = SystemClock.elapsedRealtime()
                if (now - waitStart >= NETWORK_GRACE_MS) {
                    lastXfer = XferResult(null, 0, 0, STATUS_NO_NETWORK, now)
                }
                delay(200)
                n = network
            }
            if (n == null) return
            // Back to "pending" for the first run, or to the previous run's result.
            lastXfer = before
            val client = clientFor(n)
            runIndex = run
            phase = if (cfg.upload) "ul" else "dl"
            lastXfer = withContext(Dispatchers.IO) {
                if (cfg.upload) uploadRun(client, cfg) else downloadRun(client, cfg)
            }
            phase = ""
            if (run < cfg.runs) delay(cfg.gapSec * 1000L)
        }
    }

    /**
     * OkHttp client whose sockets and DNS both go through [n]. No overall call
     * timeout (a run is bounded by [RUN_DEADLINE_NS] instead); a transfer that
     * makes no progress for 15 s fails through the read / write timeouts.
     */
    private fun clientFor(n: Network): OkHttpClient = OkHttpClient.Builder()
        .socketFactory(n.socketFactory)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                n.getAllByName(hostname).toList()
        })
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    /**
     * Runs the blocking [block] and cancels [call] the moment the surrounding
     * coroutine is cancelled (Stop pressed), so a blocking read or write ends
     * immediately. A watcher child coroutine does this: it is cancelled together
     * with the parent even while [block] is stuck in a socket call, which a
     * completion handler on the parent job would not be (it only fires once the
     * job has finished — i.e. after the transfer, defeating the point).
     */
    private suspend fun <T> cancellable(call: Call, block: () -> T): T = coroutineScope {
        val watcher = launch(Dispatchers.Default) {
            try {
                suspendCancellableCoroutine<Unit> { }   // parks until cancelled
            } finally {
                call.cancel()                            // no-op if the call already finished
            }
        }
        try {
            block()
        } finally {
            watcher.cancel()
        }
    }

    /**
     * One GET for the whole size. The rate window runs from the first received
     * read to the end of the body, so connection setup and time-to-first-byte are
     * not counted. If the run fails or hits the deadline, the rate of what did
     * arrive is still reported, with the failure status — so a slow link yields
     * a low number, not an empty result.
     */
    private suspend fun downloadRun(client: OkHttpClient, cfg: TransferSettings): XferResult {
        val deadline = System.nanoTime() + RUN_DEADLINE_NS
        var moved = 0L        // every byte received
        var rateBytes = 0L    // bytes inside the rate window (all but the first read)
        var rateNs = 0L
        var t0 = 0L
        var status = STATUS_OK
        val call = client.newCall(
            SendTransport.withCredentials(
                Request.Builder().url("http://${cfg.host}:${cfg.port}/download?bytes=${cfg.bytes}"),
                cfg.credentials
            ).build()
        )
        try {
            try {
                cancellable(call) {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw IOException("http_${resp.code}")
                        val src = resp.body!!.source()
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (System.nanoTime() > deadline) throw SocketTimeoutException("run deadline")
                            val r = src.read(buf)
                            if (r < 0) break
                            if (moved == 0L) t0 = System.nanoTime() else rateBytes += r
                            moved += r
                        }
                    }
                }
            } finally {
                if (t0 != 0L) rateNs += System.nanoTime() - t0
            }
            if (moved < cfg.bytes) throw IOException("short body")
        } catch (e: Exception) {
            Log.d(TAG, "download ended early: ${e.message}")
            status = failStatus(e)
        }
        return finish(rateBytes, rateNs, moved, status)
    }

    /**
     * One POST for the whole size. The window runs from body start to the
     * server's reply (which comes only after it has read the whole body), so it
     * includes one round trip, negligible at megabyte sizes. Partial results are
     * reported as for downloads; the byte count is what was handed to the socket,
     * so it can run ahead of the server by one send buffer.
     */
    private suspend fun uploadRun(client: OkHttpClient, cfg: TransferSettings): XferResult {
        val deadline = System.nanoTime() + RUN_DEADLINE_NS
        var written = 0L
        var t0 = 0L
        var rateNs = 0L
        var status = STATUS_OK
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = cfg.bytes
            override fun writeTo(sink: BufferedSink) {
                t0 = System.nanoTime()
                val block = ByteArray(64 * 1024)
                var left = cfg.bytes
                while (left > 0) {
                    if (System.nanoTime() > deadline) throw SocketTimeoutException("run deadline")
                    val n = minOf(left, block.size.toLong()).toInt()
                    sink.write(block, 0, n)
                    left -= n
                    written += n
                }
                sink.flush()
            }
        }
        val call = client.newCall(
            SendTransport.withCredentials(
                Request.Builder().url("http://${cfg.host}:${cfg.port}/upload").post(body),
                cfg.credentials
            ).build()
        )
        try {
            try {
                cancellable(call) {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw IOException("http_${resp.code}")
                    }
                }
            } finally {
                if (t0 != 0L) rateNs += System.nanoTime() - t0
            }
        } catch (e: Exception) {
            Log.d(TAG, "upload ended early: ${e.message}")
            status = failStatus(e)
        }
        return finish(written, rateNs, written, status)
    }

    private fun finish(rateBytes: Long, rateNs: Long, moved: Long, status: String): XferResult {
        val ms = rateNs / 1_000_000
        // Too little data to call a rate (setup failure, immediate error).
        val mbps = if (moved >= MIN_RATE_BYTES && rateBytes > 0 && rateNs > 0)
            rateBytes * 8000.0 / rateNs else null
        return XferResult(mbps, moved, ms, status, SystemClock.elapsedRealtime())
    }

    private fun failStatus(e: Exception): String = when {
        e is SocketTimeoutException || e is java.io.InterruptedIOException -> STATUS_TIMEOUT
        e is java.net.UnknownHostException -> STATUS_DNS_ERROR
        e.message?.startsWith("http_") == true -> e.message!!
        else -> STATUS_ERROR
    }

    companion object {
        private const val TAG = "QosProbe"
        private const val CONNECT_TIMEOUT_MS = 1500

        const val STATUS_OK = "ok"
        const val STATUS_TIMEOUT = "timeout"
        const val STATUS_NO_NETWORK = "no_network"
        const val STATUS_DNS_ERROR = "dns_error"
        const val STATUS_ERROR = "error"
        const val STATUS_PENDING = "pending"

        /** Default ping target, the first entry of [PING_PRESETS]. */
        const val DEFAULT_TARGET = "133.1.74.10:8080"
        // Port assumed when a ping target is typed without one.
        const val DEFAULT_PORT = 443
        /** Offered by the Ping target box's dropdown. */
        val PING_PRESETS = listOf(DEFAULT_TARGET, "192.168.0.30:8080", "1.1.1.1:443", "8.8.8.8:443")
        /** Default DL / UL probe server, the first entry of [SERVER_PRESETS]. */
        const val DEFAULT_SERVER = "133.1.74.10:8080"
        /** Offered by the Probe server box's dropdown. */
        val SERVER_PRESETS = listOf(DEFAULT_SERVER, "192.168.0.30:8080")

        // Port assumed when the test server is entered without one.
        const val DEFAULT_SERVER_PORT = 8080

        // A run that has not finished by now is cut off and reported as a partial.
        // 15 min covers 1000 MB down to about 9 Mbps.
        private val RUN_DEADLINE_NS = TimeUnit.MINUTES.toNanos(15)
        private const val MIN_RATE_BYTES = 100_000L
        // How long a transfer waits for its network before saying no_network.
        private const val NETWORK_GRACE_MS = 5_000L

        const val DEFAULT_RUNS = 2
        const val MAX_RUNS = 100
        const val DEFAULT_TRANSFER_INTERVAL_SEC = 10
        const val MIN_TRANSFER_INTERVAL_SEC = 1
        const val DEFAULT_DL_MB = 2
        const val DEFAULT_UL_MB = 1
        const val MAX_TRANSFER_MB = 1000

        /** Split "host:port"; falls back to [defaultPort]. Null if unusable. */
        fun parseTarget(text: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int>? {
            val t = text.trim()
            if (t.isEmpty()) return null
            val idx = t.lastIndexOf(':')
            if (idx < 0) return t to defaultPort
            val h = t.substring(0, idx)
            val p = t.substring(idx + 1).toIntOrNull() ?: return null
            if (h.isEmpty() || p !in 1..65535) return null
            return h to p
        }
    }
}
