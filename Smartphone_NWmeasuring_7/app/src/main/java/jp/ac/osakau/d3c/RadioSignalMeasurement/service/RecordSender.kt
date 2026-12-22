package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import android.content.Context
import android.net.Network
import android.util.Log
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.DeviceCredentials
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.OutputMode
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.SendNetwork
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.ServerTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sends records to the collector on its own coroutine, so a slow or unreachable
 * server never delays a measurement. Records wait in a short queue; when it is
 * full the oldest is dropped, and a failed send is not retried.
 */
class RecordSender(
    context: Context,
    private val mode: OutputMode,
    selection: SendNetwork,
    private val target: ServerTarget,
    // Added as "note" to every record sent; empty adds nothing.
    note: String,
    // Sent as headers with every HTTP record; ignored by the raw socket method.
    private val credentials: DeviceCredentials = DeviceCredentials()
) {
    data class Status(
        val sent: Int,
        val failed: Int,
        val dropped: Int,
        val phoneIp: String?,
        val transport: String?,
        // Empty after a successful send.
        val error: String
    )

    private val route = SendRoute(context, selection)
    private val noteField = if (note.isEmpty()) "" else ",\"note\":" + Json.encodeToString(note)
    @Volatile private var sent = 0
    @Volatile private var failed = 0
    private val dropped = AtomicInteger()
    @Volatile private var error = ""
    // Local address of the last connection; more exact than the link's list.
    @Volatile private var usedAddress: Pair<Network?, String>? = null

    private val queue = Channel<String>(
        capacity = QUEUE_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { dropped.incrementAndGet() }
    )

    /** IPv4 address on the sending network, for the record's deviceIp field. */
    fun deviceIp(): String? = route.link.value?.ipv4

    /** Queue one record. Never blocks. */
    fun offer(json: String) {
        queue.trySend(json)
    }

    fun status(): Status {
        val link = route.link.value
        val used = usedAddress?.takeIf { it.first == link?.network }?.second
        return Status(
            sent = sent,
            failed = failed,
            dropped = dropped.get(),
            phoneIp = used ?: link?.address,
            transport = link?.transport,
            error = error
        )
    }

    /** Sends until cancelled, then releases the network. */
    suspend fun run() {
        var client: OkHttpClient? = null
        var clientNetwork: Network? = null
        try {
            for (record in queue) {
                // A record is a non-empty JSON object, so the note goes before its last brace.
                val json = if (noteField.isEmpty()) record else record.dropLast(1) + noteField + "}"
                try {
                    // AUTO leaves sockets unbound. A pinned selection waits a
                    // moment for its network (it takes a second after Start).
                    val bound: Network? = if (route.selection == SendNetwork.AUTO) null else {
                        withTimeoutOrNull(NETWORK_WAIT_MS) { route.link.filterNotNull().first() }
                            ?.network
                            ?: throw IllegalStateException("${route.selection.label} is not available")
                    }
                    val current = bound ?: route.link.value?.network
                    if (mode == OutputMode.HTTP) {
                        val http = client?.takeIf { clientNetwork == current }
                            ?: run {
                                // Pooled connections belong to the old network.
                                client?.connectionPool?.evictAll()
                                newClient(bound, current)
                            }
                        client = http
                        clientNetwork = current
                        SendTransport.postHttp(
                            http, SendTransport.httpUrl(target.host, target.port), json, credentials
                        )
                    } else {
                        sendRaw(bound, current, json)
                    }
                    sent++
                    error = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    error = "${target.host}:${target.port} ${e.message ?: e.javaClass.simpleName}"
                    Log.i(TAG, "send failed: $error")
                }
            }
        } finally {
            client?.connectionPool?.evictAll()
            route.close()
        }
    }

    private suspend fun sendRaw(bound: Network?, current: Network?, json: String) {
        val socket = bound?.socketFactory?.createSocket() ?: Socket()
        // Connect has its own timeout but a write does not: close the socket
        // after the deadline, or at once when Stop cancels the worker.
        withTimeoutOrNull(SEND_TIMEOUT_MS) {
            coroutineScope {
                val watcher = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        socket.close()
                    }
                }
                try {
                    withContext(Dispatchers.IO) {
                        val address = bound?.getAllByName(target.host)?.first()
                            ?: InetAddress.getByName(target.host)
                        SendTransport.sendRaw(socket, address, target.port, json)
                            ?.let { usedAddress = current to it }
                    }
                } finally {
                    watcher.cancel()
                }
            }
        } ?: throw IllegalStateException("send timeout")
    }

    private fun newClient(bound: Network?, current: Network?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(SendTransport.CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(SEND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .eventListener(object : EventListener() {
                override fun connectionAcquired(call: Call, connection: Connection) {
                    connection.socket().localAddress?.hostAddress
                        ?.let { usedAddress = current to it }
                }
            })
        if (bound != null) {
            builder.socketFactory(bound.socketFactory)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        bound.getAllByName(hostname).toList()
                })
        }
        return builder.build()
    }

    private companion object {
        const val TAG = "RecordSender"
        // About ten seconds of records at the 1 s sampling interval.
        const val QUEUE_CAPACITY = 10
        const val SEND_TIMEOUT_MS = 5000L
        const val NETWORK_WAIT_MS = 3000L
    }
}
