package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MapPreferences
import com.example.data.model.MapViewMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapModePersistenceRobolectricTest {

    @Test
    fun `default map view mode for new users is 3D and persists 2D toggle across restarts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = MapPreferences(context)
        context.getSharedPreferences("bl_bus_map_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        assertEquals("New users must default to 3D map mode", MapViewMode.MODE_3D, prefs.getMapViewMode())

        // Switch 3D -> 2D and simulate app restart with a fresh MapPreferences instance
        prefs.setMapViewMode(MapViewMode.MODE_2D)
        val reopenedAfter2D = MapPreferences(context)
        assertEquals(MapViewMode.MODE_2D, reopenedAfter2D.getMapViewMode())

        // Switch 2D -> 3D and verify persistence
        reopenedAfter2D.setMapViewMode(MapViewMode.MODE_3D)
        val reopenedAfter3D = MapPreferences(context)
        assertEquals(MapViewMode.MODE_3D, reopenedAfter3D.getMapViewMode())
    }
}
