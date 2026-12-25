package com.qingyu.aichat.ui

import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.qingyu.aichat.QingyuApp
import com.qingyu.aichat.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsActivitySmokeTest {

    @Test
    fun settingsActivityCreatesAndBindsNewControls() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        val switch = activity.findViewById<SwitchCompat>(R.id.switch_web_search)
        assertNotNull(switch)
        // 开关必须有真实 thumb/track，避免主题样式缺失时虽然不崩但完全看不见。
        assertTrue(switch.thumbDrawable != null)
        assertTrue(switch.trackDrawable != null)
        assertNotNull(activity.findViewById<View>(R.id.row_context_count))
        val contextValue = activity.findViewById<TextView>(R.id.context_count_value)
        assertEquals("200 条", contextValue.text.toString())

        val graph = (activity.application as QingyuApp).graph
        assertTrue(switch.isChecked)
        assertTrue(graph.chat.state().webSearchEnabled)
        assertTrue(switch.performClick())
        assertFalse(switch.isChecked)
        assertFalse(graph.chat.state().webSearchEnabled)
        assertFalse(graph.settings.webSearchEnabled)
        controller.pause().stop().destroy()
    }
}
