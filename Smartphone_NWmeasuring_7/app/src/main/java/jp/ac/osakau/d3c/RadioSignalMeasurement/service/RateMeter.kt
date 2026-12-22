package jp.ac.osakau.d3c.RadioSignalMeasurement.service

/**
 * Turns a monotonically increasing byte counter (a TrafficStats getter) into a
 * per-interval rate. Call [kbps] once per tick with the seconds elapsed since the
 * previous call.
 *
 * Null when the counter is unsupported (TrafficStats returns -1), when no time
 * has elapsed, or when the counter went backwards (reset, interface restart) —
 * so a bad interval is reported as "not measured", never as a wrong number.
 */
class RateMeter(private val read: () -> Long) {
    private var prev: Long = read()

    fun kbps(dtSec: Double): Double? {
        val now = read()
        val ok = now >= 0 && prev >= 0 && dtSec > 0 && now >= prev
        val rate = if (ok) (now - prev) * 8.0 / 1000.0 / dtSec else null
        prev = now
        return rate
    }
}
