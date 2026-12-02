package com.aisla.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/** One row per class: name, probability bar, percent. Rows keep their place; the top class is highlighted. */
class ProbBarsView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var labels: List<String> = emptyList()
    private var probs: DoubleArray? = null
    private var top = -1
    private var confident = true

    private val dp = resources.displayMetrics.density
    // 7 signs = 140dp (InferenceScreenTest.fitsASmallPhone). 8-9 signs (the 9-class models of
    // 2026-12-02: + I, J) get 17dp rows, so 9 rows = 153dp and the camera picture keeps its size.
    // More than 9 (the 12-sign models of 2026-12-02b) are drawn in two columns of 20dp rows, top to
    // bottom then the next column (12 signs = 6 rows = 120dp), so the text keeps its size.
    private val cols get() = if (labels.size > 9) 2 else 1
    private val rows get() = (labels.size + cols - 1) / cols
    private val rowH get() = (if (cols == 1 && labels.size > 7) 17f else 20f) * dp
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = resources.getDimension(R.dimen.app_text_body) }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val cText = ContextCompat.getColor(context, R.color.app_text)
    private val cText2 = ContextCompat.getColor(context, R.color.app_text_secondary)
    private val cTrack = ContextCompat.getColor(context, R.color.app_track)
    private val cBar = ContextCompat.getColor(context, R.color.app_bar)
    private val cAccent = ContextCompat.getColor(context, R.color.app_accent)
    private val cWarn = ContextCompat.getColor(context, R.color.app_warn)

    fun setClasses(names: List<String>) {
        labels = names
        probs = null
        top = -1
        requestLayout()
        invalidate()
    }

    /** p = null clears the bars. confident = false paints the top bar in the warning colour. */
    fun setProbs(p: DoubleArray?, topIndex: Int = -1, confident: Boolean = true) {
        probs = p
        top = topIndex
        this.confident = confident
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (rowH * rows).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (labels.isEmpty()) return
        text.typeface = Typeface.DEFAULT_BOLD
        val gap = 8f * dp
        val colGap = 16f * dp
        val colW = (width - paddingLeft - paddingRight - colGap * (cols - 1)) / cols
        val labelW = minOf(labels.maxOf { text.measureText(it) }, colW * (if (cols == 2) 0.5f else 0.38f))
        val pctW = text.measureText("100%")
        val p = probs
        for (i in labels.indices) {
            val col = i / rows
            val x0 = paddingLeft + col * (colW + colGap)
            val xEnd = x0 + colW
            val barL = x0 + labelW + gap
            val barR = xEnd - pctW - gap
            val cy = paddingTop + rowH * (i % rows) + rowH / 2
            val isTop = p != null && i == top
            text.typeface = if (isTop) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            text.color = if (isTop) cText else cText2
            text.textAlign = Paint.Align.LEFT
            val base = cy - (text.descent() + text.ascent()) / 2
            canvas.drawText(labels[i], x0, base, text)

            val half = 4f * dp
            rect.set(barL, cy - half, barR, cy + half)
            bar.color = cTrack
            canvas.drawRoundRect(rect, half, half, bar)
            if (p != null) {
                val v = p[i].coerceIn(0.0, 1.0).toFloat()
                if (v > 0.004f) {
                    rect.set(barL, cy - half, barL + maxOf((barR - barL) * v, 2 * half), cy + half)
                    bar.color = if (!isTop) cBar else if (confident) cAccent else cWarn
                    canvas.drawRoundRect(rect, half, half, bar)
                }
                text.textAlign = Paint.Align.RIGHT
                canvas.drawText("${Math.round(p[i] * 100)}%", xEnd, base, text)
            }
        }
    }
}
