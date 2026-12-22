package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.screen

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.MonitorDataStore
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import jp.ac.osakau.d3c.RadioSignalMeasurement.data.CellRecord
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.MonitorReport
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.MonitorState
import jp.ac.osakau.d3c.RadioSignalMeasurement.estimate.GnbEstimator
import jp.ac.osakau.d3c.RadioSignalMeasurement.estimate.SiteEstimate
import jp.ac.osakau.d3c.RadioSignalMeasurement.estimate.TaSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.ExpandableSection
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.GpsRsrpPoint
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.LabeledText
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.RsrpMap
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.distanceMeters
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.CrimsonRed
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.Gold
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.SpringGreen
import java.time.format.DateTimeFormatter
import java.time.LocalDateTime


// All distinct bands observed since the app process started, split by RAT and
// accumulated across every status report so neither list shrinks during a session.
private val seenLteBands = mutableStateListOf<String  >()
private val seenNrBands = mutableStateListOf<String>()
// All distinct eNB (LTE) / gNB (NR) cells observed since the run started, one
// entry per site/PCI/band combination formatted "12345-301-B3" by siteLabel(),
// accumulated the same way as seenBands so the list never shrinks mid-session.
// A three-sector site therefore contributes three entries. Only cells that
// reported a site id are recorded — see siteLabel().
private val seenSites = mutableStateListOf<String>()
// Previous RUNNING state, kept at file scope (not via remember) so it survives
// StatusScreen being disposed/recomposed when scrolled in MainScreen's
// LazyColumn. A remembered flag would reset to false on every recompose and
// falsely look like a fresh run, wiping seenBands. Cleared only on a genuine
// (STOPPED/FAILED → RUNNING) transition.
private var bandsWasRunning = false

// Whole-run medians of the two report ages, accumulated from every RUNNING report
// and cleared alongside the band lists on a fresh run. File-scoped for the same
// reason as bandsWasRunning: scrolling StatusScreen off/on must not reset them.
// The medians themselves live in snapshot state so a new sample recomposes the
// read-out in the same frame it is added.
private val signalAgeTracker = AgeMedianTracker()
private val cellInfoAgeTracker = AgeMedianTracker()
private val signalAgeMedianState = mutableStateOf<Long?>(null)
private val cellInfoAgeMedianState = mutableStateOf<Long?>(null)

/** Drop the accumulated age samples and their medians. */
private fun clearAgeMedians() {
    signalAgeTracker.clear()
    cellInfoAgeTracker.clear()
    signalAgeMedianState.value = null
    cellInfoAgeMedianState.value = null
}

// GPS track coloured by serving-cell RSRP, fed by each report on the UI thread.
// Capped and deduped so a long session never grows the marker list unbounded.
private const val MAX_TRACK_POINTS = 1000
// Sample a new map point / TA sample after the device has moved at least this far
// from the last one — keeps the realtime track lively without piling up redundant
// stationary points.
private const val MIN_TRACK_SPACING_M = 5.0
// …and at most this often. Together: "every 5 s, if moved ≥ 5 m". Reset on each
// fresh run (sentinel below) so the first fix of a run always plots immediately.
private const val MIN_TRACK_INTERVAL_MS = 5_000L
// 0 = "no dot plotted yet". elapsedRealtime() (millis since boot) is effectively
// always > 60 s, so the first fix of a run passes the interval gate at once.
private var lastTrackPointTimeMs = 0L
private val trackPoints = mutableStateListOf<GpsRsrpPoint>()

// TA trilateration: per-eNB buffer of serving-cell (lat,lon,TA) samples and the
// latest estimate for the currently-serving eNB. Fed by the same 5 s / 5 m gate
// as the track. Capped so a long walk never grows a buffer unbounded.
private const val MAX_TA_SAMPLES = 300
private val taSamplesByEnb = mutableMapOf<Long, MutableList<TaSample>>()
private val siteEstimateState = mutableStateOf<SiteEstimate?>(null)
// Previous RUNNING state for the map track — file-scoped for the same reason as
// bandsWasRunning: survives the map screen being scrolled off/on so the track is
// only cleared on a genuine fresh run.
private var trackWasRunning = false
// Previous value of the map on/off setting, file-scoped for the same reason. The
// clear below must fire on a genuine ON→OFF toggle only; keying it off
// composition instead would wipe the track on a rotation or a scroll.
private var mapWasEnabled = false

/**
 * Drop everything the map accumulated: the track, the per-eNB Timing-Advance
 * buffers and the current site estimate.
 */
private fun clearMapTrackState() {
    trackPoints.clear()
    taSamplesByEnb.clear()
    siteEstimateState.value = null
    lastTrackPointTimeMs = 0L  // next fix plots at once
}

/**
 * Called with the persisted map setting on every change. On an ON→OFF toggle the
 * accumulated track is dropped, so turning the map back on starts a fresh track
 * from the next fix rather than resuming the old one.
 *
 * Idempotent: re-invoking with an unchanged value does nothing, which is what
 * makes it safe to drive from a `LaunchedEffect` that re-runs on recomposition.
 */
fun onMapEnabledChanged(enabled: Boolean) {
    if (mapWasEnabled && !enabled) clearMapTrackState()
    mapWasEnabled = enabled
}

@Composable
fun StatusScreen(
    report: MonitorReport,
    intervalSec: Long,
) {
    // Result unit of the download / upload test: follows the size unit in Settings.
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val transferParams by remember {
        MonitorDataStore(context).getTransferParamsStateFlow(coroutineScope)
    }.collectAsState()

    // Reset the accumulated band list whenever a fresh run starts (Start pressed),
    // detected as a transition into RUNNING from any other state. Uses the
    // file-scoped bandsWasRunning so scrolling StatusScreen off/on screen does
    // not look like a fresh run and wipe the list.
    LaunchedEffect(report.state) {
        val isRunning = report.state == MonitorState.RUNNING
        if (isRunning && !bandsWasRunning) {
            seenLteBands.clear()
            seenNrBands.clear()
            seenSites.clear()
            clearAgeMedians()
        }
        bandsWasRunning = isRunning
    }

    // Feed both age medians from every RUNNING report. Cleared above on a fresh
    // run, so the medians always describe the current run only.
    LaunchedEffect(report) {
        if (report.state != MonitorState.RUNNING) return@LaunchedEffect
        report.signalAgeMillis?.let {
            signalAgeTracker.add(it)
            signalAgeMedianState.value = signalAgeTracker.medianMillis()
        }
        report.cellInfoAgeMillis?.let {
            cellInfoAgeTracker.add(it)
            cellInfoAgeMedianState.value = cellInfoAgeTracker.medianMillis()
        }
    }

    ExpandableSection(name = "Status") {
        val date1 = LocalDateTime.now()
        val dtformat1 = DateTimeFormatter.ofPattern("yyyy/MM/dd")
        val dtformat2 = DateTimeFormatter.ofPattern("HH:mm:ss")
        LabeledText(
            label = "Date / Time :",
            value = "${dtformat1.format(date1)} ${dtformat2.format(date1)}"
        )
        Spacer(modifier = Modifier.height(6.dp))
        LabeledText(
            label = "wifi_SSID :",
            value = report.wifiSsid ?: "--"
        )
        LabeledText(
            label = "wifi_RSSI :",
            value = if (report.wifiRssi != 255) "${report.wifiRssi} [dBm]" else "-- [dBm]"
        )
        // Network type, and which path the NR numbers actually came from. In NSA
        // the "NR_NSA" type says nothing about whether NR was measured — the
        // SS / CELLS / SS+CELLS / NONE source next to it is what does.
        LabeledPairText(
            label = "NW Type / NR src :",
            first = report.networkType,
            second = nrSourceLabel(report.nrDataSource)
        )
        // Staleness of the two modem reports behind this sample, each shown as
        // "now / median-of-this-run". Rows are emitted every interval whether or
        // not the modem had anything new, so these are what separate a live
        // reading from a repeated one — and the median says whether the run as a
        // whole kept up, which a single instantaneous value cannot.
        val signalAgeMedian = signalAgeMedianState.value
        val cellInfoAgeMedian = cellInfoAgeMedianState.value
        LabeledPairText(
            label = "Signal age (now/med) :",
            first = formatAgeValue(report.signalAgeMillis),
            second = formatAge(signalAgeMedian),
            firstColor = ageColor(report.signalAgeMillis),
            secondColor = ageColor(signalAgeMedian)
        )
        LabeledPairText(
            label = "Cell info age (now/med) :",
            first = formatAgeValue(report.cellInfoAgeMillis),
            second = formatAge(cellInfoAgeMedian),
            firstColor = ageColor(report.cellInfoAgeMillis),
            secondColor = ageColor(cellInfoAgeMedian)
        )
        LabeledText(
            label = "This app DL / UL :",
            value = "${formatRate(report.throughput.appDownlinkKbps)} / ${formatRate(report.throughput.appUplinkKbps)}"
        )
        LabeledText(
            label = "This app total DL / UL :",
            value = "${formatBytes(report.appRxBytes)} / ${formatBytes(report.appTxBytes)}"
        )
        // Download / upload test result (only one direction runs per session).
        run {
            val q = report.qos
            val upload = q.ulStatus.isNotEmpty()
            if (upload || q.dlStatus.isNotEmpty()) {
                val mbps = if (upload) q.ulMbps else q.dlMbps
                val status = if (upload) q.ulStatus else q.dlStatus
                val rate = when {
                    mbps != null -> transferParams.unit.formatRate(mbps) + if (status != "ok") " ($status)" else ""
                    status == "pending" -> "..."
                    else -> status
                }
                val running = q.testPhase.isNotEmpty()
                val runInfo = if (q.testRun != null && q.testRuns != null) {
                    if (running) "running ${q.testRun}/${q.testRuns}" else "[${q.testRun}/${q.testRuns}]"
                } else ""
                // With no result yet, "running 1/2" says it all.
                val value = if (status == "pending" && running) runInfo
                    else listOf(rate, runInfo).filter { it.isNotEmpty() }.joinToString("  ")
                LabeledText(
                    label = if (upload) "Upload test :" else "Download test :",
                    value = value,
                    color = if (status == "ok" || status == "pending") Color.Unspecified else CrimsonRed
                )
            }
        }
        // Active ping probe; the row only exists while the probe is on.
        if (report.qos.pingStatus.isNotEmpty()) {
            LabeledText(
                label = "Ping (${report.qos.pingNetwork.lowercase()}) :",
                value = when (report.qos.pingStatus) {
                    "ok" -> "%.1f ms".format(report.qos.pingMs ?: 0.0)
                    "pending" -> "..."
                    else -> report.qos.pingStatus
                },
                color = if (report.qos.pingStatus == "ok" || report.qos.pingStatus == "pending")
                    Color.Unspecified else CrimsonRed
            )
        }

        // Carrier aggregation — disabled. Prefer PhysicalChannelConfig (also
        // gives NR BW), but fall back to the serving cells from the CellInfo
        // path — the same way G-NetTrack derives CA + per-carrier bandwidth —
        // since PhysicalChannelConfig is usually unavailable to non-system apps.
        // Re-enable together with MonitorReport.carriers and the
        // PhysicalChannelConfig flow in MobileSignalQualityMonitor.
        /*
        val cvs = carrierViews(report)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Carrier Aggregation",
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        if (cvs.isEmpty()) {
            LabeledText(label = "    Carriers :", value = "-- (not reported)")
        } else {
            val isCa = cvs.size > 1 || cvs.any { it.role == "SECONDARY" }
            val totalMhz = cvs.sumOf { it.bwMhz ?: 0 }
            // G-NetTrack-style "BW[20/15/15]".
            val bwList = cvs.joinToString("/") { it.bwMhz?.toString() ?: "?" }
            LabeledText(
                label = "    Carriers :",
                value = "${cvs.size}CC" + if (isCa) " (CA active)" else ""
            )
            LabeledText(label = "    BW :", value = "[$bwList] MHz")
            LabeledText(
                label = "    Combined BW :",
                value = if (totalMhz > 0) "$totalMhz [MHz]" else "--"
            )
            cvs.forEachIndexed { i, cv ->
                val tag = when (cv.role) {
                    "PRIMARY" -> "P"
                    "SECONDARY" -> "S"
                    else -> "?"
                }
                val bw = cv.bwMhz?.let { "$it MHz" } ?: "-- MHz"
                LabeledText(
                    label = "    CC${i + 1} [$tag] :",
                    value = "${cv.rat} ${cv.band ?: "--"}  $bw"
                )
            }
        }
        */

        // SignalStrength path (serving cell, from getCellSignalStrengths()).
        // LTE and NR are shown side by side; the NR column is left empty when
        // there is no NR entry this report (no EN-DC dual connectivity).
        if (report.signalStrength.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "SignalStrength",
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            SignalStrengthColumns(
                lte = report.signalStrength.firstOrNull { it.rat == "LTE" },
                nr = report.signalStrength.firstOrNull { it.rat == "NR" },
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        }

        // Order: serving primary, serving secondary, then neighbors
        val ordered = report.cells.sortedBy {
            when (it.role) {
                "PRIMARY" -> 0
                "SECONDARY" -> 1
                else -> 2
            }
        }
        // PLMN / TAC of the serving cell (first primary, else first reported)
        val servingCell = ordered.firstOrNull { it.role == "PRIMARY" } ?: ordered.firstOrNull()
        LabeledText(
            label = "MCC/MNC/TAC :",
            value = servingCell?.let {
                "${it.mcc ?: "--"}/${it.mnc ?: "--"}/${it.tac ?: "--"}"
            } ?: "--/--/--"
        )
        Spacer(modifier = Modifier.height(6.dp))

        // Accumulate every band seen across primary/secondary/neighbor cells
        // (LTE + NR) from the past up to the present report.
        LaunchedEffect(report) {
            ordered.filter { it.rat == "LTE" }.mapNotNull { it.band }
                .forEach { if (it !in seenLteBands) seenLteBands.add(it) }
            ordered.filter { it.rat == "NR" }.mapNotNull { it.band }
                .forEach { if (it !in seenNrBands) seenNrBands.add(it) }
            ordered.mapNotNull { siteLabel(it) }.forEach { if (it !in seenSites) seenSites.add(it) }
        }
        LabeledText(
            label = "Available LTE band :",
            value = if (seenLteBands.isEmpty()) "--" else seenLteBands.joinToString(", ")
        )
        LabeledText(
            label = "Available NR band :",
            value = if (seenNrBands.isEmpty()) "--" else seenNrBands.joinToString(", ")
        )
        // One entry per site/PCI/band seen this run, so the count is cells with a
        // known site — not sites, and not the current report's cell count below.
        LabeledText(
            label = "Found eNB/gNB cells :",
            value = if (seenSites.isEmpty()) "--" else "${seenSites.size} (${seenSites.joinToString(", ")})"
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        LabeledText(
            label = "Number of cells :",
            value = if (ordered.isEmpty()) "-- (no data)" else "${ordered.size}"
        )

        // Every cell (serving + neighbor, LTE + NR) in one horizontally-
        // scrollable table. Role column marks P/S/N; rows keep the serving-first
        // order already applied to `ordered`.
        if (ordered.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            CellTable(ordered)
        }

        Spacer(modifier = Modifier.height(6.dp))
        LabeledText(label = "GPS Location:", value = "")
        LabeledText(
            label = "    Latitude :",
            value = report.latitude?.let { "$it" } ?: "--"
        )
        LabeledText(
            label = "    Longitude :",
            value = report.longitude?.let { "$it" } ?: "--"
        )
        LabeledText(
            label = "    Altitude :",
            value = report.altitude?.let { "$it [m]" } ?: "--"
        )
        LabeledText(
            label = "    Accuracy :",
            value = report.gpsAccuracy?.let { "$it [m]" } ?: "--"
        )
        LabeledText(
            label = "    Fix age :",
            value = report.gpsFixAgeMillis?.let { "${it / 1000} [s]" } ?: "--"
        )

        // Device context for the sample: battery charge level.
        val device = report.device
        Spacer(modifier = Modifier.height(6.dp))
        LabeledText(label = "Device:", value = "")
        LabeledText(
            label = "    Battery :",
            value = device.batteryPercent?.let { "$it [%]" } ?: "--"
        )
    }
}

/**
 * Realtime GPS track coloured by serving-cell RSRP. Its own top-level section so
 * MainScreen can give it a separate card matching the Settings / Status areas.
 *
 * [mapEnabled] is the persisted Settings switch. When false this composable is inert:
 * no point accumulation, no Timing-Advance buffering, no [GnbEstimator] refit and
 * no [RsrpMap] — so osmdroid's MapView is never created and no tiles are fetched.
 * MainScreen already skips the whole card when off; the guards here make "off"
 * mean off from any call path, since the state above is file-scoped.
 */
@Composable
fun GpsRsrpMapScreen(report: MonitorReport, mapEnabled: Boolean) {
    // Colours come from the SignalStrength path: LTE RSRP for the circle, NR
    // SS-RSRP for the triangle (present during EN-DC dual connectivity).
    val lteEntry = report.signalStrength.firstOrNull { it.rat == "LTE" }
    val nrEntry = report.signalStrength.firstOrNull { it.rat == "NR" }

    // Clear the accumulated track whenever a fresh run starts (Start pressed),
    // detected as a transition into RUNNING from any other state. Uses the
    // file-scoped trackWasRunning so scrolling the map off/on screen does not
    // look like a fresh run and wipe the track.
    LaunchedEffect(report.state, mapEnabled) {
        if (!mapEnabled) return@LaunchedEffect
        val isRunning = report.state == MonitorState.RUNNING
        if (isRunning && !trackWasRunning) {
            clearMapTrackState()  // first fix of the run plots at once
        }
        trackWasRunning = isRunning
    }

    // Accumulate a GPS+RSRP sample per report. UI-thread only — independent of the
    // measurement worker, so it adds no collection delay.
    LaunchedEffect(report, mapEnabled) {
        if (!mapEnabled) return@LaunchedEffect
        val lat = report.latitude
        val lon = report.longitude
        if (lat != null && lon != null) {
            val now = SystemClock.elapsedRealtime()
            val last = trackPoints.lastOrNull()
            // Plot only once a minute has elapsed since the last dot (and the
            // device has actually moved ≥ MIN_TRACK_SPACING_M from it).
            if (now - lastTrackPointTimeMs >= MIN_TRACK_INTERVAL_MS &&
                (last == null ||
                    distanceMeters(last.lat, last.lon, lat, lon) >= MIN_TRACK_SPACING_M)
            ) {
                lastTrackPointTimeMs = now
                // Serving LTE anchor (CellInfo path) carries the Timing Advance that
                // both colours the dot and feeds the trilateration.
                val serving = report.cells.firstOrNull { it.rat == "LTE" && it.role == "PRIMARY" }
                trackPoints.add(
                    GpsRsrpPoint(
                        lat = lat,
                        lon = lon,
                        lteRsrp = lteEntry?.rsrp,
                        nrRsrp = nrEntry?.rsrp,
                        hasNr = nrEntry != null,
                        ta = serving?.timingAdvance,
                    )
                )
                if (trackPoints.size > MAX_TRACK_POINTS) trackPoints.removeAt(0)

                // TA trilateration: append the serving anchor's Timing Advance for
                // this position, then re-fit the currently-serving eNB. NSA NR is
                // co-sited with this anchor, so the gNB inherits the fix.
                val enb = serving?.enb
                val ta = serving?.timingAdvance
                if (serving != null && enb != null && ta != null) {
                    val buf = taSamplesByEnb.getOrPut(enb) { mutableListOf() }
                    buf.add(TaSample(lat, lon, ta))
                    if (buf.size > MAX_TA_SAMPLES) buf.removeAt(0)
                    val snapshot = buf.toList()
                    val nrPci = report.cells.firstOrNull { it.rat == "NR" }?.pci
                    val sector = serving.sector
                    val est = withContext(Dispatchers.Default) {
                        GnbEstimator.estimate(enb, snapshot, nrPci, sector)
                    }
                    if (est != null) siteEstimateState.value = est
                }
            }
        }
    }

    // Render nothing at all while off — in particular no RsrpMap, so no MapView is
    // instantiated and no tile requests go out.
    if (!mapEnabled) return

    val estimate = siteEstimateState.value
    ExpandableSection(name = "GPS / RSRP map", initiallyExpanded = true) {
        if (trackPoints.isEmpty()) {
            LabeledText(label = "Map :", value = "waiting for GPS fix…")
        } else {
            RsrpMap(
                points = trackPoints,
                estimate = estimate,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            LabeledText(label = "Track points :", value = "${trackPoints.size}")
            SiteEstimateInfo(estimate)
        }
    }
}

/**
 * Base-station estimate read-out: site position + accuracy, co-sited NR PCI, a
 * coverage-quality bar, and the "where to walk next" suggestion. Hidden until
 * enough Timing-Advance samples have been collected to fit.
 */
@Composable
private fun SiteEstimateInfo(est: SiteEstimate?) {
    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
    if (est == null) {
        LabeledText(
            label = "Base station :",
            value = "collecting Timing-Advance samples (need ≥ ${GnbEstimator.MIN_SAMPLES})…"
        )
        return
    }
    Text("Estimated base station", fontWeight = FontWeight.Bold, fontSize = 14.sp)
    LabeledText(label = "eNB :", value = "${est.enb}" +
        (est.sector?.let { " (sector $it)" } ?: "") +
        (est.nrPci?.let { "  · NR PCI $it" } ?: ""))
    LabeledText(
        label = "Position :",
        value = "%.6f, %.6f".format(est.lat, est.lon)
    )
    LabeledText(
        label = "Accuracy :",
        value = "±%.0f m  (fit RMS %.0f m, %d samples)".format(est.accuracyM, est.rmsM, est.nSamples)
    )
    Spacer(modifier = Modifier.height(4.dp))
    val q = est.guidance.quality.toFloat().coerceIn(0f, 1f)
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("Coverage ", fontSize = 12.sp)
        LinearProgressIndicator(
            progress = { q },
            color = when {
                q >= 0.85f -> SpringGreen
                q >= 0.5f -> Gold
                else -> CrimsonRed
            },
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text("${(q * 100).toInt()}%", fontSize = 12.sp)
    }
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = est.guidance.text,
        fontSize = 13.sp,
        color = if (est.guidance.walkBearingDeg != null) Gold else SpringGreen
    )
}

/**
 * LTE and NR serving-cell SignalStrength shown as two equal-width columns.
 * The NR column is left empty (blank space) when [nr] is null, so the layout
 * stays aligned whether or not EN-DC is active.
 */
@Composable
private fun SignalStrengthColumns(
    lte: CellRecord?,
    nr: CellRecord?,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            if (lte != null) SignalStrengthColumn(lte)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            // Left empty when there is no NR data this report.
            if (nr != null) SignalStrengthColumn(nr)
        }
    }
}

/** One RAT's serving-cell metrics, stacked vertically inside a column. */
@Composable
private fun SignalStrengthColumn(cell: CellRecord) {
    val isNr = cell.rat == "NR"
    Text(text = cell.rat, fontWeight = FontWeight.Bold)
    Spacer(modifier = Modifier.height(2.dp))
    MetricRow(if (isNr) "SS-RSRP" else "RSRP", cell.rsrp?.let { "$it [dBm]" } ?: "-- [dBm]")
    MetricRow(if (isNr) "SS-RSRQ" else "RSRQ", cell.rsrq?.let { "$it [dB]" } ?: "-- [dB]")
    MetricRow(if (isNr) "SS-SINR" else "SNR", cell.snr?.let { "$it [dB]" } ?: "-- [dB]")
    cell.rssi?.let { MetricRow("RSSI", "$it [dBm]") }
    if (isNr) {
        cell.csiRsrp?.let { MetricRow("CSI-RSRP", "$it [dBm]") }
        cell.csiRsrq?.let { MetricRow("CSI-RSRQ", "$it [dB]") }
        cell.csiSinr?.let { MetricRow("CSI-SINR", "$it [dB]") }
        cell.csiCqiTableIndex?.let { MetricRow("CSI CQI table", "$it") }
        cell.csiCqi?.let { MetricRow("CSI CQI", it.joinToString(",")) }
        cell.timingAdvanceMicros?.let { MetricRow("Timing Adv", "$it [µs]") }
    } else {
        // CQI / TA double as a same-cell fingerprint vs. the PRIMARY cell.
        cell.cqi?.let { MetricRow("CQI", "$it") }
        cell.timingAdvance?.let { MetricRow("Timing Adv", "$it") }
    }
}

/**
 * A [LabeledText]-shaped row whose value is two read-outs sharing one line, each
 * keeping its own colour — a plain `color =` would tint the whole string, which
 * would say e.g. that the network type is stale when only the NR source is.
 */
@Composable
private fun LabeledPairText(
    label: String,
    first: String,
    second: String,
    firstColor: Color = Color.Unspecified,
    secondColor: Color = Color.Unspecified,
) {
    val value = buildAnnotatedString {
        withStyle(SpanStyle(color = firstColor)) { append(first) }
        append(" / ")
        withStyle(SpanStyle(color = secondColor)) { append(second) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
    ) {
        Text(label)
        Spacer(modifier = Modifier.weight(1f))
        Text(value)
    }
}

/** Compact label/value pair for use inside a narrow column. */
@Composable
private fun MetricRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(text = "$label :")
        Spacer(modifier = Modifier.weight(1f))
        Text(text = value)
    }
}

/** Serving role as a single-letter tag: P = primary, S = secondary, N = neighbor. */
private fun roleTag(role: String): String = when (role) {
    "PRIMARY" -> "P"
    "SECONDARY" -> "S"
    else -> "N"
}

/**
 * One column of the cell table: its header, width, and how to render a cell's
 * value. Both LTE and NR map into the same generic columns (e.g. ECI/NCI →
 * "Cell ID", RSSNR/SS-SINR → "SINR"); fields a RAT lacks show "--".
 */
private data class CellColumn(
    val header: String,
    val width: Dp,
    val value: (CellRecord) -> String,
)

private fun Int?.orDash(): String = this?.toString() ?: "--"
private fun Long?.orDash(): String = this?.toString() ?: "--"
private fun fmt1(value: Double): String = String.format("%.1f", value)

/**
 * "eNB-PCI-Band" for a cell whose site identifier is known — "12345-301-B3" for
 * LTE, "67890-118-n78" for NR (gNB). Null when the cell reported neither enb nor
 * gnb, which is the usual case for neighbors: reading a neighbor's ECI/NCI would
 * mean decoding its SIB1, so they typically expose PCI alone.
 *
 * PCI and band can still be missing on a cell that does have a site id, so both
 * fall back to "--" rather than dropping the entry.
 */
private fun siteLabel(c: CellRecord): String? {
    val site = c.enb ?: c.gnb ?: return null
    return "$site-${c.pci.orDash()}-${c.band ?: "--"}"
}

/**
 * Channel bandwidth in MHz for the cell table. Whole values print without a
 * decimal (20, not 20.0) so the column stays narrow; the fractional LTE widths
 * (1.4, 2.5) keep theirs.
 */
private fun formatBwMhz(mhz: Double?): String = when {
    mhz == null -> "--"
    mhz % 1.0 == 0.0 -> mhz.toInt().toString()
    else -> fmt1(mhz)
}

/**
 * `nrDataSource` shortened for the screen: SERVING → SS, and SERVING+CELLS →
 * SS+CELLS by the same substitution. SS is the SignalStrength path — the same
 * one the "SignalStrength" section below reports — so the abbreviation names
 * where the numbers came from rather than hiding it.
 *
 * Display only. The logged and transmitted vocabulary is deliberately left
 * alone, so files recorded before and after this change stay comparable.
 */
private fun nrSourceLabel(source: String): String = source.replace("SERVING", "SS")

/** Report age in ms → seconds, one decimal. "--" before the first report. */
private fun formatAge(ageMillis: Long?): String =
    ageMillis?.let { "${fmt1(it / 1000.0)} [s]" } ?: "-- [s]"

/** As [formatAge] but without the unit — for the left half of a "now / med" pair. */
private fun formatAgeValue(ageMillis: Long?): String =
    ageMillis?.let { fmt1(it / 1000.0) } ?: "--"

// Age histogram resolution and range. 100 ms matches the one-decimal-second
// read-out, so bucketing costs no displayed precision; everything at or beyond
// 60 s lands in the final bucket, which only shifts the median once more than
// half a run is that stale — by then the read-out is red regardless.
private const val AGE_BUCKET_MS = 100L
private const val AGE_BUCKET_COUNT = 601

/**
 * Running median of a report age over a whole run.
 *
 * Samples go into fixed 100 ms buckets rather than a growing list: a multi-hour
 * session at 1 Hz then costs one 601-entry IntArray instead of tens of thousands
 * of boxed Longs, and each update is an increment plus a bounded scan instead of
 * a re-sort on the UI thread every second.
 */
private class AgeMedianTracker {
    private val buckets = IntArray(AGE_BUCKET_COUNT)
    private var count = 0

    fun clear() {
        buckets.fill(0)
        count = 0
    }

    fun add(ageMillis: Long) {
        val i = (ageMillis / AGE_BUCKET_MS).coerceIn(0L, (AGE_BUCKET_COUNT - 1).toLong()).toInt()
        buckets[i]++
        count++
    }

    /**
     * Middle sample of the run — the bucket holding element n/2, reported at its
     * midpoint so the printed value rounds the same way the samples in it would.
     * Null until the first sample.
     */
    fun medianMillis(): Long? {
        if (count == 0) return null
        val target = count / 2
        var seen = 0
        buckets.forEachIndexed { i, n ->
            seen += n
            if (seen > target) return i * AGE_BUCKET_MS + AGE_BUCKET_MS / 2
        }
        return null
    }
}

/**
 * Freshness at a glance for the age read-outs: green while the report is
 * keeping up with a ~1 s interval, amber once it has fallen a few seconds
 * behind, red when the modem has effectively stopped updating.
 */
private fun ageColor(ageMillis: Long?): Color = when {
    ageMillis == null -> Gold
    ageMillis <= 2_000 -> SpringGreen
    ageMillis <= 5_000 -> Gold
    else -> CrimsonRed
}

/** Data rate in kbps → human string, switching to Mbps at ≥ 1000 kbps. */
/** Byte count for display: 1 000-based units, matching the MB sizes entered in Settings. */
private fun formatBytes(bytes: Long?): String = when {
    bytes == null -> "--"
    bytes >= 1_000_000_000L -> "%.2f [GB]".format(bytes / 1e9)
    bytes >= 1_000_000L -> "%.1f [MB]".format(bytes / 1e6)
    bytes >= 1_000L -> "%.1f [kB]".format(bytes / 1e3)
    else -> "$bytes [B]"
}

private fun formatRate(kbps: Double?): String = when {
    kbps == null -> "-- [kbps]"
    kbps >= 1000.0 -> "${fmt1(kbps / 1000.0)} [Mbps]"
    else -> "${fmt1(kbps)} [kbps]"
}

// Carrier-aggregation summary helpers — disabled with the section above.
/*
/** A single aggregated carrier for the CA summary, from either source. */
private data class CarrierView(
    val rat: String,
    val role: String,    // PRIMARY | SECONDARY | UNKNOWN
    val band: String?,   // labelled, e.g. "B3" / "n78"
    val bwMhz: Int?,     // downlink bandwidth in MHz
)

/**
 * Aggregated carriers for the CA summary. Prefers PhysicalChannelConfig (it also
 * reports NR bandwidth); when that's empty — common for non-system apps — derives
 * them from the serving cells (PRIMARY/SECONDARY) of the CellInfo path with each
 * LTE cell's getBandwidth(), the same approach G-NetTrack uses.
 */
private fun carrierViews(report: MonitorReport): List<CarrierView> {
    if (report.carriers.isNotEmpty()) {
        return report.carriers.map { cc ->
            CarrierView(
                rat = cc.rat,
                role = cc.role,
                band = cc.band?.let { if (cc.rat == "NR") "n$it" else "B$it" },
                bwMhz = cc.bandwidthKhz?.let { it / 1000 },
            )
        }
    }
    return report.cells
        .filter { it.role == "PRIMARY" || it.role == "SECONDARY" }
        .map { c ->
            CarrierView(
                rat = c.rat,
                role = c.role,
                band = c.band,
                bwMhz = c.bandwidthMhz?.toInt(),
            )
        }
}
*/

private val cellColumns: List<CellColumn> = listOf(
    // Role tag (P/S/N) with a ● appended when the cell is registered.
    CellColumn("Role", 48.dp) { roleTag(it.role) + if (it.registered) "●" else "" },
    CellColumn("RAT", 40.dp) { it.rat },
    CellColumn("Band", 48.dp) { it.band ?: "--" },
    CellColumn("PCI", 48.dp) { it.pci.orDash() },
    CellColumn("ARFCN", 64.dp) { it.arfcn.orDash() },
    // Downlink / uplink frequency (MHz), computed when the record is built.
    CellColumn("DL(MHz)", 76.dp) { it.dlFreqMhz?.let { f -> fmt1(f) } ?: "--" },
    CellColumn("UL(MHz)", 76.dp) { it.ulFreqMhz?.let { f -> fmt1(f) } ?: "--" },
    // LTE channel bandwidth in MHz. NR never reports it, so it stays "--".
    CellColumn("BW(MHz)", 76.dp) { formatBwMhz(it.bandwidthMhz) },
    // Global cell identity: ECI for LTE, NCI for NR.
    CellColumn("ECI/NCI", 100.dp) { (it.eci ?: it.nci).orDash() },
    CellColumn("eNB/gNB", 76.dp) { (it.enb ?: it.gnb).orDash() },
    CellColumn("Sector", 52.dp) { it.sector.orDash() },
    CellColumn("RSRP", 48.dp) { it.rsrp.orDash() },
    CellColumn("RSRQ", 48.dp) { it.rsrq.orDash() },
    CellColumn("RSSI", 48.dp) { it.rssi.orDash() },
)

/**
 * Every cell (serving + neighbor, LTE + NR) in one horizontally-scrollable
 * table — one row per cell, all measurement fields as columns. A leading "#"
 * gives the row number; the Role column tags P/S/N.
 */
@Composable
private fun CellTable(cells: List<CellRecord>) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 16.dp)
    ) {
        // Header
        Row(modifier = Modifier.padding(vertical = 1.dp)) {
            TableCell("#", 28.dp, FontWeight.Bold)
            cellColumns.forEach { TableCell(it.header, it.width, FontWeight.Bold) }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
        // Rows
        cells.forEachIndexed { index, c ->
            Row(modifier = Modifier.padding(vertical = 1.dp)) {
                TableCell("${index + 1}", 28.dp, FontWeight.Normal)
                cellColumns.forEach { TableCell(it.value(c), it.width, FontWeight.Normal) }
            }
        }
    }
}

/** Fixed-width cell so columns line up across rows inside the scroll. */
@Composable
private fun TableCell(text: String, width: Dp, weight: FontWeight) {
    Text(
        text = text,
        fontWeight = weight,
        fontSize = 13.sp,
        modifier = Modifier
            .width(width)
            .padding(end = 8.dp)
    )
}
