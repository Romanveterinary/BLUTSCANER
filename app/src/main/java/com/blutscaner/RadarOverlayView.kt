package com.blutscaner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

enum class DirectionHint {
    NONE,
    STRAIGHT,
    LEFT,
    RIGHT,
    BEHIND
}

class RadarOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class OverlayBubble(
        val id: String,
        var title: String,
        var peakRssi: Int,
        val colorInt: Int,
        var azimuthDeg: Float,
        var pitchDeg: Float
    )

    private val bubbles = LinkedHashMap<String, OverlayBubble>()
    private var cameraAzimuthDeg: Float = 0f
    private var cameraPitchDeg: Float = 0f
    private var targetId: String? = null

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 4f
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CC000000")
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B9F6CA")
        textSize = 28f
        textAlign = Paint.Align.CENTER
    }
    private val guideLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E676")
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
    }
    private val labelRect = RectF()

    fun updateCameraOrientation(azimuthDeg: Float, pitchDeg: Float) {
        cameraAzimuthDeg = azimuthDeg
        cameraPitchDeg = pitchDeg
        invalidate()
    }

    fun setTargetId(id: String?) {
        targetId = id
        invalidate()
    }

    fun placeOrMoveBubble(
        id: String,
        title: String,
        peakRssi: Int,
        colorInt: Int,
        azimuthDeg: Float,
        pitchDeg: Float
    ) {
        bubbles[id] = OverlayBubble(
            id = id,
            title = title,
            peakRssi = peakRssi,
            colorInt = colorInt,
            azimuthDeg = azimuthDeg,
            pitchDeg = pitchDeg
        )
        invalidate()
    }

    fun updateBubbleTitle(id: String, title: String, peakRssi: Int) {
        val entry = bubbles[id] ?: return
        entry.title = title
        entry.peakRssi = peakRssi
        invalidate()
    }

    fun hasBubble(id: String): Boolean = bubbles.containsKey(id)

    fun keepOnly(id: String) {
        val keep = bubbles[id]
        bubbles.clear()
        if (keep != null) bubbles[id] = keep
        invalidate()
    }

    fun clearAll() {
        bubbles.clear()
        invalidate()
    }

    fun getDirectionHintForTarget(): DirectionHint {
        val tId = targetId ?: return DirectionHint.NONE
        val target = bubbles[tId] ?: return DirectionHint.NONE
        val dAz = shortestAngleDiff(target.azimuthDeg, cameraAzimuthDeg)
        return when {
            abs(dAz) > 110f -> DirectionHint.BEHIND
            abs(dAz) <= 18f -> DirectionHint.STRAIGHT
            dAz < 0f -> DirectionHint.LEFT
            else -> DirectionHint.RIGHT
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0 || bubbles.isEmpty()) return

        val halfW = width / 2f
        val halfH = height / 2f

        val toDraw = if (targetId != null) {
            bubbles[targetId]?.let { listOf(it) }.orEmpty()
        } else {
            bubbles.values.toList()
        }

        toDraw.forEach { b ->
            val dAz = shortestAngleDiff(b.azimuthDeg, cameraAzimuthDeg)
            val dPitch = b.pitchDeg - cameraPitchDeg

            if (abs(dAz) > HORIZONTAL_FOV * 0.7f || abs(dPitch) > VERTICAL_FOV * 0.7f) {
                return@forEach
            }

            val cx = halfW + (dAz / (HORIZONTAL_FOV / 2f)) * halfW
            val cy = halfH + (dPitch / (VERTICAL_FOV / 2f)) * halfH

            val radius = when {
                b.peakRssi >= -45 -> 54f
                b.peakRssi >= -60 -> 42f
                b.peakRssi >= -75 -> 32f
                else -> 24f
            }

            // Якщо це ціль у режимі пошуку — малюємо зелену лінію від низу екрана до бульки
            if (b.id == targetId) {
                val startX = halfW
                val startY = height - 220f
                canvas.drawLine(startX, startY, cx, cy, guideLinePaint)
            }

            // Ореол
            haloPaint.color = b.colorInt
            haloPaint.alpha = 70
            canvas.drawCircle(cx, cy, radius * 1.45f, haloPaint)

            // Основна булька
            bubblePaint.color = b.colorInt
            bubblePaint.alpha = 230
            canvas.drawCircle(cx, cy, radius, bubblePaint)
            canvas.drawCircle(cx, cy, radius, strokePaint)

            // Підпис над булькою
            val line1 = b.title
            val line2 = "Пік: ${b.peakRssi} dBm"
            val textW = maxOf(titlePaint.measureText(line1), subPaint.measureText(line2))
            val padX = 22f
            val boxH = 82f
            val boxBottom = cy - radius - 14f
            val boxTop = boxBottom - boxH

            labelRect.set(
                cx - textW / 2f - padX,
                boxTop,
                cx + textW / 2f + padX,
                boxBottom
            )
            canvas.drawRoundRect(labelRect, 16f, 16f, labelBgPaint)
            canvas.drawText(line1, cx, boxTop + 36f, titlePaint)
            canvas.drawText(line2, cx, boxTop + 70f, subPaint)
        }
    }

    private fun shortestAngleDiff(targetDeg: Float, currentDeg: Float): Float {
        var diff = (targetDeg - currentDeg + 540f) % 360f - 180f
        if (diff < -180f) diff += 360f
        return diff
    }

    companion object {
        private const val HORIZONTAL_FOV = 62f
        private const val VERTICAL_FOV = 88f
    }
}
