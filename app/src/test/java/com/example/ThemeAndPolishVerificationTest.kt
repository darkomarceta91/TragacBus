package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MapPreferences
import com.example.data.model.AppThemeMode
import com.example.data.model.DataSourceMode
import com.example.data.model.LineDisplayMode
import com.example.data.model.LocationState
import com.example.data.model.MapTileStyle
import com.example.di.AppContainer
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.PlanningStep
import com.example.ui.map.components.DataInfoSheet
import com.example.ui.map.components.HomePlannerPanel
import com.example.ui.theme.BlBusDarkPalette
import com.example.ui.theme.BlBusLightPalette
import com.example.ui.theme.BlBusTheme
import com.example.ui.theme.resolveIsDarkTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies Light & Dark theme tokens, local persistence, non-disruptive theme switching,
 * removal of user-visible TEST/DEMO/DEBUG/Razvojni labels, and discrete "by darkom91" signature.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeAndPolishVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var prefs: MapPreferences

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bl_bus_map_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = MapPreferences(context)
    }

    private fun withVm(block: (vm: MainMapViewModel, latestState: () -> MainMapUiState) -> Unit) {
        val vm = MainMapViewModel(AppContainer(context))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var current = MainMapUiState()
        val job = scope.launch {
            vm.uiState.collect { current = it }
        }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            block(vm) {
                shadowOf(Looper.getMainLooper()).idle()
                current
            }
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `01 light grey palette matches exact requested hex values`() {
        assertFalse(BlBusLightPalette.isDark)
        assertEquals(Color(0xFFF1F3F5), BlBusLightPalette.bg)
        assertEquals(Color(0xFFE9EDF1), BlBusLightPalette.bgSecondary)
        assertEquals(Color(0xFFFFFFFF), BlBusLightPalette.surface)
        assertEquals(Color(0xFFF8F9FA), BlBusLightPalette.surfaceElevated)
        assertEquals(Color(0xFF2878C7), BlBusLightPalette.accent)
        assertEquals(Color(0xFF202B38), BlBusLightPalette.textPrimary)
        assertEquals(Color(0xFF687585), BlBusLightPalette.textSecondary)
        assertEquals(Color(0xFFE0E5EA), BlBusLightPalette.divider)
        assertEquals(Color(0xFFDCE2E8), BlBusLightPalette.border)
        assertEquals(Color(0xFF159B72), BlBusLightPalette.live)
        assertEquals(Color(0xFFD99022), BlBusLightPalette.warning)
        assertEquals(Color(0xFFD94B4B), BlBusLightPalette.error)
    }

    @Test
    fun `02 dark midnight blue palette remains preserved`() {
        assertTrue(BlBusDarkPalette.isDark)
        assertTrue(BlBusDarkPalette.bg != BlBusLightPalette.bg)
        assertTrue(BlBusDarkPalette.surface != BlBusLightPalette.surface)
        assertTrue(BlBusDarkPalette.textPrimary != BlBusLightPalette.textPrimary)
    }

    @Test
    fun `03 resolveIsDarkTheme handles light dark and system modes`() {
        assertTrue(resolveIsDarkTheme(AppThemeMode.DARK, systemIsDark = false))
        assertTrue(resolveIsDarkTheme(AppThemeMode.DARK, systemIsDark = true))
        assertFalse(resolveIsDarkTheme(AppThemeMode.LIGHT, systemIsDark = false))
        assertFalse(resolveIsDarkTheme(AppThemeMode.LIGHT, systemIsDark = true))
        assertFalse(resolveIsDarkTheme(AppThemeMode.SYSTEM, systemIsDark = false))
        assertTrue(resolveIsDarkTheme(AppThemeMode.SYSTEM, systemIsDark = true))
    }

    @Test
    fun `04 map preferences defaults to LIGHT and persists theme mode changes`() {
        assertEquals(AppThemeMode.LIGHT, prefs.getAppThemeMode())

        prefs.setAppThemeMode(AppThemeMode.DARK)
        assertEquals(AppThemeMode.DARK, MapPreferences(context).getAppThemeMode())

        prefs.setAppThemeMode(AppThemeMode.SYSTEM)
        assertEquals(AppThemeMode.SYSTEM, MapPreferences(context).getAppThemeMode())

        prefs.setAppThemeMode(AppThemeMode.LIGHT)
        assertEquals(AppThemeMode.LIGHT, MapPreferences(context).getAppThemeMode())
    }

    @Test
    fun `05 switching theme mode updates state immediately without rerunning planner`() = withVm { vm, state ->
        assertEquals(AppThemeMode.LIGHT, state().appThemeMode)
        val plannerBefore = vm.plannerInvocationCount
        val linesBefore = state().selectedLines
        val trackingBefore = state().activeBusTracking
        val modeBefore = state().lineDisplayMode

        vm.setAppThemeMode(AppThemeMode.DARK)
        assertEquals(AppThemeMode.DARK, state().appThemeMode)
        assertEquals(AppThemeMode.DARK, prefs.getAppThemeMode())
        assertEquals(plannerBefore, vm.plannerInvocationCount)
        assertEquals(linesBefore, state().selectedLines)
        assertEquals(trackingBefore, state().activeBusTracking)
        assertEquals(modeBefore, state().lineDisplayMode)

        vm.setAppThemeMode(AppThemeMode.SYSTEM)
        assertEquals(AppThemeMode.SYSTEM, state().appThemeMode)
        assertEquals(AppThemeMode.SYSTEM, prefs.getAppThemeMode())
        assertEquals(plannerBefore, vm.plannerInvocationCount)

        vm.setAppThemeMode(AppThemeMode.LIGHT)
        assertEquals(AppThemeMode.LIGHT, state().appThemeMode)
        assertEquals(plannerBefore, vm.plannerInvocationCount)
    }

    @Test
    fun `06 settings sheet shows Izgled theme options author signature and no test labels`() {
        val selectedModes = mutableListOf<AppThemeMode>()
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                DataInfoSheet(
                    appThemeMode = AppThemeMode.LIGHT,
                    onAppThemeModeChange = { selectedModes.add(it) },
                    dataSourceMode = DataSourceMode.BLINFO_LIVE,
                    mapTileStyle = MapTileStyle.CARTO_POSITRON,
                    onDataSourceChange = {},
                    onMapTileStyleChange = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Podešavanja").assertIsDisplayed()
        composeRule.onNodeWithText("Izgled").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_light_option").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_dark_option").performClick()
        composeRule.onNodeWithTag("theme_mode_system_option").performClick()
        assertEquals(listOf(AppThemeMode.DARK, AppThemeMode.SYSTEM), selectedModes)

        composeRule.onNodeWithTag("about_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("O aplikaciji").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_author_signature").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("by darkom91").assertIsDisplayed()

        // Ensure no user-visible test/demo/debug/dev labels appear
        assertEquals(0, composeRule.onAllNodesWithText("TEST", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("DEMO", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("DEBUG", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Razvojni", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `07 home planner panel renders cleanly under light theme`() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                HomePlannerPanel(
                    planner = HomePlannerState(currentStep = PlanningStep.DESTINATION),
                    locationState = LocationState(),
                    lineDisplayMode = LineDisplayMode.SELECTED,
                    onToggleExpanded = {},
                    onDestinationClick = {},
                    onChooseMyLocationOrigin = {},
                    onChooseManualStopOrigin = {},
                    onOpenManualOriginSearch = {},
                    onBackStep = {},
                    onNewTrip = {},
                    onReopenResults = {},
                    onExploreAllLinesClick = {},
                    onClearClick = {},
                )
            }
        }

        composeRule.onNodeWithText("Gdje želiš da ideš?").assertIsDisplayed()
        composeRule.onNodeWithTag("home_destination_field").assertIsDisplayed()
    }

    @Test
    fun `08 strings xml has author signature and zero forbidden test or demo labels`() {
        assertEquals("by darkom91", context.getString(R.string.author_signature))
        assertEquals("BL BUS", context.getString(R.string.app_name))
        assertEquals("Podešavanja", context.getString(R.string.data_source_title))
        assertEquals("Izgled", context.getString(R.string.appearance_section_title))
        assertEquals("Svijetla", context.getString(R.string.appearance_light))
        assertEquals("Tamna", context.getString(R.string.appearance_dark))
        assertEquals("Automatski (prema sistemu)", context.getString(R.string.appearance_system))
        assertEquals("O aplikaciji", context.getString(R.string.about_section_title))

        val stringsFile = File("src/main/res/values/strings.xml").takeIf { it.exists() }
            ?: File("app/src/main/res/values/strings.xml")
        assertTrue("strings.xml should exist for resource audit", stringsFile.exists())
        val content = stringsFile.readText()
        val valueRegex = Regex("""<string[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val forbidden = listOf(
            "TEST PODACI",
            "TEST VERSION",
            "TEST BUILD",
            "DEMO",
            "DEBUG VERSION",
            "DEVELOPMENT VERSION",
            "Razvojni",
            "MOCK",
        )
        val violations = mutableListOf<String>()
        for (match in valueRegex.findAll(content)) {
            val value = match.groupValues[1]
            for (term in forbidden) {
                if (value.contains(term, ignoreCase = true)) {
                    violations.add("Forbidden '$term' found in string: $value")
                }
            }
        }
        assertTrue("Unexpected user-visible test/demo/debug labels: $violations", violations.isEmpty())
    }
}
