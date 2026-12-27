package com.example.ui.splash

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.StartupPhase
import com.example.data.model.StartupState
import kotlin.math.cos
import kotlin.math.sin

// Midnight Blue visual identity matched with the rest of BL BUS
private val NightBgTop = Color(0xFF040C18)
private val NightBgMid = Color(0xFF071426)
private val NightBgHorizon = Color(0xFF0C2240)
private val GridLineColor = Color(0x1848A9E6)
private val RiverOuterColor = Color(0x380D3E5E)
private val RiverInnerColor = Color(0x66165A80)
private val RoadSecondaryFill = Color(0xFF132944)
private val RoadSecondaryEdge = Color(0x383E7EA8)
private val RoadPrimaryFill = Color(0xFF1A3658)
private val RoadPrimaryEdge = Color(0x7056B4E9)
private val RouteGlowColor = Color(0x454CC9F0)
private val RouteCoreColor = Color(0xFF5CE1FF)
private val BusBodyWhite = Color(0xFFEAF3FC)
private val BusBodySide = Color(0xFFBBD2EB)
private val BusRoofAccent = Color(0xFF2FA8EE)
private val BusWindowDark = Color(0xFF0B1F38)
private val BuildingTopBase = Color(0xFF143154)
private val BuildingSideLeft = Color(0xFF0B1E35)
private val BuildingSideRight = Color(0xFF102845)
private val BuildingRimColor = Color(0x4467C2F5)
private val HeadlightWarm = Color(0x68D6F0FF)
private val TailLightSoft = Color(0x88E56B6F)

/**
 * Scene 2 of the cinematic intro: a GPU-light 3D perspective city navigation view of
 * downtown Banja Luka (real street geometry from `bl_routes_osm.json`) with a smoothly
 * animated BL BUS driving down Ulica Kralja Petra I Karađorđevića toward Boska.
 *
 * Uses zero MapView recreation, zero paid SDKs, zero video files, and finishes aligned
 * to the app's real initial 3D camera target (north-up, 55° pitch).
 */
@Composable
fun BanjaLuka3DIntroScene(
    sceneProgress: Float,
    startupState: StartupState,
    modifier: Modifier = Modifier,
) {
    val p = sceneProgress.coerceIn(0f, 1f)
    val projector = remember { Camera3DProjector() }
    val buildings = remember { BanjaLuka3DIntroData.buildings }
    val streets = remember { BanjaLuka3DIntroData.streetNetwork }
    val river = remember { BanjaLuka3DIntroData.vrbasRibbon }
    val sampler = remember { BanjaLuka3DIntroData.heroPathSampler }
    val reusablePath = remember { Path() }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 14f), 0f) }

    // Smooth camera choreography: bird's-eye overview -> tilted 3D chase -> settle at Boska center
    val ease = smoothStep(p)
    val busFraction = lerp(0.06f, 0.78f, easeInOutCubic(p))
    val busSample = sampler.sampleAtFraction(busFraction)

    // Camera starts slightly ahead/above overlooking downtown, chases the bus smoothly,
    // and ends aligned with north-up 55° tilt (matching MainMapScreen INITIAL_TILT_3D).
    val lookWeight = smoothStep((p / 0.85f).coerceIn(0f, 1f))
    val camTargetX = lerp(45f, busSample.x * 0.82f + BanjaLuka3DIntroData.boskaCenter.x * 0.18f, lookWeight)
    val camTargetY = lerp(120f, busSample.y * 0.82f + BanjaLuka3DIntroData.boskaCenter.y * 0.18f, lookWeight)
    val camYawDeg = lerp(-16f, 0f, smoothStep(p))
    val camPitchDeg = lerp(24f, 55f, easeInOutCubic(p))
    val camDistance = lerp(640f, 265f, ease)

    val statusText = when {
        startupState.phase == StartupPhase.READY -> stringResource(R.string.splash_status_ready)
        startupState.isSlowLoading -> stringResource(R.string.splash_slow_hint)
        startupState.phase == StartupPhase.CONNECTING_BUSES -> stringResource(R.string.splash_status_connecting_buses)
        startupState.phase == StartupPhase.PREPARING_MAP -> stringResource(R.string.splash_status_preparing_map)
        startupState.phase == StartupPhase.LOADING_ROUTES -> stringResource(R.string.splash_status_loading_routes)
        else -> stringResource(R.string.splash_status_initializing)
    }

    val hudAlpha = smoothStep(((p - 0.06f) / 0.22f).coerceIn(0f, 1f))

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(NightBgTop, NightBgMid, NightBgHorizon),
                ),
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            projector.configure(
                targetX = camTargetX,
                targetY = camTargetY,
                yawDeg = camYawDeg,
                pitchDeg = camPitchDeg,
                cameraDistanceMeters = camDistance,
                viewportWidthPx = w,
                viewportHeightPx = h,
                verticalOffsetFraction = 0.53f,
            )

            // 1. Subtle Midnight Blue atmospheric sky/horizon glow
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x301B5A96), Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.44f),
                    radius = maxOf(w, h) * 0.62f,
                ),
            )

            // 2. Subtle architectural ground grid
            drawGroundGrid(projector)

            // 3. Vrbas ambient ribbon on the southeast flank
            drawProjectedPolyline(
                points = river,
                projector = projector,
                path = reusablePath,
                color = RiverOuterColor,
                strokeWidth = 34f,
            )
            drawProjectedPolyline(
                points = river,
                projector = projector,
                path = reusablePath,
                color = RiverInnerColor,
                strokeWidth = 18f,
            )

            // 4. Secondary cross streets then primary boulevards
            for (seg in streets) {
                if (!seg.isPrimary) {
                    val baseW = (seg.widthMeters * (420f / camDistance)).coerceIn(5f, 18f)
                    drawProjectedPolyline(seg.points, projector, reusablePath, RoadSecondaryEdge, baseW + 2.4f)
                    drawProjectedPolyline(seg.points, projector, reusablePath, RoadSecondaryFill, baseW)
                }
            }
            for (seg in streets) {
                if (seg.isPrimary) {
                    val baseW = (seg.widthMeters * (460f / camDistance)).coerceIn(10f, 34f)
                    drawProjectedPolyline(seg.points, projector, reusablePath, RoadPrimaryEdge, baseW + 3.2f)
                    drawProjectedPolyline(seg.points, projector, reusablePath, RoadPrimaryFill, baseW)
                    drawProjectedPolyline(
                        points = seg.points,
                        projector = projector,
                        path = reusablePath,
                        color = Color(0x45A8D8F8),
                        strokeWidth = 1.6f,
                        pathEffect = dashEffect,
                    )
                }
            }

            // 5. Glowing cyan route trail following the exact boulevard behind the bus
            val trailPoints = sampleTrailPoints(sampler, busSample.distanceAlong)
            if (trailPoints.size >= 2) {
                val glowW = (18f * (400f / camDistance)).coerceIn(8f, 26f)
                drawProjectedPolyline(trailPoints, projector, reusablePath, RouteGlowColor, glowW)
                drawProjectedPolyline(trailPoints, projector, reusablePath, RouteCoreColor, (glowW * 0.28f).coerceIn(2.6f, 6.5f))
            }

            // 6. Subtle pulsing destination beacon at Centar (Boska)
            drawDestinationBeacon(
                point = BanjaLuka3DIntroData.boskaCenter,
                projector = projector,
                phase = p,
            )

            // 7. Depth-sorted 3D extruded buildings (painter's algorithm, zero road overlap)
            drawBuildingsDepthSorted(
                buildings = buildings,
                projector = projector,
                path = reusablePath,
            )

            // 8. Smoothly oriented 3D BL BUS driving along the boulevard
            drawAnimatedBus3D(
                sample = busSample,
                projector = projector,
                path = reusablePath,
                scaleHint = (460f / camDistance).coerceIn(0.65f, 1.55f),
            )

            // 9. Soft top/bottom atmospheric vignette matching Midnight Blue frame
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color(0xB8040C18),
                        0.20f to Color.Transparent,
                        0.76f to Color.Transparent,
                        1.0f to Color(0xDC040C18),
                    ),
                ),
            )
        }

        // Minimal corner brand identity (subtle, uncluttered, NO fake HUD)
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .graphicsLayer { alpha = hudAlpha },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCC0D233F),
                shadowElevation = 6.dp,
            ) {
                Box(
                    modifier = Modifier.size(38.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsBus,
                        contentDescription = null,
                        tint = RouteCoreColor,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.intro_brand_bl_bus),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.2.sp,
                    ),
                    color = Color.White,
                )
                Text(
                    text = stringResource(R.string.intro_city_subtitle),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.6.sp,
                    ),
                    color = Color(0xFF8CCDF0),
                )
            }
        }

        // Bottom minimal status label + thin indeterminate shimmer bar (no fake percentages)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 28.dp)
                .graphicsLayer { alpha = hudAlpha },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.4.sp,
                ),
                color = Color(0xFFD0E4F7),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("splash_status_label"),
            )
            // Thin smooth sweep bar
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.56f)
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x3362B6EC))
                    .testTag("splash_progress_bar"),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val fillW = size.width * (0.28f + 0.72f * p)
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color(0x552E8BC0), RouteCoreColor),
                            startX = 0f,
                            endX = fillW.coerceAtLeast(8f),
                        ),
                        size = Size(fillW.coerceAtLeast(4f), size.height),
                        cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawGroundGrid(projector: Camera3DProjector) {
    val step = 120f
    for (k in -4..4) {
        val c = k * step
        val a1 = projector.project(c, -480f, 0f)
        val a2 = projector.project(c, 520f, 0f)
        if (a1.visible && a2.visible) {
            drawLine(GridLineColor, Offset(a1.x, a1.y), Offset(a2.x, a2.y), strokeWidth = 1f)
        }
        val b1 = projector.project(-480f, c, 0f)
        val b2 = projector.project(480f, c, 0f)
        if (b1.visible && b2.visible) {
            drawLine(GridLineColor, Offset(b1.x, b1.y), Offset(b2.x, b2.y), strokeWidth = 1f)
        }
    }
}

private fun DrawScope.drawProjectedPolyline(
    points: List<IntroPoint2D>,
    projector: Camera3DProjector,
    path: Path,
    color: Color,
    strokeWidth: Float,
    pathEffect: PathEffect? = null,
) {
    if (points.size < 2) return
    path.reset()
    var started = false
    for (pt in points) {
        val pr = projector.project(pt.x, pt.y, 0f)
        if (!pr.visible) continue
        if (!started) {
            path.moveTo(pr.x, pr.y)
            started = true
        } else {
            path.lineTo(pr.x, pr.y)
        }
    }
    if (!started) return
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = pathEffect,
        ),
    )
}

private fun sampleTrailPoints(sampler: StreetPathSampler, endDistance: Float): List<IntroPoint2D> {
    val startDist = (endDistance - 250f).coerceAtLeast(0f)
    val steps = 16
    val list = ArrayList<IntroPoint2D>(steps + 1)
    for (i in 0..steps) {
        val d = startDist + (endDistance - startDist) * (i.toFloat() / steps)
        list.add(sampler.positionAtDistance(d))
    }
    return list
}

private fun DrawScope.drawDestinationBeacon(
    point: IntroPoint2D,
    projector: Camera3DProjector,
    phase: Float,
) {
    val pr = projector.project(point.x, point.y, 1.5f)
    if (!pr.visible) return
    val pulse = (phase * 3f) % 1f
    val ringR = 10f + pulse * 26f
    drawCircle(
        color = RouteCoreColor.copy(alpha = (1f - pulse) * 0.42f),
        radius = ringR,
        center = Offset(pr.x, pr.y),
        style = Stroke(width = 2.2f),
    )
    drawCircle(
        color = RouteCoreColor.copy(alpha = 0.85f),
        radius = 5.5f,
        center = Offset(pr.x, pr.y),
    )
}

private fun DrawScope.drawBuildingsDepthSorted(
    buildings: List<IntroBuilding3D>,
    projector: Camera3DProjector,
    path: Path,
) {
    // Sort far-to-near for crisp 3D occlusion without z-buffer overhead
    val ordered = buildings
        .map { b -> b to projector.project(b.cx, b.cy, 0f) }
        .filter { (_, c) -> c.visible && c.x in -160f..(size.width + 160f) && c.y in -160f..(size.height + 220f) }
        .sortedByDescending { (_, c) -> c.depth }

    for ((b, _) in ordered) {
        val ca = cos(b.angleRad)
        val sa = sin(b.angleRad)
        val wx = b.halfW
        val wy = b.halfD
        // 4 base corners and 4 roof corners
        val bx0 = b.cx + (-wx * ca - -wy * sa)
        val by0 = b.cy + (-wx * sa + -wy * ca)
        val bx1 = b.cx + (wx * ca - -wy * sa)
        val by1 = b.cy + (wx * sa + -wy * ca)
        val bx2 = b.cx + (wx * ca - wy * sa)
        val by2 = b.cy + (wx * sa + wy * ca)
        val bx3 = b.cx + (-wx * ca - wy * sa)
        val by3 = b.cy + (-wx * sa + wy * ca)

        val b0 = projector.project(bx0, by0, 0f)
        val b1 = projector.project(bx1, by1, 0f)
        val b2 = projector.project(bx2, by2, 0f)
        val b3 = projector.project(bx3, by3, 0f)
        val t0 = projector.project(bx0, by0, b.height)
        val t1 = projector.project(bx1, by1, b.height)
        val t2 = projector.project(bx2, by2, b.height)
        val t3 = projector.project(bx3, by3, b.height)
        if (!b0.visible || !b1.visible || !b2.visible || !b3.visible) continue

        // Depth fade so distant blocks blend seamlessly into Midnight Blue horizon
        val fade = ((900f - b0.depth) / 650f).coerceIn(0.28f, 1f)

        // Draw the 4 extruded side walls (back faces culled by screen winding)
        drawBuildingFace(b0, b1, t1, t0, BuildingSideLeft, fade, path)
        drawBuildingFace(b1, b2, t2, t1, BuildingSideRight, fade, path)
        drawBuildingFace(b2, b3, t3, t2, BuildingSideLeft, fade, path)
        drawBuildingFace(b3, b0, t0, t3, BuildingSideRight, fade, path)

        // Crisp illuminated roof prism
        path.reset()
        path.moveTo(t0.x, t0.y)
        path.lineTo(t1.x, t1.y)
        path.lineTo(t2.x, t2.y)
        path.lineTo(t3.x, t3.y)
        path.close()
        val roofTone = Color(
            red = BuildingTopBase.red + 0.03f * b.litLevel,
            green = BuildingTopBase.green + 0.05f * b.litLevel,
            blue = BuildingTopBase.blue + 0.09f * b.litLevel,
            alpha = fade * 0.96f,
        )
        drawPath(path, roofTone)
        drawPath(path, BuildingRimColor.copy(alpha = fade * 0.55f), style = Stroke(width = 1.0f))
    }
}

private fun DrawScope.drawAnimatedBus3D(
    sample: IntroSample,
    projector: Camera3DProjector,
    path: Path,
    scaleHint: Float,
) {
    val halfLen = 9.5f * scaleHint
    val halfWid = 3.9f * scaleHint
    val busHeight = 5.4f * scaleHint
    val fx = sample.dirX
    val fy = sample.dirY
    val rx = -fy
    val ry = fx

    // Subtle headlight cone cast ahead on the asphalt
    val beamLeft = projector.project(sample.x + fx * (halfLen + 36f) + rx * 14f, sample.y + fy * (halfLen + 36f) + ry * 14f, 0.3f)
    val beamRight = projector.project(sample.x + fx * (halfLen + 36f) - rx * 14f, sample.y + fy * (halfLen + 36f) - ry * 14f, 0.3f)
    val frontCenter = projector.project(sample.x + fx * halfLen, sample.y + fy * halfLen, 0.4f)
    if (beamLeft.visible && beamRight.visible && frontCenter.visible) {
        path.reset()
        path.moveTo(frontCenter.x, frontCenter.y)
        path.lineTo(beamLeft.x, beamLeft.y)
        path.lineTo(beamRight.x, beamRight.y)
        path.close()
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(HeadlightWarm, Color.Transparent),
                start = Offset(frontCenter.x, frontCenter.y),
                end = Offset((beamLeft.x + beamRight.x) * 0.5f, (beamLeft.y + beamRight.y) * 0.5f),
            ),
        )
    }

    // Soft ambient contact shadow slightly below bus
    val shadowCenter = projector.project(sample.x, sample.y, 0.1f)
    if (shadowCenter.visible) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x99020810), Color.Transparent),
                center = Offset(shadowCenter.x, shadowCenter.y),
                radius = 22f * scaleHint,
            ),
            radius = 22f * scaleHint,
            center = Offset(shadowCenter.x, shadowCenter.y),
        )
    }

    // 4 base corners (front-left, front-right, back-right, back-left)
    fun corner(along: Float, across: Float, z: Float): ProjectedPoint =
        projector.project(sample.x + fx * along + rx * across, sample.y + fy * along + ry * across, z)

    val bFL = corner(halfLen, halfWid, 0.6f)
    val bFR = corner(halfLen, -halfWid, 0.6f)
    val bBR = corner(-halfLen, -halfWid, 0.6f)
    val bBL = corner(-halfLen, halfWid, 0.6f)
    val tFL = corner(halfLen * 0.96f, halfWid * 0.94f, busHeight)
    val tFR = corner(halfLen * 0.96f, -halfWid * 0.94f, busHeight)
    val tBR = corner(-halfLen * 0.96f, -halfWid * 0.94f, busHeight)
    val tBL = corner(-halfLen * 0.96f, halfWid * 0.94f, busHeight)

    if (!bFL.visible || !tFL.visible || !bBR.visible) return

    // Soft side faces (zero allocation)
    drawQuad(bFL, bFR, tFR, tFL, BusWindowDark, path)
    drawQuad(bFR, bBR, tBR, tFR, BusBodySide, path)
    drawQuad(bBR, bBL, tBL, tBR, BusBodySide, path)
    drawQuad(bBL, bFL, tFL, tBL, BusBodySide, path)

    // Crisp illuminated BL BUS roof
    path.reset()
    path.moveTo(tFL.x, tFL.y)
    path.lineTo(tFR.x, tFR.y)
    path.lineTo(tBR.x, tBR.y)
    path.lineTo(tBL.x, tBL.y)
    path.close()
    drawPath(path, BusBodyWhite)
    drawPath(path, Color(0x55FFFFFF), style = Stroke(width = 1.0f))

    // Cyan roof racing stripe matching BL BUS brand identity
    val sF = corner(halfLen * 0.65f, 0f, busHeight + 0.25f)
    val sB = corner(-halfLen * 0.7f, 0f, busHeight + 0.25f)
    if (sF.visible && sB.visible) {
        drawLine(
            color = BusRoofAccent,
            start = Offset(sF.x, sF.y),
            end = Offset(sB.x, sB.y),
            strokeWidth = (3.4f * scaleHint).coerceIn(2.2f, 5.5f),
            cap = StrokeCap.Round,
        )
    }

    // Subtle soft rear marker glow
    val rearMid = corner(-halfLen, 0f, 1.8f)
    if (rearMid.visible) {
        drawCircle(
            color = TailLightSoft,
            radius = 3.2f * scaleHint,
            center = Offset(rearMid.x, rearMid.y),
        )
    }
}

private fun DrawScope.drawBuildingFace(
    p0: ProjectedPoint,
    p1: ProjectedPoint,
    p2: ProjectedPoint,
    p3: ProjectedPoint,
    color: Color,
    fade: Float,
    path: Path,
) {
    // Cheap front-face check using screen winding area
    val cross = (p1.x - p0.x) * (p3.y - p0.y) - (p1.y - p0.y) * (p3.x - p0.x)
    if (cross > 0f) return
    path.reset()
    path.moveTo(p0.x, p0.y)
    path.lineTo(p1.x, p1.y)
    path.lineTo(p2.x, p2.y)
    path.lineTo(p3.x, p3.y)
    path.close()
    drawPath(path, color.copy(alpha = fade * 0.94f))
}

private fun DrawScope.drawQuad(
    p0: ProjectedPoint,
    p1: ProjectedPoint,
    p2: ProjectedPoint,
    p3: ProjectedPoint,
    color: Color,
    path: Path,
) {
    path.reset()
    path.moveTo(p0.x, p0.y)
    path.lineTo(p1.x, p1.y)
    path.lineTo(p2.x, p2.y)
    path.lineTo(p3.x, p3.y)
    path.close()
    drawPath(path, color)
}

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

private fun easeInOutCubic(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).let { it * it * it } * 0.5f
}
