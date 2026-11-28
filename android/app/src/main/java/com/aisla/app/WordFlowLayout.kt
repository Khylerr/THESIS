package com.aisla.app

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import kotlin.math.max

/**
 * Lays its children out left to right and wraps to a new row when one is full (word chips).
 * A child tagged [KEEP_WITH_NEXT] (a group label) moves to the next row together with the child
 * after it, so a label never ends a row on its own.
 */
class WordFlowLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    companion object {
        const val KEEP_WITH_NEXT = "keep-with-next"
    }

    private val gap = (6 * resources.displayMetrics.density).toInt()

    /** Width this child needs on its row (itself, plus the next one if it must stay with it). */
    private fun needed(i: Int): Int {
        val c = getChildAt(i)
        val next = if (c.tag == KEEP_WITH_NEXT && i + 1 < childCount) getChildAt(i + 1) else null
        return c.measuredWidth + (next?.let { gap + it.measuredWidth } ?: 0)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val maxW = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
            else width - paddingLeft - paddingRight
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
        }
        var x = 0
        var y = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (x > 0 && x + needed(i) > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            x += c.measuredWidth + gap
            rowH = max(rowH, c.measuredHeight)
        }
        val h = y + rowH + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (x > 0 && x + needed(i) > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap
            rowH = max(rowH, c.measuredHeight)
        }
    }
}
