package com.aisla.app

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.aisla.core.GloveFlags
import com.aisla.core.GloveSample
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

/**
 * Shared helpers of the unit-tester's tests (AppUiRulesTest, NavigationTest, SensorCheckBehaviourTest,
 * SharedStateTest): the fake glove / camera of the Sensor check screen, screenshots, and the
 * "Rules for every screen" of android/DESIGN_SYSTEM.md as one checker that walks any screen.
 */
internal object UiTestKit {
    const val NORMAL = "w411dp-h891dp-420dpi"
    const val NIGHT = "w411dp-h891dp-night-420dpi"
    const val SMALL = "w360dp-h640dp-xhdpi"

    val outDir: File = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }
    val reportDir: File = File(outDir.absoluteFile.parentFile, "ut_reports").apply { mkdirs() }

    fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    fun grant(vararg permissions: String) {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(*permissions)
    }

    /**
     * AppSession is a process singleton and outlives a test (Robolectric keeps the statics of its
     * sandbox): forget the calibration AND the glove object (it holds the Application of the test
     * that created it, and its link state).
     */
    fun resetSession() {
        AppSession.flexCal = null
        val f = AppSession::class.java.getDeclaredField("gloveRef")
        f.isAccessible = true
        f.set(null, null)
    }

    /** A layout pass without letting the looper run (the 100 ms tickers would undo a hand-made state). */
    fun relayout(a: Activity) {
        val d = a.window.decorView
        d.measure(
            View.MeasureSpec.makeMeasureSpec(d.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(d.height, View.MeasureSpec.EXACTLY),
        )
        d.layout(0, 0, d.width, d.height)
    }

    fun render(a: Activity): Bitmap {
        val v = a.window.decorView
        check(v.width > 0 && v.height > 0) { "screen not laid out" }
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    fun shot(a: Activity, name: String): Bitmap {
        val bmp = render(a)
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    // ------------------------------------------------------------------ the main-thread tickers
    /** How many times the activity's `ticker` Runnable is waiting in the main looper's queue. */
    fun tickerCount(a: Activity): Int {
        val field = a.javaClass.getDeclaredField("ticker")
        field.isAccessible = true
        val ticker = field.get(a)
        var n = 0
        var m: Message? = ReflectionHelpers.getField(Looper.getMainLooper().queue, "mMessages")
        var guard = 0
        while (m != null && guard++ < 10000) {
            if (m.callback === ticker) n++
            m = ReflectionHelpers.getField(m, "next")
        }
        return n
    }

    // ------------------------------------------------------------------ view tree
    private fun entry(v: View): String? =
        if (v.id == View.NO_ID) null else try {
            v.resources.getResourceEntryName(v.id)
        } catch (e: Exception) {
            null
        }

    /** "chipCamera>chipStatus", or "TextView'Signer'" for a view without an id. */
    fun name(v: View): String {
        val own = entry(v) ?: (v.javaClass.simpleName + ((v as? TextView)?.text?.toString()?.take(24)?.let { "'$it'" } ?: ""))
        var p = v.parent as? View
        while (p != null) {
            val e = entry(p)
            if (e != null && e != "content" && e != "action_bar_root") return "$e>$own"
            p = p.parent as? View
        }
        return own
    }

    /** Every view of the screen that is really shown (itself and all its parents VISIBLE). */
    fun shown(a: Activity): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(a.findViewById(android.R.id.content))
        return out
    }

    private fun rectInWindow(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private fun insideScroll(v: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p is ScrollView) return true
            p = p.parent
        }
        return false
    }

    // ------------------------------------------------------------------ colours
    private fun lin(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }

    fun luminance(c: Int): Double = 0.2126 * lin(Color.red(c)) + 0.7152 * lin(Color.green(c)) + 0.0722 * lin(Color.blue(c))

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** src drawn over an opaque dst. */
    fun over(src: Int, dst: Int): Int {
        val al = Color.alpha(src) / 255.0
        fun mix(s: Int, d: Int) = Math.round(s * al + d * (1 - al)).toInt().coerceIn(0, 255)
        return Color.rgb(mix(Color.red(src), Color.red(dst)), mix(Color.green(src), Color.green(dst)), mix(Color.blue(src), Color.blue(dst)))
    }

    fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    /**
     * The colour behind the middle of a view: the backgrounds of the window, of all its parents
     * and its own, drawn over each other at that point. null if nothing opaque was found.
     */
    fun backgroundBehind(v: View): Int? {
        val chain = generateSequence(v) { it.parent as? View }.toList().reversed()
        val target = rectInWindow(v)
        val cx = target.centerX()
        val cy = target.centerY()
        var color: Int? = null
        val px = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        for (a in chain) {
            val bg = a.background ?: continue
            val r = rectInWindow(a)
            if (r.width() <= 0 || r.height() <= 0) continue
            // a view scrolled out of its parents is still drawn on their (plain) background
            val x = cx.coerceIn(r.left, r.right - 1)
            val y = cy.coerceIn(r.top, r.bottom - 1)
            px.eraseColor(Color.TRANSPARENT)
            val c = Canvas(px)
            c.translate(-(x - r.left).toFloat(), -(y - r.top).toFloat())
            bg.setBounds(0, 0, a.width, a.height)    // what View.draw() sets; a view scrolled out was never drawn
            bg.draw(c)
            val p = px.getPixel(0, 0)
            if (Color.alpha(p) == 0) continue
            color = if (Color.alpha(p) == 255) p else color?.let { over(p, it) }
        }
        return color
    }

    // ------------------------------------------------------------------ the design rules
    class Report {
        /** Rule broken: "<rule> | <where> | <view> | <what>". */
        val fails = ArrayList<String>()

        /** Allowed by the rules but worth a look (a one-line label that is cut, disabled low-contrast text ...). */
        val info = ArrayList<String>()
    }

    /**
     * Checks DESIGN_SYSTEM.md "Rules for every screen" on what the activity shows now.
     * where: "<screen>/<state>/<config>" for the messages.
     */
    fun checkRules(a: Activity, where: String, r: Report) {
        render(a)                                       // everything has been drawn once
        val density = a.resources.displayMetrics.density
        val scaled = a.resources.displayMetrics.scaledDensity
        val min48 = Math.floor(48.0 * density).toInt()
        val decor = a.window.decorView
        val views = shown(a)
        fun dp(px: Int) = String.format(java.util.Locale.US, "%.1f", px / density)
        fun fail(rule: String, v: View, what: String) {
            r.fails += "$rule | $where | ${name(v)} | $what"
        }

        for (v in views) {
            val wr = rectInWindow(v)

            // ---- touch targets: every clickable view is at least 48 x 48 dp
            // (a text that can be selected is "clickable" for Android, but it is not a button)
            val selectableText = v is TextView && v.isTextSelectable && !v.hasOnClickListeners()
            if (v.isClickable && !selectableText) {
                if (v.width < min48 || v.height < min48) {
                    fail("TOUCH<48dp", v, "${dp(v.width)} x ${dp(v.height)} dp" +
                        ((v as? TextView)?.text?.let { " \"${it.toString().take(30)}\"" } ?: ""))
                }
            }

            // ---- images: a contentDescription, unless explicitly decorative
            if (v is ImageView) {
                val cd = v.contentDescription
                val decorative = v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (cd.isNullOrBlank() && (v.isClickable || !decorative)) {
                    fail("IMAGE-NO-DESCRIPTION", v, if (v.isClickable) "clickable image" else "image")
                }
            }

            // ---- nothing is cut by its parent or by the screen
            val p = v.parent as? ViewGroup
            if (p != null && v !== a.findViewById<View>(android.R.id.content)) {
                val scrolls = p is ScrollView || p is HorizontalScrollView
                if (v.left < 0 || v.right > p.width) fail("CUT-HORIZONTALLY", v, "left ${v.left} right ${v.right} px in a ${p.width} px wide parent (${name(p)})")
                else if (v.left < p.paddingLeft || v.right > p.width - p.paddingRight) {
                    fail("INTO-PARENT-PADDING", v, "left ${v.left} right ${v.right} px, parent ${name(p)} is ${p.width} px with padding ${p.paddingLeft}/${p.paddingRight}")
                }
                if (!scrolls && (v.top < 0 || v.bottom > p.height)) {
                    fail("CUT-VERTICALLY", v, "top ${v.top} bottom ${v.bottom} px in a ${p.height} px tall parent (${name(p)})")
                }
            }
            if (wr.left < 0 || wr.right > decor.width) fail("OFF-SCREEN-SIDE", v, "x ${wr.left}..${wr.right} px on a ${decor.width} px wide screen")
            if (!insideScroll(v) && wr.bottom > decor.height) fail("OFF-SCREEN-BOTTOM", v, "bottom ${wr.bottom} px on a ${decor.height} px tall screen, and it cannot scroll")
            if ((v is TextView && v.text.isNotEmpty() || v.isClickable) && (v.width <= 0 || v.height <= 0)) {
                fail("SQUEEZED-TO-NOTHING", v, "${v.width} x ${v.height} px")
            }

            // ---- neighbours in a row / column do not overlap
            if (v is LinearLayout || v.javaClass.simpleName.contains("Flow")) {
                val kids = (0 until (v as ViewGroup).childCount).map { v.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
                if (v is LinearLayout) {
                    for (i in 1 until kids.size) {
                        val a0 = kids[i - 1]
                        val b0 = kids[i]
                        val bad = if (v.orientation == LinearLayout.HORIZONTAL) a0.right > b0.left else a0.bottom > b0.top
                        if (bad) fail("OVERLAP", b0, "overlaps ${name(a0)} in ${name(v)}")
                    }
                } else {
                    for (i in kids.indices) for (j in i + 1 until kids.size) {
                        val ra = Rect(kids[i].left, kids[i].top, kids[i].right, kids[i].bottom)
                        if (ra.intersects(kids[j].left, kids[j].top, kids[j].right, kids[j].bottom)) {
                            fail("OVERLAP", kids[j], "overlaps ${name(kids[i])} in ${name(v)}")
                        }
                    }
                }
            }

            // ---- text
            if (v is TextView && v.text.isNotEmpty()) {
                val l = v.layout
                val text = v.text.toString()
                val short = text.replace('\n', '⏎').take(60)
                if (l == null) {
                    if (v.width > 0) fail("TEXT-NOT-LAID-OUT", v, "\"$short\"")
                } else {
                    var cut = false
                    for (i in 0 until l.lineCount) if (l.getEllipsisCount(i) > 0) cut = true
                    val oneLine = v.maxLines == 1
                    if (cut) {
                        if (oneLine) r.info += "ELLIPSIS on a one-line label (allowed) | $where | ${name(v)} | \"$short\""
                        else fail("ELLIPSIS", v, "\"$short\" (maxLines ${v.maxLines})")
                    }
                    if (v !is EditText) {
                        val roomH = v.height - v.compoundPaddingTop - v.compoundPaddingBottom
                        if (l.height > roomH + 2) {
                            fail("TEXT-CUT-NO-ELLIPSIS", v, "${l.lineCount} lines need ${l.height} px, the view shows $roomH px (maxLines ${v.maxLines}): \"$short\"")
                        }
                        val roomW = v.width - v.compoundPaddingLeft - v.compoundPaddingRight
                        for (i in 0 until l.lineCount) {
                            if (l.getEllipsisCount(i) == 0 && l.getLineMax(i) > roomW + 2) {
                                fail("TEXT-CUT-AT-THE-SIDE", v, "line ${i + 1} needs ${l.getLineMax(i).toInt()} px, the view shows $roomW px: \"$short\"")
                                break
                            }
                        }
                        // a word broken in the middle = the view is too narrow for its text
                        for (i in 0 until l.lineCount - 1) {
                            val end = l.getLineEnd(i)
                            if (end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()) {
                                fail("WORD-BROKEN", v, "\"$short\" breaks after \"${text.substring(maxOf(0, end - 8), end)}\" (${dp(v.width)} dp wide)")
                                break
                            }
                        }
                    }
                    // ---- contrast of the text on what is behind it
                    val bg = backgroundBehind(v)
                    if (bg == null) {
                        r.info += "NO-BACKGROUND-FOUND | $where | ${name(v)} | \"$short\""
                    } else {
                        val fg = over(v.currentTextColor, bg)
                        val ratio = contrast(fg, bg)
                        val sp = v.textSize / scaled
                        val bold = v.typeface?.isBold == true || v.typeface?.style == Typeface.BOLD
                        val need = if (sp >= 18f || (sp >= 14f && bold)) 3.0 else 4.5
                        if (ratio < need) {
                            val msg = String.format(java.util.Locale.US, "%.2f:1 (needs %.1f) text %s on %s, %.0f sp%s: \"%s\"",
                                ratio, need, hex(fg), hex(bg), sp, if (bold) " bold" else "", short)
                            if (!v.isEnabled) r.info += "LOW-CONTRAST on a disabled control (WCAG exempts it) | $where | ${name(v)} | $msg"
                            else fail("LOW-CONTRAST", v, msg)
                        }
                    }
                }
            }
        }

        // ---- everything can be reached: the page scrolls to its last view
        for (s in views.filterIsInstance<ScrollView>()) {
            val content = s.getChildAt(0) ?: continue
            val y0 = s.scrollY
            s.scrollTo(0, content.height)
            val bottom = content.bottom - s.scrollY
            if (bottom > s.height - s.paddingBottom) {
                fail("CANNOT-SCROLL-TO-THE-END", s, "content ends at $bottom px, the scroll view shows up to ${s.height - s.paddingBottom} px")
            }
            s.scrollTo(0, y0)
            if (s.height < 160 * density) fail("SCROLL-AREA-TOO-SMALL", s, "only ${dp(s.height)} dp of the page is visible")
        }
    }

    /** Share of the pixels that are pure white, outside the given views (the black camera stages). */
    fun pureWhiteFraction(a: Activity, bmp: Bitmap, except: List<View>): Double {
        val skip = except.filter { it.isShown }.map { rectInWindow(it) }
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var white = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (px[y * w + x] == Color.WHITE && skip.none { it.contains(x, y) }) white++
            }
        }
        return white.toDouble() / (w * h)
    }
}

/**
 * A glove that streams at 50 Hz and a camera that sees the hand, unless a test changes it (the
 * same fake as in SensorCheckScreenTest, which keeps its own private copy).
 */
internal class FakeScSource : SensorCheckSource {
    var isConnected = true
    var btAllowed = true
    var camAllowed = true
    var state = "scanning"
    var connId = 0
    var calStatus = ""
    var status = "MPU:OK"
    var mpuOk = true
    var imuMoving = false
    var sendOk = true
    val flexBase = doubleArrayOf(100.0, 120.0, 140.0, 160.0, 180.0)
    val flexSwing = DoubleArray(5) { 300.0 }     // 0.0 = that finger's sensor does not move
    var cameraStats = ScCameraStats(30.0, 12.0, 90, 1.0)
    val commands = ArrayList<String>()

    override fun nowSec(): Double = SystemClock.elapsedRealtimeNanos() / 1e9
    override val bluetoothAllowed: Boolean get() = btAllowed
    override val connected: Boolean get() = isConnected
    override val gloveState: String get() = state
    override val connectionId: Int get() = connId
    override val calibrationStatus: String get() = calStatus
    override val lastStatus: String get() = status
    override val packets: Long get() = if (isConnected) 5000L else 0L
    override val dropped: Long get() = 0L
    override val bad: Long get() = 0L
    override fun rateHz(): Double = if (isConnected) 50.0 else 0.0

    private fun sample(k: Long): GloveSample {
        val t = k / 50.0
        val v = DoubleArray(11)
        for (i in 0 until 5) v[i] = flexBase[i] + flexSwing[i] * Math.sin(2 * Math.PI * 1.0 * t + i * 1.3)
        if (mpuOk) {
            val rest = doubleArrayOf(0.10, -0.20, 9.81, 0.002, -0.001, 0.003)
            for (a in 0 until 6) {
                val swing = if (!imuMoving) 0.0 else if (a < 3) 6.0 else 2.0
                v[5 + a] = rest[a] + swing * Math.sin(2 * Math.PI * 0.8 * t + a * 2.1)
            }
        }
        val flags = (if (mpuOk) GloveFlags.MPU_OK else 0) or GloveFlags.CALIBRATED
        return GloveSample(t, v, t, (k and 0xFFFF).toInt(), flags)
    }

    override fun latest(): GloveSample? = if (isConnected) sample(Math.floor(nowSec() * 50).toLong()) else null

    override fun recent(spanSec: Double): List<GloveSample> {
        if (!isConnected) return emptyList()
        val now = nowSec()
        val k0 = Math.ceil((now - spanSec) * 50).toLong()
        val k1 = Math.floor(now * 50).toLong()
        return (k0..k1).map { sample(it) }
    }

    override fun sendCommand(cmd: String): Boolean {
        commands += cmd
        return isConnected && sendOk
    }

    override fun measureRttMs(): Double? = 40.0
    override val cameraAllowed: Boolean get() = camAllowed
    override fun camera(): ScCameraStats = cameraStats
}
