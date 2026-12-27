package com.example.ui.splash

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin world-space point in local Banja Luka meters relative to downtown
 * Kralja Petra I Karađorđevića (44.77050°N, 17.18950°E, near Boska / Palata Republike).
 */
data class IntroPoint2D(val x: Float, val y: Float)

data class IntroPoint3D(val x: Float, val y: Float, val z: Float)

data class ProjectedPoint(val x: Float, val y: Float, val depth: Float, val visible: Boolean)

data class IntroSample(
    val x: Float,
    val y: Float,
    val headingRad: Float,
    val dirX: Float,
    val dirY: Float,
    val distanceAlong: Float,
)

data class IntroBuilding3D(
    val cx: Float,
    val cy: Float,
    val halfW: Float,
    val halfD: Float,
    val height: Float,
    val angleRad: Float,
    val litLevel: Float,
)

data class IntroStreetSegment(
    val points: List<IntroPoint2D>,
    val widthMeters: Float,
    val isPrimary: Boolean,
)

/**
 * Precomputed Banja Luka downtown 3D scene geometry derived from `assets/bl_routes_osm.json`
 * (lines 13P, 8, 12, 9, 7 around Boska, Park Petar Kočić, and Banski dvor).
 *
 * Keeping coordinates in local meters with strict road-clearance checks ensures:
 * - zero runtime JSON parsing / allocations on the main thread during splash
 * - zero building-on-road overlaps
 * - smooth 60/90/120 Hz tangent-following bus animation
 */
object BanjaLuka3DIntroData {

    /**
     * Real southbound path along Ulica Kralja Petra I Karađorđevića
     * (from Banski dvor ~44.7745°N, 17.1934°E past Boska ~44.7693°N, 17.1881°E).
     */
    val heroBoulevard: List<IntroPoint2D> = listOf(
        IntroPoint2D(305.1f, 439.2f),
        IntroPoint2D(259.5f, 376.5f),
        IntroPoint2D(191.0f, 281.9f),
        IntroPoint2D(167.4f, 249.3f),
        IntroPoint2D(126.6f, 192.8f),
        IntroPoint2D(72.0f, 118.0f),
        IntroPoint2D(8.9f, 32.2f),
        IntroPoint2D(-0.1f, 19.8f),
        IntroPoint2D(-46.0f, -44.0f),
        IntroPoint2D(-86.5f, -101.1f),
        IntroPoint2D(-100.1f, -119.5f),
        IntroPoint2D(-112.5f, -138.4f),
        IntroPoint2D(-126.0f, -162.7f),
        IntroPoint2D(-131.6f, -177.5f),
        IntroPoint2D(-134.1f, -195.0f),
        IntroPoint2D(-134.5f, -226.0f),
    )

    /**
     * Real adjacent Banja Luka downtown corridors & connecting cross streets.
     */
    val streetNetwork: List<IntroStreetSegment> = listOf(
        // Hero corridor: Kralja Petra I Karađorđevića
        IntroStreetSegment(heroBoulevard, widthMeters = 19f, isPrimary = true),
        // Parallel west avenue: Vidovdanska / Bana dr Todora Lazarevića (from OSM seg 0)
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(130f, 451f),
                IntroPoint2D(65f, 347f),
                IntroPoint2D(15f, 260f),
                IntroPoint2D(-31f, 176f),
                IntroPoint2D(-71f, 102f),
                IntroPoint2D(-110f, 34f),
                IntroPoint2D(-134f, -10f),
                IntroPoint2D(-159f, -56f),
                IntroPoint2D(-200f, -125f),
                IntroPoint2D(-217f, -152f),
            ),
            widthMeters = 14f,
            isPrimary = true,
        ),
        // South continuation / Aleja toward Zeleni most & Mejdan (from OSM seg 4)
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-257f, -400f),
                IntroPoint2D(-224f, -353f),
                IntroPoint2D(-191f, -313f),
                IntroPoint2D(-156f, -259f),
                IntroPoint2D(-134f, -216f),
                IntroPoint2D(-129f, -170f),
            ),
            widthMeters = 13f,
            isPrimary = false,
        ),
        // Cross avenue north: Gundulićeva / Olimp link
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-180f, 390f),
                IntroPoint2D(65f, 347f),
                IntroPoint2D(259.5f, 376.5f),
                IntroPoint2D(430f, 405f),
            ),
            widthMeters = 11f,
            isPrimary = false,
        ),
        // Cross street: Aleja Svetog Save (past Banski dvor / Hram Hrista Spasitelja)
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-260f, 225f),
                IntroPoint2D(-31f, 176f),
                IntroPoint2D(126.6f, 192.8f),
                IntroPoint2D(360f, 218f),
            ),
            widthMeters = 12f,
            isPrimary = false,
        ),
        // Cross street: Srpska / Veselina Masleše connector
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-285f, 45f),
                IntroPoint2D(-110f, 34f),
                IntroPoint2D(8.9f, 32.2f),
                IntroPoint2D(265f, 22f),
                IntroPoint2D(410f, 16f),
            ),
            widthMeters = 10f,
            isPrimary = false,
        ),
        // Cross street near Boska / Trg Krajine
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-335f, -108f),
                IntroPoint2D(-200f, -125f),
                IntroPoint2D(-86.5f, -101.1f),
                IntroPoint2D(145f, -72f),
                IntroPoint2D(350f, -54f),
            ),
            widthMeters = 11f,
            isPrimary = false,
        ),
        // South diagonal street near Kastel / Vrbas approach
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-350f, -248f),
                IntroPoint2D(-193f, -188f),
                IntroPoint2D(-134.1f, -195f),
                IntroPoint2D(85f, -225f),
                IntroPoint2D(280f, -245f),
            ),
            widthMeters = 10f,
            isPrimary = false,
        ),
        // East flank street running toward Borik / Vrbas
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(390f, 360f),
                IntroPoint2D(330f, 170f),
                IntroPoint2D(265f, 22f),
                IntroPoint2D(210f, -135f),
                IntroPoint2D(155f, -290f),
            ),
            widthMeters = 10f,
            isPrimary = false,
        ),
        // West residential flank street
        IntroStreetSegment(
            points = listOf(
                IntroPoint2D(-215f, 355f),
                IntroPoint2D(-245f, 180f),
                IntroPoint2D(-278f, 12f),
                IntroPoint2D(-310f, -165f),
            ),
            widthMeters = 9.5f,
            isPrimary = false,
        ),
    )

    /** Subtle ambient ribbon representing Vrbas river south-east of downtown. */
    val vrbasRibbon: List<IntroPoint2D> = listOf(
        IntroPoint2D(465f, 120f),
        IntroPoint2D(425f, -20f),
        IntroPoint2D(365f, -165f),
        IntroPoint2D(265f, -295f),
        IntroPoint2D(120f, -385f),
        IntroPoint2D(-40f, -430f),
    )

    /** Landmark destination coordinates (near Boska / Trg Krajine on the boulevard). */
    val boskaCenter = IntroPoint2D(-86.5f, -101.1f)

    /** Precomputed collision-free 3D city blocks placed strictly outside road corridors. */
    val buildings: List<IntroBuilding3D> by lazy { buildCityBlocks() }

    /** Precomputed arc-length sampler along the hero boulevard. */
    val heroPathSampler: StreetPathSampler by lazy { StreetPathSampler(heroBoulevard) }

    fun minDistanceToAnyRoad(x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        for (seg in streetNetwork) {
            val pts = seg.points
            val halfW = seg.widthMeters * 0.5f
            for (i in 0 until pts.size - 1) {
                val d = distancePointToSegment(x, y, pts[i].x, pts[i].y, pts[i + 1].x, pts[i + 1].y) - halfW
                if (d < best) best = d
            }
        }
        return best
    }

    private fun buildCityBlocks(): List<IntroBuilding3D> {
        val result = ArrayList<IntroBuilding3D>(64)
        // Downtown grid candidates aligned roughly to Banja Luka's iconic boulevard angle (~36°)
        val boulevardAngle = atan2(-138.4 - 439.2, -112.5 - 305.1).toFloat()
        val uX = cos(boulevardAngle)
        val uY = sin(boulevardAngle)
        val vX = -uY
        val vY = uX

        // Deterministic pseudo-random heights for crisp architectural skyline
        var seed = 1337L
        fun nextFloat(): Float {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            return ((seed ushr 33).toFloat() / 2147483648f).coerceIn(0f, 1f)
        }

        // Keep city center visually balanced along the boulevard and cross avenues
        for (row in -6..7) {
            for (col in -5..5) {
                val along = row * 72f + (nextFloat() - 0.5f) * 14f
                val across = col * 68f + (nextFloat() - 0.5f) * 10f
                val cx = 40f + uX * along + vX * across
                val cy = 80f + uY * along + vY * across
                if (cx !in -390f..400f || cy !in -340f..440f) continue

                val halfW = 14f + nextFloat() * 14f
                val halfD = 12f + nextFloat() * 13f
                val cornerRadius = hypot(halfW, halfD)
                // Strict clearance so no building ever touches or overlaps a street
                if (minDistanceToAnyRoad(cx, cy) < cornerRadius + 9f) continue

                // Avoid blocking the river ribbon on the south-east
                if (cx > 290f && cy < -80f) continue

                // Taller towers closer to central downtown boulevard, calmer mid-rise on outskirts
                val distFromCenter = hypot(cx, cy - 40f)
                val baseHeight = if (distFromCenter < 185f) 34f else 18f
                val height = baseHeight + nextFloat() * (if (distFromCenter < 220f) 46f else 28f)
                val lit = 0.25f + nextFloat() * 0.75f

                result.add(
                    IntroBuilding3D(
                        cx = cx,
                        cy = cy,
                        halfW = halfW,
                        halfD = halfD,
                        height = height,
                        angleRad = boulevardAngle,
                        litLevel = lit,
                    ),
                )
            }
        }
        return result
    }

    internal fun distancePointToSegment(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
    ): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq <= 1e-6f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        return hypot(px - (ax + t * abx), py - (ay + t * aby))
    }
}

/**
 * Smooth arc-length sampler along a polyline so animated vehicles travel at consistent
 * physical speed and rotate smoothly through street curves without snapping.
 */
class StreetPathSampler(private val points: List<IntroPoint2D>) {
    private val cumulativeLengths: FloatArray = FloatArray(points.size)
    val totalLength: Float

    init {
        var acc = 0f
        for (i in 1 until points.size) {
            acc += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
            cumulativeLengths[i] = acc
        }
        totalLength = acc.coerceAtLeast(1f)
    }

    fun sampleAtFraction(fraction: Float): IntroSample {
        val f = fraction.coerceIn(0f, 1f)
        return sampleAtDistance(f * totalLength)
    }

    fun sampleAtDistance(distance: Float): IntroSample {
        if (points.isEmpty()) {
            return IntroSample(0f, 0f, 0f, 1f, 0f, 0f)
        }
        if (points.size == 1) {
            return IntroSample(points[0].x, points[0].y, 0f, 1f, 0f, 0f)
        }
        val d = distance.coerceIn(0f, totalLength)
        val pos = positionAtDistance(d)
        // Look slightly behind and ahead for smooth tangent heading across corners
        val window = 18f
        val prev = positionAtDistance((d - window).coerceAtLeast(0f))
        val next = positionAtDistance((d + window).coerceAtMost(totalLength))
        val dx = next.x - prev.x
        val dy = next.y - prev.y
        val len = hypot(dx, dy).coerceAtLeast(1e-4f)
        val ndx = dx / len
        val ndy = dy / len
        return IntroSample(
            x = pos.x,
            y = pos.y,
            headingRad = atan2(ndy, ndx),
            dirX = ndx,
            dirY = ndy,
            distanceAlong = d,
        )
    }

    fun positionAtDistance(distance: Float): IntroPoint2D {
        val d = distance.coerceIn(0f, totalLength)
        var lo = 0
        var hi = cumulativeLengths.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulativeLengths[mid] <= d) lo = mid else hi = mid
        }
        val segStart = cumulativeLengths[lo]
        val segEnd = cumulativeLengths[hi]
        val segLen = (segEnd - segStart).coerceAtLeast(1e-4f)
        val t = ((d - segStart) / segLen).coerceIn(0f, 1f)
        val a = points[lo]
        val b = points[hi]
        return IntroPoint2D(
            x = a.x + (b.x - a.x) * t,
            y = a.y + (b.y - a.y) * t,
        )
    }
}

/**
 * Lightweight 3D perspective camera projecting local Banja Luka meter coordinates onto
 * the Compose Canvas. Supports smooth transitions from bird's-eye overview into a
 * 55° tilted north-up navigation chase camera matching MapLibre's initial view.
 */
class Camera3DProjector {
    private var targetX = 0f
    private var targetY = 0f
    private var cosYaw = 1f
    private var sinYaw = 0f
    private var cosPitch = 1f
    private var sinPitch = 0f
    private var camDist = 520f
    private var focalPx = 800f
    private var screenCx = 500f
    private var screenCy = 900f

    fun configure(
        targetX: Float,
        targetY: Float,
        yawDeg: Float,
        pitchDeg: Float,
        cameraDistanceMeters: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        verticalOffsetFraction: Float = 0.54f,
    ) {
        this.targetX = targetX
        this.targetY = targetY
        val yawRad = (yawDeg * (PI / 180.0)).toFloat()
        val pitchRad = (pitchDeg.coerceIn(6f, 84f) * (PI / 180.0)).toFloat()
        cosYaw = cos(yawRad)
        sinYaw = sin(yawRad)
        cosPitch = cos(pitchRad)
        sinPitch = sin(pitchRad)
        camDist = cameraDistanceMeters.coerceAtLeast(120f)
        focalPx = sqrt((viewportWidthPx * viewportHeightPx).coerceAtLeast(1f)) * 1.12f
        screenCx = viewportWidthPx * 0.5f
        screenCy = viewportHeightPx * verticalOffsetFraction
    }

    fun project(worldX: Float, worldY: Float, worldZ: Float): ProjectedPoint {
        val dx = worldX - targetX
        val dy = worldY - targetY

        // Rotate around vertical Z axis (yaw)
        val rx = dx * cosYaw - dy * sinYaw
        val ry = dx * sinYaw + dy * cosYaw

        // Camera looks along -Y tilted down by pitch:
        // depth = distance in front of camera lens; up = vertical camera plane axis
        val depth = camDist + ry * sinPitch - worldZ * cosPitch
        val visible = depth > 18f
        val safeDepth = depth.coerceAtLeast(18f)
        val up = ry * cosPitch + worldZ * sinPitch
        val inv = focalPx / safeDepth

        return ProjectedPoint(
            x = screenCx + rx * inv,
            y = screenCy - up * inv,
            depth = depth,
            visible = visible,
        )
    }

    fun cameraGroundOffset(dx: Float, dy: Float): Float = (dx * dx + dy * dy)
}
