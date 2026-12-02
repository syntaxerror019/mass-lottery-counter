package com.example.ticketreader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Transparent overlay that draws detections on top of the camera preview.
 *
 * The preview uses FILL_CENTER, so the analysis bitmap is uniformly scaled to
 * fill this view and center-cropped. The same transform is applied to the boxes.
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var detections: List<Detection> = emptyList()
    private var imageWidth: Int = 1
    private var imageHeight: Int = 1

    private val density = resources.displayMetrics.density
    private val radius = 12f * density

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        color = Color.parseColor("#4C9AFF")
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f * density
        color = Color.parseColor("#554C9AFF")
    }

    private val labelBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E60156D4")
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 12f * density
        isFakeBoldText = true
    }

    fun setResults(results: List<Detection>, bitmapWidth: Int, bitmapHeight: Int) {
        detections = results
        imageWidth = bitmapWidth.coerceAtLeast(1)
        imageHeight = bitmapHeight.coerceAtLeast(1)
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (detections.isEmpty() || width == 0 || height == 0) return

        val scale = max(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        val offsetX = (width - imageWidth * scale) / 2f
        val offsetY = (height - imageHeight * scale) / 2f

        for (detection in detections) {
            val left = detection.x1 * scale + offsetX
            val top = detection.y1 * scale + offsetY
            val right = detection.x2 * scale + offsetX
            val bottom = detection.y2 * scale + offsetY

            canvas.drawRoundRect(left, top, right, bottom, radius, radius, glowPaint)
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, boxPaint)

            val label = "${(detection.confidence * 100).toInt()}%"
            val textWidth = labelTextPaint.measureText(label)
            val textHeight = labelTextPaint.textSize
            val padH = 8f * density
            val padV = 3f * density

            val labelLeft = left
            val labelTop = (top - textHeight - padV * 2f - 4f * density).coerceAtLeast(0f)
            val labelRight = labelLeft + textWidth + padH * 2f
            val labelBottom = labelTop + textHeight + padV * 2f

            canvas.drawRoundRect(
                labelLeft,
                labelTop,
                labelRight,
                labelBottom,
                7f * density,
                7f * density,
                labelBackgroundPaint
            )
            canvas.drawText(
                label,
                labelLeft + padH,
                labelTop + padV + textHeight,
                labelTextPaint
            )
        }
    }
}
