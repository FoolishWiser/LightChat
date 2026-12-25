package com.qingyu.aichat.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 渲染层回归：复用/旋转时的宽度来源，以及独立公式块之间的换行。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarkdownRendererTest {

    @Test
    fun availableWidthUsesParentColumnInsteadOfStaleBubbleWidth() {
        val context = RuntimeEnvironment.getApplication()
        val parent = FrameLayout(context)
        val text = TextView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            this.text = "短"
        }
        parent.addView(text)
        parent.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY)
        )
        parent.layout(0, 0, 600, 800)
        assertEquals(600, MarkdownRenderer.resolveAvailableWidth(text))
    }

    @Test
    fun displayMathBlockDoesNotLeaveBlankLineBeforeNextBlock() {
        val context = RuntimeEnvironment.getApplication()
        val rendered = MarkdownRenderer.build(context, "$$\nx^2\n$$\n\n后文").toString()
        assertEquals("x^2\n后文", rendered)
        assertFalse(rendered.contains("\n\n"))
    }

    @Test
    fun consecutiveDisplayMathBlocksHaveSingleLineBreak() {
        val context = RuntimeEnvironment.getApplication()
        val rendered = MarkdownRenderer.build(context, "$$\na\n$$\n\n$$\nb\n$$").toString()
        assertEquals("a\nb", rendered)
        assertFalse(rendered.contains("\n\n"))
    }
}
