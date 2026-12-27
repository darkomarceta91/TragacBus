package com.example.service

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Online ETA calibration tracker comparing previously predicted arrival times against
 * genuinely observed arrivals at the exact same physical stop and line.
 *
 * Safeguards:
 * - Only accepts clean, complete samples (non-stale, positive predicted duration, observed arrival
 *   within plausible urban bounds).
 * - Never fabricates or applies extreme correction factors; clamps ratio to [0.65, 1.35].
 * - Requires a minimum number of verified observations before nudging estimates away from 1.0.
 * - Uses exponentially weighted moving average so recent traffic conditions adapt gradually.
 */
class EtaCalibrationTracker(
    private val minSamplesForAdjustment: Int = DEFAULT_MIN_SAMPLES,
    private val maxRatio: Double = MAX_CALIBRATION_RATIO,
    private val minRatio: Double = MIN_CALIBRATION_RATIO,
) {
    data class PredictionRecord(
        val trackerId: String,
        val lineCode: String,
        val stopId: String,
        val predictedSeconds: Double,
        val distanceMeters: Double,
        val recordedAtSec: Long,
        val isReliable: Boolean,
    )

    data class CalibrationStat(
        val sampleCount: Int,
        val ewmaActualOverPredicted: Double,
        val lastMeanAbsoluteErrorSec: Double,
    )

    private val pendingPredictions = ConcurrentHashMap<String, PredictionRecord>()
    private val corridorStats = ConcurrentHashMap<String, CalibrationStat>()
    private val lineStats = ConcurrentHashMap<String, CalibrationStat>()

    private fun pendingKey(trackerId: String, stopId: String): String = "${trackerId.trim()}|${stopId.trim()}"
    private fun corridorKey(lineCode: String, stopId: String): String = "${lineCode.trim().uppercase()}|${stopId.trim()}"
    private fun lineKey(lineCode: String): String = lineCode.trim().uppercase()

    /**
     * Records an approaching ETA prediction so it can later be verified on real arrival.
     * Keeps the first reliable prediction in a given approach cycle (does not overwrite with near-zero).
     */
    fun recordPrediction(
        trackerId: String,
        lineCode: String,
        stopId: String,
        predictedSeconds: Double,
        distanceMeters: Double,
        recordedAtSec: Long,
        isReliable: Boolean,
    ) {
        if (!isReliable || trackerId.isBlank() || lineCode.isBlank() || stopId.isBlank()) return
        if (predictedSeconds < MIN_PREDICTED_SEC || predictedSeconds > MAX_PREDICTED_SEC) return
        if (distanceMeters < MIN_PREDICTION_DISTANCE_M) return
        val key = pendingKey(trackerId, stopId)
        val existing = pendingPredictions[key]
        if (existing != null && recordedAtSec - existing.recordedAtSec < MAX_PREDICTION_AGE_SEC) {
            return
        }
        pendingPredictions[key] = PredictionRecord(
            trackerId = trackerId,
            lineCode = lineCode.trim().uppercase(),
            stopId = stopId.trim(),
            predictedSeconds = predictedSeconds,
            distanceMeters = distanceMeters,
            recordedAtSec = recordedAtSec,
            isReliable = true,
        )
    }

    /**
     * Confirms actual arrival of [trackerId] at [stopId] and updates calibration stats if a valid,
     * reliable, complete prediction record exists.
     */
    fun recordActualArrival(
        trackerId: String,
        lineCode: String,
        stopId: String,
        arrivedAtSec: Long,
    ): Boolean {
        val key = pendingKey(trackerId, stopId)
        val pred = pendingPredictions.remove(key) ?: return false
        if (!pred.isReliable) return false
        if (pred.lineCode != lineCode.trim().uppercase()) return false
        val actualSec = (arrivedAtSec - pred.recordedAtSec).toDouble()
        if (actualSec < MIN_ACTUAL_ARRIVAL_SEC || actualSec > MAX_PREDICTION_AGE_SEC) return false

        val rawRatio = actualSec / pred.predictedSeconds
        if (!rawRatio.isFinite() || rawRatio < MIN_OBSERVED_RATIO || rawRatio > MAX_OBSERVED_RATIO) {
            return false
        }
        val clampedRatio = rawRatio.coerceIn(minRatio, maxRatio)
        val absErr = abs(actualSec - pred.predictedSeconds)

        updateStat(corridorStats, corridorKey(lineCode, stopId), clampedRatio, absErr)
        updateStat(lineStats, lineKey(lineCode), clampedRatio, absErr)
        return true
    }

    private fun updateStat(
        map: ConcurrentHashMap<String, CalibrationStat>,
        key: String,
        ratio: Double,
        absErrSec: Double,
    ) {
        map.compute(key) { _, prev ->
            if (prev == null) {
                CalibrationStat(
                    sampleCount = 1,
                    ewmaActualOverPredicted = ratio,
                    lastMeanAbsoluteErrorSec = absErrSec,
                )
            } else {
                val n = prev.sampleCount + 1
                val alpha = EWMA_ALPHA
                CalibrationStat(
                    sampleCount = n,
                    ewmaActualOverPredicted = (1.0 - alpha) * prev.ewmaActualOverPredicted + alpha * ratio,
                    lastMeanAbsoluteErrorSec = (1.0 - alpha) * prev.lastMeanAbsoluteErrorSec + alpha * absErrSec,
                )
            }
        }
    }

    /**
     * Returns the bounded multiplicative adjustment factor applied to raw ETA seconds.
     * Defaults strictly to 1.0 when insufficient verified samples exist.
     */
    fun getCalibrationFactor(lineCode: String, stopId: String): Double {
        val cStat = corridorStats[corridorKey(lineCode, stopId)]
        if (cStat != null && cStat.sampleCount >= minSamplesForAdjustment) {
            return cStat.ewmaActualOverPredicted.coerceIn(minRatio, maxRatio)
        }
        val lStat = lineStats[lineKey(lineCode)]
        if (lStat != null && lStat.sampleCount >= minSamplesForAdjustment) {
            // Blend line-level factor conservatively halfway toward 1.0
            val blended = 1.0 + (lStat.ewmaActualOverPredicted - 1.0) * 0.6
            return blended.coerceIn(minRatio, maxRatio)
        }
        return 1.0
    }

    fun getStatForCorridor(lineCode: String, stopId: String): CalibrationStat? =
        corridorStats[corridorKey(lineCode, stopId)]

    fun getStatForLine(lineCode: String): CalibrationStat? =
        lineStats[lineKey(lineCode)]

    fun pendingCount(): Int = pendingPredictions.size

    companion object {
        const val DEFAULT_MIN_SAMPLES = 3
        const val MIN_CALIBRATION_RATIO = 0.65
        const val MAX_CALIBRATION_RATIO = 1.35
        private const val MIN_OBSERVED_RATIO = 0.25
        private const val MAX_OBSERVED_RATIO = 3.0
        private const val MIN_PREDICTED_SEC = 45.0
        private const val MAX_PREDICTED_SEC = 2700.0
        private const val MIN_PREDICTION_DISTANCE_M = 120.0
        private const val MIN_ACTUAL_ARRIVAL_SEC = 15.0
        private const val MAX_PREDICTION_AGE_SEC = 2700.0
        private const val EWMA_ALPHA = 0.30
    }
}
