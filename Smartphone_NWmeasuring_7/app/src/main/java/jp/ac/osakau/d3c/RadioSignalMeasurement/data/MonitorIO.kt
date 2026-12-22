package jp.ac.osakau.d3c.RadioSignalMeasurement.data

import kotlinx.serialization.Serializable

enum class MonitorState {
    STOPPED,
    RUNNING,
    FAILED
}

@Serializable
data class MonitorConfiguration(
    var serverUrl: String = "",
    var serverPort: Int = ServerTarget.DEFAULT_PORT,
    var outputMode: OutputMode = OutputMode.LOCAL,
    var sendNetwork: SendNetwork = SendNetwork.AUTO,
    // Active probe: exactly one kind per session. See QosProbe.
    var probeMode: ProbeMode = ProbeMode.OFF,
    // Transport the probe is pinned to.
    var pingNetwork: PingNetwork = PingNetwork.CELLULAR,
    var pingHost: String = "",
    var pingPort: Int = 0,
    // Download / upload test against your own server.
    var transferHost: String = "",
    var transferPort: Int = 0,
    var transferBytes: Long = 0,
    var transferRuns: Int = 0,
    // Seconds between the end of one run and the start of the next.
    var transferIntervalSec: Int = 0,
    // Added to every sent record, not to the saved file's records.
    var note: String = "",
    // Device ID + key for the servers; used by HTTP sending and the DL / UL test.
    var credentials: DeviceCredentials = DeviceCredentials()
)

@Serializable
data class MonitorReport(
    var networkType: String = NrNetworkType.NO_DATA.text,
    // Which of servingSignal / cells carried NR metrics this sample.
    var nrDataSource: String = NrDataSource.NONE.text,
    // How old the underlying modem reports are, in ms. Null before the first
    // report of a run. At a 1 s sampling interval these are what distinguish a
    // genuinely stable reading from the same values being repeated.
    var signalAgeMillis: Long? = null,
    var cellInfoAgeMillis: Long? = null,
    var wifiSsid: String? = null,
    var wifiRssi: Int = 255,
    var signalStrength: List<CellRecord> = emptyList(),
    var signalStrengthRaw: String = "",
    var cells: List<CellRecord> = emptyList(),
    var latitude: Double? = null,
    var longitude: Double? = null,
    var altitude: Double? = null,
    var gpsAccuracy: Float? = null,
    var gpsFixAgeMillis: Long? = null,
    var throughput: Throughput = Throughput(),
    // This app's total data since Start, in bytes (screen only, not logged).
    var appRxBytes: Long? = null,
    var appTxBytes: Long? = null,
    // Battery state and ambient light at the moment of the sample.
    var device: DeviceStatus = DeviceStatus(),
    var qos: QosInfo = QosInfo(),
    // Carrier aggregation — disabled; no longer collected or logged.
    // var carriers: List<ComponentCarrier> = emptyList(),
    var connectionError: String = "",
    // Send modes only: counts since Start, and the phone address in use.
    var sentCount: Int = 0,
    var failedCount: Int = 0,
    var droppedCount: Int = 0,
    var phoneIp: String? = null,
    var phoneTransport: String? = null,
    var savedRecordCount: Int = 0,
    var savedFileName: String = "",
    var state: MonitorState = MonitorState.STOPPED
)


/**
 * How a run was configured, written as one JSON line at the very end of a saved
 * log file (after the availableBands line) as {"runSettings": {...}}. Fields
 * that do not apply to the chosen probe are left out.
 */
@Serializable
data class RunSettings(
    var appVersion: String = "",
    // Seconds between signal samples.
    var sampleIntervalSec: Long = 0,
    // OFF | PING | DOWNLOAD | UPLOAD
    var probeMode: String = "",
    // CELLULAR | WIFI; only when a probe ran.
    var probeNetwork: String? = null,
    // host:port; PING only.
    var pingTarget: String? = null,
    // host:port of the DL / UL test server; DOWNLOAD / UPLOAD only.
    var testServer: String? = null,
    // Size of one run: only the field of the unit chosen is written.
    var sizeMb: Double? = null,
    var sizeKb: Double? = null,
    var runs: Int? = null,
    // Pause between runs; only when runs > 1.
    var runIntervalSec: Int? = null,
    // SOCKET | HTTP, the network and host:port; only when records were also sent.
    var sendMethod: String? = null,
    var sendNetwork: String? = null,
    var sendTarget: String? = null,
    // The note typed before Start; left out when empty.
    var note: String? = null,
    // Device ID sent to the servers (never the key); left out when none.
    var deviceId: String? = null
)

@Serializable
data class RunSettingsLine(var runSettings: RunSettings)
