package com.ukfmail.app.ui

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.ukfmail.app.R
import org.junit.Rule
import org.junit.Test

/** The home screen widget's three layouts (small, medium, large), light and dark, with sample data. */
class WidgetScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, showSystemUi = false)

    private fun dp(v: Int) = (v * paparazzi.context.resources.displayMetrics.density).toInt()

    private fun View.text(id: Int, s: String) { findViewById<TextView>(id)?.text = s }

    /** All three sizes on one "home screen". */
    private fun board(): View {
        val ctx = paparazzi.context
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
            setBackgroundColor(0xFF6E7BBF.toInt()) // a wallpaper-ish backdrop
        }
        fun add(layout: Int, w: Int, h: Int, fill: View.() -> Unit) {
            val v = paparazzi.inflate<View>(layout)
            v.fill()
            column.addView(FrameLayout(ctx).apply { addView(v, FrameLayout.LayoutParams(dp(w), dp(h))) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(18) })
        }
        add(R.layout.widget_small, 160, 70) {
            text(R.id.widget_when, "Teraz · ešte 25 min · C-203"); text(R.id.widget_title, "Programovanie v Kotline"); text(R.id.widget_mail, "3")
            findViewById<ProgressBar>(R.id.widget_progress).progress = 620
        }
        add(R.layout.widget_small, 330, 72) { // wide but one short row
            text(R.id.widget_when, "Teraz · ešte 25 min · C-203"); text(R.id.widget_title, "Programovanie v Kotline"); text(R.id.widget_mail, "3")
            findViewById<ProgressBar>(R.id.widget_progress).progress = 620
        }
        add(R.layout.widget_study, 330, 95) {
            text(R.id.widget_when, "Teraz · ešte 25 min"); text(R.id.widget_title, "Programovanie v Kotline")
            text(R.id.widget_sub, "C-203 · Mgr. Jana Kováčová, PhD."); text(R.id.widget_mail, "3")
            findViewById<ProgressBar>(R.id.widget_progress).progress = 620
        }
        add(R.layout.widget_large, 330, 230) {
            text(R.id.widget_when, "O 12 min · 12:00"); text(R.id.widget_title, "Databázové systémy")
            text(R.id.widget_sub, "B-115 · doc. Peter Novák"); text(R.id.widget_mail, "3")
            findViewById<ProgressBar>(R.id.widget_progress).visibility = View.GONE
            text(R.id.widget_rest_title, "Ďalej dnes")
            text(R.id.widget_row1_time, "13:40"); text(R.id.widget_row1_title, "Matematická analýza"); text(R.id.widget_row1_room, "A-012")
            text(R.id.widget_row2_time, "15:20"); text(R.id.widget_row2_title, "Anglický jazyk"); text(R.id.widget_row2_room, "C-310")
            findViewById<View>(R.id.widget_row3).visibility = View.GONE
            findViewById<View>(R.id.widget_row4).visibility = View.GONE
        }
        return column
    }

    @Test fun widgetLight() = paparazzi.snapshot(board())

    @Test fun widgetDark() {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_6.copy(nightMode = NightMode.NIGHT))
        paparazzi.snapshot(board())
    }
}
