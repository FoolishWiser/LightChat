package com.qingyu.aichat.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import ru.noties.jlatexmath.JLatexMathDrawable
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 用 JLaTeXMath 绘制一段 LaTeX 数学公式的 [ReplacementSpan]。
 * 支持按可用宽度缩放、按基线深度扩展行高，并在解析或绘制失败时回退为原始 LaTeX 文本。
 */
class MathSpan(
    context: Context,
    private val latex: String,
    private val textSizePx: Float,
    private val color: Int,
    private val maxWidthPx: Float,
    private val display: Boolean
) : ReplacementSpan(), LineHeightSpan {

    private val density = context.resources.displayMetrics.density
    private val horizontalPadding = 2f * density
    private val verticalPadding = 1.5f * density
    private var drawable: Drawable? = null
    private var built = false
    private var scaledWidth = 0f
    private var scaledHeight = 0f
    private var depthScaled = 0f
    private var topAboveScaled = 0f

    private fun ensureBuilt() {
        if (built) return
        built = true
        try {
            val normalized = LatexNormalizer.normalize(latex)
            if (normalized.isEmpty()) return
            val builder = JLatexMathDrawable.builder(normalized)
                .textSize(textSizePx.coerceAtLeast(1f))
                .color(color)
                .align(if (display) JLatexMathDrawable.ALIGN_CENTER else JLatexMathDrawable.ALIGN_LEFT)
            val builtDrawable = builder.build()
            val w = builtDrawable.intrinsicWidth.toFloat()
            val h = builtDrawable.intrinsicHeight.toFloat()
            if (!w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) return
            val rawDepth = builtDrawable.icon().iconDepth.toFloat()
            val safeDepth = if (rawDepth.isFinite()) rawDepth.coerceIn(0f, h) else 0f
            val available = if (display) {
                maxWidthPx.coerceAtLeast(1f)
            } else {
                (maxWidthPx - 2f * horizontalPadding).coerceAtLeast(1f)
            }
            val scale = minOf(1f, available / w)
            drawable = builtDrawable
            scaledWidth = w * scale
            scaledHeight = h * scale
            depthScaled = safeDepth * scale
            topAboveScaled = (scaledHeight - depthScaled).coerceAtLeast(0f)
        } catch (_: Throwable) {
            drawable = null
        }
    }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        ensureBuilt()
        if (drawable == null) {
            return ceil(paint.measureText(text, start, end)).toInt().coerceAtLeast(1)
        }
        return if (display) {
            ceil(maxWidthPx).toInt().coerceAtLeast(1)
        } else {
            ceil(scaledWidth + 2f * horizontalPadding).toInt().coerceAtLeast(1)
        }
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        ensureBuilt()
        val current = drawable
        if (current == null) {
            canvas.drawText(text, start, end, x, y.toFloat(), paint)
            return
        }
        try {
            val boundsTop = (y - topAboveScaled).roundToInt()
            val boundsHeight = ceil(scaledHeight).toInt().coerceAtLeast(1)
            val boundsLeft: Int
            val boundsWidth: Int
            if (display) {
                boundsLeft = x.roundToInt()
                boundsWidth = ceil(maxWidthPx).toInt().coerceAtLeast(1)
            } else {
                boundsLeft = (x + horizontalPadding).roundToInt()
                boundsWidth = ceil(scaledWidth).toInt().coerceAtLeast(1)
            }
            // JLatexMathDrawable 只使用 bounds 的宽高进行缩放/对齐，实际绘制在 canvas 原点。
            // 这里平移 canvas 后再绘制，确保每个公式落在自己的行内位置而不是全部堆到左上角。
            val save = canvas.save()
            try {
                canvas.translate(boundsLeft.toFloat(), boundsTop.toFloat())
                current.setBounds(0, 0, boundsWidth, boundsHeight)
                current.draw(canvas)
            } finally {
                canvas.restoreToCount(save)
            }
        } catch (_: Throwable) {
            drawable = null
            canvas.drawText(text, start, end, x, y.toFloat(), paint)
        }
    }

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        ensureBuilt()
        if (drawable == null) return
        val needAscent = -ceil(topAboveScaled + verticalPadding).toInt()
        val needDescent = ceil(depthScaled + verticalPadding).toInt()
        if (needAscent < fm.ascent) {
            fm.ascent = needAscent
            fm.top = minOf(fm.top, needAscent)
        }
        if (needDescent > fm.descent) {
            fm.descent = needDescent
            fm.bottom = maxOf(fm.bottom, needDescent)
        }
    }
}
