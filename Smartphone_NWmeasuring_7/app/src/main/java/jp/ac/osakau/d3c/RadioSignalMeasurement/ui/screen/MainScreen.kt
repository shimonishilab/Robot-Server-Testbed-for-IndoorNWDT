package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.screen

import android.Manifest
import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState

import jp.ac.osakau.d3c.RadioSignalMeasurement.data.MonitorState
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.MobileSignalQualityMonitor
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.BatteryOptimizationDialog
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component.PermissionDialog


@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun MainScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val intervalSec by MobileSignalQualityMonitor.getIntervalStateFlow(context, coroutineScope).collectAsState()
    val monitorReport by MobileSignalQualityMonitor.getMonitorReportFlow(context, coroutineScope).collectAsState()
    val monitorIsStopped by remember { derivedStateOf { monitorReport.state != MonitorState.RUNNING } }
    // Persisted Settings switch. Off by default; gates the third card entirely.
    val mapEnabled by MobileSignalQualityMonitor.getMapEnabledStateFlow(context, coroutineScope).collectAsState()

    /* Drop the accumulated track on an ON→OFF toggle, so turning the map back on
       starts fresh. Driven from here rather than the map composable because that
       one is not composed at all while off. onMapEnabledChanged compares against
       its own file-scoped previous value, so a re-run on the same value — a
       rotation, a recomposition — is a no-op and never wipes a live track. */
    LaunchedEffect(mapEnabled) {
        onMapEnabledChanged(mapEnabled)
    }
    val permissions = mutableListOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.READ_PHONE_STATE
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        permissions.add(Manifest.permission.POST_NOTIFICATIONS)
    }
    val appPermissionState = rememberMultiplePermissionsState(
        permissions = permissions
    )

    /* Display permission request when first composed */
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (appPermissionState.allPermissionsGranted.not()) {
                    appPermissionState.launchMultiplePermissionRequest()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    if (appPermissionState.shouldShowRationale) {
        /* Display permission dialog if all required permission are not accepted */
        PermissionDialog(
            title = "Permissions required",
            permissions = appPermissionState.revokedPermissions,
            onDismiss = { appPermissionState.launchMultiplePermissionRequest() },
            onConfirm = { appPermissionState.launchMultiplePermissionRequest() }
        )
    } else {
        /* Offer the battery-optimisation exemption once the runtime permissions
           are settled — without it the OS defers the worker's wake-ups with the
           screen off and the 1 s sampling interval stretches. Dismissable. */
        if (appPermissionState.allPermissionsGranted) {
            BatteryOptimizationDialog()
        }

        /* main screen */
        val cardShape = RoundedCornerShape(percent = 5)
        LazyColumn {
            item {
                Box(
                    modifier = Modifier
                        .padding(vertical = 8.dp, horizontal = 8.dp)
                        .border(
                            width = 2.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = cardShape
                        )
                        .clip(cardShape)
                ) {
                    ConfigScreen(
                        monitorIntervalSec = intervalSec,
                        monitorIsStopped = monitorIsStopped,
                        report = monitorReport
                    )
                }
            }
            item {
                Spacer(modifier = Modifier.height(8.dp))
            }
            item {
                Box(
                    modifier = Modifier
                        .padding(vertical = 8.dp, horizontal = 8.dp)
                        .border(
                            width = 2.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = cardShape
                        )
                        .clip(cardShape)
                ) {
                    StatusScreen(monitorReport, intervalSec)
                }
            }
            // Third card only exists while the map is switched on — no item, so
            // GpsRsrpMapScreen (and osmdroid's MapView) is never composed.
            if (mapEnabled) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                }
                item {
                    Box(
                        modifier = Modifier
                            .padding(vertical = 8.dp, horizontal = 8.dp)
                            .border(
                                width = 2.dp,
                                color = MaterialTheme.colorScheme.outline,
                                shape = cardShape
                            )
                            .clip(cardShape)
                    ) {
                        GpsRsrpMapScreen(monitorReport, mapEnabled = true)
                    }
                }
            }
        }
    }
}
