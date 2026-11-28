package com.blutscaner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.hypot

class HeatmapCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class HeatSample(
        val x: Float,
        val y: Float,
        var rssi: Int,
        var count: Int = 1
    )

    private data class PathPoint(val x: Float, val y: Float)

    private data class DeviceMarker(
        val id: String,
        var title: String,
        var peakRssi: Int,
        val colorInt: Int,
        var x: Float,
        var y: Float
    )

    private val heatSamples = mutableListOf<HeatSample>()
    private val walkPath = mutableListOf(PathPoint(0f, 0f))
    private val markers = LinkedHashMap<String, DeviceMarker>()

    private var userX = 0f
    private var userY = 0f
    private var userHeadingDeg = 0f

    // Масштаб (пікселів на 1 метр) та зсув камери карти
    private var pxPerMeter = 95f
    private var panOffsetX = 0f
    private var panOffsetY = 0f
    private var autoFollowUser = true

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isDragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pxPerMeter = (pxPerMeter * detector.scaleFactor).coerceIn(35f, 260f)
                invalidate()
                return true
            }
        }
    )

    private val bgPaint = Paint().apply { color = Color.parseColor("#0F1115") }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E2430")
        strokeWidth = 2f
    }
    private val heatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#80FFFFFF")
        strokeWidth = 5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 3f
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CC000000")
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val userArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#29B6F6")
        style = Paint.Style.FILL
    }
    private val userStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val walkPathObj = Path()
    private val arrowPath = Path()
    private val labelRect = RectF()

    fun updateUserPose(x: Float, y: Float, headingDeg: Float, stepped: Boolean) {
        userX = x
        userY = y
        userHeadingDeg = headingDeg
        if (stepped) {
            val last = walkPath.lastOrNull()
            if (last == null || hypot((x - last.x).toDouble(), (y - last.y).toDouble()) >= 0.2) {
                walkPath.add(PathPoint(x, y))
            }
        }
        invalidate()
    }

    /**
     * Додає або оновлює теплову пляму в поточній точці (x, y)
     */
    fun addHeatSample(x: Float, y: Float, rssi: Int) {
        // Якщо поруч (в межах 0.35 м) вже є точка — усереднюємо її, щоб не плодити тисячі плям
        val existing = heatSamples.findLast {
            hypot((it.x - x).toDouble(), (it.y - y).toDouble()) < 0.35
        }
        if (existing != null) {
            existing.rssi = ((existing.rssi * existing.count) + rssi) / (existing.count + 1)
            existing.count = (existing.count + 1).coerceAtMost(8)
        } else {
            heatSamples.add(HeatSample(x, y, rssi))
        }
        invalidate()
    }

    fun clearHeatmapOnly() {
        heatSamples.clear()
        invalidate()
    }

    /**
     * Ставить або переносить маркер пристрою в точку (x, y), де зафіксовано пік сигналу
     */
    fun upsertMarker(id: String, title: String, peakRssi: Int, colorInt: Int, x: Float, y: Float) {
        markers[id] = DeviceMarker(id, title, peakRssi, colorInt, x, y)
        invalidate()
    }

    fun updateMarkerTitle(id: String, title: String) {
        markers[id]?.title = title
        invalidate()
    }

    fun keepOnlyMarker(id: String) {
        val keep = markers[id]
        markers.clear()
        if (keep != null) markers[id] = keep
        invalidate()
    }

    fun centerOnUser() {
        autoFollowUser = true
        panOffsetX = 0f
        panOffsetY = 0f
        invalidate()
    }

    fun clearAll() {
        heatSamples.clear()
        markers.clear()
        walkPath.clear()
        walkPath.add(PathPoint(0f, 0f))
        userX = 0f
        userY = 0f
        centerOnUser()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                isDragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    if (hypot(dx.toDouble(), dy.toDouble()) > 4.0) {
                        autoFollowUser = false
                        panOffsetX += dx
                        panOffsetY += dy
                        lastTouchX = event.x
                        lastTouchY = event.y
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        if (width == 0 || height == 0) return

        val originScreenX = width / 2f + panOffsetX - (if (autoFollowUser) userX * pxPerMeter else 0f)
        val originScreenY = height / 2f + panOffsetY - (if (autoFollowUser) userY * pxPerMeter else 0f)

        drawMeterGrid(canvas, originScreenX, originScreenY)
        drawHeatLayer(canvas, originScreenX, originScreenY)
        drawWalkPath(canvas, originScreenX, originScreenY)
        drawMarkers(canvas, originScreenX, originScreenY)
        drawUserArrow(canvas, originScreenX + userX * pxPerMeter, originScreenY + userY * pxPerMeter)
    }

    private fun drawMeterGrid(canvas: Canvas, ox: Float, oy: Float) {
        val step = pxPerMeter
        if (step < 15f) return

        var x = ox % step
        while (x < width) {
            canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
            x += step
        }
        var y = oy % step
        while (y < height) {
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
            y += step
        }
    }

    private fun drawHeatLayer(canvas: Canvas, ox: Float, oy: Float) {
        val spotRadiusPx = 1.35f * pxPerMeter
        heatSamples.forEach { sample ->
            val sx = ox + sample.x * pxPerMeter
            val sy = oy + sample.y * pxPerMeter
            if (sx < -spotRadiusPx || sx > width + spotRadiusPx || sy < -spotRadiusPx || sy > height + spotRadiusPx) {
                return@forEach
            }

            val baseColor = heatColorForRssi(sample.rssi)
            val centerColor = Color.argb(145, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            val midColor = Color.argb(75, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            val edgeColor = Color.argb(0, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

            heatPaint.shader = RadialGradient(
                sx, sy, spotRadiusPx,
                intArrayOf(centerColor, midColor, edgeColor),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(sx, sy, spotRadiusPx, heatPaint)
        }
        heatPaint.shader = null
    }

    private fun drawWalkPath(canvas: Canvas, ox: Float, oy: Float) {
        if (walkPath.size < 2) return
        walkPathObj.reset()
        walkPathObj.moveTo(ox + walkPath[0].x * pxPerMeter, oy + walkPath[0].y * pxPerMeter)
        for (i in 1 until walkPath.size) {
            walkPathObj.lineTo(ox + walkPath[i].x * pxPerMeter, oy + walkPath[i].y * pxPerMeter)
        }
        canvas.drawPath(walkPathObj, pathPaint)
    }

    private fun drawMarkers(canvas: Canvas, ox: Float, oy: Float) {
        markers.values.forEach { m ->
            val sx = ox + m.x * pxPerMeter
            val sy = oy + m.y * pxPerMeter
            val norm = ((m.peakRssi + 90).coerceIn(0, 55)) / 55f
            val r = 14f + norm * 16f

            markerFillPaint.color = m.colorInt
            canvas.drawCircle(sx, sy, r, markerFillPaint)
            canvas.drawCircle(sx, sy, r, markerStrokePaint)

            val text = "${m.title} (${m.peakRssi})"
            val tw = labelTextPaint.measureText(text)
            val boxBottom = sy - r - 8f
            val boxTop = boxBottom - 36f
            labelRect.set(sx - tw / 2f - 12f, boxTop, sx + tw / 2f + 12f, boxBottom)
            canvas.drawRoundRect(labelRect, 10f, 10f, labelBgPaint)
            canvas.drawText(text, sx, boxBottom - 9f, labelTextPaint)
        }
    }

    private fun drawUserArrow(canvas: Canvas, sx: Float, sy: Float) {
        canvas.save()
        canvas.translate(sx, sy)
        canvas.rotate(userHeadingDeg)

        arrowPath.reset()
        arrowPath.moveTo(0f, -26f)
        arrowPath.lineTo(18f, 18f)
        arrowPath.lineTo(0f, 8f)
        arrowPath.lineTo(-18f, 18f)
        arrowPath.close()

        canvas.drawPath(arrowPath, userArrowPaint)
        canvas.drawPath(arrowPath, userStrokePaint)
        canvas.restore()
    }

    /**
     * Палітра за запитом користувача:
     * Червоний (сильний) -> Жовтий (середній) -> Фіолетовий (слабкий)
     */
    private fun heatColorForRssi(rssi: Int): Int {
        return when {
            rssi >= -48 -> Color.parseColor("#FF1744") // Яскраво-червоний (сильний)
            rssi >= -58 -> Color.parseColor("#FF9100") // Помаранчевий
            rssi >= -68 -> Color.parseColor("#FFD600") // Жовтий (середній)
            rssi >= -78 -> Color.parseColor("#AA00FF") // Фіолетовий (слабкий)
            else -> Color.parseColor("#4A148C")        // Темно-фіолетовий (дуже слабкий)
        }
    }
}
