package com.aisla.app

import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * One test per defect that the unit tester found and did NOT fix (the fix belongs to a shared
 * file or is a design decision). Each is @Ignore'd with the defect in the reason; remove the
 * @Ignore (and the matching entry in AppUiRulesTest.KNOWN) when it is fixed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = UiTestKit.NORMAL)
class KnownDefectsTest {

    @Ignore("DEFECT (open): Inference screen, the mode segment items modeLive / modeTake / modeCompare are 42 dp tall, " +
        "under the 48 dp touch-target rule. Cause: style App.Segment (values/styles.xml) is a 48 dp box with 3 dp padding " +
        "(app_segment_padding), so its App.Segment.Item children get 48 - 6 = 42 dp. Fix in the shared style, not here.")
    @Test
    fun inferenceModeSegmentItemsAreAtLeast48dpTall() {
        UiTestKit.resetSession()
        val a = Robolectric.buildActivity(InferenceActivity::class.java).setup().get()
        UiTestKit.idle()
        val density = a.resources.displayMetrics.density
        for (id in listOf(R.id.modeLive, R.id.modeTake, R.id.modeCompare)) {
            val v = a.findViewById<View>(id)
            assertTrue("${a.resources.getResourceEntryName(id)} is ${v.height / density} dp tall", v.height >= Math.floor(48.0 * density))
        }
    }
}
