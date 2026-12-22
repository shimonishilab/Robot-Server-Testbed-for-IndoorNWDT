package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.DeviceCredentials
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.MonitorDataStore
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.MonitorReport
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.OutputMode
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.SendNetwork
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.ServerTarget
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.SendRoute
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.PingNetwork
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.ProbeMode
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.SizeUnit
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.TransferParams
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.QosProbe
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.MobileSignalQualityMonitor
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.ExpandableSection
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.LabeledText
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.LabeledTextField
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.CrimsonRed
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.LightSalmon
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.LightSkyBlue

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

enum class ButtonState(val text: String) {
    START("Start"),
    STOP("stop")
}
// Keeps the note short enough for a phone card on the server's dashboard.
private const val MAX_NOTE_LENGTH = 100
private const val SCAN_ERROR_MS = 5_000L

@Composable
private fun OutputModeFields(
    selected: OutputMode,
    onSelected: (OutputMode) -> Unit,
    enabled: Boolean
) {
    Column {
        OutputMode.values().forEachIndexed { index, mode ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = mode == selected,
                        enabled = enabled,
                        onClick = { onSelected(mode) },
                        role = Role.RadioButton
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = mode == selected,
                    onClick = null, // Selected via Row's selectable modifier
                    enabled = enabled
                )
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
            // Add spacing between radio options
            if (index < OutputMode.values().size - 1) {
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun SendNetworkFields(
    selected: SendNetwork,
    onSelected: (SendNetwork) -> Unit,
    enabled: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = "Send over :")
        Spacer(modifier = Modifier.weight(1.0f))
        SendNetwork.values().forEach { network ->
            Row(
                modifier = Modifier
                    .selectable(
                        selected = selected == network,
                        enabled = enabled,
                        onClick = { onSelected(network) },
                        role = Role.RadioButton
                    )
                    .padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = selected == network, onClick = null, enabled = enabled)
                Text(
                    text = network.label,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
}

/** Arrow inside an address box: picking an address fills the box, which stays editable. */
@Composable
private fun PresetMenu(presets: List<String>, onSelected: (String) -> Unit, enabled: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) { Text("▼") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            presets.forEach { preset ->
                DropdownMenuItem(
                    text = { Text(preset) },
                    onClick = {
                        onSelected(preset)
                        expanded = false
                    }
                )
            }
        }
    }
}

/**
 * "address (transport)" of this phone on the selected network, followed while
 * the screen is visible. Null while that network is not up.
 */
@Composable
private fun rememberPhoneAddress(selection: SendNetwork): String? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var text by remember(selection) { mutableStateOf<String?>(null) }
    LaunchedEffect(selection, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            SendRoute(context, selection).use { route ->
                route.link.collect { link -> text = formatAddress(link?.address, link?.transport) }
            }
        }
    }
    return text
}

private fun formatAddress(address: String?, transport: String?): String? =
    address?.let { if (transport.isNullOrEmpty()) it else "$it ($transport)" }

@Composable
private fun PhoneAddressRow(address: String?) {
    LabeledText(label = "Phone IP :", value = address ?: "not available")
}

/** Address while stopped: only composed then, so the watch ends at Start. */
@Composable
private fun IdlePhoneAddressRow(selection: SendNetwork) {
    PhoneAddressRow(rememberPhoneAddress(selection))
}

/**
 * Label + ON/OFF switch, laid out like [LabeledText] so it lines up with the
 * other rows in the Settings card.
 */
@Composable
private fun LabeledSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label)
        Spacer(modifier = Modifier.weight(1.0f))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun StartStopButton(
    state: ButtonState,
    onClicked: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(percent = 20)
    val colors = if (state == ButtonState.START)
        ButtonDefaults.textButtonColors(
            containerColor = Color.Blue,
            contentColor = Color.White,
            disabledContainerColor = LightSkyBlue,
            disabledContentColor = Color.Gray
        )
    else
        ButtonDefaults.textButtonColors(
            containerColor = CrimsonRed,
            contentColor = Color.White,
            disabledContainerColor = LightSalmon,
            disabledContentColor = Color.Gray
        )

    Button(
        modifier = modifier,
        shape = shape,
        colors = colors,
        enabled = enabled,
        onClick = onClicked
    ) {
        Text(state.text)
    }
}

@Composable
fun ConfigScreen(
    monitorIntervalSec: Long,
    monitorIsStopped: Boolean,
    report: MonitorReport = MonitorReport()
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val dataStore = MonitorDataStore(context)
    val mapEnabled by dataStore.getMapEnabledStateFlow(coroutineScope).collectAsState()
    // remember{}: the flows must be created once, not on every recomposition,
    // or each refresh restarts them at their default value.
    val probeMode by remember { dataStore.getProbeModeStateFlow(coroutineScope) }.collectAsState()
    val pingNetwork by remember { dataStore.getPingNetworkStateFlow(coroutineScope) }.collectAsState()
    val savedPingTarget by remember { dataStore.getPingTargetStateFlow(coroutineScope) }.collectAsState()
    // Starts at the default so it is never empty; an empty box also counts as the default.
    var pingTarget by rememberSaveable { mutableStateOf(QosProbe.DEFAULT_TARGET) }
    val isPingTargetValid = QosProbe.parseTarget(pingTarget.ifBlank { QosProbe.DEFAULT_TARGET }) != null
    // Download / upload test. Text state so the fields can be edited freely; the
    // parsed values drive validation and are what Start passes on.
    val savedTransfer by remember { dataStore.getTransferParamsStateFlow(coroutineScope) }.collectAsState()
    val savedTestServer by remember { dataStore.getTransferServerStateFlow(coroutineScope) }.collectAsState()
    var testServerText by rememberSaveable { mutableStateOf(QosProbe.DEFAULT_SERVER) }
    var runsText by rememberSaveable { mutableStateOf(QosProbe.DEFAULT_RUNS.toString()) }
    var xferIntervalText by rememberSaveable { mutableStateOf(QosProbe.DEFAULT_TRANSFER_INTERVAL_SEC.toString()) }
    var xferDlText by rememberSaveable { mutableStateOf(QosProbe.DEFAULT_DL_MB.toString()) }
    var xferUlText by rememberSaveable { mutableStateOf(QosProbe.DEFAULT_UL_MB.toString()) }
    val isTransferMode = probeMode == ProbeMode.DOWNLOAD || probeMode == ProbeMode.UPLOAD
    val isTestServerValid =
        QosProbe.parseTarget(testServerText, QosProbe.DEFAULT_SERVER_PORT) != null
    val xferRuns = runsText.trim().toIntOrNull()?.takeIf { it in 1..QosProbe.MAX_RUNS }
    // The interval only matters (and is only editable) with more than one run.
    val xferInterval = xferIntervalText.trim().toIntOrNull()
        ?.takeIf { it >= QosProbe.MIN_TRANSFER_INTERVAL_SEC }
    val sizeUnit = savedTransfer.unit
    val xferDlSize = sizeUnit.parse(xferDlText)
    val xferUlSize = sizeUnit.parse(xferUlText)
    val xferSize = if (probeMode == ProbeMode.UPLOAD) xferUlSize else xferDlSize
    val isTransferValid = isTestServerValid && xferRuns != null && xferSize != null &&
        (xferRuns <= 1 || xferInterval != null)
    val isProbeValid = when (probeMode) {
        ProbeMode.OFF -> true
        ProbeMode.PING -> isPingTargetValid
        ProbeMode.DOWNLOAD, ProbeMode.UPLOAD -> isTransferValid
    }
    // Output mode and, for the send modes, one target per method.
    val outputMode by remember { dataStore.getOutputModeStateFlow(coroutineScope) }.collectAsState()
    val sendNetwork by remember { dataStore.getSendNetworkStateFlow(coroutineScope) }.collectAsState()
    val savedSocket by remember { dataStore.getSocketTargetStateFlow(coroutineScope) }.collectAsState()
    val savedHttp by remember { dataStore.getHttpTargetStateFlow(coroutineScope) }.collectAsState()
    // One "host:port" box per send method; stored as host and port as before.
    var socketText by rememberSaveable { mutableStateOf("") }
    var httpText by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(savedSocket) { socketText = savedSocket.toText() }
    LaunchedEffect(savedHttp) { httpText = savedHttp.toText() }
    val isHttp = outputMode == OutputMode.HTTP
    val isSendMode = outputMode != OutputMode.LOCAL
    val serverText = if (isHttp) httpText else socketText
    val target = ServerTarget.parse(serverText)
    // Device ID + key for the servers, shared by HTTP sending and the DL / UL
    // test. Both empty = no key headers (a server that checks no keys).
    val savedCredentials by remember { dataStore.getCredentialsStateFlow(coroutineScope) }.collectAsState()
    var deviceIdText by rememberSaveable { mutableStateOf("") }
    var serverKeyText by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(savedCredentials) {
        deviceIdText = savedCredentials.deviceId
        serverKeyText = savedCredentials.key
    }
    val needsCredentials = isHttp || isTransferMode
    val credId = deviceIdText.trim()
    val credKey = serverKeyText.trim()
    val isCredValid = !needsCredentials || DeviceCredentials.isUsable(credId, credKey)
    val credentials =
        if (needsCredentials && isCredValid) DeviceCredentials(credId, credKey) else DeviceCredentials()
    // Why the last "Scan QR code" press failed, shown inside the Server key box
    // for a few seconds. The key itself is kept.
    var scanError by remember { mutableStateOf("") }
    LaunchedEffect(scanError) {
        if (scanError.isNotEmpty()) {
            delay(SCAN_ERROR_MS)
            scanError = ""
        }
    }
    // Opens Google Play services' scanner (no camera permission needed) and fills
    // in Device ID and key from the server's QR code (python3 auth.py qr <id>).
    val scanCredentials: () -> Unit = {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        scanError = ""
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode ->
                val scanned = DeviceCredentials.fromQr(barcode.rawValue ?: "")
                if (scanned == null) {
                    scanError = "Not a device QR code"
                } else {
                    deviceIdText = scanned.deviceId
                    serverKeyText = scanned.key
                    coroutineScope.launch { dataStore.saveCredentials(scanned) }
                }
            }
            .addOnFailureListener {
                scanError = "Scanner not available"
            }
    }
    var showFileSavedDialog by remember { mutableStateOf(false) }
    var savedFilePath by remember { mutableStateOf("") }
    // Time the Start button was clicked (HH:mm:ss), shown while running.
    var startTimeText by rememberSaveable { mutableStateOf("") }
    // Describes the next run. Fixed while running; stays filled in after Stop.
    val savedNote by remember { dataStore.getNoteStateFlow(coroutineScope) }.collectAsState()
    var noteText by rememberSaveable { mutableStateOf("") }

    // Adopt the stored target once, when it first differs from the default.
    LaunchedEffect(savedPingTarget) { pingTarget = savedPingTarget }
    LaunchedEffect(savedTransfer) {
        xferIntervalText = savedTransfer.intervalSec.toString()
        xferDlText = SizeUnit.format(savedTransfer.dlSize)
        xferUlText = SizeUnit.format(savedTransfer.ulSize)
        runsText = savedTransfer.runs.toString()
    }
    LaunchedEffect(savedTestServer) { testServerText = savedTestServer }
    LaunchedEffect(savedNote) { noteText = savedNote }

    // Dialog to show where the file was saved
    if (showFileSavedDialog) {
        AlertDialog(
            onDismissRequest = { showFileSavedDialog = false },
            confirmButton = {
                TextButton(onClick = { showFileSavedDialog = false }) {
                    Text("OK")
                }
            },
            title = { Text("Saved") },
            text = { Text("The file was saved to:\n$savedFilePath") }
        )
    }

    ExpandableSection(name = "Settings") {
        OutputModeFields(
            selected = outputMode,
            onSelected = { mode -> coroutineScope.launch { dataStore.saveOutputMode(mode) } },
            enabled = monitorIsStopped
        )
        // Every mode writes the file, so the count is shown for all of them.
        if (!monitorIsStopped) {
            LabeledText(
                label = "Saved records :",
                value = "${report.savedRecordCount}"
            )
        }
        if (isSendMode) {
            LabeledTextField(
                label = "Data server (host:port)",
                value = serverText,
                onValueChange = { if (isHttp) httpText = it else socketText = it },
                placeholder = ServerTarget.PRESETS.first().toText(),
                isError = target == null,
                onErrorMessage = "host:port, e.g. 133.1.74.10:50000 (port 1-65535)",
                enabled = monitorIsStopped,
                trailingIcon = {
                    PresetMenu(
                        presets = ServerTarget.PRESETS.map { it.toText() },
                        onSelected = { if (isHttp) httpText = it else socketText = it },
                        enabled = monitorIsStopped
                    )
                }
            )
            SendNetworkFields(
                selected = sendNetwork,
                onSelected = { n -> coroutineScope.launch { dataStore.saveSendNetwork(n) } },
                enabled = monitorIsStopped
            )
            if (monitorIsStopped) {
                IdlePhoneAddressRow(sendNetwork)
            } else {
                PhoneAddressRow(formatAddress(report.phoneIp, report.phoneTransport))
                LabeledText(
                    label = "Sent / failed / dropped :",
                    value = "${report.sentCount} / ${report.failedCount} / ${report.droppedCount}"
                )
            }
            // Latest send error; cleared by the next successful send.
            if (!monitorIsStopped && report.connectionError.isNotEmpty()) {
                Text(
                    text = "Server connection : ${report.connectionError}",
                    color = CrimsonRed,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
        // GPS / RSRP map on/off. Unlike the interval and server fields this stays
        // editable while the monitor is RUNNING — turning the map off mid-run is
        // the point, and it never touches collection.
        LabeledSwitch(
            label = "GPS / RSRP map",
            checked = mapEnabled,
            onCheckedChange = { enabled ->
                coroutineScope.launch {
                    dataStore.saveMapEnabled(enabled)
                }
            }
        )
        if (needsCredentials) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "python3 auth.py add <device_name> --qr",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = scanCredentials, enabled = monitorIsStopped) {
                    Text("Scan QR code")
                }
            }
            LabeledTextField(
                label = "Device name",
                inline = true,
                value = deviceIdText,
                onValueChange = { deviceIdText = it.take(32) },
                placeholder = "phone01",
                isError = (credId.isNotEmpty() && !DeviceCredentials.isValidId(credId)) ||
                    (credId.isEmpty() && credKey.isNotEmpty()),
                onErrorMessage = "Letters, digits, _ . - only (max 32)",
                enabled = monitorIsStopped
            )
            LabeledTextField(
                label = "Server key",
                inline = true,
                // A scan error takes the key's place; touching the box brings it back.
                value = if (scanError.isEmpty()) serverKeyText else "",
                onValueChange = { if (scanError.isEmpty()) serverKeyText = it else scanError = "" },
                placeholder = scanError.ifEmpty { "Empty if no key needed" },
                placeholderColor = if (scanError.isEmpty()) Color.LightGray else CrimsonRed,
                isError = !isCredValid,
                onErrorMessage = "Needs both Device name and key (key at least " +
                    "${DeviceCredentials.MIN_KEY_LENGTH} characters), or leave both empty",
                enabled = monitorIsStopped
            )
        }
        // Active probe: exactly one of Ping / Download / Upload per session, so
        // they can never disturb each other. Settings are fixed for a run (the
        // probe is built at Start), so they lock while the monitor is running.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "Probe :")
            Spacer(modifier = Modifier.weight(1.0f))
            ProbeMode.values().forEach { mode ->
                Row(
                    modifier = Modifier
                        .selectable(
                            selected = probeMode == mode,
                            enabled = monitorIsStopped,
                            onClick = {
                                coroutineScope.launch { dataStore.saveProbeMode(mode) }
                            },
                            role = Role.RadioButton
                        )
                        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = probeMode == mode, onClick = null, enabled = monitorIsStopped)
                    Text(
                        text = when (mode) {
                            ProbeMode.DOWNLOAD -> "DL"
                            ProbeMode.UPLOAD -> "UL"
                            else -> mode.name.lowercase().replaceFirstChar { it.uppercase() }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 2.dp)
                    )
                }
            }
        }
        // One network choice serves whichever probe is selected.
        if (probeMode != ProbeMode.OFF) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Probe over :")
                Spacer(modifier = Modifier.weight(1.0f))
                PingNetwork.values().forEach { net ->
                    Row(
                        modifier = Modifier
                            .selectable(
                                selected = pingNetwork == net,
                                enabled = monitorIsStopped,
                                onClick = {
                                    coroutineScope.launch { dataStore.savePingNetwork(net) }
                                },
                                role = Role.RadioButton
                            )
                            .padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = pingNetwork == net, onClick = null, enabled = monitorIsStopped)
                        Text(
                            text = net.name.lowercase().replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }
        if (probeMode == ProbeMode.PING) {
            LabeledTextField(
                label = "Ping target (host:port)",
                value = if (monitorIsStopped) pingTarget else savedPingTarget,
                onValueChange = { pingTarget = it },
                placeholder = QosProbe.DEFAULT_TARGET,
                isError = pingTarget.isNotEmpty() && !isPingTargetValid,
                onErrorMessage = "host:port (port 1-65535)",
                enabled = monitorIsStopped,
                trailingIcon = {
                    PresetMenu(QosProbe.PING_PRESETS, { pingTarget = it }, monitorIsStopped)
                }
            )
        }
        if (isTransferMode) {
            val isUpload = probeMode == ProbeMode.UPLOAD
            LabeledTextField(
                label = "Probe server (host:port)",
                value = testServerText,
                onValueChange = { testServerText = it },
                placeholder = QosProbe.DEFAULT_SERVER,
                isError = !isTestServerValid,
                onErrorMessage = "host or host:port (port 1-65535)",
                enabled = monitorIsStopped,
                trailingIcon = {
                    PresetMenu(QosProbe.SERVER_PRESETS, { testServerText = it }, monitorIsStopped)
                }
            )
            // Size, run count and interval share one line, so the labels are short;
            // the allowed range is shown by the error message.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LabeledTextField(
                    label = "${if (isUpload) "UL" else "DL"} size (${sizeUnit.label})",
                    value = if (isUpload) xferUlText else xferDlText,
                    onValueChange = { if (isUpload) xferUlText = it else xferDlText = it },
                    placeholder = SizeUnit.format(
                        sizeUnit.convert(
                            (if (isUpload) QosProbe.DEFAULT_UL_MB else QosProbe.DEFAULT_DL_MB).toDouble(),
                            SizeUnit.MB
                        )
                    ),
                    isError = xferSize == null,
                    onErrorMessage = "${SizeUnit.format(sizeUnit.minSize)}-${SizeUnit.format(sizeUnit.maxSize)}, max 2 decimals",
                    enabled = monitorIsStopped,
                    modifier = Modifier.weight(1f)
                )
                LabeledTextField(
                    label = "Run count",
                    value = runsText,
                    onValueChange = { runsText = it },
                    placeholder = QosProbe.DEFAULT_RUNS.toString(),
                    isError = xferRuns == null,
                    onErrorMessage = "1-${QosProbe.MAX_RUNS}",
                    enabled = monitorIsStopped,
                    modifier = Modifier.weight(1f)
                )
                // Editable only with more than one run: the pause between runs.
                LabeledTextField(
                    label = "Interval (s)",
                    value = xferIntervalText,
                    onValueChange = { xferIntervalText = it },
                    placeholder = QosProbe.DEFAULT_TRANSFER_INTERVAL_SEC.toString(),
                    isError = (xferRuns ?: 1) > 1 && xferInterval == null,
                    onErrorMessage = "Min ${QosProbe.MIN_TRANSFER_INTERVAL_SEC}",
                    enabled = monitorIsStopped && (xferRuns ?: 1) > 1,
                    modifier = Modifier.weight(1f)
                )
            }
            // Also sets the unit of the result: KB shows Kbps, MB shows Mbps.
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Size unit :")
                SizeUnit.values().forEach { unit ->
                    Row(
                        modifier = Modifier
                            .selectable(
                                selected = sizeUnit == unit,
                                enabled = monitorIsStopped,
                                onClick = {
                                    if (unit != sizeUnit) {
                                        // Same amount of data in the new unit. Saved
                                        // with the unit, so the two cannot disagree.
                                        val converted = TransferParams(
                                            intervalSec = xferInterval ?: savedTransfer.intervalSec,
                                            dlSize = unit.convert(xferDlSize ?: savedTransfer.dlSize, sizeUnit),
                                            ulSize = unit.convert(xferUlSize ?: savedTransfer.ulSize, sizeUnit),
                                            runs = xferRuns ?: savedTransfer.runs,
                                            unit = unit
                                        )
                                        coroutineScope.launch { dataStore.saveTransferParams(converted) }
                                    }
                                },
                                role = Role.RadioButton
                            )
                            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = sizeUnit == unit, onClick = null, enabled = monitorIsStopped)
                        Text(
                            text = unit.label,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1.0f))
                if (xferRuns != null && xferSize != null) {
                    Text(
                        text = "Total data: ${SizeUnit.format(xferRuns * xferSize)} ${sizeUnit.label}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        LabeledTextField(
            label = "Note (location)",
            inline = true,
            value = noteText,
            onValueChange = { noteText = it.take(MAX_NOTE_LENGTH) },
            placeholder = "Optional, e.g. 3F corridor",
            isError = false,
            enabled = monitorIsStopped,
            trailingIcon = if (monitorIsStopped && noteText.isNotEmpty()) {
                {
                    IconButton(onClick = {
                        noteText = ""
                        coroutineScope.launch { dataStore.saveNote("") }
                    }) { Text("✕") }
                }
            } else null
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            // Show the time Start was clicked, before the button, while running.
            if (!monitorIsStopped && startTimeText.isNotEmpty()) {
                Text(
                    text = "Start from $startTimeText",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(end = 16.dp)
                )
            }
            if (monitorIsStopped) {
                // Send modes also need a usable server address and port.
                val isStartEnabled = (!isSendMode || target != null) && isProbeValid && isCredValid
                StartStopButton(
                    state = ButtonState.START,
                    onClicked = {
                        startTimeText = LocalDateTime.now()
                            .format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                        MobileSignalQualityMonitor.start(
                            context,
                            MobileSignalQualityMonitor.Companion.OutputSettings(
                                mode = outputMode,
                                network = sendNetwork,
                                target = target
                                    ?: ServerTarget("", ServerTarget.DEFAULT_PORT)
                            ),
                            monitorIntervalSec,
                            MobileSignalQualityMonitor.Companion.ProbeSettings(
                                mode = probeMode,
                                network = pingNetwork,
                                pingTarget = pingTarget.ifBlank { QosProbe.DEFAULT_TARGET },
                                server = testServerText,
                                size = xferSize ?: sizeUnit.convert(QosProbe.DEFAULT_DL_MB.toDouble(), SizeUnit.MB),
                                sizeUnit = sizeUnit,
                                runs = xferRuns ?: QosProbe.DEFAULT_RUNS,
                                intervalSec = xferInterval ?: QosProbe.DEFAULT_TRANSFER_INTERVAL_SEC
                            ),
                            noteText,
                            credentials
                        )
                        coroutineScope.launch {
                            dataStore.saveNote(noteText.trim())
                            if (needsCredentials && isCredValid) dataStore.saveCredentials(credentials)
                            if (target != null) dataStore.saveServerTarget(outputMode, target)
                            if (isPingTargetValid) dataStore.savePingTarget(pingTarget.ifBlank { QosProbe.DEFAULT_TARGET }.trim())
                            if (isTransferMode && isTransferValid) {
                                dataStore.saveTransferServer(testServerText.trim())
                            }
                            if (xferRuns != null && xferInterval != null && xferDlSize != null && xferUlSize != null) {
                                dataStore.saveTransferParams(
                                    TransferParams(xferInterval, xferDlSize, xferUlSize, xferRuns, sizeUnit)
                                )
                            }
                        }
                    },
                    enabled = isStartEnabled
                )
            } else {
                StartStopButton(
                    state = ButtonState.STOP,
                    onClicked = {
                        MobileSignalQualityMonitor.stop(context)
                        // Show where the run's file went, if one was written.
                        val path = MobileSignalQualityMonitor.getAndClearLastSavedFilePath()
                        if (path.isNotEmpty()) {
                            savedFilePath = path
                            showFileSavedDialog = true
                        }
                    }
                )
            }
        }
    }
}
