package com.example.service

import android.content.Context
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DepartureReviewStatus
import com.example.data.model.ExplicitVehicleDepartureLink
import com.example.data.model.GeoCoord
import com.example.data.model.PlannedDepartureRef
import com.example.data.model.ScheduleDate
import com.example.data.model.ScheduleDateTime
import com.example.data.model.ScheduleDeparture
import com.example.data.model.ScheduleDirection
import com.example.data.model.ScheduleDocument
import com.example.data.model.ScheduleLine
import com.example.data.model.ScheduleMappingStatus
import com.example.data.model.ScheduleRegime
import com.example.data.model.ScheduleValidationStats
import com.example.data.model.ScheduleValidity
import com.example.data.model.ScheduleValidityStatus
import com.example.data.model.ScheduleVersionConflict
import com.example.data.model.SchoolBreakPeriod
import com.example.data.model.ServiceDayType
import com.example.data.model.TerminalGpsMatchStatus
import com.example.data.model.TerminalScheduleSummary
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Loads the official 2026 Banja Luka timetable JSON asset from `assets/schedules/`.
 *
 * Strict separation invariant:
 * - Schedule data NEVER creates fake GPS vehicles, NEVER marks a bus as LIVE,
 *   and NEVER fabricates an intermediate-stop ETA (terminal departure times are
 *   always clearly distinguished from live arrivals at intermediate stops).
 * - Active app flow uses ONLY the 2026 schedule (`bl_schedule_2026_unverified_24lines.json`).
 *   Legacy 2025 assets are excluded unless `includeArchiveDocs = true` is passed by archive tests.
 * - Uses API-24-safe [ScheduleDate]/[ScheduleDateTime] backed by `java.util.Calendar`
 *   in `Europe/Sarajevo`.
 */
class ScheduleService(
    private val context: Context? = null,
    private val assetFolder: String = DEFAULT_ASSET_FOLDER,
    private val timeZone: TimeZone = BANJA_LUKA_TIME_ZONE,
    private val catalogAppLineIds: Set<String> = DEFAULT_BL_CATALOG_IDS,
    preloadedDocuments: List<ScheduleDocument>? = null,
    private val includeArchiveDocs: Boolean = false,
) {
    private val documentsLock = Any()
    private var cachedDocuments: List<ScheduleDocument>? = preloadedDocuments

    fun getDocuments(): List<ScheduleDocument> {
        cachedDocuments?.let { return it }
        synchronized(documentsLock) {
            cachedDocuments?.let { return it }
            val loaded = loadDocumentsFromAssets()
            cachedDocuments = loaded
            return loaded
        }
    }

    fun getDocumentsSorted(
        queryDate: ScheduleDate = ScheduleDateTime.now(timeZone).date,
    ): List<ScheduleDocument> = getDocuments().sortedWith(
        compareByDescending<ScheduleDocument> {
            it.validity.evaluateAt(queryDate) == ScheduleValidityStatus.VALID
        }.thenByDescending {
            is2026Document(it)
        }.thenByDescending {
            ScheduleDate.parse(it.validity.validUntil) != null
        }.thenByDescending {
            it.validity.validUntil
        }.thenByDescending {
            it.validity.validFrom
        }
    )

    fun getActiveDocument(
        queryDate: ScheduleDate = ScheduleDateTime.now(timeZone).date,
    ): ScheduleDocument? {
        val docs = getDocuments()
        if (docs.isEmpty()) return null
        val valid = docs
            .filter { it.validity.evaluateAt(queryDate) == ScheduleValidityStatus.VALID }
            .maxByOrNull { it.validity.validFrom }
        if (valid != null) return valid
        val doc2026 = docs.firstOrNull { is2026Document(it) }
        if (doc2026 != null && !includeArchiveDocs) return doc2026
        val datedFallback = docs
            .filter { ScheduleDate.parse(it.validity.validUntil) != null }
            .filter { !it.validity.isFutureAt(queryDate) }
            .maxByOrNull { it.validity.validUntil }
        if (datedFallback != null && includeArchiveDocs) return datedFallback
        return doc2026 ?: datedFallback ?: docs.maxByOrNull { it.validity.validUntil }
    }

    /**
     * Detects overlapping VALID schedule versions covering the same line and direction.
     * Never silently picks one version when two VALID documents overlap.
     */
    fun detectVersionConflicts(
        docs: List<ScheduleDocument> = getDocuments(),
    ): List<ScheduleVersionConflict> {
        val validDocs = docs.filter {
            it.validity.status == ScheduleValidityStatus.VALID &&
                ScheduleDate.parse(it.validity.validFrom) != null &&
                ScheduleDate.parse(it.validity.validUntil) != null
        }
        val conflicts = mutableListOf<ScheduleVersionConflict>()
        for (i in validDocs.indices) {
            for (j in i + 1 until validDocs.size) {
                val a = validDocs[i]
                val b = validDocs[j]
                val fromA = ScheduleDate.parse(a.validity.validFrom)!!
                val untilA = ScheduleDate.parse(a.validity.validUntil)!!
                val fromB = ScheduleDate.parse(b.validity.validFrom)!!
                val untilB = ScheduleDate.parse(b.validity.validUntil)!!
                val overlapStart = if (fromA > fromB) fromA else fromB
                val overlapEnd = if (untilA < untilB) untilA else untilB
                if (overlapStart <= overlapEnd) {
                    val lineKeyByDirA = a.directions.associate { dir ->
                        val line = a.lines.firstOrNull { it.scheduleLineId == dir.scheduleLineId }
                        dir.directionId to (line?.appLineId ?: dir.scheduleLineId)
                    }
                    val dirsB = b.directions.map { it.directionId }.toSet()
                    val sharedDirs = lineKeyByDirA.keys.intersect(dirsB).sorted()
                    sharedDirs.forEach { dirId ->
                        conflicts.add(
                            ScheduleVersionConflict(
                                lineKey = lineKeyByDirA[dirId] ?: dirId,
                                directionId = dirId,
                                versionA = a.validity.scheduleVersion,
                                versionB = b.validity.scheduleVersion,
                                overlapFrom = overlapStart.toIsoString(),
                                overlapUntil = overlapEnd.toIsoString(),
                            )
                        )
                    }
                }
            }
        }
        return conflicts
    }

    fun hasReducedRegime(doc: ScheduleDocument?): Boolean =
        doc?.departures?.any { it.regime == ScheduleRegime.REDUCED } == true

    fun getValidityStatus(
        doc: ScheduleDocument,
        queryDate: ScheduleDate = ScheduleDateTime.now(timeZone).date,
    ): ScheduleValidityStatus = doc.validity.evaluateAt(queryDate)

    fun resolveDayType(date: ScheduleDate): ServiceDayType = when (date.dayOfWeek(timeZone)) {
        Calendar.SATURDAY -> ServiceDayType.SATURDAY
        Calendar.SUNDAY -> ServiceDayType.SUNDAY_HOLIDAY
        else -> ServiceDayType.WORKDAY
    }

    /**
     * Resolves REGULAR vs REDUCED regime strictly from explicit user override or a confirmed
     * school-break calendar. When no school-break calendar is loaded, NEVER guesses REDUCED.
     */
    fun resolveRegime(
        date: ScheduleDate,
        doc: ScheduleDocument? = null,
        regimeOverride: ScheduleRegime? = null,
    ): ScheduleRegime {
        if (regimeOverride != null) return regimeOverride
        if (doc?.hasSchoolBreakCalendar == true && doc.schoolBreakPeriods.any { it.contains(date) }) {
            return ScheduleRegime.REDUCED
        }
        return ScheduleRegime.REGULAR
    }

    /**
     * Validates a PDF→app catalog mapping strictly. Rejects unknown IDs, number mismatches,
     * and unverified/suburban lines so they never leak into the planner.
     */
    fun validateMapping(
        line: ScheduleLine,
        validCatalogIds: Set<String> = catalogAppLineIds,
    ): ScheduleLine {
        val appId = line.appLineId?.trim()?.uppercase()
        val lineNum = line.lineNumber?.trim()?.uppercase()
        if (line.mappingStatus == ScheduleMappingStatus.UNMAPPED || appId.isNullOrBlank()) {
            return line.copy(
                appLineId = null,
                mappingStatus = ScheduleMappingStatus.UNMAPPED,
            )
        }
        val inCatalog = appId in validCatalogIds
        val numberMatches = lineNum != null && lineNum == appId
        if (!inCatalog || !numberMatches) {
            return line.copy(
                appLineId = null,
                mappingStatus = ScheduleMappingStatus.UNMAPPED,
                mappingNote = buildString {
                    if (!line.mappingNote.isNullOrBlank()) append(line.mappingNote).append(" | ")
                    append("Odbijeno nepouzdano mapiranje: PDF='$lineNum' → appLineId='$appId'.")
                },
            )
        }
        return line
    }

    fun getAllLines(doc: ScheduleDocument? = getActiveDocument()): List<ScheduleLine> =
        doc?.lines.orEmpty().map { validateMapping(it) }

    fun getMappedLines(doc: ScheduleDocument? = getActiveDocument()): List<ScheduleLine> =
        getAllLines(doc).filter { it.isUsableInCatalog }

    fun getUnmappedLines(doc: ScheduleDocument? = getActiveDocument()): List<ScheduleLine> =
        getAllLines(doc).filter { it.mappingStatus == ScheduleMappingStatus.UNMAPPED }

    fun getNeedsReviewMappingLines(doc: ScheduleDocument? = getActiveDocument()): List<ScheduleLine> =
        getAllLines(doc).filter { it.mappingStatus == ScheduleMappingStatus.NEEDS_REVIEW }

    fun getDirectionsForLine(
        scheduleLineId: String,
        doc: ScheduleDocument? = getActiveDocument(),
    ): List<ScheduleDirection> =
        doc?.directions.orEmpty().filter { it.scheduleLineId == scheduleLineId }

    fun findLineByAppLineId(
        appLineId: String,
        includeNeedsReview: Boolean = true,
        doc: ScheduleDocument? = getActiveDocument(),
    ): ScheduleLine? {
        val normalized = appLineId.trim().uppercase()
        return getAllLines(doc).firstOrNull { line ->
            val matches = line.appLineId?.trim()?.uppercase() == normalized
            if (!matches) return@firstOrNull false
            if (includeNeedsReview) {
                line.mappingStatus == ScheduleMappingStatus.MAPPED ||
                    line.mappingStatus == ScheduleMappingStatus.NEEDS_REVIEW
            } else {
                line.mappingStatus == ScheduleMappingStatus.MAPPED
            }
        }
    }

    fun getTerminalSummariesForAppLine(
        appLineId: String,
        now: ScheduleDateTime = ScheduleDateTime.now(timeZone),
        dayTypeOverride: ServiceDayType? = null,
        liveVehicles: List<BusVehicle> = emptyList(),
        staleTrackerIds: Set<String> = emptySet(),
        explicitLinks: List<ExplicitVehicleDepartureLink> = emptyList(),
        doc: ScheduleDocument? = getActiveDocument(now.date),
        regime: ScheduleRegime? = null,
    ): List<TerminalScheduleSummary> {
        if (doc == null) return emptyList()
        val line = findLineByAppLineId(appLineId, includeNeedsReview = true, doc = doc) ?: return emptyList()
        return getTerminalSummariesForScheduleLine(
            scheduleLine = line,
            now = now,
            dayTypeOverride = dayTypeOverride,
            liveVehicles = liveVehicles,
            staleTrackerIds = staleTrackerIds,
            explicitLinks = explicitLinks,
            doc = doc,
            regime = regime,
        )
    }

    fun getTerminalSummariesForScheduleLine(
        scheduleLine: ScheduleLine,
        now: ScheduleDateTime = ScheduleDateTime.now(timeZone),
        dayTypeOverride: ServiceDayType? = null,
        liveVehicles: List<BusVehicle> = emptyList(),
        staleTrackerIds: Set<String> = emptySet(),
        explicitLinks: List<ExplicitVehicleDepartureLink> = emptyList(),
        doc: ScheduleDocument? = getActiveDocument(now.date),
        regime: ScheduleRegime? = null,
    ): List<TerminalScheduleSummary> {
        if (doc == null) return emptyList()
        val directions = getDirectionsForLine(scheduleLine.scheduleLineId, doc)
        return directions.map { direction ->
            buildTerminalSummary(
                doc = doc,
                scheduleLine = scheduleLine,
                direction = direction,
                now = now,
                dayTypeOverride = dayTypeOverride,
                liveVehicles = liveVehicles,
                staleTrackerIds = staleTrackerIds,
                explicitLinks = explicitLinks,
                regime = regime,
            )
        }
    }

    fun buildTerminalSummary(
        doc: ScheduleDocument,
        scheduleLine: ScheduleLine,
        direction: ScheduleDirection,
        now: ScheduleDateTime,
        dayTypeOverride: ServiceDayType? = null,
        liveVehicles: List<BusVehicle> = emptyList(),
        staleTrackerIds: Set<String> = emptySet(),
        explicitLinks: List<ExplicitVehicleDepartureLink> = emptyList(),
        regime: ScheduleRegime? = null,
    ): TerminalScheduleSummary {
        val today = now.date
        val effectiveDayType = dayTypeOverride ?: resolveDayType(today)
        val validityStatus = doc.validity.evaluateAt(today)

        val allDirDepartures = doc.departures.filter { it.directionId == direction.directionId }
        val hasReduced = allDirDepartures.any { it.regime == ScheduleRegime.REDUCED }
        val resolvedRegime = resolveRegime(today, doc, regime)
        val effectiveRegime = if (hasReduced) resolvedRegime else ScheduleRegime.REGULAR
        val departuresForDay = filterDeparturesForDay(allDirDepartures, effectiveDayType, effectiveRegime)
        val operatesOnDay = effectiveDayType !in direction.nonOperatingDays && departuresForDay.isNotEmpty()
        val nonOperatingReason = if (!operatesOnDay) {
            when (effectiveDayType) {
                ServiceDayType.SUNDAY_HOLIDAY -> "Linija ne saobraća nedjeljom i praznikom."
                ServiceDayType.SATURDAY -> "Linija ne saobraća subotom."
                else -> "Nema evidentiranih polazaka za odabrani dan."
            }
        } else null

        val lastPlanned = if (dayTypeOverride == null) {
            findLastPlannedDeparture(allDirDepartures, direction, now, effectiveRegime)
        } else null

        val nextPlanned = if (dayTypeOverride == null) {
            findNextPlannedDeparture(allDirDepartures, direction, now, effectiveRegime)
        } else {
            departuresForDay
                .filter { it.isTimeUsableForCountdown }
                .minByOrNull { it.departureMinutes!! }
                ?.let { dep ->
                    val mins = dep.departureMinutes!!
                    val dt = ScheduleDateTime(today, mins / 60, mins % 60, 0, timeZone.id)
                    PlannedDepartureRef(dep, today, dt, now.minutesUntil(dt))
                }
        }

        val gpsMatch = matchGpsStatus(
            appLineId = scheduleLine.appLineId,
            directionId = direction.directionId,
            nextPlannedDepartureId = nextPlanned?.departure?.departureId,
            lastPlannedDepartureId = lastPlanned?.departure?.departureId,
            liveVehicles = liveVehicles,
            staleTrackerIds = staleTrackerIds,
            explicitLinks = explicitLinks,
        )

        val needsReviewCount = departuresForDay.count { it.reviewStatus == DepartureReviewStatus.NEEDS_REVIEW }
        val resolvedExplanations = linkedMapOf<String, String>()
        departuresForDay.forEach { dep ->
            val code = dep.specialCode?.trim().orEmpty()
            if (code.isNotEmpty() && code !in resolvedExplanations) {
                resolveSpecialCodeExplanation(scheduleLine.appLineId, code)?.let { explanation ->
                    resolvedExplanations[code] = explanation
                }
            }
        }
        val hasUninterpretedCodes = departuresForDay.any {
            val code = it.specialCode?.trim().orEmpty()
            code.isNotEmpty() && !isCodeInterpreted(scheduleLine.appLineId, code)
        }

        val combinedNotes = buildList {
            if (!scheduleLine.mappingNote.isNullOrBlank()) add(scheduleLine.mappingNote)
            addAll(scheduleLine.lineNotes)
            addAll(direction.notes)
        }.distinct()

        return TerminalScheduleSummary(
            scheduleLine = scheduleLine,
            direction = direction,
            evaluatedAt = now,
            effectiveDayType = effectiveDayType,
            isDayTypeOverride = dayTypeOverride != null,
            isHolidayUnconfirmed = !doc.hasHolidayCalendar,
            operatesOnDay = operatesOnDay,
            nonOperatingReason = nonOperatingReason,
            validityStatus = validityStatus,
            validFrom = doc.validity.validFrom,
            validUntil = doc.validity.validUntil,
            sourceDocument = doc.validity.sourceDocument,
            lastPlannedDeparture = lastPlanned,
            nextPlannedDeparture = nextPlanned,
            minutesUntilNext = if (dayTypeOverride == null) nextPlanned?.minutesFromNow else null,
            gpsStatus = gpsMatch.status,
            gpsStatusMessage = gpsMatch.message,
            confirmedTrackerId = gpsMatch.confirmedTrackerId,
            unlinkedLiveVehicleCount = gpsMatch.unlinkedLiveCount,
            staleVehicleCount = gpsMatch.staleCount,
            departuresForDay = departuresForDay,
            needsReviewCount = needsReviewCount,
            hasUninterpretedCodes = hasUninterpretedCodes,
            notes = combinedNotes,
            regime = effectiveRegime,
            hasReducedRegime = hasReduced,
            isRegimeOverride = regime != null && hasReduced,
            isRegimeUnconfirmed = hasReduced && !doc.hasSchoolBreakCalendar,
            resolvedCodeExplanations = resolvedExplanations,
        )
    }

    private fun findLastPlannedDeparture(
        allDirDepartures: List<ScheduleDeparture>,
        direction: ScheduleDirection,
        now: ScheduleDateTime,
        regime: ScheduleRegime = ScheduleRegime.REGULAR,
    ): PlannedDepartureRef? {
        for (dayOffset in 0 downTo -2) {
            val date = now.date.plusDays(dayOffset, timeZone)
            val dayType = resolveDayType(date)
            if (dayType in direction.nonOperatingDays) continue
            val candidates = filterDeparturesForDay(allDirDepartures, dayType, regime)
                .filter { it.isTimeUsableForCountdown }
                .mapNotNull { dep ->
                    val mins = dep.departureMinutes ?: return@mapNotNull null
                    val dt = ScheduleDateTime(date, mins / 60, mins % 60, 0, timeZone.id)
                    if (dt <= now) {
                        PlannedDepartureRef(dep, date, dt, now.minutesUntil(dt))
                    } else null
                }
            if (candidates.isNotEmpty()) {
                return candidates.maxByOrNull { it.departureDateTime }
            }
        }
        return null
    }

    private fun findNextPlannedDeparture(
        allDirDepartures: List<ScheduleDeparture>,
        direction: ScheduleDirection,
        now: ScheduleDateTime,
        regime: ScheduleRegime = ScheduleRegime.REGULAR,
    ): PlannedDepartureRef? {
        for (dayOffset in 0..7) {
            val date = now.date.plusDays(dayOffset, timeZone)
            val dayType = resolveDayType(date)
            if (dayType in direction.nonOperatingDays) continue
            val candidates = filterDeparturesForDay(allDirDepartures, dayType, regime)
                .filter { it.isTimeUsableForCountdown }
                .mapNotNull { dep ->
                    val mins = dep.departureMinutes ?: return@mapNotNull null
                    val dt = ScheduleDateTime(date, mins / 60, mins % 60, 0, timeZone.id)
                    if (dt > now) {
                        PlannedDepartureRef(dep, date, dt, now.minutesUntil(dt))
                    } else null
                }
            if (candidates.isNotEmpty()) {
                return candidates.minByOrNull { it.departureDateTime }
            }
        }
        return null
    }

    private fun filterDeparturesForDay(
        departures: List<ScheduleDeparture>,
        dayType: ServiceDayType,
        regime: ScheduleRegime = ScheduleRegime.REGULAR,
    ): List<ScheduleDeparture> {
        val byRegime = departures.filter { it.regime == regime }
        val exact = byRegime.filter { it.serviceDayType == dayType }
        val everyDay = byRegime.filter { it.serviceDayType == ServiceDayType.EVERY_DAY }
        val merged = (exact + everyDay).distinctBy { it.departureId }
        return merged.sortedWith(
            compareBy<ScheduleDeparture> { it.departureMinutes ?: Int.MAX_VALUE }
                .thenBy { it.rawTime }
        )
    }

    data class GpsMatchOutcome(
        val status: TerminalGpsMatchStatus,
        val message: String,
        val confirmedTrackerId: String? = null,
        val unlinkedLiveCount: Int = 0,
        val staleCount: Int = 0,
    )

    fun matchGpsStatus(
        appLineId: String?,
        directionId: String,
        nextPlannedDepartureId: String?,
        lastPlannedDepartureId: String?,
        liveVehicles: List<BusVehicle>,
        staleTrackerIds: Set<String>,
        explicitLinks: List<ExplicitVehicleDepartureLink>,
    ): GpsMatchOutcome {
        if (appLineId.isNullOrBlank()) {
            return GpsMatchOutcome(
                status = TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS,
                message = TerminalScheduleSummary.GPS_UNCONFIRMED_TEXT,
            )
        }
        val normLine = appLineId.trim().uppercase()
        val lineVehicles = liveVehicles.filter { it.line.trim().uppercase() == normLine && it.trackerId.isNotBlank() }
        val freshVehicles = lineVehicles.filter { it.trackerId !in staleTrackerIds }
        val staleCount = lineVehicles.size - freshVehicles.size

        val confirmedLink = explicitLinks.firstOrNull { link ->
            link.lineCode.trim().uppercase() == normLine &&
                link.directionId == directionId &&
                (link.departureId == nextPlannedDepartureId || link.departureId == lastPlannedDepartureId) &&
                freshVehicles.any { v -> v.trackerId == link.trackerId }
        }
        if (confirmedLink != null) {
            return GpsMatchOutcome(
                status = TerminalGpsMatchStatus.GPS_CONFIRMED,
                message = "Kretanje potvrđeno GPS-om (vozilo ${confirmedLink.trackerId}).",
                confirmedTrackerId = confirmedLink.trackerId,
                unlinkedLiveCount = (freshVehicles.size - 1).coerceAtLeast(0),
                staleCount = staleCount,
            )
        }

        if (freshVehicles.isNotEmpty()) {
            return GpsMatchOutcome(
                status = TerminalGpsMatchStatus.GPS_UNLINKED_VEHICLES,
                message = "${TerminalScheduleSummary.GPS_UNLINKED_PREFIX} (aktivno: ${freshVehicles.size})",
                unlinkedLiveCount = freshVehicles.size,
                staleCount = staleCount,
            )
        }

        if (staleCount > 0) {
            return GpsMatchOutcome(
                status = TerminalGpsMatchStatus.GPS_STALE_ONLY,
                message = TerminalScheduleSummary.GPS_STALE_TEXT,
                staleCount = staleCount,
            )
        }

        return GpsMatchOutcome(
            status = TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS,
            message = TerminalScheduleSummary.GPS_UNCONFIRMED_TEXT,
        )
    }

    /** Explicit guard: schedule data can NEVER provide an intermediate-stop ETA without GPS history. */
    fun getIntermediateStopEtaFromSchedule(@Suppress("UNUSED_PARAMETER") stopId: String): Int? = null

    /**
     * Explicit guard: estimates travel time from terminal to intermediate stop ONLY if verified
     * GPS history is available. Currently returns null rather than fabricating arrival times.
     */
    fun estimateTerminalToStopMinutes(
        @Suppress("UNUSED_PARAMETER") appLineId: String,
        @Suppress("UNUSED_PARAMETER") originTerminalName: String,
        @Suppress("UNUSED_PARAMETER") targetStop: BusStop,
    ): Int? = null

    /**
     * Result of looking up the next 2026 scheduled departure from an origin terminal
     * for a specific line and travel direction.
     *
     * [estimatedIntermediateStopEtaMinutes] is strictly `null` unless backed by verified GPS history.
     */
    data class TerminalDepartureLookup(
        val direction: ScheduleDirection,
        val departure: ScheduleDeparture,
        val serviceDate: ScheduleDate,
        val departureDateTime: ScheduleDateTime,
        val minutesUntilDeparture: Long,
        val originTerminalName: String,
        val destinationTerminalName: String,
        val formattedTime: String,
        val serviceDayType: ServiceDayType,
        val regime: ScheduleRegime,
        val specialCode: String?,
        val codeExplanation: String?,
        val isUpcoming: Boolean,
        val isSameDay: Boolean,
        val isRegimeUnconfirmed: Boolean,
        val isHolidayUnconfirmed: Boolean,
        val estimatedIntermediateStopEtaMinutes: Int? = null,
    )

    /**
     * Finds the next planned 2026 departure from the origin terminal matching the travel direction
     * serving [targetStop] (and moving toward [onwardCoord] when supplied).
     */
    fun findNextDepartureForDirection(
        appLineId: String,
        route: BusRoute? = null,
        targetStop: BusStop? = null,
        onwardCoord: GeoCoord? = null,
        now: ScheduleDateTime = ScheduleDateTime.now(timeZone),
        regimeOverride: ScheduleRegime? = null,
        preferTerminusName: String? = null,
        doc: ScheduleDocument? = getActiveDocument(now.date),
    ): TerminalDepartureLookup? {
        if (doc == null) return null
        val line = findLineByAppLineId(appLineId, includeNeedsReview = true, doc = doc) ?: return null
        val directions = getDirectionsForLine(line.scheduleLineId, doc)
        if (directions.isEmpty()) return null

        val chosenDirection = resolveBestDirection(
            directions = directions,
            route = route,
            targetStop = targetStop,
            onwardCoord = onwardCoord,
            preferTerminusName = preferTerminusName,
        ) ?: return null

        val allDirDepartures = doc.departures.filter { it.directionId == chosenDirection.directionId }
        if (allDirDepartures.isEmpty()) return null
        val hasReduced = allDirDepartures.any { it.regime == ScheduleRegime.REDUCED }
        val resolvedRegime = resolveRegime(now.date, doc, regimeOverride)
        val effectiveRegime = if (hasReduced) resolvedRegime else ScheduleRegime.REGULAR

        val nextRef = findNextPlannedDeparture(allDirDepartures, chosenDirection, now, effectiveRegime)
            ?: return null
        val dep = nextRef.departure
        val code = dep.specialCode?.trim()?.takeIf { it.isNotEmpty() }
        val codeExp = code?.let { resolveSpecialCodeExplanation(line.appLineId, it) }

        return TerminalDepartureLookup(
            direction = chosenDirection,
            departure = dep,
            serviceDate = nextRef.serviceDate,
            departureDateTime = nextRef.departureDateTime,
            minutesUntilDeparture = nextRef.minutesFromNow,
            originTerminalName = chosenDirection.originTerminalName,
            destinationTerminalName = chosenDirection.destinationTerminalName,
            formattedTime = dep.formattedTime,
            serviceDayType = dep.serviceDayType,
            regime = effectiveRegime,
            specialCode = code,
            codeExplanation = codeExp,
            isUpcoming = nextRef.minutesFromNow >= 0,
            isSameDay = nextRef.serviceDate == now.date,
            isRegimeUnconfirmed = hasReduced && !doc.hasSchoolBreakCalendar,
            isHolidayUnconfirmed = !doc.hasHolidayCalendar,
            estimatedIntermediateStopEtaMinutes = null,
        )
    }

    /**
     * Finds the next planned 2026 departure leaving the specified [terminusName] on [appLineId].
     * Returns null if no 2026 direction actually originates from a matching terminus name.
     */
    fun findNextDepartureFromTerminus(
        appLineId: String,
        terminusName: String,
        route: BusRoute? = null,
        targetStop: BusStop? = null,
        onwardCoord: GeoCoord? = null,
        now: ScheduleDateTime = ScheduleDateTime.now(timeZone),
        regimeOverride: ScheduleRegime? = null,
        doc: ScheduleDocument? = getActiveDocument(now.date),
    ): TerminalDepartureLookup? {
        if (doc == null || terminusName.isBlank()) return null
        val line = findLineByAppLineId(appLineId, includeNeedsReview = true, doc = doc) ?: return null
        val directions = getDirectionsForLine(line.scheduleLineId, doc)
        if (directions.isEmpty()) return null

        val normTarget = normalizeName(terminusName)
        val matched = directions.filter { dir ->
            namesLikelyMatch(normalizeName(dir.originTerminalName), normTarget)
        }
        val pool = if (matched.isNotEmpty()) matched else return null
        val chosen = if (pool.size == 1) {
            pool.first()
        } else {
            resolveBestDirection(
                directions = pool,
                route = route,
                targetStop = targetStop,
                onwardCoord = onwardCoord,
                preferTerminusName = terminusName,
            ) ?: pool.first()
        }
        val allDirDepartures = doc.departures.filter { it.directionId == chosen.directionId }
        if (allDirDepartures.isEmpty()) return null
        val hasReduced = allDirDepartures.any { it.regime == ScheduleRegime.REDUCED }
        val resolvedRegime = resolveRegime(now.date, doc, regimeOverride)
        val effectiveRegime = if (hasReduced) resolvedRegime else ScheduleRegime.REGULAR
        val nextRef = findNextPlannedDeparture(allDirDepartures, chosen, now, effectiveRegime)
            ?: return null
        val dep = nextRef.departure
        val code = dep.specialCode?.trim()?.takeIf { it.isNotEmpty() }
        return TerminalDepartureLookup(
            direction = chosen,
            departure = dep,
            serviceDate = nextRef.serviceDate,
            departureDateTime = nextRef.departureDateTime,
            minutesUntilDeparture = nextRef.minutesFromNow,
            originTerminalName = chosen.originTerminalName,
            destinationTerminalName = chosen.destinationTerminalName,
            formattedTime = dep.formattedTime,
            serviceDayType = dep.serviceDayType,
            regime = effectiveRegime,
            specialCode = code,
            codeExplanation = code?.let { resolveSpecialCodeExplanation(line.appLineId, it) },
            isUpcoming = nextRef.minutesFromNow >= 0,
            isSameDay = nextRef.serviceDate == now.date,
            isRegimeUnconfirmed = hasReduced && !doc.hasSchoolBreakCalendar,
            isHolidayUnconfirmed = !doc.hasHolidayCalendar,
            estimatedIntermediateStopEtaMinutes = null,
        )
    }

    /**
     * Picks the best matching [ScheduleDirection] for a stop and optional onward destination.
     * Uses normalized terminal stop matching + geometry bearing projection rather than line hardcoding.
     */
    fun resolveBestDirection(
        directions: List<ScheduleDirection>,
        route: BusRoute? = null,
        targetStop: BusStop? = null,
        onwardCoord: GeoCoord? = null,
        preferTerminusName: String? = null,
    ): ScheduleDirection? {
        if (directions.isEmpty()) return null
        if (directions.size == 1) return directions.first()

        val normPrefer = preferTerminusName?.takeIf { it.isNotBlank() }?.let(::normalizeName)
        if (normPrefer != null) {
            val preferred = directions.filter { namesLikelyMatch(normalizeName(it.originTerminalName), normPrefer) }
            if (preferred.size == 1) return preferred.first()
        }

        if (route == null || targetStop == null) {
            return directions.first()
        }

        val targetCoord = GeoCoord(targetStop.lat, targetStop.lon)
        val travelVector = when {
            onwardCoord != null && haversineMeters(targetCoord, onwardCoord) >= 40.0 -> {
                unitVectorMeters(targetCoord, onwardCoord)
            }
            else -> inferLocalWayTangentForStop(route, targetStop)
        }

        var bestDir: ScheduleDirection? = null
        var bestScore = Double.NEGATIVE_INFINITY

        directions.forEach { dir ->
            var score = 0.0
            if (normPrefer != null && namesLikelyMatch(normalizeName(dir.originTerminalName), normPrefer)) {
                score += 100.0
            }

            val originStop = findMatchingTerminalStop(route.stops, dir.originTerminalName)
            val destStop = findMatchingTerminalStop(route.stops, dir.destinationTerminalName)
            val originCoord = originStop?.let { GeoCoord(it.lat, it.lon) }
            val destCoord = destStop?.let { GeoCoord(it.lat, it.lon) }

            // If user is standing directly near this direction's origin terminal, prefer departing FROM here.
            if (originCoord != null && haversineMeters(targetCoord, originCoord) <= 220.0 && onwardCoord != null) {
                score += 2.0
            }

            if (travelVector != null) {
                if (originCoord != null && destCoord != null) {
                    val dirVec = unitVectorMeters(originCoord, destCoord)
                    if (dirVec != null) {
                        score += dot(travelVector, dirVec) * 4.0
                    }
                } else if (originCoord != null) {
                    val fromOrigin = unitVectorMeters(originCoord, targetCoord)
                    if (fromOrigin != null) score += dot(travelVector, fromOrigin) * 3.0
                } else if (destCoord != null) {
                    val toDest = unitVectorMeters(targetCoord, destCoord)
                    if (toDest != null) score += dot(travelVector, toDest) * 3.0
                }
            }

            if (onwardCoord != null && destCoord != null && originCoord != null) {
                val distOnwardToDest = haversineMeters(onwardCoord, destCoord)
                val distOnwardToOrigin = haversineMeters(onwardCoord, originCoord)
                if (distOnwardToDest + 80.0 < distOnwardToOrigin) {
                    score += 3.0
                } else if (distOnwardToOrigin + 80.0 < distOnwardToDest) {
                    score -= 3.0
                }
            }

            // Direction label match against stop.directionHint if present.
            val stopHintNorm = targetStop.directionHint?.let(::normalizeName)
            if (!stopHintNorm.isNullOrBlank()) {
                val destNorm = normalizeName(dir.destinationTerminalName)
                val dirNorm = normalizeName(dir.directionName)
                if (namesLikelyMatch(stopHintNorm, destNorm) || stopHintNorm in dirNorm) {
                    score += 2.5
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestDir = dir
            }
        }
        return bestDir ?: directions.first()
    }

    private fun inferLocalWayTangentForStop(route: BusRoute, stop: BusStop): Pair<Double, Double>? {
        val target = GeoCoord(stop.lat, stop.lon)
        var bestDist = Double.MAX_VALUE
        var bestTangent: Pair<Double, Double>? = null
        route.ways.forEach { way ->
            val pts = way.points
            if (pts.size < 2) return@forEach
            for (i in 0 until pts.size - 1) {
                val a = pts[i]
                val b = pts[i + 1]
                val d = distancePointToSegmentMeters(target, a, b)
                if (d < bestDist) {
                    bestDist = d
                    bestTangent = unitVectorMeters(a, b)
                }
            }
        }
        return if (bestDist <= 120.0) bestTangent else null
    }

    private fun findMatchingTerminalStop(stops: List<BusStop>, terminalName: String): BusStop? {
        val normTerm = normalizeName(terminalName)
        if (normTerm.isEmpty()) return null
        val exact = stops.firstOrNull { normalizeName(it.name) == normTerm }
        if (exact != null) return exact
        val tokens = normTerm.split(' ').filter { it.length >= 3 && it !in STOP_NAME_NOISE_TOKENS }.toSet()
        if (tokens.isEmpty()) return null
        return stops.mapNotNull { stop ->
            val stopNorm = normalizeName(stop.name)
            val stopTokens = stopNorm.split(' ').filter { it.length >= 3 && it !in STOP_NAME_NOISE_TOKENS }.toSet()
            val overlap = tokens.intersect(stopTokens).size
            if (overlap > 0) stop to overlap.toDouble() / tokens.size.toDouble() else null
        }.maxByOrNull { it.second }?.takeIf { it.second >= 0.5 }?.first
    }

    fun computeValidationStats(doc: ScheduleDocument? = getActiveDocument()): ScheduleValidationStats? {
        if (doc == null) return null
        val validatedLines = getAllLines(doc)
        val mappedAppIds = validatedLines
            .filter { it.mappingStatus == ScheduleMappingStatus.MAPPED || it.mappingStatus == ScheduleMappingStatus.NEEDS_REVIEW }
            .mapNotNull { it.appLineId?.trim()?.uppercase() }
            .toSet()
        val missingCatalog = catalogAppLineIds.filter { it !in mappedAppIds }.sorted()
        val byDay = doc.departures.groupingBy { it.serviceDayType }.eachCount()
        return ScheduleValidationStats(
            totalPdfLines = validatedLines.size,
            mappedUrbanLines = validatedLines.count { it.mappingStatus == ScheduleMappingStatus.MAPPED },
            needsReviewMappingLines = validatedLines.count { it.mappingStatus == ScheduleMappingStatus.NEEDS_REVIEW },
            unmappedSuburbanLines = validatedLines.count { it.mappingStatus == ScheduleMappingStatus.UNMAPPED },
            missingCatalogLines = missingCatalog,
            totalDepartures = doc.departures.size,
            departuresByDayType = byDay,
            needsReviewDepartures = doc.departures.count { it.reviewStatus == DepartureReviewStatus.NEEDS_REVIEW },
            ocrCleanedDepartures = doc.departures.count { it.reviewStatus == DepartureReviewStatus.OCR_CLEANED },
        )
    }

    private fun loadDocumentsFromAssets(): List<ScheduleDocument> {
        val ctx = context ?: return emptyList()
        val allFiles = runCatching { ctx.assets.list(assetFolder)?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.endsWith(".json", ignoreCase = true) }
            .sorted()
        val filesToLoad = if (includeArchiveDocs) {
            allFiles
        } else {
            when {
                ACTIVE_2026_FILE in allFiles -> listOf(ACTIVE_2026_FILE)
                else -> allFiles.filterNot { it.contains("2025") }
            }
        }
        return filesToLoad.mapNotNull { fileName ->
            runCatching {
                val jsonText = ctx.assets.open("$assetFolder/$fileName").bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseScheduleDocument(jsonText)
            }.getOrNull()
        }
    }

    companion object {
        const val DEFAULT_ASSET_FOLDER = "schedules"
        const val ACTIVE_2026_FILE = "bl_schedule_2026_unverified_24lines.json"
        val BANJA_LUKA_TIME_ZONE: TimeZone = ScheduleDate.BANJA_LUKA_TZ

        private val STOP_NAME_NOISE_TOKENS = setOf(
            "okretiste", "stanica", "ul", "ulica", "bulevar", "blvd", "trg", "banja", "luka",
            "put", "bb", "kod", "naselje", "autobuska", "stajaliste",
        )

        fun is2026Document(doc: ScheduleDocument): Boolean =
            doc.validity.scheduleVersion.contains("2026") ||
                doc.validity.sourceDocument.contains("2026") ||
                doc.validity.lastCheckedAt?.startsWith("2026") == true

        fun formatScheduleStatusLabel(
            time: String,
            terminalName: String,
            isUpcoming: Boolean,
            isGpsConfirmed: Boolean,
        ): String = when {
            isGpsConfirmed -> "Krenuo u $time iz $terminalName"
            isUpcoming -> "Polazi u $time iz $terminalName"
            else -> "Planirano u $time iz $terminalName"
        }

        private fun normalizeName(raw: String): String {
            val lowered = raw.trim().lowercase(Locale.ROOT)
                .replace('đ', 'd')
                .replace('č', 'c')
                .replace('ć', 'c')
                .replace('š', 's')
                .replace('ž', 'z')
            val nfd = Normalizer.normalize(lowered, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            return nfd.replace(Regex("[^a-z0-9]+"), " ").trim()
        }

        private fun namesLikelyMatch(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            if (a.length >= 4 && b.contains(a)) return true
            if (b.length >= 4 && a.contains(b)) return true
            val ta = a.split(' ').filter { it.length >= 3 && it !in STOP_NAME_NOISE_TOKENS }.toSet()
            val tb = b.split(' ').filter { it.length >= 3 && it !in STOP_NAME_NOISE_TOKENS }.toSet()
            if (ta.isEmpty() || tb.isEmpty()) return false
            val inter = ta.intersect(tb).size
            return inter > 0 && inter.toDouble() / minOf(ta.size, tb.size).toDouble() >= 0.6
        }

        private fun unitVectorMeters(from: GeoCoord, to: GeoCoord): Pair<Double, Double>? {
            val midLatRad = Math.toRadians((from.lat + to.lat) * 0.5)
            val dx = (to.lon - from.lon) * 111_320.0 * cos(midLatRad)
            val dy = (to.lat - from.lat) * 111_320.0
            val len = sqrt(dx * dx + dy * dy)
            if (len < 1e-3) return null
            return (dx / len) to (dy / len)
        }

        private fun dot(a: Pair<Double, Double>, b: Pair<Double, Double>): Double =
            a.first * b.first + a.second * b.second

        private fun haversineMeters(a: GeoCoord, b: GeoCoord): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val sinLat = sin(dLat / 2.0)
            val sinLon = sin(dLon / 2.0)
            val h = sinLat * sinLat + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sinLon * sinLon
            return 2.0 * r * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
        }

        private fun distancePointToSegmentMeters(p: GeoCoord, a: GeoCoord, b: GeoCoord): Double {
            val midLatRad = Math.toRadians(p.lat)
            val scaleX = 111_320.0 * cos(midLatRad)
            val scaleY = 111_320.0
            val px = (p.lon - a.lon) * scaleX
            val py = (p.lat - a.lat) * scaleY
            val bx = (b.lon - a.lon) * scaleX
            val by = (b.lat - a.lat) * scaleY
            val lenSq = bx * bx + by * by
            if (lenSq < 1e-6) return sqrt(px * px + py * py)
            val t = ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
            val dx = px - t * bx
            val dy = py - t * by
            return sqrt(dx * dx + dy * dy)
        }

        // Footnote markers documented in the official PDFs (applied globally only for generic symbols).
        private val INTERPRETED_CODES_WITH_FOOTNOTE = setOf("*", "**", "#")

        // Line-scoped confirmed special code legends.
        // Line 13A legend (К/к, Б/б, КБ/кб) is user-confirmed and MUST NOT be guessed on other lines.
        // Lowercase 'г', 'л', 'м', 'п', 'т' are explicitly printed in the 24 single-line urban PDFs.
        private val LINE_SCOPED_CODE_EXPLANATIONS: Map<String, Map<String, String>> = mapOf(
            "13A" to mapOf(
                "К" to "za Kuljane",
                "к" to "za Kuljane",
                "Б" to "za Barlovce",
                "б" to "za Barlovce",
                "КБ" to "do Kuljana i Barlovaca",
                "кб" to "do Kuljana i Barlovaca",
            ),
            "1" to mapOf(
                "м" to "Mađir",
                "п" to "do Priječana",
            ),
            "3" to mapOf(
                "г" to "do Vrbanja Groblje",
            ),
            "6" to mapOf(
                "л" to "Lauš (Tvornica kože)",
            ),
            "19" to mapOf(
                "т" to "sa Tunjica",
            ),
            "20" to mapOf(
                "п" to "Centar – Park Petar Kočić",
            ),
        )

        fun resolveSpecialCodeExplanation(appLineId: String?, specialCode: String?): String? {
            val lineKey = appLineId?.trim()?.uppercase().orEmpty()
            val codeKey = specialCode?.trim().orEmpty()
            if (lineKey.isEmpty() || codeKey.isEmpty()) return null
            return LINE_SCOPED_CODE_EXPLANATIONS[lineKey]?.get(codeKey)
        }

        fun isCodeInterpreted(appLineId: String?, specialCode: String?): Boolean {
            val codeKey = specialCode?.trim().orEmpty()
            if (codeKey.isEmpty()) return true
            return codeKey in INTERPRETED_CODES_WITH_FOOTNOTE ||
                resolveSpecialCodeExplanation(appLineId, codeKey) != null
        }

        val DEFAULT_BL_CATALOG_IDS: Set<String> = setOf(
            "1", "3", "3B", "6", "7", "8", "9", "9B", "9C", "10", "12",
            "13", "13A", "13B", "13C", "13P", "14", "14B", "17", "17A",
            "19", "20", "39", "39A",
        )

        fun parseScheduleDocument(jsonString: String): ScheduleDocument {
            val root = JSONObject(jsonString)
            val valObj = root.getJSONObject("validity")
            val validity = ScheduleValidity(
                validFrom = valObj.getString("validFrom"),
                validUntil = valObj.getString("validUntil"),
                status = ScheduleValidityStatus.valueOf(valObj.getString("status")),
                sourceDocument = valObj.getString("sourceDocument"),
                issuedBy = valObj.optString("issuedBy", "Gradska uprava Grada Banja Luka"),
                scheduleVersion = valObj.optString("scheduleVersion", "${valObj.getString("validFrom")}_${valObj.getString("validUntil")}"),
                statusNote = valObj.optNullableString("statusNote"),
                issuedDate = valObj.optNullableString("issuedDate"),
                lastCheckedAt = valObj.optNullableString("lastCheckedAt"),
            )

            val linesArr = root.getJSONArray("lines")
            val lines = (0 until linesArr.length()).map { i ->
                val obj = linesArr.getJSONObject(i)
                ScheduleLine(
                    scheduleLineId = obj.getString("scheduleLineId"),
                    appLineId = obj.optNullableString("appLineId"),
                    lineNumber = obj.optNullableString("lineNumber"),
                    displayName = obj.getString("displayName"),
                    mappingStatus = ScheduleMappingStatus.valueOf(obj.getString("mappingStatus")),
                    pdfGroup = obj.optString("pdfGroup", ""),
                    pdfSection = obj.optString("pdfSection", ""),
                    pdfCategory = obj.optString("pdfCategory", "URBAN"),
                    mappingNote = obj.optNullableString("mappingNote"),
                    lineNotes = obj.optStringList("lineNotes"),
                    sourcePages = obj.optIntList("sourcePages"),
                    sourceDocument = obj.optNullableString("sourceDocument"),
                )
            }

            val dirsArr = root.getJSONArray("directions")
            val directions = (0 until dirsArr.length()).map { i ->
                val obj = dirsArr.getJSONObject(i)
                ScheduleDirection(
                    directionId = obj.getString("directionId"),
                    scheduleLineId = obj.getString("scheduleLineId"),
                    originTerminalId = obj.getString("originTerminalId"),
                    originTerminalName = obj.getString("originTerminalName"),
                    destinationTerminalId = obj.getString("destinationTerminalId"),
                    destinationTerminalName = obj.getString("destinationTerminalName"),
                    directionName = obj.getString("directionName"),
                    routeVariantId = obj.getString("routeVariantId"),
                    operatingDaySummary = obj.optString("operatingDaySummary", ""),
                    nonOperatingDays = obj.optStringList("nonOperatingDays").map { ServiceDayType.valueOf(it) },
                    notes = obj.optStringList("notes"),
                    sourcePages = obj.optIntList("sourcePages"),
                )
            }

            val depsArr = root.getJSONArray("departures")
            val departures = (0 until depsArr.length()).map { i ->
                val obj = depsArr.getJSONObject(i)
                val minutes = if (obj.isNull("departureMinutes")) null else obj.getInt("departureMinutes")
                ScheduleDeparture(
                    departureId = obj.getString("departureId"),
                    directionId = obj.getString("directionId"),
                    departureMinutes = minutes,
                    rawTime = obj.getString("rawTime"),
                    serviceDayType = ServiceDayType.valueOf(obj.getString("serviceDayType")),
                    specialCode = obj.optNullableString("specialCode"),
                    notes = obj.optNullableString("notes"),
                    sourcePage = obj.getInt("sourcePage"),
                    reviewStatus = DepartureReviewStatus.valueOf(obj.optString("reviewStatus", "OK")),
                    sourceDayLabel = obj.optNullableString("sourceDayLabel"),
                    regime = ScheduleRegime.valueOf(obj.optString("regime", "REGULAR")),
                )
            }

            val breakArr = root.optJSONArray("schoolBreakPeriods")
            val breakPeriods = if (breakArr != null) {
                (0 until breakArr.length()).map { i ->
                    val obj = breakArr.getJSONObject(i)
                    SchoolBreakPeriod(
                        startDate = obj.getString("startDate"),
                        endDate = obj.getString("endDate"),
                        label = obj.optString("label", "Školski raspust"),
                    )
                }
            } else {
                emptyList()
            }

            return ScheduleDocument(
                validity = validity,
                hasHolidayCalendar = root.optBoolean("hasHolidayCalendar", false),
                holidayCalendarNote = root.optString(
                    "holidayCalendarNote",
                    "Službeni kalendar praznika nije uključen u lokalnu bazu; dani se određuju po danu u sedmici.",
                ),
                lines = lines,
                directions = directions,
                departures = departures,
                hasSchoolBreakCalendar = root.optBoolean("hasSchoolBreakCalendar", false),
                schoolBreakCalendarNote = root.optString(
                    "schoolBreakCalendarNote",
                    "Službeni kalendar školskog raspusta nije uključen u lokalnu bazu; podrazumijevano se prikazuje redovni režim (*).",
                ),
                schoolBreakPeriods = breakPeriods,
            )
        }

        private fun JSONObject.optNullableString(key: String): String? {
            if (!has(key) || isNull(key)) return null
            val v = optString(key)
            return v.takeIf { it.isNotEmpty() }
        }

        private fun JSONObject.optStringList(key: String): List<String> {
            val arr: JSONArray = optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        }

        private fun JSONObject.optIntList(key: String): List<Int> {
            val arr: JSONArray = optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).map { arr.getInt(it) }
        }
    }
}
