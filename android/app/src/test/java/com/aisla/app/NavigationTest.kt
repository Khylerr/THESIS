package com.aisla.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.aisla.core.FlexCalibration
import com.aisla.core.FlexCalibrator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Moving between the five screens on the JVM (Robolectric): Home opens each screen, back returns,
 * what refuses back, and every screen survives being recreated and being left and shown again
 * (with exactly one 100 ms / 500 ms ticker afterwards).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = UiTestKit.NORMAL)
class NavigationTest {

    private val screens: List<Class<out Activity>> = listOf(
        MainActivity::class.java, InferenceActivity::class.java, SensorCheckActivity::class.java, T5Activity::class.java,
    )
    private val titles = mapOf(
        MainActivity::class.java to "Record data", InferenceActivity::class.java to "Test a model",
        SensorCheckActivity::class.java to "Sensor check", T5Activity::class.java to "Gloss to sentence",
    )

    @Before
    fun clean() = UiTestKit.resetSession()

    @After
    fun cleanAfter() = UiTestKit.resetSession()

    private fun idle(ms: Long = 350) = UiTestKit.idle(ms)

    private fun <T : Activity> start(c: Class<T>): ActivityController<T> {
        val controller = Robolectric.buildActivity(c).setup()
        idle()
        return controller
    }

    private fun text(a: Activity, id: Int) = a.findViewById<TextView>(id).text.toString()

    /** The next screen that was started, leaving out the system's permission dialog. */
    private fun nextScreen(a: Activity): Intent? {
        while (true) {
            val i = shadowOf(a).nextStartedActivity ?: return null
            if (i.action != "android.content.pm.action.REQUEST_PERMISSIONS") return i
        }
    }

    private fun setPrivate(target: Any, field: String, value: Any?) {
        val f = target.javaClass.getDeclaredField(field)
        f.isAccessible = true
        f.set(target, value)
    }

    private fun getPrivate(target: Any, field: String): Any? {
        val f = target.javaClass.getDeclaredField(field)
        f.isAccessible = true
        return f.get(target)
    }

    // ------------------------------------------------------------------ Home -> screen -> back
    @Test
    fun homeOpensEachScreenAndTheManifestKnowsIt() {
        val home = start(HomeActivity::class.java).get()
        val shadow = shadowOf(home)
        while (shadow.nextStartedActivity != null) Unit
        val cards = listOf(
            R.id.homeCardTranslate to InferenceActivity::class.java,
            R.id.homeCardSensors to SensorCheckActivity::class.java,
            R.id.homeCardRecord to MainActivity::class.java,
            R.id.homeCardT5 to T5Activity::class.java,
        )
        for ((card, cls) in cards) {
            home.findViewById<View>(card).performClick()
            val intent: Intent? = nextScreen(home)
            assertEquals(ComponentName(home, cls), intent?.component)
            assertNull("${cls.simpleName}: a second screen was started", nextScreen(home))
            // the screen is declared, is not exported, and its "up" is Home
            val info = home.packageManager.getActivityInfo(intent!!.component!!, 0)
            assertFalse("${cls.simpleName} is exported", info.exported)
            assertEquals(HomeActivity::class.java.name, info.parentActivityName)
            // and it really opens from that intent
            val opened = Robolectric.buildActivity(cls, intent).setup().get()
            idle()
            assertEquals(titles[cls], text(opened, R.id.appTitle))
            assertFalse(opened.isFinishing)
            assertFalse("Home was closed by opening ${cls.simpleName}", home.isFinishing)
        }
        // Home itself has no back arrow (nothing to go back to)
        assertNull(home.findViewById<View>(R.id.appBack))
    }

    @Test
    fun topBarBackClosesEachScreen() {
        for (cls in screens) {
            val a = start(cls).get()
            val back = a.findViewById<View>(R.id.appBack)
            assertTrue("${cls.simpleName}: back arrow hidden", back.isShown)
            assertTrue("${cls.simpleName}: back arrow has no description", !back.contentDescription.isNullOrBlank())
            assertFalse(a.isFinishing)
            back.performClick()
            assertTrue("${cls.simpleName}: the back arrow did not close the screen", a.isFinishing)
            assertNull("${cls.simpleName}: back started another screen", nextScreen(a))
        }
    }

    @Test
    fun systemBackClosesEachScreenLikeTheArrow() {
        for (cls in screens) {
            val a = start(cls).get()
            (a as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed()
            idle(50)
            assertTrue("${cls.simpleName}: the system back did not close the screen", a.isFinishing)
        }
    }

    /** Leaving a screen with back never drops the shared glove link. */
    @Test
    fun backNeverStopsTheGloveLink() {
        UiTestKit.grant(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        for (cls in screens + HomeActivity::class.java) {
            val c = start(cls)
            val glove = AppSession.glove(c.get())
            c.get().finish()
            c.pause().stop().destroy()
            idle()
            assertSame("the glove object was replaced", glove, AppSession.glove(c.get()))
            assertFalse("${cls.simpleName} stopped the glove link", glove.state == "stopped")
        }
    }

    // ------------------------------------------------------------------ what refuses back
    @Test
    fun recorderRefusesBothBacksDuringACalibrationAndSaysWhy() {
        val a = start(MainActivity::class.java).get()
        a.testBeginCalibration()
        a.onBackPressedDispatcher.onBackPressed()
        assertFalse("system back left the recorder during a calibration", a.isFinishing)
        assertEquals("Finish the current take / calibration first.", text(a, R.id.info))
        a.findViewById<TextView>(R.id.info).text = ""
        a.findViewById<View>(R.id.appBack).performClick()
        assertFalse("the back arrow left the recorder during a calibration", a.isFinishing)
        assertEquals("Finish the current take / calibration first.", text(a, R.id.info))
    }

    /**
     * The Inference screen does NOT refuse back while a 4 s take or a calibration runs (its top bar
     * is the plain Ui.setUpTopBar: back = finish()). Nothing is saved there, so nothing is lost;
     * a calibration that was running is dropped and the stored calibration is not touched.
     * This test states that behaviour; change it if the screen is made to refuse.
     */
    @Test
    fun inferenceLeavesOnBackEvenDuringATakeOrACalibration() {
        val a = start(InferenceActivity::class.java).get()
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = true)
        a.selectModel(a.models.first { it.id == "multimodal_fe_aug60_moddrop" })
        a.findViewById<View>(R.id.modeTake).performClick()
        idle()
        assertEquals("Start take", text(a, R.id.btnAction))
        a.findViewById<View>(R.id.btnAction).performClick()
        idle(200)
        assertEquals("a take is running", "Cancel", text(a, R.id.btnAction))
        a.onBackPressedDispatcher.onBackPressed()
        assertTrue(a.isFinishing)

        val before = AppSession.StoredCal(FlexCalibration(DoubleArray(5) { 10.0 }, DoubleArray(5) { 500.0 }), "2026-12-01T10:00:00", 0, "")
        AppSession.flexCal = before
        val b = start(InferenceActivity::class.java).get()
        val calState = Class.forName("com.aisla.app.InferenceActivity\$CalState").declaredConstructors.first()
        calState.isAccessible = true
        setPrivate(b, "cal", calState.newInstance(FlexCalibrator(), ""))
        b.findViewById<View>(R.id.appBack).performClick()
        assertTrue(b.isFinishing)
        assertSame("leaving mid-calibration must not change the stored calibration", before, AppSession.flexCal)
    }

    // ------------------------------------------------------------------ recreate (dark mode switch, font size, process death)
    @Test
    fun recorderSurvivesRecreateAndKeepsTheTakeSettings() {
        val c = start(MainActivity::class.java)
        c.get().findViewById<EditText>(R.id.editSigner).setText("S07")
        c.get().findViewById<EditText>(R.id.editSigns).setText("home,eat")
        c.get().findViewById<EditText>(R.id.editReps).setText("3")
        c.recreate()
        idle()
        val a = c.get()
        assertFalse(a.isFinishing)
        assertEquals("Record data", text(a, R.id.appTitle))
        assertEquals("S07", a.findViewById<EditText>(R.id.editSigner).text.toString())
        assertEquals("home,eat", a.findViewById<EditText>(R.id.editSigns).text.toString())
        assertEquals("3", a.findViewById<EditText>(R.id.editReps).text.toString())
        assertEquals("Start take", text(a, R.id.btnStart))
        assertTrue(a.findViewById<View>(R.id.btnStart).isShown)
        assertFalse(a.findViewById<View>(R.id.reviewRow).isShown)
        assertEquals(1, UiTestKit.tickerCount(a))
        a.findViewById<View>(R.id.appBack).performClick()
        assertTrue(a.isFinishing)
    }

    @Test
    fun inferenceSurvivesRecreateAndKeepsTheModel() {
        val c = start(InferenceActivity::class.java)
        c.get().selectModel(c.get().models.first { it.id == "unimodal_glove_fe_aug60" })
        idle()
        c.get().findViewById<View>(R.id.modeTake).performClick()
        idle()
        c.recreate()
        idle()
        val a = c.get()
        assertFalse(a.isFinishing)
        assertEquals("Test a model", text(a, R.id.appTitle))
        assertEquals("Glove only", text(a, R.id.modelTitle))
        assertEquals(9, a.models.size)   // 5 FE models (12 signs, 2026-12-02b) + 4 old
        assertTrue(text(a, R.id.btnAction).isNotEmpty())
        assertEquals(1, UiTestKit.tickerCount(a))
        // the chips are filled in again
        for (id in listOf(R.id.chipCamera, R.id.chipGlove, R.id.chipCal)) {
            assertTrue(a.findViewById<View>(id).findViewById<TextView>(R.id.chipStatus).text.isNotEmpty())
        }
    }

    @Test
    fun sensorCheckSurvivesRecreateMidTest() {
        val c = start(SensorCheckActivity::class.java)
        val fake = FakeScSource()
        c.get().testSource = fake
        idle()
        c.get().findViewById<View>(R.id.scBtnAll).performClick()
        idle(1500)
        assertTrue(c.get().runner.running)
        c.recreate()
        idle()
        val a = c.get()
        a.testSource = fake
        idle()
        assertFalse(a.isFinishing)
        assertFalse("a test is still 'running' after the recreate", a.busy)
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertFalse(a.findViewById<View>(R.id.scBanner).isShown)
        // the results live in the screen, not in AppSession: a recreate starts from nothing
        assertEquals("Nothing tested yet", text(a, R.id.scSummary))
        assertEquals(1, UiTestKit.tickerCount(a))
        // and it still works
        a.findViewById<View>(R.id.scF1).findViewById<View>(R.id.scAction).performClick()
        idle(3300)
        assertFalse(a.runner.running)
        assertEquals("Working", a.findViewById<View>(R.id.scF1).findViewById<TextView>(R.id.scStatus).text.toString())
    }

    @Test
    fun t5AndHomeSurviveRecreate() {
        val c = start(T5Activity::class.java)
        c.get().findViewById<View>(R.id.t5Words).findViewWithTag<View>("word:HELLO").performClick()
        idle(50)
        c.recreate()
        idle()
        assertFalse(c.get().isFinishing)
        assertEquals("Gloss to sentence", text(c.get(), R.id.appTitle))
        assertEquals("the typed gloss is kept", "HELLO", c.get().findViewById<EditText>(R.id.t5Input).text.toString())

        val h = start(HomeActivity::class.java)
        h.recreate()
        idle()
        assertFalse(h.get().isFinishing)
        assertEquals("AISL-A", text(h.get(), R.id.homeTitle))
        assertEquals(1, UiTestKit.tickerCount(h.get()))
        assertTrue(h.get().findViewById<View>(R.id.homeCardSensors).isClickable)
    }

    // ------------------------------------------------------------------ pause -> stop -> start -> resume, twice
    private fun <T : Activity> leaveAndReturnTwice(c: ActivityController<T>, whileStopped: (T) -> Unit = {}) {
        repeat(2) {
            c.pause().stop()
            idle(500)
            whileStopped(c.get())
            c.restart().resume()
            idle(500)
        }
    }

    @Test
    fun homeTicksOnceAfterComingBackTwice() {
        val c = start(HomeActivity::class.java)
        assertEquals(1, UiTestKit.tickerCount(c.get()))
        leaveAndReturnTwice(c) { assertEquals("Home keeps refreshing while hidden", 0, UiTestKit.tickerCount(it)) }
        assertEquals(1, UiTestKit.tickerCount(c.get()))
        // the strip still follows the glove
        c.get().testGlove = HomeActivity.GloveInfo(true, true, "connected", 50.0, true)
        assertEquals("Glove connected · 50 Hz", text(c.get(), R.id.homeGloveStatus))
    }

    @Test
    fun inferenceTicksOnceAfterComingBackTwice() {
        val c = start(InferenceActivity::class.java)
        assertEquals(1, UiTestKit.tickerCount(c.get()))
        leaveAndReturnTwice(c) {
            assertEquals("the Inference screen keeps ticking while hidden", 0, UiTestKit.tickerCount(it))
            assertEquals(false, getPrivate(it, "started"))
        }
        val a = c.get()
        assertEquals(1, UiTestKit.tickerCount(a))
        assertEquals(true, getPrivate(a, "started"))
        assertNull("a take survived leaving the screen", getPrivate(a, "take"))
        assertNull("a calibration survived leaving the screen", getPrivate(a, "cal"))
        // still alive: the chips follow the sensors again
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = true)
        a.selectModel(a.models.first { it.id == "multimodal_fe_aug60_moddrop" })
        idle()
        assertTrue(a.findViewById<View>(R.id.chipCal).findViewById<TextView>(R.id.chipStatus).text.startsWith("done"))
    }

    @Test
    fun sensorCheckTicksOnceAfterComingBackTwiceAndTheCountdownKeepsItsSpeed() {
        val c = start(SensorCheckActivity::class.java)
        val fake = FakeScSource()
        c.get().testSource = fake
        idle()
        assertEquals(1, UiTestKit.tickerCount(c.get()))
        leaveAndReturnTwice(c) { assertEquals("the Sensor check keeps ticking while hidden", 0, UiTestKit.tickerCount(it)) }
        val a = c.get()
        assertEquals(1, UiTestKit.tickerCount(a))
        assertEquals(true, getPrivate(a, "started"))

        // a 3 s finger test still takes 3 s
        a.findViewById<View>(R.id.scF1).findViewById<View>(R.id.scAction).performClick()
        idle(1000)
        assertEquals(2.0, a.runner.secondsLeft(), 0.15)
        assertEquals(2.0, text(a, R.id.scBannerLeft).removeSuffix(" s").toDouble(), 0.15)
        idle(1800)
        assertTrue("finished early", a.runner.running)
        idle(400)
        assertFalse("did not finish in time", a.runner.running)
        assertEquals(1, UiTestKit.tickerCount(a))
    }

    /**
     * The recorder starts its ticker in onCreate and only stops it in onDestroy: one ticker, never
     * two, but it keeps running (10 times a second) while the screen is hidden. A calibration that
     * was started therefore still ends by itself in the background.
     */
    @Test
    fun recorderTicksOnceAfterComingBackTwice() {
        val c = start(MainActivity::class.java)
        assertEquals(1, UiTestKit.tickerCount(c.get()))
        leaveAndReturnTwice(c) { assertEquals(1, UiTestKit.tickerCount(it)) }
        assertEquals(1, UiTestKit.tickerCount(c.get()))
        val a = c.get()
        assertEquals("Start take", text(a, R.id.btnStart))
        assertTrue(a.findViewById<View>(R.id.btnStart).isEnabled)
        c.pause().stop().destroy()
        idle()
        assertEquals("the recorder's ticker outlives the screen", 0, UiTestKit.tickerCount(a))
    }

    @Test
    fun t5SurvivesComingBackTwice() {
        val c = start(T5Activity::class.java)
        leaveAndReturnTwice(c)
        val a = c.get()
        a.findViewById<View>(R.id.t5Words).findViewWithTag<View>("word:ME").performClick()
        idle(50)
        assertEquals("ME", a.findViewById<EditText>(R.id.t5Input).text.toString())
        assertNotNull(a.findViewById<View>(R.id.t5Translate))
        c.pause().stop().destroy()
        idle()
    }
}
