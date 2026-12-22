package jp.ac.osakau.d3c.RadioSignalMeasurement.data

/** What happens to each measurement record. Every mode also saves it to a file. */
enum class OutputMode(val label: String) {
    LOCAL("Save locally"),
    SOCKET("Send to server (raw socket)"),
    HTTP("Send to server (HTTP)")
}

/**
 * Network the records are sent over. AUTO leaves the choice to Android (its
 * default network); WIFI and CARRIER pin the connection and never fall back.
 */
enum class SendNetwork(val label: String) {
    AUTO("Auto"),
    WIFI("Wi-Fi"),
    CARRIER("Carrier")
}

/**
 * This phone's name and key for the servers (see the server's auth.py). Sent
 * as X-Device-Id and "Authorization: Bearer <key>" on every HTTP request:
 * POST /data and the DL / UL test. Both empty sends no headers, for servers
 * that check no keys. The raw socket method cannot carry them.
 */
@kotlinx.serialization.Serializable
data class DeviceCredentials(val deviceId: String = "", val key: String = "") {
    val isSet: Boolean get() = deviceId.isNotEmpty() && key.isNotEmpty()

    companion object {
        private val ID = Regex("[A-Za-z0-9_.-]{1,32}")
        const val MIN_KEY_LENGTH = 16

        // QR code made by the server's "python3 auth.py qr <id>":
        //   nwmeasure://device?id=phone01&key=<key>
        const val QR_PREFIX = "nwmeasure://device?"

        /** Device ID and key from a scanned QR code, or null if it is not one of ours. */
        fun fromQr(text: String): DeviceCredentials? {
            val t = text.trim()
            if (!t.startsWith(QR_PREFIX)) return null
            val params = t.substring(QR_PREFIX.length).split('&').mapNotNull { part ->
                val kv = part.split('=', limit = 2)
                if (kv.size == 2) kv[0] to java.net.URLDecoder.decode(kv[1], "UTF-8") else null
            }.toMap()
            val id = params["id"] ?: return null
            val key = params["key"] ?: return null
            return if (isValidId(id) && key.length >= MIN_KEY_LENGTH) DeviceCredentials(id, key) else null
        }

        fun isValidId(id: String): Boolean = ID.matches(id)

        /** Both empty, or a valid ID with a key of usable length. */
        fun isUsable(id: String, key: String): Boolean =
            (id.isEmpty() && key.isEmpty()) || (isValidId(id) && key.length >= MIN_KEY_LENGTH)
    }
}

/** Collector address of one send method. Each method keeps its own. */
data class ServerTarget(val host: String, val port: Int) {
    /** "host:port" as shown in the Settings box. */
    fun toText(): String = "$host:$port"

    companion object {
        const val DEFAULT_PORT = 50000

        /** Collectors offered by the Settings box's dropdown; the first is the default. */
        val PRESETS = listOf(
            ServerTarget("133.1.74.10", DEFAULT_PORT),
            ServerTarget("192.168.0.30", DEFAULT_PORT),
            ServerTarget("10.10.10.1", DEFAULT_PORT)
        )

        /**
         * Parse the Settings box: "host:port", both required, e.g. 133.1.74.10:50000.
         * Host is an IPv4 address or a host name (no IPv6). Null if not usable.
         */
        fun parse(text: String): ServerTarget? {
            val parts = text.trim().split(':')
            if (parts.size != 2) return null
            val host = parts[0]
            if (!NAME.matches(host)) return null
            val port = parsePort(parts[1]) ?: return null
            return ServerTarget(host, port)
        }

        // Host name or IPv4, or an IPv6 literal. No scheme, path or port.
        private val NAME = Regex("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*\\.?")
        private val IPV6 = Regex("[0-9A-Fa-f.]*:[0-9A-Fa-f.]*:[0-9A-Fa-f:.]*")

        fun isValidHost(host: String): Boolean = NAME.matches(host) || IPV6.matches(host)

        fun parsePort(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..65535 }
    }
}
