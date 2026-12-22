package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat
import jp.ac.osakau.d3c.RadioSignalMeasurement.data.DeviceStatus

/**
 * Battery charge level for each measurement sample.
 *
 * The level is pushed, not polled: one ACTION_BATTERY_CHANGED receiver is
 * registered for the run and every sample reads the cached value. Registration
 * hands back the current sticky broadcast, so the first sample is already
 * populated and there is no warm-up window.
 *
 * This replaces a per-sample registerReceiver(null, ...) read. Measured on the
 * XQ-CT44 (Android 14, 20 000 calls): that read cost 97 us of wall time and
 * ~109 us of CPU per call (58 us in-app plus ~51 us in system_server), against
 * 0.3 us for the cached read — at 1 Hz, 3600 binder round-trips an hour for a
 * value that moves about once every few minutes.
 *
 * Charging flag, battery temperature, current draw, voltage and ambient light
 * used to be reported here as well. They were dropped along with the light
 * sensor listener that fed the last of them.
 */
class DeviceStatusProvider {
    companion object {
        private const val TAG = "DeviceStatusProvider"

        // Context the receiver is registered against, kept so stopBatteryUpdates()
        // can unregister without being handed one.
        private var appContext: Context? = null
        private var receiver: BroadcastReceiver? = null

        // Latest level pushed by the framework. Null until one arrives, so a
        // missing value is never mistaken for a flat battery.
        @Volatile
        private var batteryPercent: Int? = null

        /**
         * Start listening for battery level changes.
         * Call this once when monitoring starts; a second call is a no-op.
         */
        fun startBatteryUpdates(context: Context) {
            if (receiver != null) return  // Already started

            val ctx = context.applicationContext
            val batteryReceiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    adopt(intent)
                }
            }

            // NOT_EXPORTED: only the system may deliver here. ACTION_BATTERY_CHANGED
            // is a protected system broadcast, so it still arrives.
            val sticky = try {
                ContextCompat.registerReceiver(
                    ctx,
                    batteryReceiver,
                    IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            } catch (e: Exception) {
                // Nothing registered, so batteryPercent stays null: reported as
                // "not measured" rather than as a wrong level.
                Log.w(TAG, "Battery receiver unavailable: ${e.message}")
                return
            }

            receiver = batteryReceiver
            appContext = ctx
            // The sticky broadcast returned by registration is the current state,
            // so the first sample does not have to wait for a push.
            adopt(sticky)
        }

        /**
         * Stop listening and clear the cached level.
         * Call this when monitoring stops.
         */
        fun stopBatteryUpdates() {
            receiver?.let { batteryReceiver ->
                try {
                    appContext?.unregisterReceiver(batteryReceiver)
                } catch (e: IllegalArgumentException) {
                    // Already torn down; nothing to release.
                    Log.w(TAG, "Battery receiver already unregistered")
                }
            }
            receiver = null
            appContext = null
            batteryPercent = null
        }

        /**
         * Device status for one sample (non-blocking, returns the cached level).
         * Null when no battery state has been pushed yet, which keeps
         * "not reported" distinct from a real 0 %.
         */
        fun read(): DeviceStatus = DeviceStatus(batteryPercent = batteryPercent)

        /** Take the level out of a battery broadcast, ignoring one without it. */
        private fun adopt(intent: Intent?) {
            if (intent == null) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                batteryPercent = (level * 100.0 / scale).toInt()
            }
        }
    }
}
