package com.example.ui.map.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.example.data.model.parseHexColorInt

/**
 * Generates crisp, cached Bitmaps for MapLibre SymbolLayer sprites:
 * - Upright pill badges (`ICON_ROTATION_ALIGNMENT_VIEWPORT`, `ICON_PITCH_ALIGNMENT_VIEWPORT`)
 *   so line labels stay readable at any tilt/rotation.
 * - Separate map-aligned GPS bearing arrow (`ICON_ROTATION_ALIGNMENT_MAP`)
 *   so the arrow ALWAYS points along true geographic heading even when the user rotates the map!
 */
object BusMarkerRenderer {
    const val ARROW_SPRITE_ID = "blbus_bearing_arrow"
    private val bitmapCache = mutableMapOf<String, Bitmap>()
    private var arrowBitmap: Bitmap? = null

    fun spriteId(
        lineCode: String,
        colorHex: String,
        isSelected: Boolean,
        isTracked: Boolean = false,
        isStale: Boolean = false,
    ): String {
        return "bus_${lineCode}_${colorHex.removePrefix("#")}_${if (isSelected) 1 else 0}_${if (isTracked) 1 else 0}_${if (isStale) 1 else 0}"
    }

    fun renderArrowBitmap(context: Context): Bitmap {
        arrowBitmap?.let { return it }
        val density = context.resources.displayMetrics.density
        val size = (58f * density).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        // Arrow positioned above center (0° = North) so MapLibre `iconRotate(bearing)` orbits the bus center
        val tipY = cy - 26f * density
        val baseY = cy - 16f * density
        val halfW = 6f * density

        val triPath = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx + halfW, baseY)
            lineTo(cx, baseY + 2f * density)
            lineTo(cx - halfW, baseY)
            close()
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#071426")
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 3f * density
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(triPath, strokePaint)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawPath(triPath, fillPaint)

        return bitmap.also { arrowBitmap = it }
    }

    fun renderBitmap(
        context: Context,
        lineCode: String,
        colorHex: String,
        isSelected: Boolean,
        isTracked: Boolean = false,
        isStale: Boolean = false,
    ): Bitmap {
        val key = spriteId(lineCode, colorHex, isSelected, isTracked, isStale)
        bitmapCache[key]?.let { return it }

        val density = context.resources.displayMetrics.density
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 12f * density
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }

        val textWidth = textPaint.measureText(lineCode)
        val iconSize = 12.5f * density
        val hPad = 7.5f * density
        val innerGap = 4.5f * density
        val pillWidth = (hPad + iconSize + innerGap + textWidth + hPad).coerceAtLeast(44f * density)
        val pillHeight = 26f * density
        val pad = 9f * density

        val width = (pillWidth + pad * 2).toInt()
        val height = (pillHeight + pad * 2).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val cy = height / 2f
        val left = (width - pillWidth) / 2f
        val top = (height - pillHeight) / 2f
        val pillRect = RectF(left, top, left + pillWidth, top + pillHeight)
        val corner = pillHeight / 2f
        val rawLineColor = parseHexColorInt(colorHex)
        val lineColor = if (isStale) {
            Color.argb(185, Color.red(rawLineColor), Color.green(rawLineColor), Color.blue(rawLineColor))
        } else {
            rawLineColor
        }

        val highlighted = isSelected || isTracked
        if (highlighted) {
            val haloExpand = (if (isTracked) 7.0f else 4.5f) * density
            val haloRect = RectF(
                pillRect.left - haloExpand,
                pillRect.top - haloExpand,
                pillRect.right + haloExpand,
                pillRect.bottom + haloExpand,
            )
            val haloColor = if (isTracked) {
                if (isStale) Color.argb(115, 245, 158, 11) else Color.argb(128, 52, 211, 153)
            } else {
                Color.argb(100, Color.red(rawLineColor), Color.green(rawLineColor), Color.blue(rawLineColor))
            }
            val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = haloColor
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(haloRect, corner + haloExpand, corner + haloExpand, haloPaint)
        }

        val shadowRect = RectF(pillRect.left, pillRect.top + 2f * density, pillRect.right, pillRect.bottom + 2.8f * density)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (isStale) 95 else 135, 3, 10, 20)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(shadowRect, corner, corner, shadowPaint)

        val borderExpand = (if (isTracked) 3.2f else if (isSelected) 2.6f else 1.8f) * density
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isStale -> Color.parseColor("#F59E0B")
                isTracked -> Color.parseColor("#34D399")
                isSelected -> Color.WHITE
                else -> Color.argb(235, 232, 244, 255)
            }
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(
                pillRect.left - borderExpand,
                pillRect.top - borderExpand,
                pillRect.right + borderExpand,
                pillRect.bottom + borderExpand,
            ),
            corner + borderExpand,
            corner + borderExpand,
            borderPaint,
        )

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lineColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(pillRect, corner, corner, fillPaint)

        val bx = left + hPad
        val by = cy - iconSize / 2f
        val busBody = RectF(bx + 1f * density, by + 1f * density, bx + iconSize - 1f * density, by + iconSize - 2f * density)
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(busBody, 2.5f * density, 2.5f * density, iconPaint)

        val windowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lineColor
            style = Paint.Style.FILL
        }
        val windshield = RectF(
            busBody.left + 1.4f * density,
            busBody.top + 1.8f * density,
            busBody.right - 1.4f * density,
            busBody.top + 5.4f * density,
        )
        canvas.drawRoundRect(windshield, 1f * density, 1f * density, windowPaint)
        canvas.drawCircle(busBody.left + 2.6f * density, busBody.bottom + 0.6f * density, 1.15f * density, iconPaint)
        canvas.drawCircle(busBody.right - 2.6f * density, busBody.bottom + 0.6f * density, 1.15f * density, iconPaint)

        val fm = textPaint.fontMetrics
        val textY = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(lineCode, bx + iconSize + innerGap, textY, textPaint)

        bitmapCache[key] = bitmap
        return bitmap
    }
}

/**
 * Generates crisp, high-contrast electric cyan/blue **location beacon** Bitmaps for the user's
 * real GPS marker so it stands out unambiguously from bus stops, route polylines, and bus pills
 * in both Light and Dark themes.
 * Stale GPS fixes render in muted amber so outdated positions are never mistaken for live fixes.
 */
object UserMarkerRenderer {
    private val cache = mutableMapOf<String, Bitmap>()

    fun spriteId(isDark: Boolean, isStale: Boolean): String {
        return "blbus_user_person_${if (isDark) "dark" else "light"}_${if (isStale) "stale" else "fresh"}"
    }

    fun renderBitmap(context: Context, isDark: Boolean, isStale: Boolean): Bitmap {
        val key = spriteId(isDark, isStale)
        cache[key]?.let { return it }

        val density = context.resources.displayMetrics.density
        val size = (48f * density).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val outerHaloColor = when {
            isStale -> Color.argb(if (isDark) 82 else 64, 217, 119, 6)
            isDark -> Color.argb(74, 0, 229, 255)
            else -> Color.argb(66, 0, 184, 212)
        }
        val outerRingStrokeColor = when {
            isStale -> Color.argb(if (isDark) 150 else 125, 217, 119, 6)
            isDark -> Color.argb(145, 0, 229, 255)
            else -> Color.argb(135, 0, 184, 212)
        }
        val coreColor = when {
            isStale -> Color.parseColor("#D97706")
            isDark -> Color.parseColor("#00E5FF")
            else -> Color.parseColor("#00B8D4")
        }
        val darkBorderColor = Color.parseColor("#0B192C")
        val whiteRingColor = Color.WHITE
        val shadowColor = Color.argb(if (isDark) 140 else 92, 6, 15, 28)

        // Subtle outer translucent accuracy halo
        canvas.drawCircle(
            cx,
            cy,
            21.0f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = outerHaloColor
                style = Paint.Style.FILL
            },
        )
        canvas.drawCircle(
            cx,
            cy,
            20.2f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = outerRingStrokeColor
                style = Paint.Style.STROKE
                strokeWidth = 1.4f * density
            },
        )
        // Soft drop shadow beneath the beacon
        canvas.drawCircle(
            cx,
            cy + 1.6f * density,
            13.8f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = shadowColor
                style = Paint.Style.FILL
            },
        )
        // Crisp dark outer border for maximum contrast on light & satellite-like backgrounds
        canvas.drawCircle(
            cx,
            cy,
            14.4f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = darkBorderColor
                style = Paint.Style.FILL
            },
        )
        // White contrast ring
        canvas.drawCircle(
            cx,
            cy,
            12.6f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = whiteRingColor
                style = Paint.Style.FILL
            },
        )
        // Vibrant electric cyan/blue core (amber when stale)
        canvas.drawCircle(
            cx,
            cy,
            10.2f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = coreColor
                style = Paint.Style.FILL
            },
        )
        // Crisp white center dot
        canvas.drawCircle(
            cx,
            cy,
            3.3f * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            },
        )

        cache[key] = bitmap
        return bitmap
    }
}

