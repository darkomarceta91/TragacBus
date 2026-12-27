package com.example.ui.splash

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.model.StartupState
import com.example.ui.map.MainMapViewModel
import kotlin.math.sin

private val IntroBlack = Color(0xFF02060C)
private val IntroMidnightGlow = Color(0xFF0B2545)
private val IntroCyanEyeGlow = Color(0xFF7FD8FF)
private val IntroSubtextColor = Color(0xFF9EB4CC)

/**
 * Premium two-scene cinematic BL BUS intro experience (~4.8 seconds total):
 *
 * 1. Scene 1 (0.00–0.44, ~2.1s): Mysterious hooded silhouette emerging from pitch darkness,
 *    with only subtly illuminated eyes and crisp "Powered by Tragac" / "All rights reserved!"
 *    typography.
 * 2. Scene 2 (0.38–0.96, ~2.7s): Smooth 3D navigation flyover of real downtown Banja Luka
 *    streets with an animated BL BUS gliding along Kralja Petra I Karađorđevića toward Boska.
 * 3. Exit (0.90–1.00, ~0.48s): Seamless fade and subtle push-in revealing the already-loaded
 *    interactive MapLibre map underneath with zero flash or jump.
 *
 * Respects system Reduce Motion (`ANIMATOR_DURATION_SCALE == 0f`) with a calm 1.1s static
 * reveal.
 */
@Composable
fun BlBusSplashScreen(
    startupState: StartupState,
    onIntroFinished: () -> Unit = {},
    reduceMotionOverride: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isReduceMotion = reduceMotionOverride ?: remember(context) { isSystemReduceMotionEnabled(context) }
    val timeline = remember { Animatable(0f) }

    LaunchedEffect(isReduceMotion) {
        val durationMs = if (isReduceMotion) {
            MainMapViewModel.INTRO_REDUCE_MOTION_MS.toInt()
        } else {
            MainMapViewModel.INTRO_DURATION_MS.toInt()
        }
        timeline.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = durationMs, easing = LinearEasing),
        )
        onIntroFinished()
    }

    val p = timeline.value

    if (isReduceMotion) {
        val fadeOutAlpha = if (p > 0.78f) 1f - ((p - 0.78f) / 0.22f).coerceIn(0f, 1f) else 1f
        TragacStaticReduceMotionView(
            alpha = fadeOutAlpha,
            modifier = modifier.testTag("blbus_splash_screen"),
        )
        return
    }

    // Scene blending curves (seamless overlap, zero black/white gaps)
    val scene1Alpha = 1f - smoothStep(((p - 0.37f) / 0.11f).coerceIn(0f, 1f))
    val scene2Alpha = smoothStep(((p - 0.36f) / 0.12f).coerceIn(0f, 1f))
    val scene2Progress = ((p - 0.36f) / 0.62f).coerceIn(0f, 1f)
    val globalExitAlpha = 1f - smoothStep(((p - 0.89f) / 0.11f).coerceIn(0f, 1f))
    val globalExitScale = 1f + 0.035f * smoothStep(((p - 0.87f) / 0.13f).coerceIn(0f, 1f))

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = globalExitAlpha
                scaleX = globalExitScale
                scaleY = globalExitScale
            }
            .testTag("blbus_splash_screen"),
    ) {
        if (scene2Alpha > 0.005f) {
            BanjaLuka3DIntroScene(
                sceneProgress = scene2Progress,
                startupState = startupState,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = scene2Alpha },
            )
        }

        if (scene1Alpha > 0.005f) {
            TragacProgrammerScene(
                progress = (p / 0.44f).coerceIn(0f, 1f),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = scene1Alpha },
            )
        }
    }
}

@Composable
private fun TragacProgrammerScene(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isPreview = LocalInspectionMode.current
    val p = progress.coerceIn(0f, 1f)

    // 1. Ambient blue glow wakes first
    val glowAlpha = smoothStep((p / 0.40f).coerceIn(0f, 1f))
    // 2. Hooded silhouette materializes out of darkness with gentle Ken Burns drift
    val silhouetteAlpha = smoothStep(((p - 0.08f) / 0.42f).coerceIn(0f, 1f))
    val kenBurnsScale = 1.055f - 0.055f * smoothStep(p)
    // 3. Subtle cool eye luminance pulse deep inside the hood shadow
    val eyePulse = smoothStep(((p - 0.22f) / 0.28f).coerceIn(0f, 1f)) *
        (0.75f + 0.25f * sin(p * Math.PI.toFloat() * 2.2f))
    // 4. Typography reveal with delicate upward float & soft sweep
    val titleAlpha = smoothStep(((p - 0.30f) / 0.30f).coerceIn(0f, 1f))
    val subtitleAlpha = smoothStep(((p - 0.42f) / 0.28f).coerceIn(0f, 1f))
    val textSlideY = (1f - titleAlpha) * 14f
    val sweepX = ((p - 0.32f) / 0.48f).coerceIn(-0.4f, 1.4f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(IntroBlack),
    ) {
        // Subtle radial bluish atmospheric glow emerging behind silhouette
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        IntroMidnightGlow.copy(alpha = 0.72f * glowAlpha),
                        Color(0xFF061326).copy(alpha = 0.35f * glowAlpha),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.38f),
                    radius = size.minDimension * 0.85f,
                ),
            )
        }

        // Real generated cinematic hooded portrait (non-blocking Coil decode)
        val previewFallback = if (isPreview) painterResource(R.drawable.img_tragac_hoodie_v2_1798360191854) else null
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(R.drawable.img_tragac_hoodie_v2_1798360191854)
                .crossfade(false)
                .allowHardware(true)
                .build(),
            placeholder = previewFallback,
            error = previewFallback,
            contentDescription = stringResource(R.string.intro_powered_by_tragac),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = silhouetteAlpha
                    scaleX = kenBurnsScale
                    scaleY = kenBurnsScale
                },
        )

        // Edge vignette + delicate ice-blue eye-area light breath (confined strictly inside hood shadow)
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        IntroCyanEyeGlow.copy(alpha = 0.16f * eyePulse),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.50f, size.height * 0.33f),
                    radius = size.minDimension * 0.16f,
                ),
                radius = size.minDimension * 0.16f,
                center = Offset(size.width * 0.50f, size.height * 0.33f),
            )
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to IntroBlack.copy(alpha = 0.65f),
                        0.22f to Color.Transparent,
                        0.60f to Color.Transparent,
                        0.76f to IntroBlack.copy(alpha = 0.82f),
                        1.0f to IntroBlack,
                    ),
                ),
            )
        }

        // Crisp cinematic signature in the clean dark lower third
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier.graphicsLayer {
                    alpha = titleAlpha
                    translationY = textSlideY
                },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.intro_powered_by_tragac),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.0.sp,
                        brush = Brush.linearGradient(
                            colorStops = arrayOf(
                                (sweepX - 0.25f).coerceIn(0f, 1f) to Color(0xFFDCEBF8),
                                sweepX.coerceIn(0f, 1f) to Color(0xFFFFFFFF),
                                (sweepX + 0.25f).coerceIn(0f, 1f) to Color(0xFFAAD9F8),
                            ),
                        ),
                    ),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("intro_powered_by_tragac_text"),
                )
            }

            // Delicate divider accent line
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.24f * subtitleAlpha)
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, Color(0xAA6BC5F2), Color.Transparent),
                        ),
                    ),
            )

            Text(
                text = stringResource(R.string.intro_all_rights_reserved),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.Normal,
                    letterSpacing = 1.4.sp,
                ),
                color = IntroSubtextColor,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .graphicsLayer {
                        alpha = subtitleAlpha
                        translationY = textSlideY * 0.7f
                    }
                    .testTag("intro_all_rights_text"),
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun TragacStaticReduceMotionView(
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF071426))
            .graphicsLayer { this.alpha = alpha },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(28.dp),
        ) {
            Text(
                text = stringResource(R.string.intro_brand_bl_bus),
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp,
                ),
                color = Color.White,
            )
            Text(
                text = stringResource(R.string.intro_powered_by_tragac),
                style = MaterialTheme.typography.titleMedium.copy(letterSpacing = 1.6.sp),
                color = Color(0xFFB9DCF5),
                modifier = Modifier.testTag("intro_powered_by_tragac_text"),
            )
            Text(
                text = stringResource(R.string.intro_all_rights_reserved),
                style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 1.sp),
                color = IntroSubtextColor,
                modifier = Modifier.testTag("intro_all_rights_text"),
            )
        }
    }
}

internal fun isSystemReduceMotionEnabled(context: Context): Boolean {
    return runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)
}

private fun smoothStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}
