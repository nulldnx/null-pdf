package com.nulldnx.pdf

import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val imageMatrixState = Matrix()
    private val matrixValues = FloatArray(9)

    private var currentScale = 1.0f
    private val minScale = 1.0f
    private val maxScale = 5.0f

    private val lastTouchPoint = PointF()
    private var isDragging = false

    private val scaleDetector: ScaleGestureDetector
    private val gestureDetector: GestureDetector

    init {
        scaleType = ScaleType.MATRIX

        scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val scaleFactor = detector.scaleFactor
                val targetScale = currentScale * scaleFactor

                if (targetScale in minScale..maxScale) {
                    currentScale = targetScale
                    imageMatrixState.postScale(scaleFactor, scaleFactor, detector.focusX, detector.focusY)
                    clampMatrix()
                    imageMatrix = imageMatrixState
                }
                return true
            }
        })

        gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.2f) {
                    resetZoom()
                } else {
                    val zoomFactor = 2.5f / currentScale
                    currentScale = 2.5f
                    imageMatrixState.postScale(zoomFactor, zoomFactor, e.x, e.y)
                    clampMatrix()
                    imageMatrix = imageMatrixState
                }
                return true
            }
        })
    }

    fun resetZoom() {
        currentScale = 1.0f
        fitToScreen()
    }

    fun isZoomed(): Boolean = currentScale > 1.05f

    fun fitToScreen() {
        val d = drawable ?: return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth <= 0 || viewHeight <= 0) return

        val drawableWidth = d.intrinsicWidth.toFloat()
        val drawableHeight = d.intrinsicHeight.toFloat()
        if (drawableWidth <= 0 || drawableHeight <= 0) return

        imageMatrixState.reset()
        val scale = (viewWidth / drawableWidth).coerceAtMost(viewHeight / drawableHeight)
        val dx = (viewWidth - drawableWidth * scale) / 2f
        val dy = (viewHeight - drawableHeight * scale) / 2f

        imageMatrixState.postScale(scale, scale)
        imageMatrixState.postTranslate(dx, dy)
        currentScale = 1.0f
        imageMatrix = imageMatrixState
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToScreen()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchPoint.set(event.x, event.y)
                isDragging = isZoomed()
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress) {
                    val dx = event.x - lastTouchPoint.x
                    val dy = event.y - lastTouchPoint.y
                    imageMatrixState.postTranslate(dx, dy)
                    clampMatrix()
                    imageMatrix = imageMatrixState
                    lastTouchPoint.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }

        // Return true if zoomed in to consume scroll/drag gestures
        return if (isZoomed()) true else super.onTouchEvent(event)
    }

    private fun clampMatrix() {
        val d = drawable ?: return
        val rect = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        imageMatrixState.mapRect(rect)

        var deltaX = 0f
        var deltaY = 0f

        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()

        if (rect.width() <= viewWidth) {
            deltaX = (viewWidth - rect.width()) / 2f - rect.left
        } else if (rect.left > 0) {
            deltaX = -rect.left
        } else if (rect.right < viewWidth) {
            deltaX = viewWidth - rect.right
        }

        if (rect.height() <= viewHeight) {
            deltaY = (viewHeight - rect.height()) / 2f - rect.top
        } else if (rect.top > 0) {
            deltaY = -rect.top
        } else if (rect.bottom < viewHeight) {
            deltaY = viewHeight - rect.bottom
        }

        imageMatrixState.postTranslate(deltaX, deltaY)
    }
}
