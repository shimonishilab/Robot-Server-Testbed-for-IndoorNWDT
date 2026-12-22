package jp.ac.osakau.d3c.RadioSignalMeasurement.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.ActivityCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

class LocationProvider {
    companion object {
        private var client: FusedLocationProviderClient? = null
        private var locationCallback: LocationCallback? = null

        // Latest location stored here (updated continuously)
        @Volatile
        private var latestLocation: Location? = null

        /**
         * Start continuous location updates for fastest GPS tracking.
         * Call this once when monitoring starts.
         */
        fun startLocationUpdates(context: Context) {
            if (!checkPermission(context)) return
            if (client != null) return  // Already started

            client = LocationServices.getFusedLocationProviderClient(context)

            // Seed with the last known fix so we always have *something* to
            // report immediately, even before the first live update arrives
            // (e.g. when entering a GNSS-blocked area like a train carriage).
            try {
                client?.lastLocation?.addOnSuccessListener { loc ->
                    if (loc != null && latestLocation == null) {
                        latestLocation = loc
                    }
                }
            } catch (_: SecurityException) {
                // Permission revoked between checkPermission() and here; ignore.
            }

            // Request fastest possible updates with high accuracy
            val locationRequest = LocationRequest.Builder(
                Priority.PRIORITY_HIGH_ACCURACY,
                500L  // Update interval: 500ms (2 Hz)
            ).apply {
                setMinUpdateIntervalMillis(100L)  // Fastest: 100ms (10 Hz if available)
                setMaxUpdateDelayMillis(0L)       // No batching delay
                setMinUpdateDistanceMeters(0f)    // Update even if not moving
                setWaitForAccurateLocation(false) // Don't wait for better accuracy
            }.build()

            locationCallback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { location ->
                        latestLocation = location
                    }
                }
            }

            client?.requestLocationUpdates(
                locationRequest,
                locationCallback!!,
                Looper.getMainLooper()
            )
        }

        /**
         * Stop continuous location updates.
         * Call this when monitoring stops.
         */
        fun stopLocationUpdates() {
            locationCallback?.let { callback ->
                client?.removeLocationUpdates(callback)
            }
            client = null
            locationCallback = null
            latestLocation = null
        }

        /**
         * Get the latest location (non-blocking, returns cached location).
         * For backward compatibility with existing code.
         */
        suspend fun getLocation(context: Context): Pair<Double, Double> {
            // If continuous updates not started, start them
            if (client == null) {
                startLocationUpdates(context)
            }

            // Return latest cached location
            val loc = latestLocation
            return if (loc != null) {
                Pair(loc.latitude, loc.longitude)
            } else {
                Pair(0.0, 0.0)
            }
        }

        /**
         * Get full location object with accuracy, speed, etc.
         */
        fun getFullLocation(): Location? = latestLocation

        /**
         * Age of the cached fix in milliseconds, or null if no fix yet.
         * Uses the elapsed-realtime clock (monotonic, unaffected by wall-clock
         * changes) so a large value reliably means "stale fix".
         */
        fun getLocationAgeMillis(): Long? {
            val loc = latestLocation ?: return null
            val ageNanos = SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos
            return ageNanos / 1_000_000
        }

        private fun checkPermission(context: Context): Boolean {
            val fineLocation = ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
            val coarseLocation = ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            return (fineLocation == PackageManager.PERMISSION_GRANTED) ||
                   (coarseLocation == PackageManager.PERMISSION_GRANTED)
        }
    }
}
