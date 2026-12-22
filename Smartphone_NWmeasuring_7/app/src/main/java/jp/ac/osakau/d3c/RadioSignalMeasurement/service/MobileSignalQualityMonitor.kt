package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.telephony.*
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.work.*

import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

import jp.ac.osakau.d3c.RadioSignalMeasurement.BuildConfig
import jp.ac.osakau.d3c.RadioSignalMeasurement.R
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.*
import kotlinx.datetime.format
import kotlinx.datetime.format.DateTimeFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import android.content.ContentValues
import android.provider.MediaStore
import java.io.FileOutputStream
import android.os.Environment
import java.time.Instant
import java.net.Inet4Address
import android.net.TrafficStats
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.annotation.SuppressLint
// Carrier aggregation — disabled; both imports were only used by that code.
// import android.telephony.PhysicalChannelConfig
// import androidx.annotation.RequiresApi
import android.net.wifi.WifiManager
import android.net.ConnectivityManager
import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.net.ConnectivityManager.NetworkCallback
import android.net.Network
import android.net.wifi.WifiInfo

class MobileSignalQualityMonitor(context: Context, workerParams: WorkerParameters)
    :CoroutineWorker(context, workerParams) {

    private val sysVerIsSlater = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    @Volatile private var nrNetworkType: NrNetworkType = NrNetworkType.NO_DATA
    @Volatile private var signalStrength: SignalStrength? = null
    // elapsedRealtime() when the modem last delivered a SignalStrength report,
    // 0 before the first one. Drives MonitorReport.signalAgeMillis.
    @Volatile private var signalStrengthAtMs: Long = 0L
    // Latest cell list. Fed from three sources, all writing through
    // adoptCellInfos(): the awaited requestCellInfoUpdate() each tick (primary),
    // the getAllCellInfo() read that covers ticks where that timed out or was
    // throttled, and the pushed CellInfoListener where the device fires it.
    @Volatile private var cellInfoCache: List<CellInfo> = emptyList()
    // elapsedRealtime() when this worker adopted the current list — the fallback
    // for cell age when a CellInfo carries no modem timestamp of its own.
    @Volatile private var cellInfoAtMs: Long = 0L
    // How many cell lists the pushed CellInfoListener has delivered this run.
    // In the 2026-08-22 logs it never fired on that handset — every cell refresh
    // lined up exactly with the polling gate — so the loop no longer relies on
    // it. The count is logged so whether a given device supports the push at all
    // is visible from logcat rather than having to be inferred from the output.
    @Volatile private var cellInfoPushCount: Int = 0
    // Carrier aggregation — disabled. Latest active component carriers, updated
    // by the PhysicalChannelConfig callback. Empty below API 31 or unreported.
    // @Volatile private var carriers: List<ComponentCarrier> = emptyList()
    private val telephonyManager =
        applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val notificationManager =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val powerManager =
        applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var notification = createRunningNotification()
    private var dataStore: MonitorDataStore =
        MonitorDataStore(
            applicationContext
        )
//    private var rsltwifirssi: Int = -127
    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .build()
    private val connManager = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager


    /**
     * Worker main task
     */
    @SuppressLint("WakelockTimeout")
    override suspend fun doWork(): Result {
        val strConfig = inputData.getString("config")
        var intervalSec = inputData.getLong("interval", DEFAULT_WORK_INTERVAL)

        if ((!checkPermission()) || (strConfig == null)) {
            return Result.failure()
        }
        val config = Json.decodeFromString<MonitorConfiguration>(strConfig)

        // Keep the CPU awake for the whole run. The foreground service alone
        // keeps the process alive but does not stop the device suspending with
        // the screen off, which stretches the sampling interval from 1 s to
        // whatever the next wake-up happens to be. No timeout: the run is
        // user-bounded (Stop cancels the worker) and the finally below always
        // releases.
        val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)

        try {
            wakeLock.acquire()
            // Set this worker as a foreground service
            setForeground(getForegroundInfo())

            // Start continuous GPS updates for faster, more accurate location tracking
            LocationProvider.startLocationUpdates(applicationContext)
            // Start pushed battery level updates, so each sample reads a cached
            // value instead of making a binder call for it.
            DeviceStatusProvider.startBatteryUpdates(applicationContext)

            // Init progress
            updateProgress(MonitorReport())
            dataStore.saveInterval(intervalSec)

            coroutineScope {
                // Collect network type with callback
                launch {
                    telephonyDisplayInfoFlow().cancellable().collect { telephonyDisplayInfo ->
                        nrNetworkType = convertNetworkType(
                            telephonyDisplayInfo.networkType,
                            telephonyDisplayInfo.overrideNetworkType
                        )
                        Log.i(
                            "MobileSignalQualityMonitor",
                            "NW type: ${nrNetworkType.text}"
                        )
                    }
                }
                // Collect signal strength with callback
                launch {
                    cellSignalStrengthFlow().cancellable().collect { ss ->
                        signalStrength = ss
                        signalStrengthAtMs = SystemClock.elapsedRealtime()
                    }
                }
                // Collect cell lists pushed by the modem. A best-effort bonus
                // only: it is not rate-limited, but plenty of OEMs never fire it
                // (this handset among them), so `cells` is driven by the loop's
                // own awaited refresh and this just tops the cache up in between
                // on devices where it does work.
                launch {
                    try {
                        cellInfoFlow().cancellable().collect { infos ->
                            cellInfoPushCount++
                            // Loud for the first few, then sparse: enough to tell
                            // "never fires" from "fires constantly" without
                            // flooding logcat over a long run.
                            if (cellInfoPushCount <= 3 || cellInfoPushCount % 100 == 0) {
                                Log.i(
                                    "MobileSignalQualityMonitor",
                                    "CellInfoListener push #$cellInfoPushCount (${infos.size} cells)"
                                )
                            }
                            adoptCellInfos(infos)
                        }
                    } catch (e: Exception) {
                        Log.w("MobileSignalQualityMonitor", "CellInfo flow stopped: ${e.message}")
                    }
                }
                // Carrier aggregation — disabled. Collected the CA component
                // carriers (API 31+), best-effort so a CA failure never stopped
                // the monitor.
                /*
                launch {
                    try {
                        physicalChannelConfigFlow().cancellable().collect { ccs ->
                            carriers = ccs
                        }
                    } catch (e: Exception) {
                        Log.w("MobileSignalQualityMonitor", "CA flow stopped: ${e.message}")
                    }
                }
                */
                // Collect wifi info with callback
                /*
                launch {
                    cellWifiInfoFlow().cancellable().collect { wifiinfo ->
                        rsltwifirssi = wifiinfo.rssi
                    }
                }
                 */
                // Active ping probe, on its own coroutine so a slow or timed-out
                // connect never delays a signal sample. The main loop only reads
                // its latest result.
                val probe = when (config.probeMode) {
                    ProbeMode.PING ->
                        if (config.pingHost.isNotEmpty()) QosProbe(
                            applicationContext,
                            config.pingNetwork,
                            config.pingHost to config.pingPort,
                            null
                        ) else null
                    ProbeMode.DOWNLOAD, ProbeMode.UPLOAD ->
                        if (config.transferHost.isNotEmpty()) QosProbe(
                            applicationContext,
                            config.pingNetwork,
                            null,
                            TransferSettings(
                                upload = config.probeMode == ProbeMode.UPLOAD,
                                bytes = config.transferBytes,
                                runs = config.transferRuns,
                                gapSec = config.transferIntervalSec,
                                host = config.transferHost,
                                port = config.transferPort,
                                credentials = config.credentials
                            )
                        ) else null
                    ProbeMode.OFF -> null
                }?.also { p -> launch { p.run() } }
                // Sending runs on its own coroutine too: the loop only queues.
                val sender = if (config.outputMode == OutputMode.LOCAL) null else
                    RecordSender(
                        applicationContext,
                        config.outputMode,
                        config.sendNetwork,
                        ServerTarget(config.serverUrl, config.serverPort),
                        config.note,
                        config.credentials
                    ).also { s -> launch { s.run() } }
                // main loop
                launch {
                    Log.i("MobileSignalQualityMonitor", "Into main")
                    // Throughput baseline: total bytes / time at the previous tick,
                    // used to derive the per-interval data rate (kbps) below.
                    // Only this app's own traffic is logged (per-uid counters,
                    // Wi-Fi + cellular combined), so other apps and the system
                    // cannot show up in the throughput figures.
                    val myUid = Process.myUid()
                    val appRx = RateMeter { TrafficStats.getUidRxBytes(myUid) }
                    val appTx = RateMeter { TrafficStats.getUidTxBytes(myUid) }
                    // Totals since Start, for the screen. null if the counter is unsupported.
                    val startRxBytes = TrafficStats.getUidRxBytes(myUid)
                    val startTxBytes = TrafficStats.getUidTxBytes(myUid)
                    var prevThroughputMs = SystemClock.elapsedRealtime()
                    // Fixed-cadence scheduling: sleep until the next absolute
                    // deadline rather than for a whole interval each time, so the
                    // work done inside the loop does not push every subsequent
                    // sample later and later.
                    var nextTickMs = SystemClock.elapsedRealtime()
                    while (isStopped.not()) {
                        // Wait for the next tick. If a tick was missed entirely
                        // (a slow modem call, a suspended device), resync to now rather
                        // than firing off the backlog.
                        nextTickMs += TimeUnit.SECONDS.toMillis(intervalSec)
                        val sleepMs = nextTickMs - SystemClock.elapsedRealtime()
                        if (sleepMs > 0) {
                            delay(sleepMs)
                        } else {
                            nextTickMs = SystemClock.elapsedRealtime()
                        }

                        // Data throughput over the interval just elapsed. A field
                        // is null when its counter is unsupported or no time has
                        // elapsed.
                        val nowMs = SystemClock.elapsedRealtime()
                        val dtSec = (nowMs - prevThroughputMs) / 1000.0
                        val throughput = Throughput(
                            appDownlinkKbps = appRx.kbps(dtSec),
                            appUplinkKbps = appTx.kbps(dtSec)
                        )
                        prevThroughputMs = nowMs

                        // Serving-cell signal qualities from the SignalStrength
                        // report (independent of the CellInfo path below).
                        val signalCells = buildSignalStrengthRecords(signalStrength)
                        // DIAGNOSTIC (CA) — disabled: how many signal-strength
                        // carriers does the modem report? >1 LTE entry usually
                        // means CA.
                        /*
                        Log.d(
                            "CADiag",
                            "signalStrength carriers=${signalCells.size} " +
                                "rats=${signalCells.map { it.rat }} " +
                                "physChanConfigs=${carriers.size}"
                        )
                        */
                        // Cell list. Ask the modem for a genuinely fresh scan
                        // every tick and wait for it — but only briefly, so a
                        // throttled or slow call cannot stall the fixed cadence.
                        // On timeout, throttling or error we fall back to
                        // getAllCellInfo(), the modem's own cached list.
                        //
                        // This replaces a fire-and-forget refresh gated to one
                        // call per 5 s. That gate was the single biggest source
                        // of staleness: measured against the 2026-08-22 run it
                        // halved how often `cells` carried a new value (serving
                        // RSRP changed every 4.8 s here versus 2.4 s in v4), and
                        // it starved the SignalStrength path too — the forced
                        // scan is what makes the modem emit fresh
                        // onSignalStrengthsChanged reports, which fell to one
                        // per ~21 s without it.
                        val freshCells = freshCellInfos(applicationContext)
                        adoptCellInfos(
                            if (!freshCells.isNullOrEmpty()) freshCells else cachedCellInfos()
                        )
                        // The SignalStrength callback is change-driven and the
                        // framework/modem throttle it hard while the screen is
                        // off, so it can go silent for hours. Pull the platform's
                        // current value every tick as a backstop. On API 34+ the
                        // report carries its own modem timestamp, so the age
                        // stays honest; before that we only adopt the object.
                        pollSignalStrength()
                        val cells = buildCellRecords(cellInfoCache)
                        // Which path actually carried NR metrics this sample, and
                        // how stale each path's underlying report is.
                        val nrDataSource = nrDataSourceOf(signalCells, cells)
                        val signalAge = signalAgeMillis()
                        val cellAge = cellInfoAgeMillis()
                        // get GPS (continuous updates; cached latest known fix,
                        // non-blocking). When no fix is available position stays
                        // null; otherwise fixAgeMillis records how old it is so a
                        // recovered last-known position is distinguishable from a
                        // fresh one (e.g. inside a GNSS-blocked train).
                        val location = LocationProvider.getFullLocation()
                        val gps = if (location != null) {
                            Gps(
                                latitude = location.latitude,
                                longitude = location.longitude,
                                altitude = if (location.hasAltitude()) location.altitude else null,
                                accuracy = if (location.hasAccuracy()) location.accuracy else null,
                                speed = location.speed,
                                bearing = location.bearing,
                                fixAgeMillis = LocationProvider.getLocationAgeMillis()
                            )
                        } else {
                            Gps()
                        }
                        // get wifi SSID and RSSI, from one read so they match
                        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                        val wifiInfo = wifiManager.connectionInfo
                        val wifiRssi = wifiInfo.rssi
                        val wifiSsid = ssidName(wifiInfo.ssid)
                        // Battery charge level, from the pushed value cached by
                        // DeviceStatusProvider. A plain field read, no binder call.
                        val device = DeviceStatusProvider.read()
                        // Latest ping result; default (omitted from the log) when off.
                        val qos = probe?.latest() ?: QosInfo()

                        // Save the record, and queue it if a send mode is on.
                        recordSignalQuality(
                            signalCells,
                            cells,
                            nrDataSource,
                            signalAge,
                            cellAge,
                            WifiSignal(wifiRssi, wifiSsid),
                            gps,
                            throughput,
                            device,
                            qos,
                            sender)
                        val sendStatus = sender?.status()

                        // Update progress for activity
                        updateProgress(
                            MonitorReport(
                                networkType = nrNetworkType.text,
                                nrDataSource = nrDataSource.text,
                                signalAgeMillis = signalAge,
                                cellInfoAgeMillis = cellAge,
                                wifiSsid = wifiSsid,
                                wifiRssi = wifiRssi,
                                signalStrength = signalCells,
                                // signalStrengthRaw = signalStrength?.toString() ?: "",
                                cells = cells,
                                latitude = gps.latitude,
                                longitude = gps.longitude,
                                altitude = gps.altitude,
                                gpsAccuracy = gps.accuracy,
                                gpsFixAgeMillis = gps.fixAgeMillis,
                                throughput = throughput,
                                appRxBytes = TrafficStats.getUidRxBytes(myUid)
                                    .takeIf { it >= 0 && startRxBytes >= 0 }?.let { it - startRxBytes },
                                appTxBytes = TrafficStats.getUidTxBytes(myUid)
                                    .takeIf { it >= 0 && startTxBytes >= 0 }?.let { it - startTxBytes },
                                device = device,
                                qos = qos,
                                // carriers = carriers,
                                connectionError = sendStatus?.error ?: "",
                                sentCount = sendStatus?.sent ?: 0,
                                failedCount = sendStatus?.failed ?: 0,
                                droppedCount = sendStatus?.dropped ?: 0,
                                phoneIp = sendStatus?.phoneIp,
                                phoneTransport = sendStatus?.transport,
                                savedRecordCount = savedRecordCount,
                                savedFileName = savename
                            )
                        )
                    }
                }
            }
        } finally {
            // Whether the pushed CellInfo path did anything on this device. Zero
            // means the loop's awaited refresh was the only source of cell data.
            Log.i(
                "MobileSignalQualityMonitor",
                "Run ended. CellInfoListener pushes: $cellInfoPushCount" +
                    if (cellInfoPushCount == 0) " (never fired — polling only)" else ""
            )
            // Stop GPS updates
            LocationProvider.stopLocationUpdates()
            // Stop battery level updates
            DeviceStatusProvider.stopBatteryUpdates()
            // Release the CPU. Guarded because acquire() itself can throw, in
            // which case there is nothing held to release.
            if (wakeLock.isHeld) wakeLock.release()
            // If any exception (including cancellation), delete notification
            destroyRunningNotification()
        }

        return Result.success()
    }

    /**
     * Map every reported LTE / NR CellInfo to a [CellRecord], capturing
     * identities and per-cell signal qualities. Per-cell metrics are read from
     * each cell's own cellSignalStrength, which is what allows reporting
     * secondary (carrier-aggregation) and neighbor cells, not only the serving
     * cell. 2G (GSM) and 3G (WCDMA) are intentionally not measured.
     */
    private fun buildCellRecords(cellInfos: List<CellInfo>): List<CellRecord> {
        // DIAGNOSTIC (carrier aggregation) — disabled: dumped what this modem
        // actually exposes per cell — connectionStatus (1=PRIMARY, 2=SECONDARY,
        // 0=NONE, else UNKNOWN), registration, band and bandwidth, under the
        // logcat tag "CADiag".
        /*
        cellInfos.forEach { ci ->
            val rat = when (ci) {
                is CellInfoLte -> "LTE"
                is CellInfoNr -> "NR"
                else -> ci.javaClass.simpleName
            }
            val bwKhz = (ci as? CellInfoLte)?.cellIdentity?.bandwidth ?: -1
            Log.d(
                "CADiag",
                "cell rat=$rat reg=${ci.isRegistered} " +
                    "connStatus=${ci.cellConnectionStatus} bwKhz=$bwKhz"
            )
        }
        */
        return cellInfos.mapNotNull { cellInfo ->
            when (cellInfo) {
                is CellInfoLte -> lteRecord(cellInfo)
                is CellInfoNr -> nrRecord(cellInfo)
                else -> null
            }
        }
    }

    /**
     * Build per-cell records from the modem's SignalStrength report
     * (SignalStrength.getCellSignalStrengths()). This is an independent source
     * from the CellInfo path: it covers only the serving cell(s) and carries no
     * cell identity (PCI/CI/etc. stay null), but it often exposes SNR
     * (RSSNR / SS-SINR) where the CellInfo path returns UNAVAILABLE.
     * As with the CellInfo path, only LTE and NR are measured.
     */
    private fun buildSignalStrengthRecords(signalStrength: SignalStrength?): List<CellRecord> =
        signalStrength?.cellSignalStrengths?.mapNotNull { css ->
            when (css) {
                is CellSignalStrengthLte -> CellRecord(
                    rat = "LTE",
                    rsrp = css.rsrp.orNull(),
                    rsrq = css.rsrq.orNull(),
                    snr = css.rssnr.orNull(),
                    rssi = css.rssi.orNull(),
                    cqi = css.cqi.orNull(),
                    timingAdvance = css.timingAdvance.orNull()
                )
                is CellSignalStrengthNr -> CellRecord(
                    rat = "NR",
                    rsrp = css.ssRsrp.orNull(),
                    rsrq = css.ssRsrq.orNull(),
                    snr = css.ssSinr.orNull()
                ).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        csiRsrp = css.csiRsrp.orNull()
                        csiRsrq = css.csiRsrq.orNull()
                        csiSinr = css.csiSinr.orNull()
                        csiCqiTableIndex = css.csiCqiTableIndex.orNull()
                        csiCqi = css.csiCqiReport.takeIf { it.isNotEmpty() }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        timingAdvanceMicros = css.timingAdvanceMicros.orNull()
                    }
                }
                else -> null
            }
        } ?: emptyList()

    /**
     * Serving role for a cell. Prefers cellConnectionStatus, but many modems
     * never populate it (returning CONNECTION_NONE/UNKNOWN for every cell), so
     * fall back to isRegistered: a registered cell is the serving cell even when
     * the connection-status field is empty.
     */
    private fun roleOf(cellInfo: CellInfo): String = when (cellInfo.cellConnectionStatus) {
        CellInfo.CONNECTION_PRIMARY_SERVING -> "PRIMARY"
        CellInfo.CONNECTION_SECONDARY_SERVING -> "SECONDARY"
        else -> if (cellInfo.isRegistered) "PRIMARY" else "NEIGHBOR"
    }

    private fun Int.orNull(): Int? = if (this != CellInfo.UNAVAILABLE) this else null
    private fun Long.orNullLong(): Long? =
        // Some modems report an unavailable value using the 32-bit sentinel
        // (CellInfo.UNAVAILABLE = Integer.MAX_VALUE) instead of UNAVAILABLE_LONG,
        // e.g. NR NCI in NSA mode. Without this, nci=2147483647 -> gnb=524287 for every cell.
        if (this != CellInfo.UNAVAILABLE_LONG && this != CellInfo.UNAVAILABLE.toLong()) this else null

    private fun lteRecord(cellInfo: CellInfoLte): CellRecord {
        val id = cellInfo.cellIdentity
        val ss = cellInfo.cellSignalStrength
        val eci = id.ci.orNull()?.toLong()
        val earfcn = id.earfcn.orNull()
        val bands = id.bands.firstOrNull()?.let { "B$it" }
            ?: earfcn?.let { CellRecord.lteBandFromEarfcn(it) }
        val freq = earfcn?.let { CellRecord.lteDlUlFreqMhz(it) }
        return CellRecord(
            rat = "LTE",
            role = roleOf(cellInfo),
            registered = cellInfo.isRegistered,
            mcc = id.mccString,
            mnc = id.mncString,
            tac = id.tac.orNull(),
            eci = eci,
            enb = eci?.let { it / 256 },
            sector = eci?.let { (it % 256).toInt() },
            pci = id.pci.orNull(),
            arfcn = earfcn,
            band = bands,
            // API reports kHz; stored as MHz. UNAVAILABLE for most neighbors.
            bandwidthMhz = id.bandwidth.orNull()?.let { it / 1000.0 },
            dlFreqMhz = freq?.first,
            ulFreqMhz = freq?.second,
            rsrp = ss.rsrp.orNull(),
            rsrq = ss.rsrq.orNull(),
            snr = ss.rssnr.orNull(),
            rssi = ss.rssi.orNull(),
            cqi = ss.cqi.orNull(),
            timingAdvance = ss.timingAdvance.orNull()
        )
    }

    private fun nrRecord(cellInfo: CellInfoNr): CellRecord {
        val id = cellInfo.cellIdentity as CellIdentityNr
        val ss = cellInfo.cellSignalStrength as CellSignalStrengthNr
        val nci = id.nci.orNullLong()
        val nrarfcn = id.nrarfcn.orNull()
        val bands = id.bands.firstOrNull()?.let { "n$it" }
            ?: nrarfcn?.let { CellRecord.nrBandFromArfcn(it) }
        val shift = CellRecord.NCI_LENGTH - CellRecord.GNB_ID_LENGTH
        // Downlink freq from the NR raster; uplink only known for TDD bands (= DL).
        val dlFreq = nrarfcn?.let { CellRecord.nrDlFreqMhz(it) }
        // CSI-RS based measurements + CQI are only available from API 31 (Android 12).
        val record = CellRecord(
            rat = "NR",
            role = roleOf(cellInfo),
            registered = cellInfo.isRegistered,
            mcc = id.mccString,
            mnc = id.mncString,
            tac = id.tac.orNull(),
            nci = nci,
            gnb = nci?.let { it shr shift },
            // local cell id within the gNB = lower (NCI_LENGTH - gNB-ID-length) bits
            sector = nci?.let { (it and ((1L shl shift) - 1)).toInt() },
            pci = id.pci.orNull(),
            arfcn = nrarfcn,
            band = bands,
            dlFreqMhz = dlFreq,
            ulFreqMhz = if (CellRecord.nrBandIsTdd(bands)) dlFreq else null,
            rsrp = ss.ssRsrp.orNull(),
            rsrq = ss.ssRsrq.orNull(),
            snr = ss.ssSinr.orNull()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            record.csiRsrp = ss.csiRsrp.orNull()
            record.csiRsrq = ss.csiRsrq.orNull()
            record.csiSinr = ss.csiSinr.orNull()
            record.csiCqiTableIndex = ss.csiCqiTableIndex.orNull()
            // getCsiCqiReport() returns an empty list (not UNAVAILABLE) when unreported.
            record.csiCqi = ss.csiCqiReport.takeIf { it.isNotEmpty() }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            record.timingAdvanceMicros = ss.timingAdvanceMicros.orNull()
        }
        return record
    }

    /**
     * Adopt a freshly reported cell list into [cellInfoCache].
     *
     * Empty lists are ignored: modems routinely report an empty list for a
     * moment around a handover, and blanking the cache would turn that into a
     * sample with no cells at all. Keeping the last known list and letting
     * [cellInfoAgeMillis] grow is the more honest reading — the age says how
     * much to trust it.
     */
    private fun adoptCellInfos(cellInfos: List<CellInfo>) {
        if (cellInfos.isEmpty()) return
        cellInfoCache = cellInfos
        cellInfoAtMs = SystemClock.elapsedRealtime()
    }

    /**
     * The modem's own cached cell list. Unlike [freshCellInfos] this is not
     * rate-limited and returns immediately, but the data is only as fresh as the
     * modem's last internal update — so this is the fallback for ticks where the
     * forced scan timed out or was throttled, not the primary source.
     */
    private fun cachedCellInfos(): List<CellInfo> = try {
        if (checkPermission()) telephonyManager.allCellInfo ?: emptyList() else emptyList()
    } catch (e: Exception) {
        Log.w("MobileSignalQualityMonitor", "getAllCellInfo failed: ${e.message}")
        emptyList()
    }

    /**
     * Ask the modem for a genuinely fresh cell list and wait for the answer,
     * giving up after [CELL_REFRESH_TIMEOUT_MS].
     *
     * Returns null when the scan timed out, was throttled, errored or the
     * permission is missing — in every one of those cases the caller falls back
     * to [cachedCellInfos]. Never returns without the timeout having bounded how
     * long it blocked, which is what lets the sampling loop hold a fixed 1 s
     * cadence while still forcing a real measurement each tick.
     *
     * The platform rate-limits requestCellInfoUpdate(), so some ticks will be
     * refused; that is expected and logged at debug. Asking and being refused
     * costs nothing, and the ticks that are served are what keep both `cells`
     * and the SignalStrength callback fresh.
     *
     * suspendCancellableCoroutine (not suspendCoroutine) is required here: the
     * timeout can only interrupt a continuation that is cancellable. The
     * isActive guards stop a late callback resuming an already-cancelled one.
     */
    private suspend fun freshCellInfos(context: Context): List<CellInfo>? {
        if (!checkPermission()) return null
        return withTimeoutOrNull(CELL_REFRESH_TIMEOUT_MS) {
            suspendCancellableCoroutine<List<CellInfo>?> { cont ->
                try {
                    telephonyManager.requestCellInfoUpdate(
                        context.mainExecutor,
                        object : TelephonyManager.CellInfoCallback() {
                            override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                                if (cont.isActive) cont.resume(cellInfo)
                            }

                            override fun onError(errorCode: Int, detail: Throwable?) {
                                Log.d(
                                    "MobileSignalQualityMonitor",
                                    "CellInfo refresh unavailable (code $errorCode) — using cache"
                                )
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (e: Exception) {
                    Log.w("MobileSignalQualityMonitor", "CellInfo refresh failed: ${e.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    /**
     * Age of the cached cell list in ms, or null before the first report.
     *
     * Prefers each CellInfo's own modem timestamp (`timestampMillis`, on the
     * same elapsedRealtime clock), which is when the modem measured the cell —
     * a truer staleness reading than when this worker happened to pick the list
     * up. Falls back to [cellInfoAtMs] for modems that leave it unset.
     */
    private fun cellInfoAgeMillis(): Long? {
        if (cellInfoAtMs == 0L) return null
        val newestReport = cellInfoCache.maxOfOrNull { it.timestampMillis } ?: 0L
        val measuredAt = if (newestReport > 0L) newestReport else cellInfoAtMs
        return (SystemClock.elapsedRealtime() - measuredAt).coerceAtLeast(0L)
    }

    /** Pull telephonyManager.signalStrength when the callback has gone quiet. */
    private fun pollSignalStrength() {
        if (!checkPermission()) return
        try {
            val polled = telephonyManager.signalStrength ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val ts = polled.timestampMillis
                if (ts > signalStrengthAtMs) {
                    signalStrength = polled
                    signalStrengthAtMs = ts
                }
            } else if (signalStrength == null) {
                signalStrength = polled
            }
        } catch (e: Exception) {
            Log.w("MobileSignalQualityMonitor", "getSignalStrength failed: ${e.message}")
        }
    }

    /** Age of the last SignalStrength report in ms, or null before the first one. */
    private fun signalAgeMillis(): Long? =
        if (signalStrengthAtMs == 0L) null
        else (SystemClock.elapsedRealtime() - signalStrengthAtMs).coerceAtLeast(0L)

    /**
     * Which of the two measurement paths actually carried NR metrics.
     *
     * Needed because the NR_NSA label comes from the LTE anchor's
     * TelephonyDisplayInfo and only means "a 5G leg is attached" — the NR
     * numbers themselves usually arrive on the SignalStrength path, and often
     * never appear in the CellInfo path at all.
     *
     * The two paths use different tests. `servingSignal` must carry a real
     * measurement — an entry there with every metric UNAVAILABLE is not data.
     * `cells` counts on the NR entry alone, because the modem commonly reports
     * an NR cell there with only an identity (PCI/NCI) and no RSRP; that the
     * cell was seen is the useful fact, and the missing numbers are visible in
     * the `cells` records themselves.
     */
    private fun nrDataSourceOf(
        servingSignal: List<CellRecord>,
        cells: List<CellRecord>
    ): NrDataSource {
        val inServing = servingSignal.any { it.rat == "NR" && it.hasNrMeasurement() }
        val inCells = cells.any { it.rat == "NR" }
        return when {
            inServing && inCells -> NrDataSource.BOTH
            inServing -> NrDataSource.SERVING
            inCells -> NrDataSource.CELLS
            else -> NrDataSource.NONE
        }
    }

    /** True when an NR record carries a real measurement, not just an identity. */
    private fun CellRecord.hasNrMeasurement(): Boolean =
        rsrp != null || rsrq != null || snr != null || csiRsrp != null

    /**
     * CallbackFlow for TelephonyDisplayInfo
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun telephonyDisplayInfoFlow() = callbackFlow {
        if (sysVerIsSlater) {
            val callback = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
                override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                    trySend(telephonyDisplayInfo)
                }
            }
            telephonyManager.registerTelephonyCallback(applicationContext.mainExecutor, callback)
            awaitClose { telephonyManager.unregisterTelephonyCallback(callback) }
        } else {
            val callback = object : PhoneStateListener() {
                override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                    trySend(telephonyDisplayInfo)
                }
            }
            telephonyManager.listen(callback, PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED)
            awaitClose { telephonyManager.listen(callback, PhoneStateListener.LISTEN_NONE) }
        }
    }

    /**
     * CallbackFlow for SignalStrength — the serving-cell quality reports the
     * modem pushes. Note these arrive on the modem's own hysteresis, not on a
     * clock: a run whose loop does not force cell scans can see gaps of a minute
     * or more between reports, which is what signalAgeMillis exposes.
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun cellSignalStrengthFlow() = callbackFlow {
        if (sysVerIsSlater) {
            val callback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                   trySend(signalStrength)
                }
            }
            telephonyManager.registerTelephonyCallback(applicationContext.mainExecutor, callback)
            awaitClose { telephonyManager.unregisterTelephonyCallback(callback) }
        } else {
            val callback = object : PhoneStateListener() {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
                    trySend(signalStrength)
                }
            }
            telephonyManager.listen(callback, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
            awaitClose { telephonyManager.listen(callback, PhoneStateListener.LISTEN_NONE) }
        }
    }

    /**
     * CallbackFlow for CellInfo — cell lists pushed by the modem as they change.
     *
     * This is the primary source for the `cells` section. Unlike
     * requestCellInfoUpdate() it carries no rate limit, so it can keep pace with
     * a 1 s sampling interval; it just fires on the modem's own schedule rather
     * than on demand, which is why the loop also reads getAllCellInfo() and
     * forces a periodic refresh.
     *
     * Registering requires ACCESS_FINE_LOCATION. Wrapped in try/catch because
     * some OEM builds gate it behind a privileged permission and throw.
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun cellInfoFlow() = callbackFlow<List<CellInfo>> {
        if (sysVerIsSlater) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CellInfoListener {
                override fun onCellInfoChanged(cellInfo: List<CellInfo>) {
                    trySend(cellInfo)
                }
            }
            try {
                telephonyManager.registerTelephonyCallback(
                    applicationContext.mainExecutor, callback
                )
            } catch (e: Exception) {
                Log.w("MobileSignalQualityMonitor", "CellInfo listener unavailable: ${e.message}")
            }
            awaitClose {
                try {
                    telephonyManager.unregisterTelephonyCallback(callback)
                } catch (_: Exception) {
                }
            }
        } else {
            val callback = object : PhoneStateListener() {
                override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) {
                    if (cellInfo != null) trySend(cellInfo)
                }
            }
            telephonyManager.listen(callback, PhoneStateListener.LISTEN_CELL_INFO)
            awaitClose { telephonyManager.listen(callback, PhoneStateListener.LISTEN_NONE) }
        }
    }

    // Carrier aggregation — disabled. The PhysicalChannelConfig listener and its
    // mapping to ComponentCarrier; re-enable with MonitorReport.carriers and the
    // "Carrier Aggregation" section of StatusScreen.
    /*
    /**
     * CallbackFlow for PhysicalChannelConfig — the active set of aggregated
     * component carriers (carrier aggregation). API 31+ only; emits nothing on
     * older platforms where the listener does not exist.
     */
    private fun physicalChannelConfigFlow() = callbackFlow {
        if (sysVerIsSlater) {
            val callback = object : TelephonyCallback(),
                TelephonyCallback.PhysicalChannelConfigListener {
                override fun onPhysicalChannelConfigChanged(
                    configs: List<PhysicalChannelConfig>
                ) {
                    try {
                        trySend(buildComponentCarriers(configs))
                    } catch (e: Exception) {
                        // Some OEM modems throw from the PhysicalChannelConfig
                        // getters; ignore so CA simply stays empty.
                        Log.w("MobileSignalQualityMonitor", "CA parse failed: ${e.message}")
                    }
                }
            }
            // Registering this listener requires READ_PHONE_STATE, but some
            // devices gate it behind a privileged permission and throw. Swallow
            // it so carrier-aggregation reporting is best-effort and never fails
            // the whole monitor.
            try {
                telephonyManager.registerTelephonyCallback(
                    applicationContext.mainExecutor, callback
                )
            } catch (e: Exception) {
                Log.w("MobileSignalQualityMonitor", "CA listener unavailable: ${e.message}")
            }
            awaitClose {
                try {
                    telephonyManager.unregisterTelephonyCallback(callback)
                } catch (_: Exception) {
                }
            }
        } else {
            awaitClose { }
        }
    }

    /** Map PhysicalChannelConfig entries to serializable [ComponentCarrier]s. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun buildComponentCarriers(
        configs: List<PhysicalChannelConfig>
    ): List<ComponentCarrier> = configs.map { pcc ->
        ComponentCarrier(
            rat = when (pcc.networkType) {
                TelephonyManager.NETWORK_TYPE_NR -> "NR"
                TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
                else -> "?"
            },
            role = when (pcc.connectionStatus) {
                PhysicalChannelConfig.CONNECTION_PRIMARY_SERVING -> "PRIMARY"
                PhysicalChannelConfig.CONNECTION_SECONDARY_SERVING -> "SECONDARY"
                else -> "UNKNOWN"
            },
            band = pcc.band.takeIf { it > 0 },
            bandwidthKhz = pcc.cellBandwidthDownlinkKhz.takeIf { it > 0 },
            pci = pcc.physicalCellId.takeIf { it >= 0 },
            downlinkFreqKhz = pcc.downlinkFrequencyKhz.takeIf { it > 0 },
        )
    }
    */
    /**
     * CallbackFlow for wifi rssi
     */
    /*
    private fun cellWifiInfoFlow() = callbackFlow {
        if (sysVerIsSlater) {
            val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities
                ) {
                    super.onCapabilitiesChanged(network, networkCapabilities)
                    trySend(networkCapabilities.transportInfo as WifiInfo)
                }
            }
            connManager.registerNetworkCallback(request, callback)
            awaitClose { connManager.unregisterNetworkCallback(callback) }

        } else {
        }
    }

     */

    /**
     * The network name from WifiInfo.getSSID(), without the quotes Android puts
     * around a text name. Null for the "<unknown ssid>" placeholder (not
     * connected, or location is switched off) and for an empty name.
     */
    private fun ssidName(raw: String?): String? =
        raw?.takeIf { it != WifiManager.UNKNOWN_SSID }
            ?.removeSurrounding("\"")
            ?.takeIf { it.isNotEmpty() }

    /**
     * Convert a network type to another one related on 5G
     */
    @Suppress("deprecation")
    private fun convertNetworkType(networkType: Int, overrideNetworkType: Int): NrNetworkType {
        /* 5G NSA is regarded as LTE in system,                                               */
        /* but TelephonyDisplayInfo.overrideNetworkType can be used to detect correct type.   */
        /* For details, refer to https://source.android.com/docs/core/connect/acts-5g-testing */
        if (networkType == TelephonyManager.NETWORK_TYPE_NR) {
            return NrNetworkType.NR_SA
        }

        // mmWave is not reported as its own type: NR_ADVANCED / NR_NSA_MMWAVE
        // are both NSA and map to NR_NSA. The mmWave distinction survives in each
        // cell's band / ARFCN, which is a more reliable signal than the display
        // override anyway.
        return when (overrideNetworkType) {
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE -> NrNetworkType.NR_NSA
            else -> NrNetworkType.LTE
        }
    }

    /**
     * This device's IPv4 address on the currently active network (WiFi or
     * mobile), so the collector can tell measurement sources apart without
     * having to look at the socket. Null when there is no active network or
     * only an IPv6 address is assigned.
     */
    private fun deviceIp(): String? = try {
        connManager.getLinkProperties(connManager.activeNetwork)
            ?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    } catch (e: Exception) {
        Log.w("MobileSignalQualityMonitor", "device IP unavailable: ${e.message}")
        null
    }

    /**
     * Build one record, append it to the run's file, and hand it to [sender]
     * when a send mode is selected.
     */
    private fun recordSignalQuality(
        signalCells: List<CellRecord>,
        cells: List<CellRecord>,
        nrDataSource: NrDataSource,
        signalAgeMillis: Long?,
        cellInfoAgeMillis: Long?,
        wifi: WifiSignal,
        gps: Gps,
        throughput: Throughput,
        device: DeviceStatus,
        qos: QosInfo,
        sender: RecordSender?
    ) {
        val nowtime = LocalDateTime.now()
        val dft = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        // Split the reported cells into the serving cell and the rest. Compared
        // by identity, so two neighbors with identical values are both kept.
        val servingCell = cells.firstOrNull { it.role == "PRIMARY" || it.registered }
        val neighborCells = cells.filter { it !== servingCell }
        val sendData =
            MobileSignalInfo(
                // The address on the sending network, not just the default one.
                deviceIp = if (sender != null) sender.deviceIp() else deviceIp(),
                timestamp = nowtime.toString(),
                networkType = nrNetworkType.text,
                nrDataSource = nrDataSource.text,
                wifi = wifi,
                servingSignal = signalCells,
                cells = CellGroup(servingCell, neighborCells),
                location = gps,
                throughput = throughput,
                device = device,
                qos = qos,
                signalAgeMillis = signalAgeMillis,
                cellInfoAgeMillis = cellInfoAgeMillis
            )

        val json = Json.encodeToString(sendData)

        // Queue first: it never blocks, and does not depend on the file.
        sender?.offer(json)

        // Create the temp file on the first record (in app's external files dir)
        if (savename.isEmpty()) {
            savename = dft.format(nowtime) + "_radiowave.txt"
            Log.i("MobileSignalQualityMonitor", "Creating new file: $savename")
            val externalDir = applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if (externalDir != null) {
                saveFile = File(externalDir, savename)
                Log.i("MobileSignalQualityMonitor", "File path: ${saveFile?.absolutePath}")
            } else {
                Log.e("MobileSignalQualityMonitor", "Failed to get external files directory!")
            }
        }
        // Track every band seen so a summary line can be written on stop
        (signalCells + cells).forEach { cell -> cell.band?.let { seenBands.add(it) } }
        // Append this record immediately to the temp file
        if (appendToFile(json + "\r\n")) {
            savedRecordCount++
            Log.i("MobileSignalQualityMonitor", "Record saved: $savedRecordCount to $savename")
        } else {
            Log.e("MobileSignalQualityMonitor", "Failed to save record to file")
        }
    }

    /**
     * Update worker progress report
     */
    private suspend fun updateProgress(report: MonitorReport) {
        val progressData = Data.Builder().apply {
            putString(PROGRESS_REPORT_KEY, Json.encodeToString(report))
        }.build()
        setProgress(progressData)
    }

    /**
     * Return this worker's foreground information
     */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    /**
     * Create a notification to work this worker as foreground service
     */
    private fun createRunningNotification(): Notification {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            applicationContext.getString(R.string.app_name),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        notificationManager.createNotificationChannel(channel)

        return NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID).apply {
            setSmallIcon(R.drawable.ic_launcher_foreground)
            setContentTitle(applicationContext.getString(R.string.app_name))
            setContentText("Signal monitor is running...")
            setOngoing(true)
        }.build()
    }

    /**
     * Destroy a notification of this worker
     */
    private fun destroyRunningNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }

    /**
     * Check necessary permission locally
     */
    private fun checkPermission(): Boolean {
        val fineLocation = ActivityCompat.checkSelfPermission(applicationContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val readPhoneState = ActivityCompat.checkSelfPermission(applicationContext, Manifest.permission.READ_PHONE_STATE)

        return (fineLocation == PackageManager.PERMISSION_GRANTED) && (readPhoneState == PackageManager.PERMISSION_GRANTED)
    }


    companion object {
        const val DEFAULT_WORK_INTERVAL = 1L

        // How long a tick will wait for requestCellInfoUpdate() before giving
        // up and using the cached list. Sized to leave clear headroom inside the
        // 1 s sampling interval for the rest of the tick, so a slow or
        // throttled modem never pushes a sample late.
        private const val CELL_REFRESH_TIMEOUT_MS = 700L
        private const val WAKE_LOCK_TAG =
            "RadioSignalMeasurement:MobileSignalQualityMonitor"

        private const val NOTIFICATION_CHANNEL_ID = "jp.ac.osaka-u.d3c.trafficdigitaltwin.NrQualityNotifier"
        private const val NOTIFICATION_ID = 63
        private const val UNIQUE_WORK_NAME = "jp.ac.osakau.d3c.trafficdigitaltwin.NrQualityNotifier"

        private const val PROGRESS_REPORT_KEY = "report"
        private val NR_RSSI_ALPHA = log10(20.0)
        private var savename: String = ""
        private var savedRecordCount: Int = 0
        private var saveFile: File? = null            // temp file appended to during a run
        private var lastSavedFilePath: String = ""    // public Downloads path after stop
        private var runSettings: RunSettings? = null  // how the current run was configured
        private val seenBands = linkedSetOf<String>() // every band (LTE+NR) seen during a run


        /** Ping probe settings chosen on the config screen. */
        data class ProbeSettings(
            val mode: ProbeMode = ProbeMode.OFF,
            val network: PingNetwork = PingNetwork.CELLULAR,
            val pingTarget: String = QosProbe.DEFAULT_TARGET,
            // "host[:port]" of your own DL / UL server.
            val server: String = "",
            val size: Double = QosProbe.DEFAULT_DL_MB.toDouble(),
            val sizeUnit: SizeUnit = SizeUnit.MB,
            val runs: Int = QosProbe.DEFAULT_RUNS,
            val intervalSec: Int = QosProbe.DEFAULT_TRANSFER_INTERVAL_SEC
        )

        /** Output settings chosen on the config screen. */
        data class OutputSettings(
            val mode: OutputMode = OutputMode.LOCAL,
            val network: SendNetwork = SendNetwork.AUTO,
            // Unused in LOCAL mode.
            val target: ServerTarget = ServerTarget("", ServerTarget.DEFAULT_PORT)
        )

        private fun createWorkRequest(
            output: OutputSettings,
            intervalSec: Long = DEFAULT_WORK_INTERVAL,
            ping: ProbeSettings = ProbeSettings(),
            note: String = "",
            credentials: DeviceCredentials = DeviceCredentials()
        ): OneTimeWorkRequest {
            val target = QosProbe.parseTarget(ping.pingTarget)
            val server = QosProbe.parseTarget(ping.server, QosProbe.DEFAULT_SERVER_PORT)
            val config =
                MonitorConfiguration(
                    serverUrl = output.target.host,
                    serverPort = output.target.port,
                    outputMode = output.mode,
                    sendNetwork = output.network,
                    probeMode = ping.mode,
                    pingNetwork = ping.network,
                    pingHost = target?.first ?: "",
                    pingPort = target?.second ?: 0,
                    transferHost = server?.first ?: "",
                    transferPort = server?.second ?: 0,
                    transferBytes = Math.round(ping.size * ping.sizeUnit.bytes),
                    transferRuns = ping.runs,
                    transferIntervalSec = ping.intervalSec,
                    note = note,
                    credentials = credentials
                )
            val inputData = Data.Builder().apply {
                putString("config", Json.encodeToString(config))
                putLong("interval", intervalSec)
            }.build()

            val workReq =  OneTimeWorkRequest.Builder(MobileSignalQualityMonitor::class.java)
                .setInputData(inputData)
                //.addTag("jp.ac.osakau.d3c.trafficdigitaltwin")
            return workReq.build()
        }

        /** The settings that go into the last line of the saved file. */
        private fun describeRun(
            sampleIntervalSec: Long,
            p: ProbeSettings,
            output: OutputSettings,
            note: String,
            deviceId: String = ""
        ): RunSettings {
            val sending = output.mode != OutputMode.LOCAL
            val transfer = p.mode == ProbeMode.DOWNLOAD || p.mode == ProbeMode.UPLOAD
            val server = QosProbe.parseTarget(p.server, QosProbe.DEFAULT_SERVER_PORT)
            return RunSettings(
                appVersion = BuildConfig.VERSION_NAME,
                sampleIntervalSec = sampleIntervalSec,
                probeMode = p.mode.name,
                probeNetwork = if (p.mode != ProbeMode.OFF) p.network.name else null,
                pingTarget = if (p.mode == ProbeMode.PING)
                    QosProbe.parseTarget(p.pingTarget)?.let { "${it.first}:${it.second}" } else null,
                testServer = if (transfer) server?.let { "${it.first}:${it.second}" } else null,
                sizeMb = if (transfer && p.sizeUnit == SizeUnit.MB) p.size else null,
                sizeKb = if (transfer && p.sizeUnit == SizeUnit.KB) p.size else null,
                runs = if (transfer) p.runs else null,
                runIntervalSec = if (transfer && p.runs > 1) p.intervalSec else null,
                sendMethod = if (sending) output.mode.name else null,
                sendNetwork = if (sending) output.network.name else null,
                sendTarget = if (sending) "${output.target.host}:${output.target.port}" else null,
                note = note.ifEmpty { null },
                deviceId = deviceId.ifEmpty { null }
            )
        }

        fun start(
            context: Context,
            output: OutputSettings,
            intervalSec: Long = DEFAULT_WORK_INTERVAL,
            ping: ProbeSettings = ProbeSettings(),
            note: String = "",
            credentials: DeviceCredentials = DeviceCredentials()
        ): UUID {
            val workManager = WorkManager.getInstance(context)
            val runNote = note.trim()
            runSettings = describeRun(intervalSec, ping, output, runNote, credentials.deviceId)
            val workReq = createWorkRequest(
                output,
                intervalSec,
                ping,
                runNote,
                credentials
            )
            workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, workReq)
            return workReq.id
        }

        fun stop(context: Context) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            // Stop GPS updates
            LocationProvider.stopLocationUpdates()
            // Stop battery level updates
            DeviceStatusProvider.stopBatteryUpdates()
            // Copy the temp file to public Downloads and reset state
            if (saveFile != null) {
                // One-time summary line: every band (LTE+NR) seen during the run
                val summaryLine = "{\"availableBands\":[" +
                    seenBands.joinToString(",") { "\"$it\"" } + "]}\r\n"
                appendToFile(summaryLine)
                // Last line: how this run was configured (probe, network, target,
                // size, run count, interval), so the file documents itself.
                runSettings?.let {
                    appendToFile(Json.encodeToString(RunSettingsLine(it)) + "\r\n")
                }
                Log.i("MobileSignalQualityMonitor", "Stopped. Total records saved: $savedRecordCount to $savename. Available bands: $seenBands")
                copyToDownloads(context)
                lastSavedFilePath = "${Environment.DIRECTORY_DOWNLOADS}/$savename"
                savename = ""
                savedRecordCount = 0
                saveFile = null
                seenBands.clear()
            }
        }

        /**
         * Get and clear the last saved file path (for showing in a dialog).
         */
        fun getAndClearLastSavedFilePath(): String {
            val path = lastSavedFilePath
            lastSavedFilePath = ""
            return path
        }

        fun getMonitorReportFlow(context: Context, scope: CoroutineScope): StateFlow<MonitorReport> = flow {
            val workManager = WorkManager.getInstance(context)
            workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME).collect { workInfos ->
                if (workInfos.isNotEmpty()) {
                    val uniqueWorkInfo = workInfos[0]
                    val reportStr = uniqueWorkInfo.progress.getString(PROGRESS_REPORT_KEY)
                    val report = if (reportStr != null) {
                        Json.decodeFromString<MonitorReport>(reportStr)
                    } else {
                        MonitorReport()
                    }

                    when (uniqueWorkInfo.state) {
                        WorkInfo.State.RUNNING -> {
                            report.state = MonitorState.RUNNING
                            emit(report)
                        }
                        WorkInfo.State.FAILED -> {
                            report.state = MonitorState.FAILED
                            emit(report)
                        }
                        WorkInfo.State.CANCELLED, WorkInfo.State.SUCCEEDED -> {
                            report.state = MonitorState.STOPPED
                            emit(report)
                        }
                        else -> {
                            /* Ignore other states (BLOCKED, ENQUEUED) */
                        }
                    }
                }
            }
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = MonitorReport()
        )

        fun getIntervalStateFlow(context: Context, scope: CoroutineScope): StateFlow<Long> {
            val dataStore =
                MonitorDataStore(
                    context
                )
            return dataStore.getIntervalStateFlow(scope)
        }

        /**
         * Whether the GPS / RSRP map card is enabled. A UI-only setting — the
         * measurement loop ignores it entirely and the log schema is unaffected
         * — but routed through here so the UI keeps one entry point for settings.
         */
        fun getMapEnabledStateFlow(context: Context, scope: CoroutineScope): StateFlow<Boolean> {
            val dataStore =
                MonitorDataStore(
                    context
                )
            return dataStore.getMapEnabledStateFlow(scope)
        }

        /**
         * Append a single record to the temp save file (simple File I/O).
         */
        private fun appendToFile(data: String): Boolean {
            val file = saveFile
            if (file == null) {
                Log.e("MobileSignalQualityMonitor", "appendToFile: saveFile is null")
                return false
            }
            return try {
                FileOutputStream(file, true).use { outputStream ->
                    outputStream.write(data.toByteArray())
                    outputStream.flush()
                }
                true
            } catch (e: Exception) {
                Log.e("MobileSignalQualityMonitor", "Failed to append to file: ${e.message}")
                e.printStackTrace()
                false
            }
        }

        /**
         * Copy the temp save file to the public Downloads folder, then delete it.
         */
        private fun copyToDownloads(context: Context) {
            val file = saveFile ?: return
            if (!file.exists()) {
                Log.e("MobileSignalQualityMonitor", "copyToDownloads: source file doesn't exist")
                return
            }
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, savename)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                        file.inputStream().use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }
                    Log.i("MobileSignalQualityMonitor", "File copied to Downloads: $savename")
                    file.delete()
                } else {
                    Log.e("MobileSignalQualityMonitor", "Failed to create Downloads entry")
                }
            } catch (e: Exception) {
                Log.e("MobileSignalQualityMonitor", "Failed to copy to Downloads: ${e.message}")
                e.printStackTrace()
            }
        }

    }
}
