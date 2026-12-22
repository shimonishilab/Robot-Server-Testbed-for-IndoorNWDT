package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * True when the app is exempt from Doze / App Standby battery optimisation.
 *
 * Without the exemption the OS is free to defer the measurement worker's wake-ups
 * once the screen has been off for a while, which stretches the sampling interval
 * well past 1 s no matter what the loop asks for.
 */
fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

/**
 * One-time prompt offering to open the battery-optimisation exemption dialog.
 *
 * Shown only while the app is *not* already exempt, and dismissable — the app
 * still records without the exemption, just with a cadence the OS may stretch in
 * the background. Declining is remembered for the lifetime of the composition
 * (via rememberSaveable, so it survives rotation) rather than persisted, so the
 * offer comes back on the next launch if the user changes their mind.
 */
@Composable
fun BatteryOptimizationDialog() {
    val context = LocalContext.current
    // Re-checked on each composition entry; flipped by the user's own choice in
    // the system dialog, which we cannot observe directly.
    val alreadyExempt = remember { isIgnoringBatteryOptimizations(context) }
    var dismissed by rememberSaveable { mutableStateOf(false) }

    if (alreadyExempt || dismissed) return

    AlertDialog(
        icon = { Icon(Icons.Default.Info, contentDescription = null) },
        title = { Text("Exclude from battery optimization") },
        text = {
            Text(
                "To keep measuring every second with the screen off, " +
                    "please exclude this app from battery optimization.\n\n" +
                    "Measurement continues without this, but in the background " +
                    "the measuring interval may become longer."
            )
        },
        onDismissRequest = { dismissed = true },
        confirmButton = {
            TextButton(
                onClick = {
                    dismissed = true
                    // ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS is refused by
                    // some OEM builds; fall back to the general battery-
                    // optimisation settings list so the user can still get there.
                    val direct = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    try {
                        context.startActivity(direct)
                    } catch (e: Exception) {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
            ) {
                Text("Set up")
            }
        },
        dismissButton = {
            TextButton(onClick = { dismissed = true }) {
                Text("Later")
            }
        }
    )
}
