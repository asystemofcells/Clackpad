package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The WPM arithmetic: five characters a word, idle gaps over 2 s are not typing, backspaced characters come off. Plain JVM. */
class WpmMathTest {

    /** Type [n] characters at a steady [gapMs] apart, starting at [t0]; returns the time of the last key. */
    private fun WpmMath.Meter.type(n: Int, gapMs: Long, t0: Long): Long {
        var t = t0
        repeat(n) { key(t); t += gapMs }
        return t - gapMs
    }

    @Test fun `steady typing is characters over five per minute`() {
        val m = WpmMath.Meter()
        m.type(101, 200, 0)                      // 100 intervals of 200 ms = 20 s, 100 counted characters (the first starts the clock)
        val s = m.drain()
        assertEquals(100L, s.chars); assertEquals(20_000L, s.activeMs)
        // 100 chars / 5 = 20 words in 1/3 of a minute = 60 WPM
        assertEquals(60.0, WpmMath.wpm(s.chars, s.activeMs)!!, 1e-9)
    }

    @Test fun `a pause longer than two seconds adds no time and ends the burst`() {
        val m = WpmMath.Meter()
        val end = m.type(51, 200, 0)             // 10 s, 50 chars
        m.key(end + 30_000)                      // came back half a minute later: opens a new burst, counts nothing, no 30 s
        val s = m.drain()
        assertEquals(50L, s.chars)
        assertEquals(10_000L, s.activeMs)
    }

    @Test fun `a gap of exactly two seconds still counts and just over does not`() {
        val a = WpmMath.Meter(); a.key(0); a.key(2_000)
        assertEquals(2_000L, a.drain().activeMs)
        val b = WpmMath.Meter(); b.key(0); b.key(2_001)
        assertEquals(0L, b.drain().activeMs)
    }

    @Test fun `idle time between bursts never lowers the speed`() {
        val m = WpmMath.Meter()
        var t = 0L
        repeat(6) { t = m.type(41, 150, t) + 600_000 }          // six bursts ten minutes apart
        val s = m.drain()
        assertEquals(6 * 40L, s.chars)
        assertEquals(6 * 6_000L, s.activeMs)
        assertEquals(80.0, WpmMath.wpm(s.chars, s.activeMs)!!, 1e-9)
    }

    @Test fun `a backspace takes one typed character back off and its time still counts`() {
        val m = WpmMath.Meter()
        m.key(0); m.key(200); m.key(400); m.key(600)         // 3 counted
        m.backspace(800); m.backspace(1000)                  // 1 left
        m.key(1200); m.key(1400)                             // 3
        val s = m.drain()
        assertEquals(3L, s.chars)
        assertEquals(1_400L, s.activeMs)
    }

    @Test fun `a word typed wrong and fixed counts once at its final length`() {
        val clean = WpmMath.Meter(); clean.type(9, 200, 0)                           // 8 counted characters, 1.6 s
        val fixed = WpmMath.Meter()
        val t = fixed.type(9, 200, 0)                                                 // the same 8, then two wrong ones taken back
        fixed.backspace(t + 200); fixed.backspace(t + 400)
        fixed.key(t + 600); fixed.key(t + 800)                                        // and typed again: the same final text
        val c = clean.drain(); val f = fixed.drain()
        assertEquals(8L, c.chars)
        assertEquals("net characters equal the clean run's", c.chars, f.chars)
        assertTrue("the time spent fixing still counts: ${f.activeMs} > ${c.activeMs}", f.activeMs > c.activeMs)
    }

    @Test fun `backspacing past the start of a burst never goes negative`() {
        val m = WpmMath.Meter()
        m.key(0); m.backspace(100); m.backspace(200); m.backspace(300)
        val s = m.drain()
        assertEquals(0L, s.chars)
    }

    @Test fun `the best burst needs enough characters and time`() {
        val short = WpmMath.Meter(); short.type(10, 100, 0); short.finish()
        assertEquals("under 15 characters is not a speed record", 0L, short.drain().bestWpm10)
        val quick = WpmMath.Meter(); quick.type(15, 100, 0); quick.finish()
        assertEquals("under 3 s of typing is not one either", 0L, quick.drain().bestWpm10)
        val ok = WpmMath.Meter(); ok.type(51, 100, 0); ok.finish()       // 50 chars in 5 s = 120 WPM
        assertEquals(1200L, ok.drain().bestWpm10)
    }

    @Test fun `the best burst is the fastest of several and survives a drain mid-burst`() {
        val m = WpmMath.Meter()
        var t = m.type(51, 200, 0)                    // 50 chars in 10 s = 60 WPM
        t = m.type(51, 100, t + 10_000)               // 50 chars in 5 s = 120 WPM
        val mid = m.drain()                           // the second burst is still running; it is scored without ending it
        assertEquals(1200L, mid.bestWpm10)
        m.key(t + 150_000)                            // a new burst; closing the old one re-scores it, which is harmless: the store MAX-merges
        assertEquals(1200L, m.drain().bestWpm10)
    }

    @Test fun `drain starts the next sample from zero`() {
        val m = WpmMath.Meter(); m.type(21, 100, 0)
        assertTrue(!m.drain().isEmpty)
        assertTrue(m.drain().isEmpty)
    }

    @Test fun `finish closes the burst so the next key does not bridge the gap`() {
        val m = WpmMath.Meter(); m.key(0); m.key(100); m.finish(); m.key(200)
        assertEquals(100L, m.drain().activeMs)
    }

    @Test fun `a day average needs enough typing behind it`() {
        assertNull(WpmMath.wpm(19, 60_000))
        assertNull(WpmMath.wpm(500, 14_999))
        assertNull(WpmMath.wpm(100, 0))
        assertNotNull(WpmMath.wpm(20, 15_000))
        assertEquals(WpmMath.wpm(20, 15_000)!!, 16.0, 1e-9)
    }

    @Test fun `trend compares the last week with the week before`() {
        val up = List(7) { 30.0 } + List(7) { 36.0 }
        assertEquals(WpmMath.Trend.UP, WpmMath.trend(up))
        assertEquals(WpmMath.Trend.DOWN, WpmMath.trend(List(7) { 40.0 } + List(7) { 30.0 }))
        assertEquals(WpmMath.Trend.FLAT, WpmMath.trend(List(7) { 40.0 } + List(7) { 40.5 }))
        assertEquals(WpmMath.Trend.UNKNOWN, WpmMath.trend(listOf(30.0, 31.0)))
        assertEquals("nulls are days without enough typing, ignored", WpmMath.Trend.UP, WpmMath.trend(listOf<Double?>(30.0, null, 30.0, null, null, null, null, 40.0, null, 41.0)))
        assertEquals(WpmMath.Trend.UNKNOWN, WpmMath.trend(List(14) { null }))
    }
}
