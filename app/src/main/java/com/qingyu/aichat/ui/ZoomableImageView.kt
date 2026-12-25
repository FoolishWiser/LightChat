package com.qingyu.aichat.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/** 支持双指缩放、双击放大/还原与拖动平移的图片视图（Matrix 实现，无第三方依赖）。 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val drawMatrix = Matrix()
    private val baseMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private val drawRect = RectF()
    private var baseScale = 1f
    private var lastX = 0f
    private var lastY = 0f
    private var hasImage = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (!hasImage) return false
            drawMatrix.getValues(matrixValues)
            val current = matrixValues[Matrix.MSCALE_X]
            if (current <= 0f) return false
            val target = (current * detector.scaleFactor).coerceIn(baseScale, baseScale * MAX_ZOOM)
            val factor = target / current
            if (factor != 1f) {
                drawMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                fixTranslation()
                imageMatrix = drawMatrix
            }
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!hasImage) return false
            drawMatrix.getValues(matrixValues)
            val current = matrixValues[Matrix.MSCALE_X]
            val target = if (current > baseScale * 1.5f) baseScale else (baseScale * 2.5f).coerceAtMost(baseScale * MAX_ZOOM)
            val factor = target / current
            drawMatrix.postScale(factor, factor, e.x, e.y)
            fixTranslation()
            imageMatrix = drawMatrix
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
        scaleDetector.isQuickScaleEnabled = false
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        hasImage = bm != null
        if (hasImage) {
            post { configureBounds() }
        } else {
            drawMatrix.reset()
            imageMatrix = drawMatrix
        }
    }

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        hasImage = drawable != null
        if (hasImage) {
            post { configureBounds() }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) configureBounds()
    }

    private fun configureBounds() {
        val d = drawable ?: return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (dw <= 0f || dh <= 0f || vw <= 0f || vh <= 0f) return
        val scale = minOf(vw / dw, vh / dh)
        baseScale = scale
        baseMatrix.reset()
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate((vw - dw * scale) / 2f, (vh - dh * scale) / 2f)
        drawMatrix.set(baseMatrix)
        imageMatrix = drawMatrix
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && event.pointerCount == 1 && hasImage) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (dx != 0f || dy != 0f) {
                        drawMatrix.postTranslate(dx, dy)
                        fixTranslation()
                        imageMatrix = drawMatrix
                    }
                }
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastX = 0f
                lastY = 0f
            }
        }
        return true
    }

    private fun fixTranslation() {
        val d = drawable ?: return
        drawMatrix.getValues(matrixValues)
        val current = matrixValues[Matrix.MSCALE_X]
        if (current < baseScale * 0.999f) {
            drawMatrix.set(baseMatrix)
            return
        }
        drawRect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        drawMatrix.mapRect(drawRect)
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dx = when {
            drawRect.width() <= vw -> vw / 2f - drawRect.centerX()
            drawRect.left > 0f -> -drawRect.left
            drawRect.right < vw -> vw - drawRect.right
            else -> 0f
        }
        val dy = when {
            drawRect.height() <= vh -> vh / 2f - drawRect.centerY()
            drawRect.top > 0f -> -drawRect.top
            drawRect.bottom < vh -> vh - drawRect.bottom
            else -> 0f
        }
        if (dx != 0f || dy != 0f) drawMatrix.postTranslate(dx, dy)
    }

    companion object {
        private const val MAX_ZOOM = 5f
    }
}
