package jp.ac.osakau.d3c.RadioSignalMeasurement.data

import android.content.Context
import java.math.BigDecimal
import java.math.RoundingMode
import androidx.datastore.core.DataStore
import androidx.datastore.core.IOException
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

import jp.ac.osakau.d3c.RadioSignalMeasurement.service.MobileSignalQualityMonitor
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.QosProbe


private const val MONITOR_PREF_NAME = "monitor_pref"
private val Context.dataStore : DataStore<Preferences> by preferencesDataStore(name = MONITOR_PREF_NAME)

class MonitorDataStore(context: Context) {
    private val dataStore = context.applicationContext.dataStore

    private companion object {
        val INTERVAL_KEY    = longPreferencesKey("interval")
        // Device ID and key for the servers (DeviceCredentials).
        val DEV_ID_KEY      = stringPreferencesKey("dev_id")
        val SERVER_KEY_KEY  = stringPreferencesKey("server_key")
        // Raw socket target (the key predates the HTTP method).
        val SERVER_URL_KEY  = stringPreferencesKey("server_url")
        val SOCKET_PORT_KEY = intPreferencesKey("socket_port")
        val HTTP_HOST_KEY   = stringPreferencesKey("http_host")
        val HTTP_PORT_KEY   = intPreferencesKey("http_port")
        val OUTPUT_MODE_KEY = stringPreferencesKey("output_mode")
        val SEND_NETWORK_KEY = stringPreferencesKey("send_network")
        val MAP_ENABLED_KEY = booleanPreferencesKey("map_enabled")
        val PING_NETWORK_KEY = stringPreferencesKey("ping_network")
        val PING_TARGET_KEY  = stringPreferencesKey("ping_target")
        val NOTE_KEY          = stringPreferencesKey("note")
        val PROBE_MODE_KEY    = stringPreferencesKey("probe_mode")
        val XFER_SERVER_KEY   = stringPreferencesKey("xfer_server")
        val XFER_RUNS_KEY     = intPreferencesKey("xfer_runs")
        val XFER_INTERVAL_KEY = intPreferencesKey("xfer_interval_sec")
        val XFER_DL_MB_KEY    = intPreferencesKey("xfer_dl_mb")
        val XFER_UL_MB_KEY    = intPreferencesKey("xfer_ul_mb")
        // Sizes with decimals, in the unit below. The two Int keys above are the
        // older whole-MB values, still read until these have been saved.
        val XFER_DL_SIZE_KEY  = doublePreferencesKey("xfer_dl_size")
        val XFER_UL_SIZE_KEY  = doublePreferencesKey("xfer_ul_size")
        val XFER_UNIT_KEY     = stringPreferencesKey("xfer_size_unit")

        // The GPS / RSRP map is off on a fresh install: it costs OSM tile
        // fetches and the TA trilateration refit, neither of which a plain
        // measurement run needs.
        const val MAP_ENABLED_DEFAULT = false
    }

    suspend fun saveInterval(interval: Long) {
        dataStore.edit { preferences ->
            preferences[INTERVAL_KEY] = interval
        }
    }

    fun getIntervalStateFlow(scope: CoroutineScope): StateFlow<Long> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[INTERVAL_KEY] ?: MobileSignalQualityMonitor.DEFAULT_WORK_INTERVAL
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = MobileSignalQualityMonitor.DEFAULT_WORK_INTERVAL
        )

    suspend fun saveDevId(devId: String) {
        dataStore.edit { preferences ->
            preferences[DEV_ID_KEY] = devId
        }
    }

    fun getDevIdStateFlow(scope: CoroutineScope): StateFlow<String> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[DEV_ID_KEY] ?: ""
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = ""
        )

    suspend fun saveCredentials(c: DeviceCredentials) {
        dataStore.edit {
            it[DEV_ID_KEY] = c.deviceId
            it[SERVER_KEY_KEY] = c.key
        }
    }

    fun getCredentialsStateFlow(scope: CoroutineScope): StateFlow<DeviceCredentials> =
        prefFlow(scope, DeviceCredentials()) {
            DeviceCredentials(it[DEV_ID_KEY] ?: "", it[SERVER_KEY_KEY] ?: "")
        }

    // --- Output mode and collector addresses ---

    suspend fun saveOutputMode(mode: OutputMode) {
        dataStore.edit { it[OUTPUT_MODE_KEY] = mode.name }
    }

    fun getOutputModeStateFlow(scope: CoroutineScope): StateFlow<OutputMode> =
        prefFlow(scope, OutputMode.LOCAL) { prefs ->
            OutputMode.values().firstOrNull { it.name == prefs[OUTPUT_MODE_KEY] } ?: OutputMode.LOCAL
        }

    suspend fun saveSendNetwork(network: SendNetwork) {
        dataStore.edit { it[SEND_NETWORK_KEY] = network.name }
    }

    fun getSendNetworkStateFlow(scope: CoroutineScope): StateFlow<SendNetwork> =
        prefFlow(scope, SendNetwork.AUTO) { prefs ->
            SendNetwork.values().firstOrNull { it.name == prefs[SEND_NETWORK_KEY] } ?: SendNetwork.AUTO
        }

    suspend fun saveServerTarget(mode: OutputMode, target: ServerTarget) {
        if (mode == OutputMode.LOCAL) return
        val http = mode == OutputMode.HTTP
        dataStore.edit {
            it[if (http) HTTP_HOST_KEY else SERVER_URL_KEY] = target.host
            it[if (http) HTTP_PORT_KEY else SOCKET_PORT_KEY] = target.port
        }
    }

    fun getSocketTargetStateFlow(scope: CoroutineScope): StateFlow<ServerTarget> =
        targetFlow(scope, SERVER_URL_KEY, SOCKET_PORT_KEY)

    fun getHttpTargetStateFlow(scope: CoroutineScope): StateFlow<ServerTarget> =
        targetFlow(scope, HTTP_HOST_KEY, HTTP_PORT_KEY)

    private fun targetFlow(
        scope: CoroutineScope,
        hostKey: Preferences.Key<String>,
        portKey: Preferences.Key<Int>
    ): StateFlow<ServerTarget> {
        val fallback = ServerTarget.PRESETS.first()
        return prefFlow(scope, fallback) {
            ServerTarget(it[hostKey] ?: fallback.host, it[portKey] ?: fallback.port)
        }
    }

    suspend fun saveMapEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[MAP_ENABLED_KEY] = enabled
        }
    }

    /**
     * Whether the GPS / RSRP map card is shown. Persisted so the app reopens in
     * the state it was left in; off by default on a fresh install.
     */
    fun getMapEnabledStateFlow(scope: CoroutineScope): StateFlow<Boolean> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[MAP_ENABLED_KEY] ?: MAP_ENABLED_DEFAULT
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = MAP_ENABLED_DEFAULT
        )

    private fun <T> prefFlow(scope: CoroutineScope, initial: T, read: (Preferences) -> T): StateFlow<T> =
        dataStore.data
            .catch { exception ->
                if (exception is IOException) emit(emptyPreferences()) else throw exception
            }
            .map(read)
            .stateIn(scope = scope, started = SharingStarted.Eagerly, initialValue = initial)

    // --- Active ping probe (QosProbe) ---

    suspend fun saveProbeMode(mode: ProbeMode) {
        dataStore.edit { it[PROBE_MODE_KEY] = mode.name }
    }

    fun getProbeModeStateFlow(scope: CoroutineScope): StateFlow<ProbeMode> =
        prefFlow(scope, ProbeMode.OFF) { prefs ->
            prefs[PROBE_MODE_KEY]?.let { name ->
                ProbeMode.values().firstOrNull { it.name == name }
            } ?: ProbeMode.OFF
        }

    suspend fun savePingNetwork(network: PingNetwork) {
        dataStore.edit { it[PING_NETWORK_KEY] = network.name }
    }

    fun getPingNetworkStateFlow(scope: CoroutineScope): StateFlow<PingNetwork> =
        prefFlow(scope, PingNetwork.CELLULAR) { prefs ->
            prefs[PING_NETWORK_KEY]?.let { name ->
                PingNetwork.values().firstOrNull { it.name == name }
            } ?: PingNetwork.CELLULAR
        }

    // --- Run note: the last one used, filled in again next time ---

    suspend fun saveNote(note: String) {
        dataStore.edit { it[NOTE_KEY] = note }
    }

    fun getNoteStateFlow(scope: CoroutineScope): StateFlow<String> =
        prefFlow(scope, "") { it[NOTE_KEY] ?: "" }

    suspend fun savePingTarget(target: String) {
        dataStore.edit { it[PING_TARGET_KEY] = target }
    }

    fun getPingTargetStateFlow(scope: CoroutineScope): StateFlow<String> =
        prefFlow(scope, QosProbe.DEFAULT_TARGET) { it[PING_TARGET_KEY] ?: QosProbe.DEFAULT_TARGET }

    // --- Periodic download / upload test (QosProbe) ---

    suspend fun saveTransferServer(server: String) {
        dataStore.edit { it[XFER_SERVER_KEY] = server }
    }

    /** Your own DL / UL test server as "host[:port]". */
    fun getTransferServerStateFlow(scope: CoroutineScope): StateFlow<String> =
        prefFlow(scope, QosProbe.DEFAULT_SERVER) { it[XFER_SERVER_KEY] ?: QosProbe.DEFAULT_SERVER }

    suspend fun saveTransferParams(p: TransferParams) {
        dataStore.edit {
            it[XFER_INTERVAL_KEY] = p.intervalSec
            it[XFER_DL_SIZE_KEY] = p.dlSize
            it[XFER_UL_SIZE_KEY] = p.ulSize
            it[XFER_UNIT_KEY] = p.unit.name
            it[XFER_RUNS_KEY] = p.runs
        }
    }

    fun getTransferParamsStateFlow(scope: CoroutineScope): StateFlow<TransferParams> =
        prefFlow(scope, TransferParams()) {
            val unit = SizeUnit.values().firstOrNull { u -> u.name == it[XFER_UNIT_KEY] } ?: SizeUnit.MB
            TransferParams(
                intervalSec = it[XFER_INTERVAL_KEY] ?: QosProbe.DEFAULT_TRANSFER_INTERVAL_SEC,
                dlSize = it[XFER_DL_SIZE_KEY]
                    ?: (it[XFER_DL_MB_KEY] ?: QosProbe.DEFAULT_DL_MB).toDouble(),
                ulSize = it[XFER_UL_SIZE_KEY]
                    ?: (it[XFER_UL_MB_KEY] ?: QosProbe.DEFAULT_UL_MB).toDouble(),
                runs = it[XFER_RUNS_KEY] ?: QosProbe.DEFAULT_RUNS,
                unit = unit
            )
        }
}

/**
 * Unit of the download / upload test size. It also picks the unit the result is
 * shown in (KB: Kbps, MB: Mbps); the log keeps dlMbps / ulMbps either way.
 */
enum class SizeUnit(
    val label: String,
    val bytes: Long,
    val minSize: Double,
    val maxSize: Double,
    private val rateLabel: String,
    private val ratePerMbps: Double,
    private val ratePattern: String
) {
    // The minimum is 100 KB in both units: below that no rate is reported.
    KB("KB", 1_000L, 100.0, QosProbe.MAX_TRANSFER_MB * 1000.0, "Kbps", 1000.0, "%.0f"),
    MB("MB", 1_000_000L, 0.1, QosProbe.MAX_TRANSFER_MB.toDouble(), "Mbps", 1.0, "%.1f");

    fun formatRate(mbps: Double): String = "${ratePattern.format(mbps * ratePerMbps)} $rateLabel"

    /** [size], given in [from], in this unit: 2 decimals, within the limits. */
    fun convert(size: Double, from: SizeUnit): Double =
        (Math.round(size * from.bytes / bytes * 100) / 100.0).coerceIn(minSize, maxSize)

    /** A typed size: at most 2 decimals and within the limits, else null. */
    fun parse(text: String): Double? = text.trim()
        .takeIf { SIZE_TEXT.matches(it) }
        ?.toDouble()
        ?.takeIf { it in minSize..maxSize }

    companion object {
        private val SIZE_TEXT = Regex("""\d+(\.\d{0,2})?|\.\d{1,2}""")

        /** Rounded to 2 decimals, trailing zeros dropped: 2, 1.5, 0.25. */
        fun format(size: Double): String = BigDecimal.valueOf(size)
            .setScale(2, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }
}

/** Stored settings of the download / upload test. */
data class TransferParams(
    val intervalSec: Int = QosProbe.DEFAULT_TRANSFER_INTERVAL_SEC,
    val dlSize: Double = QosProbe.DEFAULT_DL_MB.toDouble(),
    val ulSize: Double = QosProbe.DEFAULT_UL_MB.toDouble(),
    val runs: Int = QosProbe.DEFAULT_RUNS,
    val unit: SizeUnit = SizeUnit.MB
)
