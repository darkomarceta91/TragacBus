package com.example

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.BusRoute
import com.example.data.model.BusVehicle
import com.example.data.model.DepartureReviewStatus
import com.example.data.model.ExplicitVehicleDepartureLink
import com.example.data.model.ScheduleDate
import com.example.data.model.ScheduleDateTime
import com.example.data.model.ScheduleLine
import com.example.data.model.ScheduleMappingStatus
import com.example.data.model.ScheduleValidityStatus
import com.example.data.model.ServiceDayType
import com.example.data.model.TerminalGpsMatchStatus
import com.example.data.model.TerminalScheduleSummary
import com.example.service.ScheduleService
import com.example.ui.map.components.TerminalScheduleSheet
import com.example.ui.theme.BlBusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone

/**
 * Comprehensive verification of the official Banja Luka PDF timetable integration
 * (01.09.2025. – 31.12.2025.), strict separation from live GPS, midnight rollover,
 * variant preservation, NEEDS_REVIEW flags, and invalid mapping guards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduleIntegrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var scheduleService: ScheduleService
    private val zone: TimeZone = TimeZone.getTimeZone("Europe/Sarajevo")

    private fun blTime(year: Int, month: Int, day: Int, hour: Int, minute: Int): ScheduleDateTime =
        ScheduleDateTime.of(year, month, day, hour, minute, zone)

    private fun sampleVehicle(line: String, trackerId: String, timestampSec: Long = 1_760_000_000L): BusVehicle =
        BusVehicle(
            trackerId = trackerId,
            line = line,
            lineId = line,
            routeName = "Linija $line",
            colorHex = "#1664B9",
            slug = "linija-${line.lowercase()}",
            category = "gradska",
            lat = 44.7722,
            lon = 17.1910,
            bearing = 180f,
            timestampSec = timestampSec,
        )

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        scheduleService = ScheduleService(context = app, includeArchiveDocs = true)
    }

    @Test
    fun test01_separateDeparturesFromBothTerminals() {
        val now = blTime(2025, 10, 15, 8, 0) // Wednesday (valid window)
        val summaries = scheduleService.getTerminalSummariesForAppLine("10", now = now)
        assertEquals(2, summaries.size)
        val fromAs = summaries.first { it.direction.originTerminalId == "autobuska_stanica" }
        val fromOb = summaries.first { it.direction.originTerminalId == "obilicevo" }
        assertTrue(fromAs.departuresForDay.isNotEmpty())
        assertTrue(fromOb.departuresForDay.isNotEmpty())
        assertEquals("05:25", fromAs.departuresForDay.first().formattedTime)
        assertEquals("05:45", fromOb.departuresForDay.first().formattedTime)
        assertTrue(fromAs.departuresForDay.map { it.departureId }.intersect(fromOb.departuresForDay.map { it.departureId }.toSet()).isEmpty())
    }

    @Test
    fun test02_workdaySaturdaySundayDifferentiation() {
        val wd = scheduleService.getTerminalSummariesForAppLine("17", now = blTime(2025, 10, 15, 7, 0)) // Wed
            .first { it.direction.originTerminalId == "obilicevo" }
        val sat = scheduleService.getTerminalSummariesForAppLine("17", now = blTime(2025, 10, 18, 7, 0)) // Sat
            .first { it.direction.originTerminalId == "obilicevo" }
        val sun = scheduleService.getTerminalSummariesForAppLine("17", now = blTime(2025, 10, 19, 7, 0)) // Sun
            .first { it.direction.originTerminalId == "obilicevo" }

        assertEquals(ServiceDayType.WORKDAY, wd.effectiveDayType)
        assertEquals(ServiceDayType.SATURDAY, sat.effectiveDayType)
        assertEquals(ServiceDayType.SUNDAY_HOLIDAY, sun.effectiveDayType)
        assertTrue(wd.departuresForDay.size > sat.departuresForDay.size)
        assertTrue(sat.departuresForDay.size > sun.departuresForDay.size)
        assertEquals("05:30", wd.departuresForDay.first().formattedTime)
        assertEquals("05:50", sat.departuresForDay.first().formattedTime)
        assertEquals("06:40", sun.departuresForDay.first().formattedTime)
    }

    @Test
    fun test03_everyDayLines13C7And39() {
        listOf("13C", "7", "39").forEach { code ->
            val wd = scheduleService.getTerminalSummariesForAppLine(code, now = blTime(2025, 10, 15, 8, 0))
            val sat = scheduleService.getTerminalSummariesForAppLine(code, now = blTime(2025, 10, 18, 8, 0))
            val sun = scheduleService.getTerminalSummariesForAppLine(code, now = blTime(2025, 10, 19, 8, 0))
            assertEquals("Line $code should have 2 directions", 2, wd.size)
            assertEquals(wd[0].departuresForDay.size, sat[0].departuresForDay.size)
            assertEquals(wd[0].departuresForDay.size, sun[0].departuresForDay.size)
            assertTrue(wd[0].departuresForDay.all { it.serviceDayType == ServiceDayType.EVERY_DAY })
        }
    }

    @Test
    fun test04_nonOperatingDaysLine20Line39AAndSuburban111() {
        val line20Sun = scheduleService.getTerminalSummariesForAppLine("20", now = blTime(2025, 10, 19, 9, 0))
        assertTrue(line20Sun.isNotEmpty())
        line20Sun.forEach { summary ->
            assertFalse(summary.operatesOnDay)
            assertTrue(summary.departuresForDay.isEmpty())
            assertNotNull(summary.nonOperatingReason)
        }
        // 7,10* on line 20 from Paprikovac/Centar is ONLY on workday, NOT Saturday
        val line20Wd = scheduleService.getTerminalSummariesForAppLine("20", now = blTime(2025, 10, 15, 6, 0))
            .first { it.direction.originTerminalId == "paprikovac_ranka_sipke" }
        val line20Sat = scheduleService.getTerminalSummariesForAppLine("20", now = blTime(2025, 10, 18, 6, 0))
            .first { it.direction.originTerminalId == "paprikovac_ranka_sipke" }
        assertTrue(line20Wd.departuresForDay.any { it.rawTime == "7,10*" })
        assertFalse(line20Sat.departuresForDay.any { it.rawTime == "7,10*" })

        val line39aSat = scheduleService.getTerminalSummariesForAppLine("39A", now = blTime(2025, 10, 18, 9, 0))
        val line39aSun = scheduleService.getTerminalSummariesForAppLine("39A", now = blTime(2025, 10, 19, 9, 0))
        assertTrue(line39aSat.all { !it.operatesOnDay })
        assertTrue(line39aSun.all { !it.operatesOnDay })

        val doc = scheduleService.getActiveDocument(ScheduleDate(2025, 10, 19))!!
        val sub111 = doc.lines.first { it.scheduleLineId == "pdf_1_11_bl_dragocaj_stranjani" }
        assertEquals(ScheduleMappingStatus.UNMAPPED, sub111.mappingStatus)
        val sub111Sun = scheduleService.getTerminalSummariesForScheduleLine(sub111, now = blTime(2025, 10, 19, 9, 0), doc = doc).first()
        assertFalse(sub111Sun.operatesOnDay)
    }

    @Test
    fun test05_line13SeparateLazarevoAndObilicevo() {
        val summaries = scheduleService.getTerminalSummariesForAppLine("13", now = blTime(2025, 10, 15, 14, 0))
        assertEquals(2, summaries.size)
        val fromLaz = summaries.first { it.direction.originTerminalId == "lazarevo" }
        val fromOb = summaries.first { it.direction.originTerminalId == "obilicevo" }
        assertEquals("05:20", fromLaz.departuresForDay[1].formattedTime)
        assertEquals("05:30", fromOb.departuresForDay[1].formattedTime)
        assertTrue(fromOb.departuresForDay.any { it.rawTime == "15,05" })
        assertTrue(fromOb.departuresForDay.any { it.rawTime == "15,10" })
        assertEquals("14:20", fromLaz.nextPlannedDeparture?.departure?.formattedTime)
        assertEquals("14:10", fromOb.nextPlannedDeparture?.departure?.formattedTime)
    }

    @Test
    fun test06_line13ARawCodesPreservedUninterpreted() {
        val sat = scheduleService.getTerminalSummariesForAppLine("13A", now = blTime(2025, 10, 18, 12, 0))
            .first { it.direction.originTerminalId == "nova_bolnica" }
        // Confirmed legend provided for Line 13A; raw codes remain preserved for traceability
        assertFalse(sat.hasUninterpretedCodes)
        assertTrue(sat.departuresForDay.any { it.specialCode == "Б" })
        assertTrue(sat.departuresForDay.any { it.specialCode == "К" })
        assertTrue(sat.departuresForDay.any { it.specialCode == "КБ" && it.rawTime == "16,50 КБ" })
        assertEquals("za Barlovce", sat.resolvedCodeExplanations["Б"])
        assertEquals("za Kuljane", sat.resolvedCodeExplanations["К"])
        assertEquals("do Kuljana i Barlovaca", sat.resolvedCodeExplanations["КБ"])
        assertTrue(sat.notes.any { it.contains("legendu") || it.contains("nisu objašnjene") })
    }

    @Test
    fun test07_line3StarVrbanjaGrobljeVariant() {
        val wd = scheduleService.getTerminalSummariesForAppLine("3", now = blTime(2025, 10, 15, 8, 0))
        val fromEtf = wd.first { it.direction.originTerminalId == "etf_centar" }
        val fromZv = wd.first { it.direction.originTerminalId == "zeleni_vir" }
        assertEquals(listOf("9,30*", "10,30*", "11,30*"), fromEtf.departuresForDay.filter { it.specialCode == "*" }.map { it.rawTime })
        assertEquals(listOf("11,00*", "12,00*", "13,00*"), fromZv.departuresForDay.filter { it.specialCode == "*" }.map { it.rawTime })
        assertTrue(fromEtf.notes.any { it.contains("Vrbanja Groblje") })
    }

    @Test
    fun test08_line6SeparateLausVariant() {
        val wd = scheduleService.getTerminalSummariesForAppLine("6", now = blTime(2025, 10, 15, 7, 0))
        assertEquals(4, wd.size)
        val variantIds = wd.map { it.direction.routeVariantId }.toSet()
        assertEquals(setOf("saracica_full", "laus_short"), variantIds)
        val fromLaus = wd.first { it.direction.originTerminalId == "laus" }
        assertEquals("05:30", fromLaus.departuresForDay.first().formattedTime)
        assertEquals("17:10", fromLaus.departuresForDay.last().formattedTime)
        val lausSat = scheduleService.getTerminalSummariesForAppLine("6", now = blTime(2025, 10, 18, 7, 0))
            .first { it.direction.originTerminalId == "laus" }
        assertFalse(lausSat.operatesOnDay)
    }

    @Test
    fun test09_line14TwoCenterVariants() {
        val wd = scheduleService.getTerminalSummariesForAppLine("14", now = blTime(2025, 10, 15, 8, 0))
        assertEquals(2, wd.size)
        val borik = wd.first { it.direction.routeVariantId == "via_borik_posta" }
        val ob = wd.first { it.direction.routeVariantId == "via_obilicevo_boska" }
        assertTrue(borik.direction.directionName.contains("Pošta"))
        assertTrue(ob.direction.directionName.contains("Boska"))
        // Verify Sunday split: morning Borik (ends 13:00), afternoon Obilićevo (starts 13:30)
        val sun = scheduleService.getTerminalSummariesForAppLine("14", now = blTime(2025, 10, 19, 10, 0))
        val sunBorik = sun.first { it.direction.routeVariantId == "via_borik_posta" }
        val sunOb = sun.first { it.direction.routeVariantId == "via_obilicevo_boska" }
        assertEquals("13:00", sunBorik.departuresForDay.last().formattedTime)
        assertEquals("13:30", sunOb.departuresForDay.first().formattedTime)
    }

    @Test
    fun test10_line39ACrkvaRestrictionNote() {
        val wd = scheduleService.getTerminalSummariesForAppLine("39A", now = blTime(2025, 10, 15, 7, 0))
        assertEquals(2, wd.size)
        wd.forEach { summary ->
            assertTrue(summary.notes.any { it.contains("Crkva") })
            assertTrue(summary.departuresForDay.all { it.notes?.contains("Crkva") == true })
        }
    }

    @Test
    fun test11_needsReviewTimesPreservedRaw() {
        val doc = scheduleService.getActiveDocument(ScheduleDate(2025, 10, 15))!!
        val dep4435 = doc.departures.first { it.rawTime == "44,35" }
        assertEquals(DepartureReviewStatus.NEEDS_REVIEW, dep4435.reviewStatus)
        assertNull(dep4435.departureMinutes)
        assertFalse(dep4435.isTimeUsableForCountdown)
        assertEquals("44,35", dep4435.formattedTime)

        val deps8500 = doc.departures.filter { it.rawTime == "8,500" }
        assertEquals(2, deps8500.size) // Workday + Saturday
        deps8500.forEach {
            assertEquals(DepartureReviewStatus.NEEDS_REVIEW, it.reviewStatus)
            assertNull(it.departureMinutes)
            assertFalse(it.isTimeUsableForCountdown)
        }

        val dup2030 = doc.departures.filter {
            it.directionId == "1_ortopedija_origin" && it.serviceDayType == ServiceDayType.WORKDAY && it.rawTime == "20,30"
        }
        assertEquals(2, dup2030.size)
        assertTrue(dup2030.all { it.reviewStatus == DepartureReviewStatus.NEEDS_REVIEW })

        val barlovciReview = doc.departures.filter {
            it.directionId == "pdf_1_5_barlovci_to_zaluzani" && it.reviewStatus == DepartureReviewStatus.NEEDS_REVIEW
        }
        assertEquals(4, barlovciReview.size)
    }

    @Test
    fun test12_expiredScheduleFlaggedHonestly() {
        val doc = scheduleService.getActiveDocument(ScheduleDate(2026, 12, 25))
        assertNotNull(doc)
        assertEquals(ScheduleValidityStatus.EXPIRED, scheduleService.getValidityStatus(doc!!, ScheduleDate(2026, 12, 25)))
        assertEquals(ScheduleValidityStatus.VALID, scheduleService.getValidityStatus(doc, ScheduleDate(2025, 10, 15)))
        assertEquals(ScheduleValidityStatus.EXPIRED, scheduleService.getValidityStatus(doc, ScheduleDate(2025, 8, 31)))

        val summary = scheduleService.getTerminalSummariesForAppLine("10", now = blTime(2026, 12, 25, 10, 0)).first()
        assertEquals(ScheduleValidityStatus.EXPIRED, summary.validityStatus)
        assertTrue(summary.isHolidayUnconfirmed)
    }

    @Test
    fun test13_nextDepartureAfterMidnight() {
        // Tuesday 23:40 -> next planned departure is Wednesday 05:25 (Line 10 A.stanica)
        val summary = scheduleService.getTerminalSummariesForAppLine("10", now = blTime(2025, 10, 14, 23, 40))
            .first { it.direction.originTerminalId == "autobuska_stanica" }
        assertNotNull(summary.lastPlannedDeparture)
        assertEquals("22:25", summary.lastPlannedDeparture!!.departure.formattedTime)
        assertNotNull(summary.nextPlannedDeparture)
        assertEquals(ScheduleDate(2025, 10, 15), summary.nextPlannedDeparture!!.serviceDate)
        assertEquals("05:25", summary.nextPlannedDeparture!!.departure.formattedTime)
        assertEquals(345L, summary.minutesUntilNext) // 5h 45m = 345 min
    }

    @Test
    fun test14_dayTypeChangeAtMidnight() {
        // Friday 23:30 -> next day is SATURDAY (Line 10 A.stanica starts 05:35 on Saturday, 05:25 on Workday)
        val friNight = scheduleService.getTerminalSummariesForAppLine("10", now = blTime(2025, 10, 17, 23, 30))
            .first { it.direction.originTerminalId == "autobuska_stanica" }
        assertEquals(ServiceDayType.WORKDAY, friNight.effectiveDayType)
        assertEquals(ScheduleDate(2025, 10, 18), friNight.nextPlannedDeparture!!.serviceDate)
        assertEquals(ServiceDayType.SATURDAY, friNight.nextPlannedDeparture!!.departure.serviceDayType)
        assertEquals("05:35", friNight.nextPlannedDeparture!!.departure.formattedTime)

        // Saturday 23:30 on Line 20 -> Sunday does NOT operate, so rolls to MONDAY!
        val line20SatNight = scheduleService.getTerminalSummariesForAppLine("20", now = blTime(2025, 10, 18, 23, 30))
            .first { it.direction.originTerminalId == "incel" }
        assertEquals(ScheduleDate(2025, 10, 20), line20SatNight.nextPlannedDeparture!!.serviceDate)
        assertEquals(ServiceDayType.WORKDAY, line20SatNight.nextPlannedDeparture!!.departure.serviceDayType)
        assertEquals("06:00", line20SatNight.nextPlannedDeparture!!.departure.formattedTime)
    }

    @Test
    fun test15_plannedDepartureWithoutGpsVehicle() {
        val summary = scheduleService.getTerminalSummariesForAppLine(
            appLineId = "10",
            now = blTime(2025, 10, 15, 8, 20),
            liveVehicles = emptyList(),
        ).first()
        assertEquals(TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS, summary.gpsStatus)
        assertEquals(TerminalScheduleSummary.GPS_UNCONFIRMED_TEXT, summary.gpsStatusMessage)
        assertFalse(summary.isLiveGpsConfirmed)
        assertNull(summary.confirmedTrackerId)
    }

    @Test
    fun test16_gpsVehicleWithoutReliableDepartureLinkage() {
        // Vehicle on line 10 exists, but NO explicit departure link is provided -> never auto-match!
        val summary = scheduleService.getTerminalSummariesForAppLine(
            appLineId = "10",
            now = blTime(2025, 10, 15, 8, 20),
            liveVehicles = listOf(sampleVehicle("10", "TRK-10-01")),
            explicitLinks = emptyList(),
        ).first()
        assertEquals(TerminalGpsMatchStatus.GPS_UNLINKED_VEHICLES, summary.gpsStatus)
        assertFalse(summary.isLiveGpsConfirmed)
        assertNull(summary.confirmedTrackerId)
        assertEquals(1, summary.unlinkedLiveVehicleCount)
        assertTrue(summary.gpsStatusMessage.contains("nije pouzdano povezan"))
    }

    @Test
    fun test17_gpsConfirmedMovementWithExplicitLink() {
        val now = blTime(2025, 10, 15, 8, 20)
        val initial = scheduleService.getTerminalSummariesForAppLine("10", now = now)
            .first { it.direction.originTerminalId == "autobuska_stanica" }
        val nextDepId = initial.nextPlannedDeparture!!.departure.departureId
        val link = ExplicitVehicleDepartureLink(
            trackerId = "TRK-10-77",
            lineCode = "10",
            directionId = initial.direction.directionId,
            departureId = nextDepId,
            sourceDescription = "explicit_dispatch_id",
        )
        val confirmed = scheduleService.getTerminalSummariesForAppLine(
            appLineId = "10",
            now = now,
            liveVehicles = listOf(sampleVehicle("10", "TRK-10-77")),
            explicitLinks = listOf(link),
        ).first { it.direction.originTerminalId == "autobuska_stanica" }

        assertEquals(TerminalGpsMatchStatus.GPS_CONFIRMED, confirmed.gpsStatus)
        assertTrue(confirmed.isLiveGpsConfirmed)
        assertEquals("TRK-10-77", confirmed.confirmedTrackerId)

        // Same link with a STALE vehicle MUST NOT be confirmed!
        val staleResult = scheduleService.getTerminalSummariesForAppLine(
            appLineId = "10",
            now = now,
            liveVehicles = listOf(sampleVehicle("10", "TRK-10-77")),
            staleTrackerIds = setOf("TRK-10-77"),
            explicitLinks = listOf(link),
        ).first { it.direction.originTerminalId == "autobuska_stanica" }
        assertEquals(TerminalGpsMatchStatus.GPS_STALE_ONLY, staleResult.gpsStatus)
        assertFalse(staleResult.isLiveGpsConfirmed)
    }

    @Test
    fun test18_scheduleNeverCreatesFakeLiveStatus() {
        // Without live GPS feed vehicles, every single mapped line must have isLiveGpsConfirmed = false
        val doc = scheduleService.getActiveDocument(ScheduleDate(2025, 10, 15))!!
        scheduleService.getMappedLines(doc).forEach { line ->
            val summaries = scheduleService.getTerminalSummariesForScheduleLine(
                scheduleLine = line,
                now = blTime(2025, 10, 15, 12, 0),
                liveVehicles = emptyList(),
                doc = doc,
            )
            summaries.forEach { summary ->
                assertFalse("Schedule must never set LIVE status on ${line.appLineId}", summary.isLiveGpsConfirmed)
                assertEquals(TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS, summary.gpsStatus)
            }
        }
    }

    @Test
    fun test19_scheduleNeverUsedAsIntermediateStopEta() {
        val summary = scheduleService.getTerminalSummariesForAppLine("13", now = blTime(2025, 10, 15, 8, 0)).first()
        assertFalse(summary.canBeUsedAsIntermediateStopEta)
        assertNull(scheduleService.getIntermediateStopEtaFromSchedule("stop_lesnina_1"))
        assertTrue(summary.disclaimer.contains("ETA"))
    }

    @Test
    fun test20_invalidOrUnreliableMappingRejected() {
        val badNumberMismatch = ScheduleLine(
            scheduleLineId = "bad_1",
            appLineId = "10",
            lineNumber = "99",
            displayName = "Fake mismatch",
            mappingStatus = ScheduleMappingStatus.MAPPED,
        )
        val validated1 = scheduleService.validateMapping(badNumberMismatch)
        assertEquals(ScheduleMappingStatus.UNMAPPED, validated1.mappingStatus)
        assertNull(validated1.appLineId)

        val unknownCatalogId = ScheduleLine(
            scheduleLineId = "bad_2",
            appLineId = "155",
            lineNumber = "155",
            displayName = "Unknown line",
            mappingStatus = ScheduleMappingStatus.MAPPED,
        )
        val validated2 = scheduleService.validateMapping(unknownCatalogId)
        assertEquals(ScheduleMappingStatus.UNMAPPED, validated2.mappingStatus)
        assertNull(validated2.appLineId)

        // Line 12 in real PDF is NEEDS_REVIEW (PDF omits Rebrovac) and excluded when includeNeedsReview = false
        assertNull(scheduleService.findLineByAppLineId("12", includeNeedsReview = false))
        val line12Review = scheduleService.findLineByAppLineId("12", includeNeedsReview = true)
        assertNotNull(line12Review)
        assertEquals(ScheduleMappingStatus.NEEDS_REVIEW, line12Review!!.mappingStatus)
    }

    @Test
    fun test21_line9CNotMergedWith9BAndStatsAudit() {
        val doc = scheduleService.getActiveDocument(ScheduleDate(2025, 10, 15))!!
        val stats = scheduleService.computeValidationStats(doc)!!
        assertEquals(55, stats.totalPdfLines)
        assertEquals(115, doc.directions.size)
        assertEquals(22, stats.mappedUrbanLines)
        assertEquals(1, stats.needsReviewMappingLines)
        assertEquals(32, stats.unmappedSuburbanLines)
        assertEquals(listOf("9C"), stats.missingCatalogLines)
        assertNull(scheduleService.findLineByAppLineId("9C", includeNeedsReview = true))
        assertNotNull(scheduleService.findLineByAppLineId("9B", includeNeedsReview = false))
        assertEquals(3944, stats.totalDepartures)
        assertEquals(1779, stats.departuresByDayType[ServiceDayType.WORKDAY])
        assertEquals(1142, stats.departuresByDayType[ServiceDayType.SATURDAY])
        assertEquals(869, stats.departuresByDayType[ServiceDayType.SUNDAY_HOLIDAY])
        assertEquals(154, stats.departuresByDayType[ServiceDayType.EVERY_DAY])
        assertEquals(9, stats.needsReviewDepartures)
        assertEquals(5, stats.ocrCleanedDepartures)

        // Every single one of the 55 PDF lines has at least one direction and departure
        doc.lines.forEach { line ->
            val dirs = scheduleService.getDirectionsForLine(line.scheduleLineId, doc)
            assertTrue("Line ${line.scheduleLineId} should have directions", dirs.isNotEmpty())
            val depCount = doc.departures.count { dep -> dirs.any { it.directionId == dep.directionId } }
            assertTrue("Line ${line.scheduleLineId} should have departures", depCount > 0)
        }
    }

    @Test
    fun test22_terminalScheduleSheetRendersActive2026With9C() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val runtimeService = ScheduleService(context = app)
        val routes = listOf(
            BusRoute("13", "Lazarevo – Obilićevo", "#E53935", "linija-13", "gradska", emptyList(), emptyList()),
            BusRoute("9C", "Česma - Centar", "#1E88E5", "linija-9c", "gradska", emptyList(), emptyList()),
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                TerminalScheduleSheet(
                    scheduleService = runtimeService,
                    routes = routes,
                    liveVehicles = emptyList(),
                    staleTrackerIds = emptySet(),
                    initialLineCode = "9C",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("terminal_schedule_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_validity_banner").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("2026", substring = true))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun test23_suburbanSpecialCasesAndFootnotes() {
        val doc = scheduleService.getActiveDocument(ScheduleDate(2025, 10, 15))!!

        // 1.8 OCR_CLEANED "10, 20"
        val deps18 = doc.departures.filter { it.directionId == "pdf_1_8_bl_to_d_piskavica" && it.rawTime == "10, 20" }
        assertEquals(2, deps18.size)
        assertTrue(deps18.all { it.reviewStatus == DepartureReviewStatus.OCR_CLEANED && it.departureMinutes == 620 })

        // 2.11 Bočac has no Sunday return departure
        val bocac = doc.lines.first { it.scheduleLineId == "pdf_2_11_bl_bocac" }
        val bocacSun = scheduleService.getTerminalSummariesForScheduleLine(bocac, now = blTime(2025, 10, 19, 8, 0), doc = doc)
        assertTrue(bocacSun.first { it.direction.originTerminalId == "banjaluka" }.operatesOnDay)
        assertFalse(bocacSun.first { it.direction.originTerminalId == "bocac" }.operatesOnDay)

        // 2.12 Krmine has 3 distinct origins and no Sunday service
        val krmine = doc.lines.first { it.scheduleLineId == "pdf_2_12_bl_krmine" }
        val krmineDirs = scheduleService.getDirectionsForLine(krmine.scheduleLineId, doc)
        assertEquals(3, krmineDirs.size)
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(krmine, now = blTime(2025, 10, 19, 8, 0), doc = doc).all { !it.operatesOnDay })

        // 2.13 Racune footnotes *, **, #
        val racuneCodes = doc.departures.filter {
            it.directionId.startsWith("pdf_2_13_") && !it.specialCode.isNullOrBlank()
        }.mapNotNull { it.specialCode }.toSet()
        assertEquals(setOf("*", "**", "#"), racuneCodes)

        // 3.8 Rakovac - Motike: 6,33* workday only
        val motike = doc.lines.first { it.scheduleLineId == "pdf_3_8_rakovac_motike" }
        val motikeWd = scheduleService.getTerminalSummariesForScheduleLine(motike, now = blTime(2025, 10, 15, 6, 0), doc = doc)
            .first { it.direction.originTerminalId == "motike" }
        val motikeSat = scheduleService.getTerminalSummariesForScheduleLine(motike, now = blTime(2025, 10, 18, 6, 0), doc = doc)
            .first { it.direction.originTerminalId == "motike" }
        assertTrue(motikeWd.departuresForDay.any { it.rawTime == "6,33*" })
        assertFalse(motikeSat.departuresForDay.any { it.rawTime == "6,33*" })

        // 3.20 separates Kola (workday) and Gornje Rekavice (weekend) origins
        val line320 = doc.lines.first { it.scheduleLineId == "pdf_3_20_bl_g_rekavice_kola" }
        val wd320 = scheduleService.getTerminalSummariesForScheduleLine(line320, now = blTime(2025, 10, 15, 8, 0), doc = doc)
        val sat320 = scheduleService.getTerminalSummariesForScheduleLine(line320, now = blTime(2025, 10, 18, 8, 0), doc = doc)
        assertTrue(wd320.first { it.direction.originTerminalId == "kola" }.operatesOnDay)
        assertFalse(wd320.first { it.direction.originTerminalId == "gornje_rekavice" }.operatesOnDay)
        assertFalse(sat320.first { it.direction.originTerminalId == "kola" }.operatesOnDay)
        assertTrue(sat320.first { it.direction.originTerminalId == "gornje_rekavice" }.operatesOnDay)

        // 3.21 workday only, 3.23 Saturday only, 3.24 workday only
        val l321 = doc.lines.first { it.scheduleLineId == "pdf_3_21_bl_g_rekavice_kola_radulovici_samare" }
        val l323 = doc.lines.first { it.scheduleLineId == "pdf_3_23_bl_kola_samare" }
        val l324 = doc.lines.first { it.scheduleLineId == "pdf_3_24_bl_konotari" }
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(l321, now = blTime(2025, 10, 15, 8, 0), doc = doc).all { it.operatesOnDay })
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(l321, now = blTime(2025, 10, 18, 8, 0), doc = doc).all { !it.operatesOnDay })
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(l323, now = blTime(2025, 10, 15, 8, 0), doc = doc).all { !it.operatesOnDay })
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(l323, now = blTime(2025, 10, 18, 8, 0), doc = doc).all { it.operatesOnDay })
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(l324, now = blTime(2025, 10, 15, 8, 0), doc = doc).all { it.operatesOnDay })
        assertTrue(scheduleService.getTerminalSummariesForScheduleLine(l324, now = blTime(2025, 10, 18, 8, 0), doc = doc).all { !it.operatesOnDay })
    }
}
