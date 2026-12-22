package jp.ac.osakau.d3c.RadioSignalMeasurement.estimate

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * On-device LTE Timing-Advance trilateration of a base-station (eNB) position,
 * with a walk-guidance suggestion. Pure Kotlin (no Android deps) so it can be
 * unit-tested and run off the UI thread.
 *
 * Method (same as the offline Python `estimate_gnb.ta_fix`):
 *   Each serving sample carries a TA value → distance band (t+0.5)·78.07 m from
 *   the eNB. The eNB is the point whose distance to every sample best matches its
 *   TA-expected distance; found by a bounded coarse→fine grid search minimising
 *   the RMS ring mismatch. Accuracy is a bootstrap 1σ over resampled refits.
 *
 * NSA 5G NR is co-sited with its LTE anchor, so the gNB inherits this position
 * (co-siting assumption — see project notes).
 */
data class TaSample(val lat: Double, val lon: Double, val ta: Int)

/** Suggestion to the user for the next measurement. [quality] is 0..1. */
data class Guidance(
    val walkBearingDeg: Double?,   // compass bearing to walk; null when coverage is already good
    val text: String,
    val quality: Double
)

data class SiteEstimate(
    val enb: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Double,
    val rmsM: Double,
    val nSamples: Int,
    val nrPci: Int?,
    val sector: Int?,
    val guidance: Guidance
)

object GnbEstimator {

    const val LTE_TA_M = 78.07           // metres per LTE Timing-Advance unit
    const val MIN_SAMPLES = 5            // need at least this many TA samples to fit
    private const val MAX_RADIUS_M = 2000.0

    /** Great-circle distance in metres. */
    fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Initial bearing p→q, degrees clockwise from north. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun compass(az: Double): String {
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return dirs[(((az + 22.5) % 360) / 45).toInt()]
    }

    private fun angDist(a: Double, b: Double): Double {
        val d = abs((a - b) % 360)
        return min(d, 360 - d)
    }

    /**
     * Bounded grid-search TA fit. Returns [lat, lon, rmsMetres]. The reference
     * frame is a local equirectangular plane centred on the samples' mean.
     */
    fun taFix(samples: List<TaSample>): DoubleArray {
        val n = samples.size
        val lat0 = samples.sumOf { it.lat } / n
        val lon0 = samples.sumOf { it.lon } / n
        val mLat = 111_320.0
        val mLon = 111_320.0 * cos(Math.toRadians(lat0))
        val sx = DoubleArray(n) { (samples[it].lon - lon0) * mLon }
        val sy = DoubleArray(n) { (samples[it].lat - lat0) * mLat }
        val tg = DoubleArray(n) { (samples[it].ta + 0.5) * LTE_TA_M }

        var ext = 100.0
        for (i in 0 until n) ext = max(ext, max(abs(sx[i]), abs(sy[i])))
        val half0 = min(ext + 300.0, MAX_RADIUS_M)
        val cx = sx.average(); val cy = sy.average()

        fun best(bx: Double, by: Double, half: Double, steps: Int): DoubleArray {
            val step = 2 * half / (steps - 1)
            var rbx = bx; var rby = by; var rrms = Double.MAX_VALUE
            var gx = bx - half
            for (ix in 0 until steps) {
                var gy = by - half
                for (iy in 0 until steps) {
                    var se = 0.0
                    for (k in 0 until n) {
                        val dx = sx[k] - gx; val dy = sy[k] - gy
                        val d = sqrt(dx * dx + dy * dy) - tg[k]
                        se += d * d
                    }
                    val rms = sqrt(se / n)
                    if (rms < rrms) { rrms = rms; rbx = gx; rby = gy }
                    gy += step
                }
                gx += step
            }
            return doubleArrayOf(rbx, rby, rrms)
        }

        var r = best(cx, cy, half0, 41)
        val cell = 2 * half0 / 40
        r = best(r[0], r[1], cell * 1.5, 21)
        val elat = lat0 + r[1] / mLat
        val elon = lon0 + r[0] / mLon
        return doubleArrayOf(elat, elon, r[2])
    }

    /** Bootstrap 1σ position uncertainty in metres (≥ half a TA bin). */
    fun bootstrapAccuracy(samples: List<TaSample>, elat: Double, elon: Double,
                          iters: Int = 20, seed: Int = 1): Double {
        val n = samples.size
        if (n < 8) return LTE_TA_M / 2.0
        val rng = Random(seed)
        var se = 0.0; var cnt = 0
        repeat(iters) {
            val res = ArrayList<TaSample>(n)
            for (i in 0 until n) res.add(samples[rng.nextInt(n)])
            val f = taFix(res)
            val d = haversine(elat, elon, f[0], f[1])
            se += d * d; cnt++
        }
        return max(sqrt(se / cnt), LTE_TA_M / 2.0)
    }

    /**
     * Where to walk next. The fix is weakest in the tangential (along-ring)
     * direction, so we steer the user to add angular diversity: find the largest
     * unsampled bearing gap around the site, then recommend walking perpendicular
     * to the current site→user line, toward that gap. [quality] is the angular
     * coverage (1.0 ≈ ≥180° of bearings sampled around the site).
     */
    fun guidance(samples: List<TaSample>, elat: Double, elon: Double): Guidance {
        if (samples.size < 3) {
            return Guidance(null, "Collecting samples… keep moving.", 0.0)
        }
        val brs = samples.map { bearing(elat, elon, it.lat, it.lon) }.sorted()
        var maxGap = 0.0; var gapMid = 0.0
        for (i in brs.indices) {
            val a = brs[i]
            val b = if (i + 1 < brs.size) brs[i + 1] else brs[0] + 360
            val gap = b - a
            if (gap > maxGap) { maxGap = gap; gapMid = ((a + b) / 2) % 360 }
        }
        val coverage = ((360 - maxGap) / 180.0).coerceIn(0.0, 1.0)
        if (coverage >= 0.85) {
            return Guidance(null, "Good coverage — the fix is well constrained.", coverage)
        }
        val last = samples.last()
        val bNow = bearing(elat, elon, last.lat, last.lon)   // site → user
        val c1 = (bNow + 90) % 360
        val c2 = (bNow + 270) % 360
        val walk = if (angDist(c1, gapMid) <= angDist(c2, gapMid)) c1 else c2
        val text = "Walk ~30 m toward ${compass(walk)} (${walk.toInt()}°) — you've measured " +
            "this site mostly from one side; circling it tightens the fix."
        return Guidance(walk, text, coverage)
    }

    /** Full estimate for one eNB, or null when there are too few TA samples. */
    fun estimate(enb: Long, samples: List<TaSample>, nrPci: Int?, sector: Int?): SiteEstimate? {
        if (samples.size < MIN_SAMPLES) return null
        val f = taFix(samples)
        val acc = bootstrapAccuracy(samples, f[0], f[1])
        val g = guidance(samples, f[0], f[1])
        return SiteEstimate(
            enb = enb, lat = f[0], lon = f[1], accuracyM = acc, rmsM = f[2],
            nSamples = samples.size, nrPci = nrPci, sector = sector, guidance = g
        )
    }
}
