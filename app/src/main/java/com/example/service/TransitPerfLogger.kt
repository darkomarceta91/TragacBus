package com.example.service

import android.util.Log
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, JVM-test-safe performance and crash-forensics logger for BL BUS search flow.
 *
 * Uses tag [TAG] so physical devices can capture exact phase timings, thread names, graph sizes,
 * transfer candidate counts, HTTP durations, and last completed phase via:
 * `adb logcat -s BLBUS_PERF`
 *
 * Falls back silently (or to custom [sink]) in plain JVM unit tests where `android.util.Log`
 * is not mocked, preventing `RuntimeException: Method d in android.util.Log not mocked`.
 */
object TransitPerfLogger {
    const val TAG = "BLBUS_PERF"

    @Volatile
    var sink: ((level: Char, message: String, error: Throwable?) -> Unit)? = null

    @Volatile
    var enabled: Boolean = true

    private val searchIdCounter = AtomicLong(0L)
    private val lastCompletedPhaseRef = ThreadLocal<String>()

    fun nextSearchId(): Long = searchIdCounter.incrementAndGet()

    fun setLastCompletedPhase(phase: String) {
        lastCompletedPhaseRef.set(phase)
    }

    fun getLastCompletedPhase(): String = lastCompletedPhaseRef.get() ?: "none"

    fun currentThreadName(): String = Thread.currentThread().name

    fun info(message: String) {
        if (!enabled) return
        emit('I', message, null)
    }

    fun warn(message: String, error: Throwable? = null) {
        if (!enabled) return
        emit('W', message, error)
    }

    fun error(message: String, error: Throwable? = null) {
        if (!enabled) return
        emit('E', message, error)
    }

    inline fun <T> tracePhase(searchId: Long, phase: String, block: () -> T): T {
        val startMs = System.currentTimeMillis()
        val startNs = System.nanoTime()
        val thread = currentThreadName()
        info("[#$searchId] START phase=$phase thread=$thread t=$startMs")
        return try {
            val result = block()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            setLastCompletedPhase(phase)
            info("[#$searchId] END phase=$phase thread=$thread durationMs=${formatMs(elapsedMs)}")
            result
        } catch (t: Throwable) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            warn(
                "[#$searchId] FAIL phase=$phase thread=$thread durationMs=${formatMs(elapsedMs)} lastOk=${getLastCompletedPhase()} err=${t::class.simpleName}:${t.message}",
                t,
            )
            throw t
        }
    }

    fun formatMs(ms: Double): String = String.format(java.util.Locale.US, "%.1f", ms)

    private fun emit(level: Char, message: String, error: Throwable?) {
        val custom = sink
        if (custom != null) {
            custom(level, message, error)
            return
        }
        try {
            when (level) {
                'E' -> if (error != null) Log.e(TAG, message, error) else Log.e(TAG, message)
                'W' -> if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
                else -> Log.i(TAG, message)
            }
        } catch (_: RuntimeException) {
            // Plain JVM unit test environment where android.util.Log is stubbed
        }
    }
}
