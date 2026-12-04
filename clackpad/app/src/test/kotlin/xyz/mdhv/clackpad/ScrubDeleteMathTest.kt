package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubDeleteMathTest {
    private fun math(max: Int = ScrubDeleteMath.MAX_DELETES) = ScrubDeleteMath(100f, 10f, max)

    @Test fun `does not engage below threshold`() {
        val m = math(); m.begin(500f, 100f)
        assertEquals(0, m.onSample(466f, 100f))
        assertFalse(m.engaged)
    }

    @Test fun `engages at threshold and deletes one`() {
        val m = math(); m.begin(500f, 100f)
        assertEquals(1, m.onSample(465f, 100f))
        assertTrue(m.engaged)
    }

    @Test fun `vertical dominance blocks engage`() {
        val m = math(); m.begin(500f, 100f)
        assertEquals(0, m.onSample(460f, 160f))
        assertFalse(m.engaged)
    }

    @Test fun `rightward travel never engages`() {
        val m = math(); m.begin(500f, 100f)
        assertEquals(0, m.onSample(700f, 100f))
        assertFalse(m.engaged)
    }

    @Test fun `steps accumulate per step width`() {
        val m = math(); m.begin(500f, 100f)
        assertEquals(1, m.onSample(465f, 100f))
        assertEquals(0, m.onSample(436f, 100f))
        assertEquals(1, m.onSample(435f, 100f))
        assertEquals(3, m.onSample(345f, 100f))
        assertEquals(5, m.deleted)
    }

    @Test fun `historical batch equals incremental`() {
        val xs = (0..60).map { 500f - it * 5f }
        val a = math(); a.begin(500f, 0f)
        var inc = 0
        for (x in xs) inc += a.onSample(x, 0f)
        val b = math(); b.begin(500f, 0f)
        val jump = b.onSample(xs.last(), 0f)
        assertEquals(inc, a.deleted)
        assertEquals(inc, jump)
    }

    @Test fun `rightward travel after engage deletes nothing then resumes`() {
        val m = math(); m.begin(500f, 0f)
        m.onSample(400f, 0f)
        val before = m.deleted
        assertEquals(0, m.onSample(480f, 0f))
        assertEquals(before, m.deleted)
        assertEquals(0, m.onSample(460f, 0f))
        assertEquals(1, m.onSample(450f, 0f))
    }

    @Test fun `cap limits deletes`() {
        val m = math(5); m.begin(5000f, 0f)
        assertEquals(1, m.onSample(4960f, 0f))
        assertEquals(4, m.onSample(0f, 0f))
        assertEquals(0, m.onSample(-1000f, 0f))
        assertEquals(5, m.deleted)
    }

    @Test fun `min step floors small keys`() {
        val m = ScrubDeleteMath(10f, 10f); m.begin(100f, 0f)
        assertEquals(0, m.onSample(95f, 0f))
        assertEquals(1, m.onSample(90f, 0f))
        assertEquals(0, m.onSample(81f, 0f))
        assertEquals(1, m.onSample(80f, 0f))
    }
}
