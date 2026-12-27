package com.example.data.model

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Lightweight API-24-safe local calendar date (YYYY-MM-DD) avoiding java.time desugaring requirements.
 */
data class ScheduleDate(
    val year: Int,
    val month: Int, // 1..12
    val day: Int,   // 1..31
) : Comparable<ScheduleDate> {
    override fun compareTo(other: ScheduleDate): Int {
        if (year != other.year) return year.compareTo(other.year)
        if (month != other.month) return month.compareTo(other.month)
        return day.compareTo(other.day)
    }

    fun toIsoString(): String = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)

    fun dayOfWeek(timeZone: TimeZone = BANJA_LUKA_TZ): Int {
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month - 1, day, 12, 0, 0)
        }
        return cal.get(Calendar.DAY_OF_WEEK) // Calendar.SATURDAY / SUNDAY / etc.
    }

    fun plusDays(days: Int, timeZone: TimeZone = BANJA_LUKA_TZ): ScheduleDate {
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month - 1, day, 12, 0, 0)
            add(Calendar.DAY_OF_MONTH, days)
        }
        return ScheduleDate(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    companion object {
        val BANJA_LUKA_TZ: TimeZone = TimeZone.getTimeZone("Europe/Sarajevo")

        fun parse(iso: String): ScheduleDate? {
            val parts = iso.trim().split("-")
            if (parts.size != 3) return null
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val d = parts[2].toIntOrNull() ?: return null
            if (m !in 1..12 || d !in 1..31) return null
            return ScheduleDate(y, m, d)
        }
    }
}

/**
 * Lightweight API-24-safe local date+time anchored to Banja Luka timezone (`Europe/Sarajevo`).
 */
data class ScheduleDateTime(
    val date: ScheduleDate,
    val hour: Int,
    val minute: Int,
    val second: Int = 0,
    val timeZoneId: String = "Europe/Sarajevo",
) : Comparable<ScheduleDateTime> {
    fun toEpochMillis(): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone(timeZoneId)).apply {
            clear()
            set(date.year, date.month - 1, date.day, hour, minute, second)
        }
        return cal.timeInMillis
    }

    fun minutesUntil(other: ScheduleDateTime): Long =
        (other.toEpochMillis() - this.toEpochMillis()) / 60_000L

    override fun compareTo(other: ScheduleDateTime): Int =
        this.toEpochMillis().compareTo(other.toEpochMillis())

    companion object {
        fun now(timeZone: TimeZone = ScheduleDate.BANJA_LUKA_TZ): ScheduleDateTime {
            val cal = Calendar.getInstance(timeZone)
            return ScheduleDateTime(
                date = ScheduleDate(
                    year = cal.get(Calendar.YEAR),
                    month = cal.get(Calendar.MONTH) + 1,
                    day = cal.get(Calendar.DAY_OF_MONTH),
                ),
                hour = cal.get(Calendar.HOUR_OF_DAY),
                minute = cal.get(Calendar.MINUTE),
                second = cal.get(Calendar.SECOND),
                timeZoneId = timeZone.id,
            )
        }

        fun of(
            year: Int,
            month: Int,
            day: Int,
            hour: Int,
            minute: Int,
            timeZone: TimeZone = ScheduleDate.BANJA_LUKA_TZ,
        ): ScheduleDateTime = ScheduleDateTime(
            date = ScheduleDate(year, month, day),
            hour = hour,
            minute = minute,
            second = 0,
            timeZoneId = timeZone.id,
        )
    }
}

enum class ScheduleMappingStatus {
    MAPPED,
    UNMAPPED,
    NEEDS_REVIEW,
}

enum class ScheduleValidityStatus {
    VALID,
    EXPIRED,
    UNVERIFIED,
    NEEDS_REVIEW,
}

enum class ServiceDayType {
    WORKDAY,
    SATURDAY,
    SUNDAY_HOLIDAY,
    EVERY_DAY,
}

enum class ScheduleRegime {
    REGULAR,
    REDUCED,
}

enum class DepartureReviewStatus {
    OK,
    OCR_CLEANED,
    NEEDS_REVIEW,
}

enum class TerminalGpsMatchStatus {
    GPS_CONFIRMED,
    GPS_UNLINKED_VEHICLES,
    GPS_UNCONFIRMED_NO_BUS,
    GPS_STALE_ONLY,
}

data class ScheduleValidity(
    val validFrom: String,
    val validUntil: String,
    val status: ScheduleValidityStatus,
    val sourceDocument: String,
    val issuedBy: String = "Gradska uprava Grada Banja Luka",
    val scheduleVersion: String = "${validFrom}_${validUntil}",
    val statusNote: String? = null,
    val issuedDate: String? = null,
    val lastCheckedAt: String? = null,
) {
    fun evaluateAt(queryDate: ScheduleDate): ScheduleValidityStatus {
        if (status == ScheduleValidityStatus.UNVERIFIED || status == ScheduleValidityStatus.NEEDS_REVIEW) {
            return status
        }
        val from = ScheduleDate.parse(validFrom) ?: return ScheduleValidityStatus.UNVERIFIED
        val until = ScheduleDate.parse(validUntil) ?: return ScheduleValidityStatus.UNVERIFIED
        return if (queryDate < from || queryDate > until) {
            ScheduleValidityStatus.EXPIRED
        } else {
            ScheduleValidityStatus.VALID
        }
    }

    /** True when the document has a valid future start date strictly after [queryDate]. */
    fun isFutureAt(queryDate: ScheduleDate): Boolean {
        if (status != ScheduleValidityStatus.VALID) return false
        val from = ScheduleDate.parse(validFrom) ?: return false
        return queryDate < from
    }
}

data class ScheduleVersionConflict(
    val lineKey: String,
    val directionId: String,
    val versionA: String,
    val versionB: String,
    val overlapFrom: String,
    val overlapUntil: String,
)

data class ScheduleLine(
    val scheduleLineId: String,
    val appLineId: String?,
    val lineNumber: String?,
    val displayName: String,
    val mappingStatus: ScheduleMappingStatus,
    val pdfGroup: String = "",
    val pdfSection: String = "",
    val pdfCategory: String = "URBAN",
    val mappingNote: String? = null,
    val lineNotes: List<String> = emptyList(),
    val sourcePages: List<Int> = emptyList(),
    val sourceDocument: String? = null,
) {
    /** Only reliably mapped urban lines may be associated with the app catalog. */
    val isUsableInCatalog: Boolean
        get() = mappingStatus == ScheduleMappingStatus.MAPPED && !appLineId.isNullOrBlank()
}

data class ScheduleDirection(
    val directionId: String,
    val scheduleLineId: String,
    val originTerminalId: String,
    val originTerminalName: String,
    val destinationTerminalId: String,
    val destinationTerminalName: String,
    val directionName: String,
    val routeVariantId: String,
    val operatingDaySummary: String = "",
    val nonOperatingDays: List<ServiceDayType> = emptyList(),
    val notes: List<String> = emptyList(),
    val sourcePages: List<Int> = emptyList(),
)

data class ScheduleDeparture(
    val departureId: String,
    val directionId: String,
    val departureMinutes: Int?,
    val rawTime: String,
    val serviceDayType: ServiceDayType,
    val specialCode: String? = null,
    val notes: String? = null,
    val sourcePage: Int,
    val reviewStatus: DepartureReviewStatus = DepartureReviewStatus.OK,
    val sourceDayLabel: String? = null,
    val regime: ScheduleRegime = ScheduleRegime.REGULAR,
) {
    val isTimeUsableForCountdown: Boolean
        get() = departureMinutes != null &&
            departureMinutes in 0..1439 &&
            reviewStatus != DepartureReviewStatus.NEEDS_REVIEW

    val formattedTime: String
        get() = if (departureMinutes != null && departureMinutes in 0..1439) {
            val h = departureMinutes / 60
            val m = departureMinutes % 60
            String.format(Locale.US, "%02d:%02d", h, m)
        } else {
            rawTime
        }
}

data class SchoolBreakPeriod(
    val startDate: String,
    val endDate: String,
    val label: String = "Školski raspust",
) {
    fun contains(date: ScheduleDate): Boolean {
        val start = ScheduleDate.parse(startDate) ?: return false
        val end = ScheduleDate.parse(endDate) ?: return false
        return date >= start && date <= end
    }
}

data class ScheduleDocument(
    val validity: ScheduleValidity,
    val hasHolidayCalendar: Boolean = false,
    val holidayCalendarNote: String = "Službeni kalendar praznika nije uključen u lokalnu bazu; dani se određuju po danu u sedmici.",
    val lines: List<ScheduleLine>,
    val directions: List<ScheduleDirection>,
    val departures: List<ScheduleDeparture>,
    val hasSchoolBreakCalendar: Boolean = false,
    val schoolBreakCalendarNote: String = "Službeni kalendar školskog raspusta nije uključen u lokalnu bazu; podrazumijevano se prikazuje redovni režim (*).",
    val schoolBreakPeriods: List<SchoolBreakPeriod> = emptyList(),
)

data class PlannedDepartureRef(
    val departure: ScheduleDeparture,
    val serviceDate: ScheduleDate,
    val departureDateTime: ScheduleDateTime,
    val minutesFromNow: Long,
)

/**
 * Optional explicit identity link between a live GPS vehicle and a specific scheduled departure.
 * Never inferred solely by proximity or closest timestamp.
 */
data class ExplicitVehicleDepartureLink(
    val trackerId: String,
    val lineCode: String,
    val directionId: String,
    val departureId: String,
    val sourceDescription: String,
)

data class TerminalScheduleSummary(
    val scheduleLine: ScheduleLine,
    val direction: ScheduleDirection,
    val evaluatedAt: ScheduleDateTime,
    val effectiveDayType: ServiceDayType,
    val isDayTypeOverride: Boolean,
    val isHolidayUnconfirmed: Boolean,
    val operatesOnDay: Boolean,
    val nonOperatingReason: String? = null,
    val validityStatus: ScheduleValidityStatus,
    val validFrom: String,
    val validUntil: String,
    val sourceDocument: String,
    val lastPlannedDeparture: PlannedDepartureRef?,
    val nextPlannedDeparture: PlannedDepartureRef?,
    val minutesUntilNext: Long?,
    val gpsStatus: TerminalGpsMatchStatus,
    val gpsStatusMessage: String,
    val confirmedTrackerId: String? = null,
    val unlinkedLiveVehicleCount: Int = 0,
    val staleVehicleCount: Int = 0,
    val departuresForDay: List<ScheduleDeparture> = emptyList(),
    val needsReviewCount: Int = 0,
    val hasUninterpretedCodes: Boolean = false,
    val notes: List<String> = emptyList(),
    val disclaimer: String = SCHEDULE_DISCLAIMER,
    val regime: ScheduleRegime = ScheduleRegime.REGULAR,
    val hasReducedRegime: Boolean = false,
    val isRegimeOverride: Boolean = false,
    val isRegimeUnconfirmed: Boolean = false,
    val resolvedCodeExplanations: Map<String, String> = emptyMap(),
) {
    /** Schedule NEVER sets LIVE status on its own. */
    val isLiveGpsConfirmed: Boolean
        get() = gpsStatus == TerminalGpsMatchStatus.GPS_CONFIRMED && !confirmedTrackerId.isNullOrBlank()

    /** Terminal scheduled departure is strictly prohibited as an intermediate stop ETA. */
    val canBeUsedAsIntermediateStopEta: Boolean
        get() = false

    companion object {
        const val GPS_UNCONFIRMED_TEXT = "Autobus nije potvrđen GPS-om."
        const val GPS_STALE_TEXT = "GPS signal postoji, ali je zastario — autobus nije potvrđen kao aktivan."
        const val GPS_UNLINKED_PREFIX = "Na liniji postoji aktivan GPS autobus, ali nije pouzdano povezan sa ovim polaskom."
        const val SCHEDULE_DISCLAIMER =
            "Planirani polazak sa okretišta nije procjena dolaska (ETA) na međustanici niti simulira GPS vozilo."
    }
}

data class ScheduleValidationStats(
    val totalPdfLines: Int,
    val mappedUrbanLines: Int,
    val needsReviewMappingLines: Int,
    val unmappedSuburbanLines: Int,
    val missingCatalogLines: List<String>,
    val totalDepartures: Int,
    val departuresByDayType: Map<ServiceDayType, Int>,
    val needsReviewDepartures: Int,
    val ocrCleanedDepartures: Int,
)
