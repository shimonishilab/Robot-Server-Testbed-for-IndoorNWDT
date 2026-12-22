package jp.ac.osakau.d3c.RadioSignalMeasurement.data

import kotlinx.serialization.Serializable

/**
 * One measurement record sent to the server / saved to file.
 *
 * Two independent cell measurements are carried:
 *  - [servingSignal]: serving-cell signal qualities read from the modem's
 *    SignalStrength.getCellSignalStrengths() report. These carry no cell
 *    identity, but often expose SNR (RSSNR / SS-SINR) where the CellInfo path
 *    returns UNAVAILABLE.
 *  - [cells]: every cell reported by the modem from the CellInfo path, split
 *    into the serving cell and everything else (see [CellGroup]).
 *
 * Plus the device address, the aggregate network type, the connected WiFi
 * RSSI, the GPS fix and the interval's data throughput.
 *
 * Note kotlinx encodes no defaults, so a sub-object that still holds its
 * default value — no WiFi connection, no GPS fix, no throughput measured yet —
 * is left out of the JSON entirely rather than written as an empty object.
 */
@Serializable
data class MobileSignalInfo(
    // IPv4 address of the device on the active network; null when unknown.
    var deviceIp: String? = null,
    var timestamp: String = "",
    var networkType: String = "",
    // SERVING | CELLS | BOTH | NONE — which of the two paths below actually
    // carried NR metrics. See NrDataSource; in NSA the networkType alone does
    // not tell you whether any NR numbers were measured.
    var nrDataSource: String = "",
    var wifi: WifiSignal = WifiSignal(),
    var servingSignal: List<CellRecord> = emptyList(),
    var cells: CellGroup = CellGroup(),
    var location: Gps = Gps(),
    var throughput: Throughput = Throughput(),
    var device: DeviceStatus = DeviceStatus(),
    // Active QoS probe result. Left out of the JSON entirely when the probe is
    // off, so a missing key means "not measured".
    var qos: QosInfo = QosInfo(),
    // Age of the modem reports behind [servingSignal] and [cells], in ms, at the
    // moment this record was built. Rows are emitted on a fixed interval whether
    // or not the modem had anything new, so these are what tell a fresh reading
    // apart from a repeat.
    var signalAgeMillis: Long? = null,
    var cellInfoAgeMillis: Long? = null
)

/**
 * The connected WiFi network: signal quality and name. rssi 255 means not
 * connected. ssid is null, and so left out of the JSON, when there is no
 * connection or the platform withholds the name.
 */
@Serializable
data class WifiSignal(
    var rssi: Int = 255,
    var ssid: String? = null
)

/**
 * The cells reported by the modem, split by serving role.
 *
 * [serving] is the registered / PRIMARY cell, null when the device is not
 * camped anywhere. [neighbors] holds every other reported cell; note that
 * carrier-aggregation secondaries land here too, told apart by their
 * `role` = "SECONDARY".
 */
@Serializable
data class CellGroup(
    var serving: CellRecord? = null,
    var neighbors: List<CellRecord> = emptyList()
)

/**
 * This app's own data throughput over the last measurement interval, in kbps
 * (per-uid TrafficStats; Wi-Fi and cellular combined). Downlink = received,
 * uplink = transmitted. Includes the ping and DL/UL probes, and excludes every
 * other app and the system. Null when the platform doesn't support the counter
 * or no interval has elapsed yet.
 */
@Serializable
data class Throughput(
    var appDownlinkKbps: Double? = null,
    var appUplinkKbps: Double? = null
)

/**
 * Device-level context for the sample: battery charge level only.
 *
 * Pushed by the framework over ACTION_BATTERY_CHANGED and cached for the run, so
 * it is the level as of the platform's last report rather than of this sample —
 * the framework pushes on change, and the field has 1 % resolution, so the two
 * only differ within one step. Null when no battery state has been published,
 * which keeps "not reported" distinct from a real 0 %.
 *
 * Charging flag, battery temperature, current draw, voltage and ambient light
 * were collected up to 2026-08-22 and have been dropped; readers of older logs
 * will still see those keys.
 */
@Serializable
data class DeviceStatus(
    var batteryPercent: Int? = null
)

/**
 * One aggregated component carrier (CC) reported by PhysicalChannelConfig.
 *
 * @param rat          "LTE" | "NR" | "?"
 * @param role         "PRIMARY" (PCell) | "SECONDARY" (SCell) | "UNKNOWN"
 * @param band         Band number (e.g. 3 for LTE B3, 78 for NR n78); null if unknown
 * @param bandwidthKhz Downlink channel bandwidth of this carrier, in kHz
 * @param pci          Physical Cell ID of this carrier
 * @param downlinkFreqKhz Downlink centre frequency, in kHz
 */
@Serializable
data class ComponentCarrier(
    var rat: String = "",
    var role: String = "",
    var band: Int? = null,
    var bandwidthKhz: Int? = null,
    var pci: Int? = null,
    var downlinkFreqKhz: Int? = null,
)

/**
 * Mobile gps.
 *
 * Position fields are null when no fix is available (e.g. GNSS blocked inside a
 * train). When a (possibly stale) fix exists, [fixAgeMillis] tells how old it
 * is, so a recovered last-known position can be told apart from a fresh one.
 * Note [altitude] is the WGS84 ellipsoidal height from GNSS; network-only fixes
 * have no altitude, so it may be null even when lat/lon are present.
 */
@Serializable
data class Gps(
    var latitude: Double? = null,
    var longitude: Double? = null,
    var altitude: Double? = null,
    var accuracy: Float? = null,
    var speed: Float = 0f,
    var bearing: Float = 0f,
    var fixAgeMillis: Long? = null
)

/** Which transport the active probes are pinned to. */
enum class PingNetwork { CELLULAR, WIFI }

/** Which active probe runs during a session. Only one at a time. */
enum class ProbeMode { OFF, PING, DOWNLOAD, UPLOAD }

/**
 * Latest active-probe result, as of the moment the record was built.
 *
 * [pingMs] is the TCP-handshake round trip to [pingTarget] over [pingNetwork];
 * null when the last attempt failed (see [pingStatus]: ok | timeout |
 * no_network | dns_error | error | pending). [pingAgeMs] is how old that result
 * is, so a repeat of the previous value can be told from a fresh one.
 */
@Serializable
data class QosInfo(
    var pingMs: Double? = null,
    var pingStatus: String = "",
    var pingNetwork: String = "",
    var pingTarget: String = "",
    var pingAgeMs: Long? = null,
    // Periodic download / upload test. Mbps is null when that test failed (see
    // the status: ok | timeout | no_network | dns_error | http_NNN | error |
    // pending). Bytes / Ms are what was actually moved and how long the rate
    // window was. Each result is repeated on every record until the next test,
    // so the Age says how old it is.
    var dlMbps: Double? = null,
    var dlBytes: Long? = null,
    var dlMs: Long? = null,
    var dlStatus: String = "",
    var dlAgeMs: Long? = null,
    var ulMbps: Double? = null,
    var ulBytes: Long? = null,
    var ulMs: Long? = null,
    var ulStatus: String = "",
    var ulAgeMs: Long? = null,
    // "dl" | "ul" while a transfer test is running, otherwise omitted. Ping
    // samples taken while this is set were measured under load.
    var testPhase: String = "",
    // Which run of the transfer test this is (1-based) and how many were asked
    // for. After the last run completes, testPhase is empty again.
    var testRun: Int? = null,
    var testRuns: Int? = null
)
