package jp.ac.osakau.d3c.RadioSignalMeasurement

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import jp.ac.osakau.d3c.RadioSignalMeasurement.service.DeviceStatusProvider
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Temporary benchmark: what polling the battery every second actually costs, and
 * what a registered ACTION_BATTERY_CHANGED receiver would cost instead.
 * Not part of the product; delete once the numbers are taken.
 */
@RunWith(AndroidJUnit4::class)
class BatteryPollBenchmark {

    private val tag = "BatteryPollBench"

    private class Holder {
        @Volatile
        var percent: Int? = null
    }

    private fun iterations(): Int =
        InstrumentationRegistry.getArguments().getString("iterations")?.toIntOrNull() ?: 2000

    private fun report(name: String, samples: LongArray, wallTotalNs: Long, cpuTotalNs: Long) {
        if (samples.isEmpty()) {
            Log.i(tag, "RESULT $name n=0 (skipped)")
            return
        }
        val sorted = samples.clone().also { it.sort() }
        val n = sorted.size
        fun pct(p: Double) = sorted[minOf(n - 1, (p * n).toInt())] / 1000.0
        val dist = "meanUs=%.2f medianUs=%.2f p90Us=%.2f p99Us=%.2f maxUs=%.2f".format(
            samples.average() / 1000.0, pct(0.50), pct(0.90), pct(0.99), sorted[n - 1] / 1000.0
        )
        val totals = "wallTotalMs=%.1f appCpuTotalMs=%.1f appCpuPerCallUs=%.2f".format(
            wallTotalNs / 1e6, cpuTotalNs / 1e6, cpuTotalNs / 1000.0 / n
        )
        Log.i(tag, "RESULT $name n=$n $dist $totals")
    }

    /**
     * The old per-sample poll: registerReceiver(null, ...) plus level decoding,
     * exactly what DeviceStatusProvider.read() did on every 1 Hz tick before the
     * cached receiver replaced it.
     */
    private fun stickyPollOnce(ctx: Context): Int? {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent != null) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) return (level * 100.0 / scale).toInt()
        }
        return null
    }

    @Test
    fun a_stickyPollRead() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val n = iterations()
        repeat(minOf(200, n)) { stickyPollOnce(ctx) }
        val samples = LongArray(n)
        val cpu0 = Debug.threadCpuTimeNanos()
        val wall0 = System.nanoTime()
        for (i in 0 until n) {
            val t0 = System.nanoTime()
            stickyPollOnce(ctx)
            samples[i] = System.nanoTime() - t0
        }
        report(
            "stickyPollRead", samples,
            System.nanoTime() - wall0, Debug.threadCpuTimeNanos() - cpu0
        )
    }

    /** The current production path: a cached-field read, no binder call. */
    @Test
    fun e_productionCachedRead() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val n = iterations()
        DeviceStatusProvider.startBatteryUpdates(ctx)
        Log.i(tag, "RESULT productionCached initialValue=${DeviceStatusProvider.read().batteryPercent}")
        try {
            val samples = LongArray(n)
            var sink = 0
            val cpu0 = Debug.threadCpuTimeNanos()
            val wall0 = System.nanoTime()
            for (i in 0 until n) {
                val t0 = System.nanoTime()
                sink += DeviceStatusProvider.read().batteryPercent ?: 0
                samples[i] = System.nanoTime() - t0
            }
            report(
                "productionCachedRead", samples,
                System.nanoTime() - wall0, Debug.threadCpuTimeNanos() - cpu0
            )
            Log.i(tag, "RESULT productionCached sink=$sink")
        } finally {
            DeviceStatusProvider.stopBatteryUpdates()
        }
    }

    /** Bare binder round-trip, no extras decoding, to isolate the binder cost. */
    @Test
    fun b_bareRegisterReceiverOnly() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val n = iterations()
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        repeat(minOf(200, n)) { ctx.registerReceiver(null, filter) }
        val samples = LongArray(n)
        val cpu0 = Debug.threadCpuTimeNanos()
        val wall0 = System.nanoTime()
        for (i in 0 until n) {
            val t0 = System.nanoTime()
            ctx.registerReceiver(null, filter)
            samples[i] = System.nanoTime() - t0
        }
        report(
            "bareRegisterReceiver", samples,
            System.nanoTime() - wall0, Debug.threadCpuTimeNanos() - cpu0
        )
    }

    /** The alternative: register once, then every sample reads a cached field. */
    @Test
    fun c_cachedReceiverRead() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val n = iterations()
        val holder = Holder()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) holder.percent = (level * 100.0 / scale).toInt()
            }
        }
        // Registration returns the current sticky value, so the first sample is
        // populated immediately with no waiting for the first broadcast.
        val sticky = ctx.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) holder.percent = (level * 100.0 / scale).toInt()
        Log.i(tag, "RESULT cachedReceiver initialValue=${holder.percent}")
        try {
            val samples = LongArray(n)
            var sink = 0
            val cpu0 = Debug.threadCpuTimeNanos()
            val wall0 = System.nanoTime()
            for (i in 0 until n) {
                val t0 = System.nanoTime()
                sink += holder.percent ?: 0
                samples[i] = System.nanoTime() - t0
            }
            report(
                "cachedReceiverRead", samples,
                System.nanoTime() - wall0, Debug.threadCpuTimeNanos() - cpu0
            )
            Log.i(tag, "RESULT cachedReceiver sink=$sink")
        } finally {
            ctx.unregisterReceiver(receiver)
        }
    }

    /**
     * How often the framework actually pushes ACTION_BATTERY_CHANGED. This is the
     * staleness bound for the receiver approach, and the real information rate
     * that the 1 Hz poll is sampling far above.
     */
    @Test
    fun d_broadcastArrivalRate() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val windowSec =
            InstrumentationRegistry.getArguments().getString("windowSec")?.toIntOrNull() ?: 120
        val count = AtomicInteger(0)
        val start = SystemClock.elapsedRealtime()
        val timeline = StringBuilder()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val t = SystemClock.elapsedRealtime() - start
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val n = count.incrementAndGet()
                if (n <= 40) timeline.append("[t=${t}ms lvl=$level]")
            }
        }
        ctx.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        try {
            CountDownLatch(1).await(windowSec.toLong(), TimeUnit.SECONDS)
        } finally {
            ctx.unregisterReceiver(receiver)
        }
        val total = count.get()
        val rate = "perMinute=%.2f meanGapSec=%.1f".format(
            total * 60.0 / windowSec,
            if (total > 1) windowSec.toDouble() / (total - 1) else Double.NaN
        )
        Log.i(tag, "RESULT broadcastRate windowSec=$windowSec broadcasts=$total $rate")
        Log.i(tag, "RESULT broadcastTimeline $timeline")
    }
}
