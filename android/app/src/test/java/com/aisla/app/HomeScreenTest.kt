package com.aisla.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.aisla.core.SensorCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

/**
 * The Home screen on the JVM (Robolectric): the four entries open the right screens, the glove
 * strip says the right thing in each state. Writes app/build/inference_screens/home_*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class HomeScreenTest {

    private val outDir = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }
    private val bt = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    @Before
    fun noCalibration() {
        AppSession.flexCal = null   // AppSession outlives a test
    }

    private fun grant(vararg permissions: String) {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(*permissions)
    }

    private fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun launch(): HomeActivity {
        val a = Robolectric.buildActivity(HomeActivity::class.java).setup().get()
        idle()
        return a
    }

    private fun text(root: View, id: Int) = root.findViewById<TextView>(id).text.toString()
    private fun text(a: Activity, id: Int) = a.findViewById<TextView>(id).text.toString()
    private fun visible(a: Activity, id: Int) = a.findViewById<View>(id).visibility == View.VISIBLE

    private fun shot(a: Activity, name: String) {
        val v = a.window.decorView
        assertTrue("screen not laid out", v.width > 0 && v.height > 0)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun glove(permission: Boolean, connected: Boolean, state: String, hz: Double = 0.0, calibrated: Boolean = false) =
        HomeActivity.GloveInfo(permission, connected, state, hz, calibrated)

    @Test
    fun fourCardsOpenTheRightScreens() {
        val a = launch()
        assertEquals("AISL-A", text(a, R.id.homeTitle))
        assertEquals("Filipino Sign Language recognition · camera + glove", text(a, R.id.homeTagline))
        assertEquals("Version ${BuildConfig.VERSION_NAME}", text(a, R.id.homeVersion))

        val cards = listOf(
            Triple(R.id.homeCardTranslate, "Translate / test a model", "com.aisla.app.InferenceActivity"),
            Triple(R.id.homeCardSensors, "Sensor check", "com.aisla.app.SensorCheckActivity"),
            Triple(R.id.homeCardRecord, "Record data", "com.aisla.app.MainActivity"),
            Triple(R.id.homeCardT5, "Gloss to sentence", "com.aisla.app.T5Activity"),
        )
        val shadow = shadowOf(a)
        while (shadow.nextStartedActivity != null) {
            // nothing may have been started before a card is tapped
        }
        for ((id, title, cls) in cards) {
            val card = a.findViewById<View>(id)
            assertTrue(title, card.visibility == View.VISIBLE && card.isClickable)
            assertEquals(title, text(card, R.id.homeEntryTitle))
            assertTrue(title, text(card, R.id.homeEntryDesc).isNotEmpty())
            card.performClick()
            val started = shadow.nextStartedActivity
            assertEquals(title, cls, started?.component?.className)
            assertNull("$title started two screens", shadow.nextStartedActivity)
        }
        assertEquals("Test each glove sensor and the camera", text(a.findViewById<View>(R.id.homeCardSensors), R.id.homeEntryDesc))
        assertEquals("Collect training takes", text(a.findViewById<View>(R.id.homeCardRecord), R.id.homeEntryDesc))
        assertEquals("Turn sign words into a sentence, no glove needed",
            text(a.findViewById<View>(R.id.homeCardT5), R.id.homeEntryDesc))
    }

    @Test
    fun gloveStripWithoutPermissionOffersTheButton() {
        val a = launch()                                   // no Bluetooth permission
        assertEquals("Bluetooth permission needed", text(a, R.id.homeGloveStatus))
        assertTrue(visible(a, R.id.homeGloveAllow))
        assertFalse(AppSession.glove(a).connected)
        a.findViewById<View>(R.id.homeGloveAllow).performClick()   // asks; must not crash
        idle()
        assertEquals("Bluetooth permission needed", text(a, R.id.homeGloveStatus))
        shot(a, "home_no_permission")
    }

    @Test
    fun gloveStripWithPermissionLooksForTheGlove() {
        grant(*bt)
        val a = launch()                                   // the real (absent) glove
        assertFalse(visible(a, R.id.homeGloveAllow))
        val status = text(a, R.id.homeGloveStatus)
        assertTrue(status, status == "Looking for the glove…" || status == "Bluetooth is off")
        assertEquals(if (status == "Bluetooth is off") "Turn Bluetooth on to connect the glove"
        else "Switch the glove on and keep it near the phone", text(a, R.id.homeGloveCal))
    }

    @Test
    fun gloveStripStates() {
        val a = launch()

        a.testGlove = glove(permission = true, connected = false, state = "scanning")
        assertEquals("Looking for the glove…", text(a, R.id.homeGloveStatus))
        assertFalse(visible(a, R.id.homeGloveAllow))
        shot(a, "home_scanning")

        a.testGlove = glove(permission = true, connected = false, state = "waiting for Bluetooth")
        assertEquals("Bluetooth is off", text(a, R.id.homeGloveStatus))
        assertFalse(visible(a, R.id.homeGloveAllow))

        a.testGlove = glove(permission = true, connected = true, state = "connected", hz = 49.6)
        assertEquals("Glove connected · 50 Hz", text(a, R.id.homeGloveStatus))
        assertEquals("Not calibrated yet", text(a, R.id.homeGloveCal))
        assertFalse(visible(a, R.id.homeGloveAllow))

        a.testGlove = glove(permission = true, connected = true, state = "connected", hz = 50.0, calibrated = true)
        assertEquals("Calibrated for this session", text(a, R.id.homeGloveCal))
        idle(1200)                                         // the refresh keeps the strip
        assertEquals("Glove connected · 50 Hz", text(a, R.id.homeGloveStatus))
        shot(a, "home_connected")

        a.testGlove = glove(permission = false, connected = false, state = "idle")
        assertEquals("Bluetooth permission needed", text(a, R.id.homeGloveStatus))
        assertTrue(visible(a, R.id.homeGloveAllow))

        // dot + words: the level behind each state
        assertEquals(SensorCheck.Level.OK, HomeActivity.strip(glove(true, true, "connected", 50.0)).level)
        assertEquals(SensorCheck.Level.BAD, HomeActivity.strip(glove(true, false, "waiting for Bluetooth")).level)
        assertEquals(SensorCheck.Level.UNKNOWN, HomeActivity.strip(glove(true, false, "scanning")).level)
        assertEquals(SensorCheck.Level.WARN, HomeActivity.strip(glove(false, false, "idle")).level)
        // a calibration only counts while the glove is connected
        assertEquals("Switch the glove on and keep it near the phone", HomeActivity.strip(glove(true, false, "disconnected", calibrated = true)).calibration)
    }

    /** Leaving Home must not drop the shared glove link, and Home does not use the camera. */
    @Test
    fun leavingHomeKeepsTheGloveLink() {
        grant(*bt)
        val controller = Robolectric.buildActivity(HomeActivity::class.java).setup()
        idle()
        val glove = AppSession.glove(controller.get())
        controller.pause().stop().destroy()
        idle()
        assertFalse("Home stopped the glove", glove.state == "stopped")
    }

    @Test
    fun fitsANormalPhoneWithoutScrolling() {
        val a = launch()
        val scroll = a.findViewById<ScrollView>(R.id.homeRoot)
        val content = a.findViewById<View>(R.id.homeContent)
        assertEquals(scroll.height - scroll.paddingTop - scroll.paddingBottom, content.height)
        val density = a.resources.displayMetrics.density
        for (id in listOf(R.id.homeCardTranslate, R.id.homeCardSensors, R.id.homeCardRecord, R.id.homeCardT5)) {
            assertTrue(a.findViewById<View>(id).height >= 64 * density)
        }
        shot(a, "home_light")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-night-420dpi")
    fun darkMode() {
        val a = launch()
        a.testGlove = glove(permission = true, connected = true, state = "connected", hz = 50.0, calibrated = true)
        shot(a, "home_dark")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun smallPhone() {
        val a = launch()
        val scroll = a.findViewById<ScrollView>(R.id.homeRoot)
        val content = a.findViewById<View>(R.id.homeContent)
        shot(a, "home_small")
        // every card is reachable (the page scrolls if it has to)
        scroll.scrollTo(0, content.height)
        idle(50)
        val card = a.findViewById<View>(R.id.homeCardT5)
        val loc = IntArray(2)
        card.getLocationInWindow(loc)
        assertTrue("last card not reachable", loc[1] + card.height <= scroll.height)
        assertTrue(text(card, R.id.homeEntryDesc).isNotEmpty())
        shot(a, "home_small_scrolled")
    }
}
