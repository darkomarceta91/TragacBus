package com.example

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.BusRoute
import com.example.data.model.DepartureReviewStatus
import com.example.data.model.ScheduleDate
import com.example.data.model.ScheduleDateTime
import com.example.data.model.ScheduleDeparture
import com.example.data.model.ScheduleDirection
import com.example.data.model.ScheduleDocument
import com.example.data.model.ScheduleLine
import com.example.data.model.ScheduleMappingStatus
import com.example.data.model.ScheduleRegime
import com.example.data.model.ScheduleValidity
import com.example.data.model.ScheduleValidityStatus
import com.example.data.model.SchoolBreakPeriod
import com.example.data.model.ServiceDayType
import com.example.data.model.TerminalGpsMatchStatus
import com.example.service.JourneyPlannerService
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
 * Verifies multi-version timetable management, UNVERIFIED safety guards,
 * overlapping VALID conflict detection, REGULAR vs REDUCED school-break regimes,
 * resolved/unresolved anomalies between 2025 and the 24 single-line urban PDFs,
 * and strict GPS/planner separation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduleVersioningTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var scheduleService: ScheduleService
    private val zone: TimeZone = TimeZone.getTimeZone("Europe/Sarajevo")

    private fun blTime(y: Int, m: Int, d: Int, h: Int, min: Int): ScheduleDateTime =
        ScheduleDateTime.of(y, m, d, h, min, zone)

    private fun makeSyntheticDoc(
        version: String,
        validFrom: String,
        validUntil: String,
        status: ScheduleValidityStatus,
        lineId: String = "BL_10",
        appLineId: String = "10",
        dirId: String = "10_as_to_obilicevo",
        minutes: Int = 325,
    ): ScheduleDocument = ScheduleDocument(
        validity = ScheduleValidity(
            validFrom = validFrom,
            validUntil = validUntil,
            status = status,
            sourceDocument = "test_$version.pdf",
            scheduleVersion = version,
        ),
        lines = listOf(
            ScheduleLine(
                scheduleLineId = lineId,
                appLineId = appLineId,
                lineNumber = appLineId,
                displayName = "Test $appLineId",
                mappingStatus = ScheduleMappingStatus.MAPPED,
            )
        ),
        directions = listOf(
            ScheduleDirection(
                directionId = dirId,
                scheduleLineId = lineId,
                originTerminalId = "as",
                originTerminalName = "Autobuska stanica",
                destinationTerminalId = "ob",
                destinationTerminalName = "Obilićevo",
                directionName = "AS → Obilićevo",
                routeVariantId = "test_var",
            )
        ),
        departures = listOf(
            ScheduleDeparture(
                departureId = "${version}_dep_1",
                directionId = dirId,
                departureMinutes = minutes,
                rawTime = "%02d:%02d".format(minutes / 60, minutes % 60),
                serviceDayType = ServiceDayType.WORKDAY,
                sourcePage = 1,
            )
        ),
    )

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        scheduleService = ScheduleService(context = app, includeArchiveDocs = true)
    }

    @Test
    fun v00_defaultServiceLoadsOnly2026Schedule() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val runtimeService = ScheduleService(context = app)
        val docs = runtimeService.getDocuments()
        assertEquals(1, docs.size)
        assertEquals("2026_unverified_24lines", docs.first().validity.scheduleVersion)
        assertEquals("2026_unverified_24lines", runtimeService.getActiveDocument(ScheduleDate(2026, 12, 25))?.validity?.scheduleVersion)
    }

    @Test
    fun v01_bothVersionsLoadedAndUnverifiedNeverAutoActivated() {
        val docs = scheduleService.getDocuments()
        assertEquals(2, docs.size)
        val doc2025 = docs.first { it.validity.scheduleVersion == "2025-09-01_2025-12-31" }
        val doc2026 = docs.first { it.validity.scheduleVersion == "2026_unverified_24lines" }

        assertEquals(ScheduleValidityStatus.UNVERIFIED, doc2026.validity.status)
        assertEquals("", doc2026.validity.validFrom)
        assertEquals("", doc2026.validity.validUntil)
        assertEquals("2026-12-25", doc2026.validity.lastCheckedAt)

        // At 2026-12-25, active document must remain dated 2025 doc (marked EXPIRED), NOT auto-activate UNVERIFIED
        val activeToday = scheduleService.getActiveDocument(ScheduleDate(2026, 12, 25))!!
        assertEquals(doc2025.validity.scheduleVersion, activeToday.validity.scheduleVersion)
        assertEquals(ScheduleValidityStatus.EXPIRED, scheduleService.getValidityStatus(activeToday, ScheduleDate(2026, 12, 25)))
    }

    @Test
    fun v02_activationTransitionAndFutureVersionNotEarly() {
        val oldDoc = makeSyntheticDoc("v_old", "2025-09-01", "2025-12-31", ScheduleValidityStatus.VALID, minutes = 325)
        val newDoc = makeSyntheticDoc("v_new", "2026-01-01", "2026-06-30", ScheduleValidityStatus.VALID, minutes = 330)
        val unvDoc = makeSyntheticDoc("v_unv", "", "", ScheduleValidityStatus.UNVERIFIED, minutes = 340)
        val svc = ScheduleService(preloadedDocuments = listOf(oldDoc, newDoc, unvDoc))

        // Before transition: oldDoc active, newDoc is future (NOT active early)
        assertEquals("v_old", svc.getActiveDocument(ScheduleDate(2025, 12, 31))?.validity?.scheduleVersion)
        assertTrue(newDoc.validity.isFutureAt(ScheduleDate(2025, 12, 31)))

        // On transition day: newDoc activates automatically
        assertEquals("v_new", svc.getActiveDocument(ScheduleDate(2026, 1, 1))?.validity?.scheduleVersion)
        assertFalse(newDoc.validity.isFutureAt(ScheduleDate(2026, 1, 1)))

        // After expiration of newDoc: falls back to dated expired doc, never UNVERIFIED
        val after = svc.getActiveDocument(ScheduleDate(2026, 7, 15))!!
        assertEquals("v_new", after.validity.scheduleVersion)
        assertEquals(ScheduleValidityStatus.EXPIRED, svc.getValidityStatus(after, ScheduleDate(2026, 7, 15)))
        assertTrue(svc.detectVersionConflicts().isEmpty())
    }

    @Test
    fun v03_overlappingValidVersionsFlagConflict() {
        val vA = makeSyntheticDoc("v_a", "2026-01-01", "2026-06-30", ScheduleValidityStatus.VALID)
        val vB = makeSyntheticDoc("v_b", "2026-05-01", "2026-12-31", ScheduleValidityStatus.VALID)
        val svc = ScheduleService(preloadedDocuments = listOf(vA, vB))

        val conflicts = svc.detectVersionConflicts()
        assertEquals(1, conflicts.size)
        val c = conflicts.first()
        assertEquals("10", c.lineKey)
        assertEquals("10_as_to_obilicevo", c.directionId)
        assertEquals("2026-05-01", c.overlapFrom)
        assertEquals("2026-06-30", c.overlapUntil)

        // Real repository documents have NO overlapping VALID conflicts
        assertTrue(scheduleService.detectVersionConflicts().isEmpty())
    }

    @Test
    fun v04_all24UrbanLinesMappedInNewVersionIncluding9CAnd12() {
        val doc2026 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2026_unverified_24lines" }
        val stats = scheduleService.computeValidationStats(doc2026)!!
        assertEquals(24, stats.totalPdfLines)
        assertEquals(24, stats.mappedUrbanLines)
        assertEquals(0, stats.needsReviewMappingLines)
        assertEquals(0, stats.unmappedSuburbanLines)
        assertTrue(stats.missingCatalogLines.isEmpty())
        assertEquals(51, doc2026.directions.size)
        assertEquals(6652, stats.totalDepartures)

        // Line 9C is MAPPED in 2026, absent in 2025
        val line9c = scheduleService.findLineByAppLineId("9C", includeNeedsReview = false, doc = doc2026)
        assertNotNull(line9c)
        assertEquals(ScheduleMappingStatus.MAPPED, line9c!!.mappingStatus)
        val dirs9c = scheduleService.getDirectionsForLine(line9c.scheduleLineId, doc2026)
        assertEquals(2, dirs9c.size)

        // Line 12 is MAPPED with Rebrovac in 2026, NEEDS_REVIEW in 2025
        val line12New = scheduleService.findLineByAppLineId("12", includeNeedsReview = false, doc = doc2026)
        assertNotNull(line12New)
        assertTrue(line12New!!.displayName.contains("Rebrovac"))
        val dirs12New = scheduleService.getDirectionsForLine(line12New.scheduleLineId, doc2026)
        assertTrue(dirs12New.any { it.originTerminalId == "rebrovac" })

        val doc2025 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2025-09-01_2025-12-31" }
        assertNull(scheduleService.findLineByAppLineId("9C", includeNeedsReview = true, doc = doc2025))
        assertNull(scheduleService.findLineByAppLineId("12", includeNeedsReview = false, doc = doc2025))
    }

    @Test
    fun v05_resolvedTyposAndSpecialCasesInNew24Pdfs() {
        val doc2026 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2026_unverified_24lines" }

        // Line 10 Saturday AS: 11:35 clearly present (no 44,35)
        val l10Sat = scheduleService.getTerminalSummariesForAppLine("10", now = blTime(2026, 12, 26, 8, 0), doc = doc2026)
            .first { it.direction.directionId == "10_as_to_obilicevo" }
        assertTrue(l10Sat.departuresForDay.any { it.formattedTime == "11:35" })
        assertTrue(l10Sat.departuresForDay.none { it.rawTime == "44,35" })

        // Line 6 Saračica WD/Sat: 08:50 clearly present (no 8,500)
        val l6SarWd = scheduleService.getTerminalSummariesForAppLine("6", now = blTime(2026, 12, 28, 8, 0), doc = doc2026)
            .first { it.direction.directionId == "6_saracica_to_as" }
        assertTrue(l6SarWd.departuresForDay.any { it.formattedTime == "08:50" })
        assertTrue(l6SarWd.departuresForDay.none { it.rawTime == "8,500" })

        // Line 1 Ortopedija WD: single 20:30 (no duplicate)
        val l1OrtWd = scheduleService.getTerminalSummariesForAppLine("1", now = blTime(2026, 12, 28, 8, 0), doc = doc2026)
            .first { it.direction.directionId == "1_ortopedija_origin" }
        assertEquals(1, l1OrtWd.departuresForDay.count { it.formattedTime == "20:30" })

        // Line 13P Petrićevac WD: clean 14:00 (no stray apostrophe), new 06:55, Obilićevo 23:00
        val l13pWd = scheduleService.getTerminalSummariesForAppLine("13P", now = blTime(2026, 12, 28, 8, 0), doc = doc2026)
        val pet = l13pWd.first { it.direction.directionId == "13p_petricevac_to_obilicevo" }
        val ob = l13pWd.first { it.direction.directionId == "13p_obilicevo_to_petricevac" }
        assertTrue(pet.departuresForDay.any { it.formattedTime == "14:00" && !it.rawTime.contains("'") })
        assertTrue(pet.departuresForDay.any { it.formattedTime == "06:55" })
        assertTrue(ob.departuresForDay.any { it.formattedTime == "23:00" })

        // Line 3B new 04:30 Debeljaci and 23:00 ETF
        val l3bWd = scheduleService.getTerminalSummariesForAppLine("3B", now = blTime(2026, 12, 28, 8, 0), doc = doc2026)
        assertEquals("04:30", l3bWd.first { it.direction.originTerminalId == "debeljaci" }.departuresForDay.first().formattedTime)
        assertEquals("23:00", l3bWd.first { it.direction.originTerminalId == "etf" }.departuresForDay.last().formattedTime)

        // Line 20 weekend completely removed in v2 (workday only)
        val l20Sat = scheduleService.getTerminalSummariesForAppLine("20", now = blTime(2026, 12, 26, 9, 0), doc = doc2026)
        assertTrue(l20Sat.all { !it.operatesOnDay && it.departuresForDay.isEmpty() })

        // Line 1.5 suburban anomalies remain preserved in 2025 historical JSON
        val doc2025 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2025-09-01_2025-12-31" }
        val barlovciReview = doc2025.departures.filter {
            it.directionId == "pdf_1_5_barlovci_to_zaluzani" && it.reviewStatus == DepartureReviewStatus.NEEDS_REVIEW
        }
        assertEquals(4, barlovciReview.size)
    }

    @Test
    fun v06_regularVsReducedRegimeAndLegendCodes() {
        val doc2026 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2026_unverified_24lines" }
        assertTrue(scheduleService.hasReducedRegime(doc2026))

        // Line 20 Incel 16h: REGULAR=16:10, REDUCED=16:08
        val l20Reg = scheduleService.getTerminalSummariesForAppLine(
            "20", now = blTime(2026, 12, 28, 8, 0), doc = doc2026, regime = ScheduleRegime.REGULAR
        ).first { it.direction.directionId == "20_incel_to_paprikovac" }
        val l20Red = scheduleService.getTerminalSummariesForAppLine(
            "20", now = blTime(2026, 12, 28, 8, 0), doc = doc2026, regime = ScheduleRegime.REDUCED
        ).first { it.direction.directionId == "20_incel_to_paprikovac" }
        assertTrue(l20Reg.departuresForDay.any { it.formattedTime == "16:10" })
        assertTrue(l20Red.departuresForDay.any { it.formattedTime == "16:08" })

        // Line 39A Drakulić WD: REGULAR=11 trips, REDUCED=5 trips
        val l39aReg = scheduleService.getTerminalSummariesForAppLine(
            "39A", now = blTime(2026, 12, 28, 8, 0), doc = doc2026, regime = ScheduleRegime.REGULAR
        ).first { it.direction.directionId == "39a_drakulic_to_centar" }
        val l39aRed = scheduleService.getTerminalSummariesForAppLine(
            "39A", now = blTime(2026, 12, 28, 8, 0), doc = doc2026, regime = ScheduleRegime.REDUCED
        ).first { it.direction.directionId == "39a_drakulic_to_centar" }
        assertEquals(11, l39aReg.departuresForDay.size)
        assertEquals(5, l39aRed.departuresForDay.size)

        // Line 19 Sunday 18:45: REGULAR has NO 'т', REDUCED has 'т'
        val l19SunReg = scheduleService.getTerminalSummariesForAppLine(
            "19", now = blTime(2026, 12, 27, 10, 0), doc = doc2026, regime = ScheduleRegime.REGULAR
        ).first { it.direction.directionId == "19_sargovac_to_centar" }
        val l19SunRed = scheduleService.getTerminalSummariesForAppLine(
            "19", now = blTime(2026, 12, 27, 10, 0), doc = doc2026, regime = ScheduleRegime.REDUCED
        ).first { it.direction.directionId == "19_sargovac_to_centar" }
        assertNull(l19SunReg.departuresForDay.first { it.formattedTime == "18:45" }.specialCode)
        assertEquals("т", l19SunRed.departuresForDay.first { it.formattedTime == "18:45" }.specialCode)
        assertFalse("Documented 'т' legend should NOT trigger uninterpreted flag", l19SunRed.hasUninterpretedCodes)

        // Documented legends 'г', 'л', 'м', 'п' do NOT trigger uninterpreted flag
        val l3 = scheduleService.getTerminalSummariesForAppLine("3", now = blTime(2026, 12, 28, 8, 0), doc = doc2026).first()
        val l6 = scheduleService.getTerminalSummariesForAppLine("6", now = blTime(2026, 12, 28, 8, 0), doc = doc2026).first { it.direction.directionId == "6_as_to_laus" }
        val l1 = scheduleService.getTerminalSummariesForAppLine("1", now = blTime(2026, 12, 28, 8, 0), doc = doc2026).first { it.direction.directionId == "1_nova_bolnica_origin" }
        assertFalse(l3.hasUninterpretedCodes)
        assertFalse(l6.hasUninterpretedCodes)
        assertFalse(l1.hasUninterpretedCodes)

        // Line 13A lowercase 'б', 'к', 'кб' now use the user-confirmed legend while keeping raw codes intact
        val l13a = scheduleService.getTerminalSummariesForAppLine("13A", now = blTime(2026, 12, 26, 10, 0), doc = doc2026)
            .first { it.direction.directionId == "13a_nova_bolnica_to_zaluzani" }
        assertFalse(l13a.hasUninterpretedCodes)
        assertTrue(l13a.departuresForDay.any { it.specialCode == "б" })
        assertTrue(l13a.departuresForDay.any { it.specialCode == "к" })
        assertTrue(l13a.departuresForDay.any { it.specialCode == "кб" })
        assertEquals("za Barlovce", l13a.resolvedCodeExplanations["б"])
        assertEquals("za Kuljane", l13a.resolvedCodeExplanations["к"])
        assertEquals("do Kuljana i Barlovaca", l13a.resolvedCodeExplanations["кб"])

        // Line 39 Sat/Sun Rakovačke Bare note preserved
        val l39Sat = scheduleService.getTerminalSummariesForAppLine("39", now = blTime(2026, 12, 26, 10, 0), doc = doc2026).first()
        assertTrue(l39Sat.notes.any { it.contains("Rakovačkih Bara") })

        // Line 6 Sat REDUCED includes PDF's 22:45 while REGULAR ends at 22:25
        val l6SatReg = scheduleService.getTerminalSummariesForAppLine("6", now = blTime(2026, 12, 26, 10, 0), doc = doc2026, regime = ScheduleRegime.REGULAR)
            .first { it.direction.directionId == "6_as_to_saracica" }
        val l6SatRed = scheduleService.getTerminalSummariesForAppLine("6", now = blTime(2026, 12, 26, 10, 0), doc = doc2026, regime = ScheduleRegime.REDUCED)
            .first { it.direction.directionId == "6_as_to_saracica" }
        assertEquals("22:25", l6SatReg.departuresForDay.last().formattedTime)
        assertEquals("22:45", l6SatRed.departuresForDay.last().formattedTime)
    }

    @Test
    fun v07_plannerConfigAndGpsSeparationPreserved() {
        assertTrue(JourneyPlannerService.PlannerConfig().requireActiveBus)
        assertNull(scheduleService.getIntermediateStopEtaFromSchedule("stop_any"))
        val doc2026 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2026_unverified_24lines" }
        scheduleService.getMappedLines(doc2026).forEach { line ->
            val sums = scheduleService.getTerminalSummariesForScheduleLine(
                scheduleLine = line,
                now = blTime(2026, 12, 28, 12, 0),
                liveVehicles = emptyList(),
                doc = doc2026,
            )
            sums.forEach { s ->
                assertFalse(s.isLiveGpsConfirmed)
                assertEquals(TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS, s.gpsStatus)
                assertFalse(s.canBeUsedAsIntermediateStopEta)
            }
        }
    }

    @Test
    fun v08_sheetDefaultsDirectlyTo2026WithoutVersionPicker() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val runtimeService = ScheduleService(context = app)
        val routes = listOf(
            BusRoute("9C", "Česma - Most (Vrbas) - Centar", "#1E88E5", "linija-9c", "gradska", emptyList(), emptyList()),
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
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
        // 2026 schedule is loaded directly: 9C is present with regime toggle and NO 2025 version picker
        val listNode = composeRule.onNode(hasScrollToIndexAction())
        listNode.performScrollToNode(hasTestTag("schedule_regime_regular"))
        composeRule.onNodeWithTag("schedule_regime_regular").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_regime_reduced").assertIsDisplayed()
        listNode.performScrollToNode(hasTestTag("schedule_direction_card_9c_cesma_to_centar"))
        composeRule.onNodeWithTag("schedule_direction_card_9c_cesma_to_centar").assertIsDisplayed()
    }

    @Test
    fun v09_allSixDayRegimeCombinationsDistinctAndNeverGuessReduced() {
        val doc2026 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2026_unverified_24lines" }
        assertFalse(doc2026.hasSchoolBreakCalendar)

        val combos = doc2026.departures.groupingBy { it.serviceDayType to it.regime }.eachCount()
        assertEquals(6, combos.size)
        assertEquals(1551, combos[ServiceDayType.WORKDAY to ScheduleRegime.REGULAR])
        assertEquals(1296, combos[ServiceDayType.WORKDAY to ScheduleRegime.REDUCED])
        assertEquals(1030, combos[ServiceDayType.SATURDAY to ScheduleRegime.REGULAR])
        assertEquals(1027, combos[ServiceDayType.SATURDAY to ScheduleRegime.REDUCED])
        assertEquals(876, combos[ServiceDayType.SUNDAY_HOLIDAY to ScheduleRegime.REGULAR])
        assertEquals(872, combos[ServiceDayType.SUNDAY_HOLIDAY to ScheduleRegime.REDUCED])

        // Without school-break calendar, resolveRegime MUST default to REGULAR and never treat REDUCED as Sat/Holiday
        val monday = ScheduleDate(2026, 12, 28)
        assertEquals(ScheduleRegime.REGULAR, scheduleService.resolveRegime(monday, doc2026, null))
        assertEquals(ScheduleRegime.REDUCED, scheduleService.resolveRegime(monday, doc2026, ScheduleRegime.REDUCED))

        val l39aAuto = scheduleService.getTerminalSummariesForAppLine("39A", now = blTime(2026, 12, 28, 8, 0), doc = doc2026)
            .first { it.direction.directionId == "39a_drakulic_to_centar" }
        assertEquals(ServiceDayType.WORKDAY, l39aAuto.effectiveDayType)
        assertEquals(ScheduleRegime.REGULAR, l39aAuto.regime)
        assertFalse(l39aAuto.isRegimeOverride)
        assertTrue(l39aAuto.isRegimeUnconfirmed)
        assertEquals(11, l39aAuto.departuresForDay.size)

        // When a confirmed SchoolBreakPeriod IS present, only dates inside it resolve to REDUCED
        val docWithCalendar = doc2026.copy(
            hasSchoolBreakCalendar = true,
            schoolBreakPeriods = listOf(SchoolBreakPeriod("2026-12-28", "2027-01-15", "Zimski raspust")),
        )
        assertEquals(ScheduleRegime.REDUCED, scheduleService.resolveRegime(ScheduleDate(2026, 12, 28), docWithCalendar, null))
        assertEquals(ScheduleRegime.REGULAR, scheduleService.resolveRegime(ScheduleDate(2027, 1, 16), docWithCalendar, null))
    }

    @Test
    fun v10_line13AConfirmedLegendScopedAndPreservesRawCodes() {
        val doc2025 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2025-09-01_2025-12-31" }
        val doc2026 = scheduleService.getDocuments().first { it.validity.scheduleVersion == "2026_unverified_24lines" }

        // Direct resolver checks for all three confirmed interpretations (both uppercase 2025 and lowercase 2026)
        assertEquals("za Kuljane", ScheduleService.resolveSpecialCodeExplanation("13A", "К"))
        assertEquals("za Kuljane", ScheduleService.resolveSpecialCodeExplanation("13A", "к"))
        assertEquals("za Barlovce", ScheduleService.resolveSpecialCodeExplanation("13A", "Б"))
        assertEquals("za Barlovce", ScheduleService.resolveSpecialCodeExplanation("13A", "б"))
        assertEquals("do Kuljana i Barlovaca", ScheduleService.resolveSpecialCodeExplanation("13A", "КБ"))
        assertEquals("do Kuljana i Barlovaca", ScheduleService.resolveSpecialCodeExplanation("13A", "кб"))

        // Strict line scoping: NEVER apply 13A codes to other lines, and keep 'п' line-specific
        assertNull(ScheduleService.resolveSpecialCodeExplanation("10", "К"))
        assertNull(ScheduleService.resolveSpecialCodeExplanation("10", "Б"))
        assertNull(ScheduleService.resolveSpecialCodeExplanation("10", "КБ"))
        assertNull(ScheduleService.resolveSpecialCodeExplanation("13", "б"))
        assertNull(ScheduleService.resolveSpecialCodeExplanation("13", "к"))
        assertEquals("do Priječana", ScheduleService.resolveSpecialCodeExplanation("1", "п"))
        assertEquals("Centar – Park Petar Kočić", ScheduleService.resolveSpecialCodeExplanation("20", "п"))
        assertNull(ScheduleService.resolveSpecialCodeExplanation("10", "п"))

        // Confirm К/Б/КБ/б/к/кб (and Latin lookalikes) appear EXCLUSIVELY on Line 13A in both assets
        val targetCodes = setOf("К", "Б", "КБ", "к", "б", "кб", "K", "B", "KB", "k", "b", "kb")
        listOf(doc2025, doc2026).forEach { doc ->
            val dirToApp = doc.directions.associate { dir ->
                val line = doc.lines.first { it.scheduleLineId == dir.scheduleLineId }
                dir.directionId to line.appLineId
            }
            val matchedAppLines = doc.departures
                .filter { it.specialCode?.trim() in targetCodes }
                .map { dirToApp[it.directionId] }
                .toSet()
            assertEquals(setOf("13A"), matchedAppLines)
        }
        assertEquals(95, doc2025.departures.count { it.specialCode == "Б" })
        assertEquals(93, doc2025.departures.count { it.specialCode == "К" })
        assertEquals(8, doc2025.departures.count { it.specialCode == "КБ" })
        assertEquals(173, doc2026.departures.count { it.specialCode == "б" })
        assertEquals(171, doc2026.departures.count { it.specialCode == "к" })
        assertEquals(27, doc2026.departures.count { it.specialCode == "кб" })
    }

    @Test
    fun v11_uiDisplays13ACodeExplanationsAndUnconfirmedRegimeNote() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val runtimeService = ScheduleService(context = app)
        val routes = listOf(
            BusRoute("13A", "Nova bolnica - Zalužani", "#1E88E5", "linija-13a", "gradska", emptyList(), emptyList()),
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                TerminalScheduleSheet(
                    scheduleService = runtimeService,
                    routes = routes,
                    liveVehicles = emptyList(),
                    staleTrackerIds = emptySet(),
                    initialLineCode = "13A",
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("schedule_day_saturday").performClick()
        composeRule.waitForIdle()
        val listNode = composeRule.onNode(hasScrollToIndexAction())
        listNode.performScrollToNode(hasTestTag("schedule_regime_unconfirmed_note"))
        composeRule.onNodeWithTag("schedule_regime_unconfirmed_note").assertIsDisplayed()
        listNode.performScrollToNode(hasTestTag("schedule_code_legend_13a_nova_bolnica_to_zaluzani"))
        composeRule.onNodeWithTag("schedule_code_legend_13a_nova_bolnica_to_zaluzani").assertIsDisplayed()
        composeRule.onNodeWithText("б = za Barlovce", substring = false).assertIsDisplayed()
        composeRule.onNodeWithText("к = za Kuljane", substring = false).assertIsDisplayed()
        composeRule.onNodeWithText("кб = do Kuljana i Barlovaca", substring = false).assertIsDisplayed()
    }
}
