package com.example.ticketreader

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.min

/**
 * Decorative scanner frame: subtle vignette, rounded target area, corner
 * brackets and an animated scan line.
 */
class ScanGuideView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val guideRect = RectF()
    private val outerPath = Path()
    private val holePath = Path()
    private val scrimPath = Path()

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E000000")
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.parseColor("#4D4C9AFF")
    }

    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#4C9AFF")
    }

    private val scanGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#334C9AFF")
    }

    private val scanLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#CC4C9AFF")
    }

    private var progress = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1900L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        guideRect.set(guideRectFor(w, h))
        rebuildPaths(26f * density)
    }

    private fun rebuildPaths(radius: Float) {
        outerPath.reset()
        outerPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        holePath.reset()
        holePath.addRoundRect(guideRect, radius, radius, Path.Direction.CW)
        scrimPath.reset()
        scrimPath.set(outerPath)
        scrimPath.op(holePath, Path.Op.DIFFERENCE)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (guideRect.isEmpty || scrimPath.isEmpty) return

        val radius = 26f * density

        canvas.drawPath(scrimPath, scrimPaint)
        canvas.drawRoundRect(guideRect, radius, radius, borderPaint)

        drawCorners(canvas, radius)

        val lineY = guideRect.top + guideRect.height() * progress
        val inset = 26f * density
        canvas.drawLine(guideRect.left + inset, lineY, guideRect.right - inset, lineY, scanGlowPaint)
        canvas.drawLine(guideRect.left + inset, lineY, guideRect.right - inset, lineY, scanLinePaint)
    }

    private fun drawCorners(canvas: Canvas, radius: Float) {
        val length = min(guideRect.width(), guideRect.height()) * 0.16f
        val l = guideRect.left
        val t = guideRect.top
        val r = guideRect.right
        val b = guideRect.bottom
        val c = radius * 0.8f

        // Top-left
        canvas.drawLine(l + c, t, l + c + length, t, cornerPaint)
        canvas.drawLine(l, t + c, l, t + c + length, cornerPaint)
        // Top-right
        canvas.drawLine(r - c, t, r - c - length, t, cornerPaint)
        canvas.drawLine(r, t + c, r, t + c + length, cornerPaint)
        // Bottom-left
        canvas.drawLine(l + c, b, l + c + length, b, cornerPaint)
        canvas.drawLine(l, b - c, l, b - c - length, cornerPaint)
        // Bottom-right
        canvas.drawLine(r - c, b, r - c - length, b, cornerPaint)
        canvas.drawLine(r, b - c, r, b - c - length, cornerPaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            if (!animator.isStarted) animator.start()
        } else {
            animator.cancel()
        }
    }

    companion object {
        fun guideRectFor(width: Int, height: Int): RectF {
            val guideWidth = width * 0.78f
            val guideHeight = guideWidth / 1.6f
            val left = (width - guideWidth) / 2f
            val top = (height - guideHeight) / 2f - height * 0.04f
            return RectF(left, top, left + guideWidth, top + guideHeight)
        }
    }
}
