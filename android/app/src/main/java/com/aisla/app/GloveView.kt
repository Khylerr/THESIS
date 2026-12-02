package com.aisla.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Shown instead of the camera picture when a model runs without the camera: the five flex
 * sensors as bars (0 = open hand, 1 = fist, from the two-point calibration) and the IMU values.
 *
 * Drawn on the black stage, so it uses the app_stage_* colours (same in light and dark mode).
 * Layout, top to bottom: [topInset: room for the sentence strip that lies over the stage] ->
 * bars -> "F1".."F5" + values -> IMU line -> caption (why there is no camera picture).
 */
class GloveView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var flex: DoubleArray? = null     // 5 normalized values, null = not calibrated / no data
    private var imu: DoubleArray? = null      // acc x,y,z (m/s^2), gyro x,y,z (rad/s)

    private val dp = resources.displayMetrics.density
    private val cText = ContextCompat.getColor(context, R.color.app_stage_text_secondary)
    private val cTrack = ContextCompat.getColor(context, R.color.app_stage_track)
    private val cFill = ContextCompat.getColor(context, R.color.app_stage_accent)

    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = resources.getDimension(R.dimen.app_text_caption); textAlign = Paint.Align.CENTER
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = resources.getDimension(R.dimen.app_text_caption); textAlign = Paint.Align.CENTER
    }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = resources.getDimension(R.dimen.app_text_label); typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** true while a message is shown on top: the bars are drawn faint. */
    var dimmed = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    /** Line at the bottom of the panel (why the camera picture is not shown). */
    var caption = "Camera is off for this model"
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    /**
     * Pixels at the top that something else covers (the sentence strip of the Inference screen):
     * nothing is drawn there, so the two never overlap.
     */
    var topInset = 0
        set(v) {
            val n = maxOf(v, 0)
            if (field != n) {
                field = n
                invalidate()
            }
        }

    fun set(flexNorm: DoubleArray?, imuValues: DoubleArray?) {
        flex = flexNorm
        imu = imuValues
        invalidate()
    }

    /** color with its own alpha scaled by f (the stage colours are partly transparent already). */
    private fun faded(color: Int, f: Float): Int =
        Color.argb((Color.alpha(color) * f).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val f = if (dimmed) 0.25f else 1f
        title.color = cText                    // the caption stays readable under a message
        small.color = faded(cText, f)
        mono.color = faded(cText, f)
        track.color = faded(cTrack, f)
        fill.color = faded(cFill, f)

        // bottom up: caption, IMU line, bar values, bar names
        val captionBase = height - 12f * dp
        val imuBase = captionBase - 18f * dp
        canvas.drawText(caption, cx, captionBase, title)
        val m = imu
        if (m != null) {
            canvas.drawText(
                String.format(Locale.US, "acc %5.1f %5.1f %5.1f   gyro %5.2f %5.2f %5.2f", m[0], m[1], m[2], m[3], m[4], m[5]),
                cx, imuBase, mono,
            )
        }

        val top = topInset + 8f * dp
        val bottom = imuBase - 46f * dp
        if (bottom - top < 30f * dp) return    // no room for the bars (short stage, long sentence)
        val n = 5
        val barW = minOf(34f * dp, width / (n * 2.2f))
        val step = minOf(width / (n + 1f), barW * 2.1f)
        val startX = cx - step * (n - 1) / 2f
        val fl = flex
        for (i in 0 until n) {
            val x = startX + step * i
            rect.set(x - barW / 2, top, x + barW / 2, bottom)
            canvas.drawRoundRect(rect, 8f * dp, 8f * dp, track)
            if (fl != null) {
                val v = fl[i].coerceIn(0.0, 1.0).toFloat()
                if (v > 0f) {
                    rect.set(x - barW / 2, bottom - maxOf((bottom - top) * v, 16f * dp), x + barW / 2, bottom)
                    canvas.drawRoundRect(rect, 8f * dp, 8f * dp, fill)
                }
            }
            canvas.drawText("F${i + 1}", x, bottom + 15f * dp, small)
            if (fl != null) canvas.drawText(String.format(Locale.US, "%.2f", fl[i]), x, bottom + 29f * dp, mono)
        }
    }
}
