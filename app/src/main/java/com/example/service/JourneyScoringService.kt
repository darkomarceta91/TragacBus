package com.example.service

import com.example.data.model.DataReliability
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.JourneyCategoryBadge
import com.example.data.model.JourneyOption
import com.example.data.model.JourneyRankingBreakdown
import com.example.data.model.TransferConnection
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Computes itemized multi-criteria journey cost, deduplicates near-identical options,
 * suppresses unjustified 2-transfer routes, prevents invalid routes from beating valid ones,
 * and assigns independent category badges accurately:
 * - [JourneyCategoryBadge.FASTEST]: lowest KNOWN `totalDurationMinutes` (never invented when unknown!)
 * - [JourneyCategoryBadge.LEAST_WALKING]: lowest `totalWalkDistanceMeters` (ties allowed)
 * - [JourneyCategoryBadge.FEWEST_TRANSFERS]: lowest `transferCount` (ties allowed)
 * - [JourneyCategoryBadge.RECOMMENDED]: best balanced cost among valid options
 */
class JourneyScoringService {

    fun scoreJourney(
        walkToFirst: WalkingLeg,
        walkFromLast: WalkingLeg,
        legs: List<TransitLeg>,
        transfers: List<TransferConnection>,
    ): JourneyRankingBreakdown {
        val walkOriginCost = walkToFirst.distanceMeters * WEIGHT_WALK_ORIGIN_PER_M
        val walkDestinationCost = walkFromLast.distanceMeters * WEIGHT_WALK_DEST_PER_M

        val firstLeg = legs.firstOrNull()
        val firstWaitMin = when {
            firstLeg?.arrival?.etaMinutes != null -> firstLeg.arrival.etaMinutes.toDouble()
            firstLeg?.arrival?.minutesUntilTerminalDeparture != null ->
                firstLeg.arrival.minutesUntilTerminalDeparture.coerceIn(0L, 90L).toDouble() * PLANNED_DEPARTURE_WAIT_FACTOR
            else -> NEUTRAL_UNKNOWN_WAIT_MIN.toDouble()
        }
        val waitFirstCost = firstWaitMin * WEIGHT_FIRST_WAIT_PER_MIN

        var rideCost = 0.0
        legs.forEach { leg ->
            val dist = leg.rideDistanceMeters ?: FALLBACK_RIDE_DISTANCE_M
            rideCost += dist * WEIGHT_RIDE_PER_M
        }

        val transferWalkCost = transfers.sumOf { tx ->
            var c = tx.walkingLeg.distanceMeters * WEIGHT_TRANSFER_WALK_PER_M
            if (tx.exceedsDefaultThreshold) c += EXCEEDED_TRANSFER_WALK_PENALTY
            if (tx.crossesMajorRoadWarning) c += MAJOR_ROAD_CROSS_PENALTY
            c
        }

        val transferWaitCost = legs.drop(1).sumOf { leg ->
            val w = leg.arrival.etaMinutes ?: NEUTRAL_TRANSFER_WAIT_MIN
            w * WEIGHT_TRANSFER_WAIT_PER_MIN
        }

        val transferRiskPenalty = transfers.sumOf { tx ->
            when (tx.isTimedCatchable) {
                false -> PENALTY_UNCATCHABLE_TRANSFER
                null -> 0.0
                true -> 0.0
            }
        }

        var walkQualityPenalty = 0.0
        if (!walkToFirst.isConfirmedPath) walkQualityPenalty += PENALTY_UNCONFIRMED_WALK
        if (!walkFromLast.isConfirmedPath) walkQualityPenalty += PENALTY_UNCONFIRMED_WALK
        transfers.forEach { tx ->
            if (!tx.isSamePhysicalStop && !tx.walkingLeg.isConfirmedPath) {
                walkQualityPenalty += PENALTY_UNCONFIRMED_TRANSFER_WALK
            }
        }

        val transferCount = transfers.size
        val transferPenalty = when (transferCount) {
            0 -> 0.0
            1 -> PENALTY_ONE_TRANSFER
            else -> PENALTY_TWO_TRANSFERS + (transferCount - 2) * PENALTY_EXTRA_TRANSFER
        }

        var graphReliabilityPenalty = 0.0
        var gpsReliabilityPenalty = 0.0
        legs.forEach { leg ->
            graphReliabilityPenalty += when (leg.reliability) {
                DataReliability.VERIFIED -> BONUS_VERIFIED_DIRECTION
                DataReliability.INFERRED -> 0.0
                DataReliability.AMBIGUOUS -> PENALTY_AMBIGUOUS_ROUTE
                DataReliability.INVALID -> PENALTY_INVALID_ROUTE
            }
            if (leg.directionConfidence != DirectionConfidence.SEGMENT_VERIFIED) {
                graphReliabilityPenalty += PENALTY_UNVERIFIED_DIRECTION
            }
            if (leg.isRouteDataIncomplete && leg.reliability != DataReliability.INVALID) {
                graphReliabilityPenalty += PENALTY_INCOMPLETE_ROUTE
            }
            gpsReliabilityPenalty += when (leg.arrival.etaStatus) {
                EtaStatus.LIVE_ETA -> BONUS_LIVE_GPS
                EtaStatus.ESTIMATED -> if (leg.arrival.source == EtaSource.OFFICIAL_SCHEDULE) BONUS_OFFICIAL_SCHEDULE else 0.0
                EtaStatus.UNAVAILABLE -> if (leg.arrival.isStale) PENALTY_STALE_GPS else PENALTY_UNAVAILABLE_ETA
            }
        }

        val reliabilityPenalty = graphReliabilityPenalty + gpsReliabilityPenalty + walkQualityPenalty + transferRiskPenalty

        val totalCost = walkOriginCost +
            waitFirstCost +
            rideCost +
            transferWalkCost +
            transferWaitCost +
            walkDestinationCost +
            transferPenalty +
            reliabilityPenalty

        val reason = buildString {
            when (transferCount) {
                0 -> append("Direktna linija bez presjedanja")
                1 -> append("1 presjedanje")
                else -> append("$transferCount presjedanja")
            }
            val totalWalk = (walkToFirst.distanceMeters +
                transfers.sumOf { it.walkingLeg.distanceMeters } +
                walkFromLast.distanceMeters).roundToInt()
            append(" · ukupno pješačenja ${totalWalk} m")
            if (legs.all { it.arrival.etaStatus == EtaStatus.LIVE_ETA }) {
                append(" · svjež GPS ETA")
            } else if (legs.any { it.arrival.isPlannedDeparture }) {
                append(" · planirani polazak (red vožnje 2026)")
            } else if (legs.any { it.arrival.source == EtaSource.UNAVAILABLE }) {
                append(" · bez potpunog ETA")
            }
            if (transfers.any { it.isTimedCatchable == false }) {
                append(" · rizik propuštanja presjedanja")
            }
        }

        return JourneyRankingBreakdown(
            walkOriginCost = walkOriginCost,
            waitFirstCost = waitFirstCost,
            rideCost = rideCost,
            transferWalkCost = transferWalkCost,
            transferWaitCost = transferWaitCost,
            walkDestinationCost = walkDestinationCost,
            transferPenalty = transferPenalty,
            reliabilityPenalty = reliabilityPenalty,
            totalCost = totalCost,
            rankingReason = reason,
            transferRiskPenalty = transferRiskPenalty,
            walkQualityPenalty = walkQualityPenalty,
            gpsReliabilityPenalty = gpsReliabilityPenalty,
        )
    }

    /**
     * Deduplicates near-identical paths, ensures INVALID options never beat valid ones,
     * filters out unjustified 2-transfer options, and assigns accurate independent category badges.
     */
    fun selectBestDistinctOptions(
        candidates: List<JourneyOption>,
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<JourneyOption> {
        if (candidates.isEmpty()) return emptyList()

        // 1. Deduplicate exact/near-identical line sequences + transfer hub names
        val deduped = LinkedHashMap<String, JourneyOption>()
        val validityFirst = candidates.sortedWith { a, b -> compareValidityAndScore(a, b) }
        validityFirst.forEach { opt ->
            val key = buildSignatureKey(opt)
            val existing = deduped[key]
            if (existing == null || compareValidityAndScore(opt, existing) < 0) {
                deduped[key] = opt
            }
        }

        val unique = deduped.values.sortedWith { a, b -> compareValidityAndScore(a, b) }
        if (unique.isEmpty()) return emptyList()

        // Never let INVALID options pollute results when ANY non-invalid option exists
        val nonInvalid = unique.filter { it.reliability != DataReliability.INVALID }
        val validPoolBase = if (nonInvalid.isNotEmpty()) nonInvalid else unique

        // 2. Transfer discipline:
        //    - Never force a 1-transfer option ahead of a good direct line unless meaningfully better
        //    - Only keep 2-transfer options if no 0/1-transfer option exists OR they save significant cost
        val bestDirect = validPoolBase.firstOrNull { it.transferCount == 0 }
        val bestOneTransfer = validPoolBase.firstOrNull { it.transferCount == 1 }
        val filtered = validPoolBase.filter { opt ->
            when (opt.transferCount) {
                0 -> true
                1 -> {
                    if (bestDirect == null) true
                    else opt.practicalityScore <= bestDirect.practicalityScore + MAX_ONE_TX_OVER_DIRECT_MARGIN
                }
                2 -> {
                    val baseline = bestDirect ?: bestOneTransfer
                    if (baseline == null) true
                    else opt.practicalityScore < baseline.practicalityScore - MIN_TWO_TX_SAVING_REQUIRED
                }
                else -> false
            }
        }

        val pool = if (filtered.isNotEmpty()) filtered else validPoolBase.take(1)

        // 3. Re-rank preserving validity, confirmed direction, AND direct-line preference on negligible differences
        val sortedPool = pool.sortedWith { a, b ->
            val aInvalid = a.reliability == DataReliability.INVALID
            val bInvalid = b.reliability == DataReliability.INVALID
            if (aInvalid != bInvalid) return@sortedWith if (aInvalid) 1 else -1

            if (a.isDirectionAmbiguous != b.isDirectionAmbiguous) {
                return@sortedWith if (a.isDirectionAmbiguous) 1 else -1
            }

            val scoreDiff = a.practicalityScore - b.practicalityScore
            if (a.transferCount == 0 && b.transferCount > 0 && scoreDiff < DIRECT_TIE_MARGIN) {
                -1
            } else if (b.transferCount == 0 && a.transferCount > 0 && -scoreDiff < DIRECT_TIE_MARGIN) {
                1
            } else {
                scoreDiff.compareTo(0.0)
            }
        }

        // 4. Independent category winners (ties allowed!)
        val recommended = sortedPool.first()

        // FASTEST: strictly ONLY among options whose totalDurationMinutes is genuinely KNOWN
        val knownDurationOptions = sortedPool.filter { it.totalDurationMinutes != null }
        val minKnownDuration = knownDurationOptions.minOfOrNull { it.totalDurationMinutes!! }
        val fastestIds = if (minKnownDuration != null) {
            knownDurationOptions.filter { it.totalDurationMinutes == minKnownDuration }.map { it.id }.toSet()
        } else {
            emptySet()
        }

        // LEAST_WALKING: minimum total walking distance (ties within 5 m)
        val minWalk = sortedPool.minOf { it.totalWalkDistanceMeters }
        val leastWalkIds = sortedPool
            .filter { abs(it.totalWalkDistanceMeters - minWalk) <= WALK_TIE_EPSILON_M }
            .map { it.id }
            .toSet()

        // FEWEST_TRANSFERS: minimum transfer count (ties allowed)
        val minTransfers = sortedPool.minOf { it.transferCount }
        val fewestTxIds = sortedPool
            .filter { it.transferCount == minTransfers }
            .map { it.id }
            .toSet()

        // 5. Pick top distinct options ensuring distinct category leaders are represented
        val pickedIds = LinkedHashSet<String>()
        val selected = ArrayList<JourneyOption>()
        fun tryPick(opt: JourneyOption?) {
            if (opt != null && selected.size < maxResults && pickedIds.add(opt.id)) {
                selected.add(opt)
            }
        }

        tryPick(recommended)
        tryPick(sortedPool.firstOrNull { it.id in fastestIds })
        tryPick(sortedPool.firstOrNull { it.id in leastWalkIds })
        tryPick(sortedPool.firstOrNull { it.id in fewestTxIds })
        sortedPool.forEach { tryPick(it) }

        return selected.map { opt ->
            val badges = buildList {
                if (opt.id == recommended.id) add(JourneyCategoryBadge.RECOMMENDED)
                if (opt.id in fastestIds) add(JourneyCategoryBadge.FASTEST)
                if (opt.id in leastWalkIds) add(JourneyCategoryBadge.LEAST_WALKING)
                if (opt.id in fewestTxIds) add(JourneyCategoryBadge.FEWEST_TRANSFERS)
            }
            val updatedReason = buildString {
                opt.scoringBreakdown?.rankingReason?.let { append(it) }
                if (opt.id == recommended.id) {
                    append(if (bestDirect != null && opt.transferCount == 0) " · Najbolji balans (direktna)" else " · Najbolji balans")
                }
                if (opt.id in fastestIds) append(" · Najbrže")
                if (opt.id in leastWalkIds) append(" · Najmanje pješačenja")
                if (opt.id in fewestTxIds) append(" · Najmanje presjedanja")
            }
            opt.copy(
                isRecommended = opt.id == recommended.id,
                categoryBadges = badges,
                scoringBreakdown = opt.scoringBreakdown?.copy(rankingReason = updatedReason),
            )
        }
    }

    private fun compareValidityAndScore(a: JourneyOption, b: JourneyOption): Int {
        val aInvalid = a.reliability == DataReliability.INVALID
        val bInvalid = b.reliability == DataReliability.INVALID
        if (aInvalid != bInvalid) return if (aInvalid) 1 else -1
        if (a.isDirectionAmbiguous != b.isDirectionAmbiguous) {
            return if (a.isDirectionAmbiguous) 1 else -1
        }
        return a.practicalityScore.compareTo(b.practicalityScore)
    }

    private fun buildSignatureKey(opt: JourneyOption): String {
        val lineSeq = opt.lineSequenceLabel
        val txBucket = opt.transfers.joinToString(",") {
            "${it.fromStop.name.lowercase().trim()}->${it.toStop.name.lowercase().trim()}"
        }
        return "$lineSeq|$txBucket"
    }

    companion object {
        private const val DEFAULT_MAX_RESULTS = 3
        private const val WALK_TIE_EPSILON_M = 5.0

        private const val WEIGHT_WALK_ORIGIN_PER_M = 1.85
        private const val WEIGHT_WALK_DEST_PER_M = 1.55
        private const val WEIGHT_TRANSFER_WALK_PER_M = 1.85
        private const val WEIGHT_FIRST_WAIT_PER_MIN = 45.0
        private const val WEIGHT_TRANSFER_WAIT_PER_MIN = 55.0
        private const val WEIGHT_RIDE_PER_M = 0.14

        private const val NEUTRAL_UNKNOWN_WAIT_MIN = 10
        private const val NEUTRAL_TRANSFER_WAIT_MIN = 8
        private const val PLANNED_DEPARTURE_WAIT_FACTOR = 0.75
        private const val FALLBACK_RIDE_DISTANCE_M = 2500.0

        private const val PENALTY_ONE_TRANSFER = 520.0
        private const val PENALTY_TWO_TRANSFERS = 1450.0
        private const val PENALTY_EXTRA_TRANSFER = 900.0
        private const val EXCEEDED_TRANSFER_WALK_PENALTY = 420.0
        private const val MAJOR_ROAD_CROSS_PENALTY = 110.0
        private const val PENALTY_UNCATCHABLE_TRANSFER = 800.0
        private const val PENALTY_UNCONFIRMED_WALK = 95.0
        private const val PENALTY_UNCONFIRMED_TRANSFER_WALK = 180.0

        private const val BONUS_VERIFIED_DIRECTION = -180.0
        private const val PENALTY_UNVERIFIED_DIRECTION = 240.0
        private const val PENALTY_INCOMPLETE_ROUTE = 85.0
        private const val PENALTY_AMBIGUOUS_ROUTE = 350.0
        private const val PENALTY_INVALID_ROUTE = 5000.0

        private const val BONUS_LIVE_GPS = -110.0
        private const val BONUS_OFFICIAL_SCHEDULE = -70.0
        private const val PENALTY_UNAVAILABLE_ETA = 60.0
        private const val PENALTY_STALE_GPS = 180.0

        private const val DIRECT_TIE_MARGIN = 220.0
        private const val MAX_ONE_TX_OVER_DIRECT_MARGIN = 900.0
        private const val MIN_TWO_TX_SAVING_REQUIRED = 350.0
    }
}
