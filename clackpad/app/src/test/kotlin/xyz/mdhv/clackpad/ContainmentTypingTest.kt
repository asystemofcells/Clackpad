package xyz.mdhv.clackpad

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import xyz.mdhv.clackpad.Containment.Feature

/**
 * A throwing analytics collector must never reach the typing path (round 30, lane C): the text the user typed is the
 * text in the field, byte for byte, on both boards, while the analytics kill switch trips after [Containment.LIMIT].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
class ContainmentTypingTest {
    @Before fun setUp() { Containment.resetForTest(); AnalyticsCollector.failOnGetForTest = IllegalStateException("collector down") }
    @After fun tearDown() { AnalyticsCollector.failOnGetForTest = null; Containment.resetForTest() }

    private fun script(rig: TypingRig) {
        rig.typeKeys("the quick brown fox ")
        rig.backspace(); rig.backspace()
        rig.typeKeys("x jumps ")
    }

    @Test fun `portrait typing is unharmed by a throwing analytics collector`() {
        val rig = TypingRig.portrait()
        try {
            script(rig)
            assertTrue(rig.text.endsWith("jumps "))
            assertTrue("analytics tripped", Containment.isDisabled(Feature.ANALYTICS))
        } finally { rig.close() }
    }

    @Test fun `landscape typing is unharmed by a throwing analytics collector`() {
        val rig = TypingRig.landscape()
        try {
            script(rig)
            assertTrue(rig.text.endsWith("jumps "))
            assertTrue("analytics tripped", Containment.isDisabled(Feature.ANALYTICS))
        } finally { rig.close() }
    }

    @Test fun `the typed text is identical with a healthy and a throwing collector`() {
        AnalyticsCollector.failOnGetForTest = null
        val healthy = TypingRig.portrait().let { r -> try { script(r); r.text } finally { r.close() } }
        AnalyticsCollector.failOnGetForTest = IllegalStateException("collector down")
        val broken = TypingRig.portrait().let { r -> try { script(r); r.text } finally { r.close() } }
        assertEquals(healthy, broken)
    }
}
