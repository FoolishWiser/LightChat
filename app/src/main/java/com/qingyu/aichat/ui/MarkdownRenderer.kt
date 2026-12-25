package com.qingyu.aichat.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.qingyu.aichat.R

/** 把 [MarkdownLite] 的解析结果渲染为可点击的 [Spannable]。 */
object MarkdownRenderer {

    /** 渲染 Markdown 并返回本次使用的可用宽度（像素），便于调用方在宽度变化后判断是否需要重渲染。 */
    fun render(view: TextView, markdown: String): Int {
        val context = view.context
        val availableWidth = resolveAvailableWidth(view)
        view.setText(build(context, markdown, view.textSize.coerceAtLeast(1f), availableWidth.toFloat()))
        view.movementMethod = LinkMovementMethod.getInstance()
        return availableWidth
    }

    /**
     * 计算消息正文真正可用的宽度。正文是 wrap_content，直接取 view.width 会拿到上一条
     * 短消息遗留的窄宽度；优先取父容器（消息列）宽度，父容器尚未布局时按屏幕保守估算。
     */
    internal fun resolveAvailableWidth(view: TextView): Int {
        val context = view.context
        val padding = view.compoundPaddingLeft + view.compoundPaddingRight
        val params = view.layoutParams
        val parent = view.parent as? View
        var parentContent = 0
        if (parent != null && parent.width > 0) {
            parentContent = parent.width - parent.paddingLeft - parent.paddingRight
            val margins = params as? ViewGroup.MarginLayoutParams
            if (margins != null) parentContent -= margins.marginStart + margins.marginEnd
        }
        val wrapContent = params != null && params.width == ViewGroup.LayoutParams.WRAP_CONTENT
        val ownWidth = if (!wrapContent && view.width > 0) view.width - padding else 0
        val available = when {
            parentContent > 0 -> parentContent - padding
            ownWidth > 0 -> ownWidth
            else -> defaultMaxWidth(context).toInt()
        }
        return available.coerceAtLeast(dp(context, 120f))
    }

    fun build(context: Context, markdown: String): CharSequence {
        return build(
            context,
            markdown,
            context.resources.getDimension(R.dimen.message_text_size),
            defaultMaxWidth(context)
        )
    }

    fun build(context: Context, markdown: String, baseTextSizePx: Float, maxWidthPx: Float): CharSequence {
        val builder = SpannableStringBuilder()
        val blocks = MarkdownLite.parse(markdown)
        val headingSizes = floatArrayOf(1.35f, 1.22f, 1.1f, 1.05f, 1.0f, 1.0f)
        val mathColor = ContextCompat.getColor(context, R.color.text_primary)
        for ((index, block) in blocks.withIndex()) {
            if (index > 0 && builder.isNotEmpty() && builder[builder.length - 1] != '\n') builder.append("\n")
            when (block) {
                is MdBlock.Paragraph -> appendSpans(context, builder, block.spans, baseTextSizePx, maxWidthPx, mathColor)
                is MdBlock.MathBlock -> appendSpans(
                    context,
                    builder,
                    listOf(MdSpan(block.latex, math = true, displayMath = block.display)),
                    baseTextSizePx,
                    maxWidthPx,
                    mathColor
                )
                is MdBlock.Heading -> {
                    val start = builder.length
                    val size = headingSizes[(block.level - 1).coerceIn(0, headingSizes.size - 1)]
                    appendSpans(context, builder, block.spans, baseTextSizePx * size, maxWidthPx, mathColor)
                    val end = builder.length
                    if (end > start) {
                        builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (size != 1f) builder.setSpan(RelativeSizeSpan(size), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.heading)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MdBlock.ListItem -> {
                    val prefix = if (block.ordered) "${block.number}. " else "• "
                    val start = builder.length
                    builder.append(prefix)
                    appendSpans(context, builder, block.spans, baseTextSizePx, maxWidthPx, mathColor)
                    val end = builder.length
                    if (end > start) {
                        builder.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.text_secondary)), start, start + prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(LeadingMarginSpan.Standard(0, dp(context, 14f)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    builder.append("\n")
                }
                is MdBlock.Quote -> {
                    val start = builder.length
                    appendSpans(context, builder, block.spans, baseTextSizePx, maxWidthPx, mathColor)
                    val end = builder.length
                    if (end > start) {
                        builder.setSpan(QuoteSpan(ContextCompat.getColor(context, R.color.quote_bar)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(LeadingMarginSpan.Standard(dp(context, 12f)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.quote_text)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is MdBlock.CodeBlock -> {
                    val start = builder.length
                    builder.append(block.code)
                    val end = builder.length
                    if (end > start) {
                        builder.setSpan(BackgroundColorSpan(ContextCompat.getColor(context, R.color.code_bg)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.code_text)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        builder.setSpan(RelativeSizeSpan(0.9f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    builder.append("\n")
                }
            }
        }
        while (builder.isNotEmpty() && builder[builder.length - 1] == '\n') {
            builder.delete(builder.length - 1, builder.length)
        }
        return builder
    }

    private fun appendSpans(
        context: Context,
        builder: SpannableStringBuilder,
        spans: List<MdSpan>,
        textSizePx: Float,
        maxWidthPx: Float,
        mathColor: Int
    ) {
        for (span in spans) {
            if (span.math) {
                if (span.displayMath && builder.isNotEmpty() && builder[builder.length - 1] != '\n') {
                    builder.append("\n")
                }
                val start = builder.length
                builder.append(span.text)
                val end = builder.length
                if (end > start) {
                    builder.setSpan(
                        MathSpan(context, span.text, textSizePx, mathColor, maxWidthPx, span.displayMath),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    if (span.bold) builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (span.italic) builder.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (span.displayMath) builder.append("\n")
                continue
            }
            val start = builder.length
            builder.append(span.text)
            val end = builder.length
            if (end <= start) continue
            if (span.bold) builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (span.italic) builder.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (span.code) {
                builder.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(BackgroundColorSpan(ContextCompat.getColor(context, R.color.inline_code_bg)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(ForegroundColorSpan(ContextCompat.getColor(context, R.color.inline_code_text)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val link = span.link
            if (link != null && MarkdownLite.isSafeLink(link)) {
                val linkColor = ContextCompat.getColor(context, R.color.link)
                builder.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        openUrl(widget.context, link)
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = linkColor
                        ds.isUnderlineText = true
                    }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(ForegroundColorSpan(linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    fun openUrl(context: Context, url: String) {
        if (!MarkdownLite.isSafeLink(url)) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())).addCategory(Intent.CATEGORY_BROWSABLE)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            android.widget.Toast.makeText(context, R.string.chat_source_open_failed, android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    private fun dp(context: Context, value: Float): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    /** 视图尚未布局时的保守可用宽度（消息列宽约为屏幕宽减去头像与间距）。 */
    private fun defaultMaxWidth(context: Context): Float {
        val screenWidth = context.resources.displayMetrics.widthPixels
        return (screenWidth - dp(context, 64f)).coerceAtLeast(dp(context, 120f)).toFloat()
    }
}
