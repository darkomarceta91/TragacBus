package com.example.data

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import java.util.Calendar
import java.util.Locale

/**
 * Bundled development dataset representing real corridors and stops in Banja Luka.
 * Preserves multi-segment `ways`, separate physical stops that share the same name,
 * and does not rely on pre-sorted stop order.
 */
object BanjaLukaSeedData {

    // Robna kuća Boska / Trg Krajine, Centar Banje Luke
    val banjaLukaCenter = GeoCoord(lat = 44.76929, lon = 17.18956)

    private fun nextDepartures(offsetMinutes: List<Int>): List<String> {
        val cal = Calendar.getInstance()
        return offsetMinutes.map { addMin ->
            val c = cal.clone() as Calendar
            c.add(Calendar.MINUTE, addMin)
            String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
        }
    }

    fun buildStops(): List<BusStop> = listOf(
        // Intentionally two distinct physical stops sharing the name "Centar – Pošta"
        BusStop(
            id = "stop_centar_posta_n",
            name = "Centar – Pošta",
            lat = 44.7724,
            lon = 17.1907,
            lines = listOf("13", "13A", "13B", "14", "17"),
            directionHint = "Preko Mladena Stojanovića / Sjever",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(6, 18, 30)),
                "13A" to nextDepartures(listOf(11, 26, 41)),
                "13B" to nextDepartures(listOf(17, 37)),
                "14" to nextDepartures(listOf(9, 24, 39)),
            ),
        ),
        BusStop(
            id = "stop_centar_posta_s",
            name = "Centar – Pošta",
            lat = 44.7719,
            lon = 17.1913,
            lines = listOf("13", "14", "17"),
            directionHint = "Ka Obilićevu / Starčevici",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(8, 20, 32)),
                "14" to nextDepartures(listOf(14, 29, 44)),
            ),
        ),
        // Intentionally unsorted order relative to route direction
        BusStop(
            id = "stop_lazarevo_raskrsce",
            name = "Lazarevo – Raskršće",
            lat = 44.7952,
            lon = 17.1932,
            lines = listOf("13", "13A", "13B"),
            directionHint = "Knjaza Miloša",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(10, 22, 34)),
                "13B" to nextDepartures(listOf(15, 35)),
            ),
        ),
        BusStop(
            id = "stop_pozoriste",
            name = "Pozorište",
            lat = 44.7745,
            lon = 17.1924,
            lines = listOf("13", "13A", "13B", "14"),
            directionHint = "Narodno pozorište RS",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(5, 17, 29)),
                "13A" to nextDepartures(listOf(12, 27)),
            ),
        ),
        BusStop(
            id = "stop_mljekara",
            name = "Mljekara",
            lat = 44.7824,
            lon = 17.1958,
            lines = listOf("13", "13A"),
            directionHint = "Mladena Stojanovića",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(9, 21, 33)),
            ),
        ),
        BusStop(
            id = "stop_pmf",
            name = "PMF – Park Mladen Stojanović",
            lat = 44.7790,
            lon = 17.1945,
            lines = listOf("13", "13A", "14"),
            directionHint = "Park Mladena Stojanovića",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(7, 19, 31)),
                "13A" to nextDepartures(listOf(14, 29)),
            ),
        ),
        BusStop(
            id = "stop_lesnina",
            name = "Lesnina",
            lat = 44.7878,
            lon = 17.1965,
            lines = listOf("13", "13A"),
            directionHint = "Knjaza Miloša",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(12, 24, 36)),
            ),
        ),
        BusStop(
            id = "stop_lazarevo_okretnica",
            name = "Lazarevo – Okretnica",
            lat = 44.8012,
            lon = 17.1930,
            lines = listOf("13", "13B"),
            directionHint = "Početna / Krajnja stanica",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(13, 25, 37)),
                "13B" to nextDepartures(listOf(19, 39)),
            ),
        ),
        BusStop(
            id = "stop_zaluzani_ulaz",
            name = "Zalužani – Centar",
            lat = 44.8110,
            lon = 17.1948,
            lines = listOf("13A"),
            directionHint = "Sjeverni pravac",
            scheduledDepartures = mapOf(
                "13A" to nextDepartures(listOf(16, 31, 46)),
            ),
        ),
        BusStop(
            id = "stop_autobuska_stanica",
            name = "Autobuska stanica",
            lat = 44.7877,
            lon = 17.1852,
            lines = listOf("13B"),
            directionHint = "Glavna autobuska stanica",
            scheduledDepartures = mapOf(
                "13B" to nextDepartures(listOf(7, 27, 47)),
            ),
        ),
        BusStop(
            id = "stop_novo_groblje",
            name = "Novo groblje",
            lat = 44.7815,
            lon = 17.1774,
            lines = listOf("13B"),
            directionHint = "Zapadni krak",
            scheduledDepartures = mapOf(
                "13B" to nextDepartures(listOf(12, 32, 52)),
            ),
        ),
        BusStop(
            id = "stop_vodovod",
            name = "Vodovod",
            lat = 44.7676,
            lon = 17.1912,
            lines = listOf("13", "17"),
            directionHint = "Kralja Petra I Karađorđevića",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(6, 18, 30)),
            ),
        ),
        BusStop(
            id = "stop_zeleni_most",
            name = "Zeleni most",
            lat = 44.7606,
            lon = 17.1932,
            lines = listOf("13", "17"),
            directionHint = "Obilićevo",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(11, 23, 35)),
            ),
        ),
        BusStop(
            id = "stop_obilicevo_bema",
            name = "Obilićevo – Bema",
            lat = 44.7565,
            lon = 17.1918,
            lines = listOf("13"),
            directionHint = "Krajnja stanica",
            scheduledDepartures = mapOf(
                "13" to nextDepartures(listOf(14, 26, 38)),
            ),
        ),
        BusStop(
            id = "stop_borik_campus",
            name = "Borik – Kampus",
            lat = 44.7736,
            lon = 17.2066,
            lines = listOf("14"),
            directionHint = "Bulevar vojvode Petra Bojovića",
            scheduledDepartures = mapOf(
                "14" to nextDepartures(listOf(8, 23, 38)),
            ),
        ),
        BusStop(
            id = "stop_starcevica_jug",
            name = "Starčevica – Okretnica",
            lat = 44.7609,
            lon = 17.2116,
            lines = listOf("14"),
            directionHint = "Bulevar vojvode Stepe Stepanovića",
            scheduledDepartures = mapOf(
                "14" to nextDepartures(listOf(12, 27, 42)),
            ),
        ),
        // Stop with NO official schedule on line 17 to demonstrate honest unavailable ETA state
        BusStop(
            id = "stop_nova_bolnica",
            name = "Nova bolnica – UKC",
            lat = 44.7778,
            lon = 17.1705,
            lines = listOf("17"),
            directionHint = "Paprikovac",
            scheduledDepartures = emptyMap(),
        ),
    )

    fun buildRoutes(allStops: List<BusStop>): List<BusRoute> {
        fun stopsFor(code: String): List<BusStop> = allStops.filter { code in it.lines }

        return listOf(
            BusRoute(
                code = "13",
                name = "Lazarevo – Obilićevo",
                colorHex = "#1664B9",
                slug = "linija-13-lazarevo-obilicevo",
                category = "urban",
                ways = listOf(
                    // Segment 1: Obilićevo -> Centar -> Lazarevo (sjever)
                    RouteWaySegment(
                        segmentId = "13_northbound",
                        directionHint = "Lazarevo",
                        points = listOf(
                            GeoCoord(44.7565, 17.1918),
                            GeoCoord(44.7606, 17.1932),
                            GeoCoord(44.7644, 17.1918),
                            GeoCoord(44.7676, 17.1912),
                            GeoCoord(44.7719, 17.1910),
                            GeoCoord(44.7724, 17.1907),
                            GeoCoord(44.7745, 17.1924),
                            GeoCoord(44.7790, 17.1945),
                            GeoCoord(44.7824, 17.1958),
                            GeoCoord(44.7878, 17.1965),
                            GeoCoord(44.7918, 17.1950),
                            GeoCoord(44.7952, 17.1932),
                            GeoCoord(44.8012, 17.1930),
                        ),
                    ),
                    // Segment 2: Separate return lane (Lazarevo -> Centar -> Obilićevo)
                    RouteWaySegment(
                        segmentId = "13_southbound",
                        directionHint = "Obilićevo",
                        points = listOf(
                            GeoCoord(44.8012, 17.1936),
                            GeoCoord(44.7952, 17.1938),
                            GeoCoord(44.7917, 17.1956),
                            GeoCoord(44.7878, 17.1970),
                            GeoCoord(44.7824, 17.1962),
                            GeoCoord(44.7790, 17.1949),
                            GeoCoord(44.7745, 17.1929),
                            GeoCoord(44.7719, 17.1913),
                            GeoCoord(44.7676, 17.1917),
                            GeoCoord(44.7606, 17.1937),
                            GeoCoord(44.7565, 17.1922),
                        ),
                    ),
                ),
                stops = stopsFor("13"),
            ),
            BusRoute(
                code = "13A",
                name = "Centar – Zalužani",
                colorHex = "#0E8A7D",
                slug = "linija-13a-centar-zaluzani",
                category = "urban",
                ways = listOf(
                    RouteWaySegment(
                        segmentId = "13a_north",
                        directionHint = "Zalužani",
                        points = listOf(
                            GeoCoord(44.7724, 17.1907),
                            GeoCoord(44.7745, 17.1924),
                            GeoCoord(44.7790, 17.1945),
                            GeoCoord(44.7824, 17.1958),
                            GeoCoord(44.7878, 17.1965),
                            GeoCoord(44.7952, 17.1932),
                            GeoCoord(44.8014, 17.1935),
                            GeoCoord(44.8065, 17.1941),
                            GeoCoord(44.8110, 17.1948),
                        ),
                    ),
                    // Separate return segment (not merged with outbound)
                    RouteWaySegment(
                        segmentId = "13a_south",
                        directionHint = "Centar",
                        points = listOf(
                            GeoCoord(44.8110, 17.1954),
                            GeoCoord(44.8065, 17.1947),
                            GeoCoord(44.8014, 17.1941),
                            GeoCoord(44.7952, 17.1938),
                            GeoCoord(44.7878, 17.1971),
                            GeoCoord(44.7824, 17.1963),
                            GeoCoord(44.7790, 17.1950),
                            GeoCoord(44.7745, 17.1928),
                            GeoCoord(44.7724, 17.1912),
                        ),
                    ),
                ),
                stops = stopsFor("13A"),
            ),
            BusRoute(
                code = "13B",
                name = "Novo groblje – Lazarevo",
                colorHex = "#5458B8",
                slug = "linija-13b-novo-groblje-lazarevo",
                category = "urban",
                ways = listOf(
                    // Segment 1: Novo groblje -> Autobuska stanica -> Lazarevo
                    RouteWaySegment(
                        segmentId = "13b_eastbound",
                        directionHint = "Lazarevo",
                        points = listOf(
                            GeoCoord(44.7815, 17.1774),
                            GeoCoord(44.7848, 17.1812),
                            GeoCoord(44.7877, 17.1852),
                            GeoCoord(44.7916, 17.1892),
                            GeoCoord(44.7952, 17.1932),
                            GeoCoord(44.8012, 17.1930),
                        ),
                    ),
                    // Segment 2: Separate branch via Centar – Pošta / Pozorište
                    RouteWaySegment(
                        segmentId = "13b_center_link",
                        directionHint = "Centar",
                        points = listOf(
                            GeoCoord(44.7724, 17.1907),
                            GeoCoord(44.7745, 17.1924),
                            GeoCoord(44.7775, 17.1865),
                            GeoCoord(44.7815, 17.1774),
                        ),
                    ),
                ),
                stops = stopsFor("13B"),
            ),
            BusRoute(
                code = "14",
                name = "Starčevica – Centar – Borik",
                colorHex = "#D45B2A",
                slug = "linija-14-starcevica-centar",
                category = "urban",
                ways = listOf(
                    RouteWaySegment(
                        segmentId = "14_loop",
                        directionHint = "Starčevica",
                        points = listOf(
                            GeoCoord(44.7609, 17.2116),
                            GeoCoord(44.7662, 17.2094),
                            GeoCoord(44.7736, 17.2066),
                            GeoCoord(44.7768, 17.2008),
                            GeoCoord(44.7790, 17.1945),
                            GeoCoord(44.7745, 17.1924),
                            GeoCoord(44.7724, 17.1907),
                            GeoCoord(44.7719, 17.1913),
                            GeoCoord(44.7668, 17.1995),
                            GeoCoord(44.7634, 17.2058),
                            GeoCoord(44.7609, 17.2116),
                        ),
                    ),
                ),
                stops = stopsFor("14"),
            ),
            BusRoute(
                code = "17",
                name = "Obilićevo – Nova bolnica",
                colorHex = "#B23A6F",
                slug = "linija-17-obilicevo-nova-bolnica",
                category = "urban",
                ways = listOf(
                    RouteWaySegment(
                        segmentId = "17_westbound",
                        directionHint = "Nova bolnica",
                        points = listOf(
                            GeoCoord(44.7606, 17.1932),
                            GeoCoord(44.7676, 17.1912),
                            GeoCoord(44.7719, 17.1913),
                            GeoCoord(44.7724, 17.1907),
                            GeoCoord(44.7740, 17.1840),
                            GeoCoord(44.7759, 17.1774),
                            GeoCoord(44.7778, 17.1705),
                        ),
                    ),
                ),
                stops = stopsFor("17"),
            ),
        )
    }
}
