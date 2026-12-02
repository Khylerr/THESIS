package com.aisla.app

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aisla.core.SensorCheck

/** Small shared UI helpers so every screen draws status and bars the same way (android/DESIGN_SYSTEM.md). */
object Ui {
    fun levelColorRes(level: SensorCheck.Level): Int = when (level) {
        SensorCheck.Level.OK -> R.color.app_ok
        SensorCheck.Level.WARN -> R.color.app_warn
        SensorCheck.Level.BAD -> R.color.app_bad
        SensorCheck.Level.UNKNOWN -> R.color.app_idle
    }

    fun levelColor(context: Context, level: SensorCheck.Level): Int =
        ContextCompat.getColor(context, levelColorRes(level))

    /** chipRoot = the root of an included layout/app_status_chip.xml. */
    fun bindChip(chipRoot: View, title: CharSequence, status: CharSequence, level: SensorCheck.Level) {
        chipRoot.findViewById<TextView>(R.id.chipTitle).text = title
        chipRoot.findViewById<TextView>(R.id.chipStatus).text = status
        chipRoot.findViewById<View>(R.id.chipDot).backgroundTintList =
            ColorStateList.valueOf(levelColor(chipRoot.context, level))
        chipRoot.contentDescription = "$title: $status"
    }

    /** Adds the status/navigation bar insets to the root's own padding (edge-to-edge on Android 15). */
    fun applySystemBarInsets(root: View) {
        val l = root.paddingLeft
        val t = root.paddingTop
        val r = root.paddingRight
        val b = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(l + bars.left, t + bars.top, r + bars.right, b + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    /** For a layout that includes layout/app_top_bar.xml: sets the title; back = finish(). showBack=false on Home. */
    fun setUpTopBar(activity: Activity, title: CharSequence, showBack: Boolean = true) {
        activity.findViewById<TextView>(R.id.appTitle).text = title
        val back = activity.findViewById<View>(R.id.appBack)
        back.visibility = if (showBack) View.VISIBLE else View.GONE
        back.setOnClickListener { activity.finish() }
    }
}
