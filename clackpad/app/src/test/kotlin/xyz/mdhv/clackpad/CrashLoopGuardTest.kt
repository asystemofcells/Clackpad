package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The crash-loop rule (pure, injected clock) and the attribution rule. */
class CrashLoopGuardTest {
    private val now = 10_000_000L
    private fun times(vararg agoSeconds: Int) = agoSeconds.map { now - it * 1000L }.sortedDescending()

    @Test fun `no history is never a loop`() = assertFalse(CrashLoopGuard.isLoop(emptyList(), now))

    @Test fun `two crashes are not a loop, three within the gap window are`() {
        assertFalse(CrashLoopGuard.isLoop(times(5, 20), now))
        assertTrue(CrashLoopGuard.isLoop(times(5, 20, 40), now))
    }

    @Test fun `the gap is measured between consecutive crashes, not from the first`() {
        // 50 s apart each: 100 s end to end, still one loop.
        assertTrue(CrashLoopGuard.isLoop(times(5, 55, 105), now))
        // A 61 s gap breaks the chain.
        assertFalse(CrashLoopGuard.isLoop(times(5, 20, 81), now))
    }

    @Test fun `a loop that ended long ago is not a loop now`() {
        assertFalse(CrashLoopGuard.isLoop(times(11 * 60, 11 * 60 + 10, 11 * 60 + 20), now))
        assertTrue(CrashLoopGuard.isLoop(times(9 * 60, 9 * 60 + 10, 9 * 60 + 20), now))
    }

    @Test fun `a clock that moved backwards is never a loop`() {
        assertFalse(CrashLoopGuard.isLoop(listOf(now + 5_000, now + 1_000, now - 1_000), now))
    }

    @Test fun `crashes at or before the last safe mode application are ignored`() {
        val t = times(5, 20, 40)
        assertFalse(CrashLoopGuard.isLoop(t, now, after = now - 5_000))
        assertFalse(CrashLoopGuard.isLoop(t, now, after = now - 30_000))   // only 2 left
        assertTrue(CrashLoopGuard.isLoop(t, now, after = now - 41_000))
    }

    @Test fun `unsorted-looking long history only looks at the newest run`() {
        val t = times(5, 20, 40, 7200, 7210, 7220)
        assertTrue(CrashLoopGuard.isLoop(t, now))
    }

    @Test fun `extension safe mode is turned on only when extensions are enabled and it was not already on`() {
        assertFalse(SafeMode.extensionsNeedSafeMode(wasSafe = false, anyEnabled = false))
        assertTrue(SafeMode.extensionsNeedSafeMode(wasSafe = false, anyEnabled = true))
        assertFalse(SafeMode.extensionsNeedSafeMode(wasSafe = true, anyEnabled = true))
    }

    // --- attribution (pure) ---

    private fun throwableWithFrames(vararg cls: String): Throwable =
        IllegalStateException("x").also { e -> e.stackTrace = cls.map { StackTraceElement(it, "m", "F.kt", 1) }.toTypedArray() }

    @Test fun `a crash inside extension code with a running extension names that extension`() {
        val t = throwableWithFrames("xyz.mdhv.clackpad.ActionRunner", "xyz.mdhv.clackpad.ExtensionToolsTab")
        val s = CrashAttribution.suspectFor(t, running = "com.example.x", fretsOwner = null)!!
        assertEquals(CrashAttribution.Suspect.Kind.EXTENSION, s.kind); assertEquals("com.example.x", s.id)
    }

    @Test fun `extension frames without a running extension are not attributed to a guess`() {
        assertNull(CrashAttribution.suspectFor(throwableWithFrames("xyz.mdhv.clackpad.ActionRunner"), null, null))
    }

    @Test fun `a crash in the frets surface names the extension that supplies frets`() {
        val s = CrashAttribution.suspectFor(throwableWithFrames("xyz.mdhv.clackpad.FretSurface\$draw"), null, "com.example.frets")!!
        assertEquals("com.example.frets", s.id)
    }

    @Test fun `a crash in theme code is a theme suspect`() {
        val s = CrashAttribution.suspectFor(throwableWithFrames("xyz.mdhv.clackpad.ThemeApply"), null, null)!!
        assertEquals(CrashAttribution.Suspect.Kind.THEME, s.kind)
    }

    @Test fun `the cause chain is searched`() {
        val inner = throwableWithFrames("xyz.mdhv.clackpad.ThemeParser")
        val outer = RuntimeException("wrap", inner).also { it.stackTrace = arrayOf(StackTraceElement("a.B", "m", "B.kt", 1)) }
        assertTrue(CrashAttribution.suspectFor(outer, null, null) != null)
    }

    @Test fun `an unrelated crash is attributed to nobody`() {
        assertNull(CrashAttribution.suspectFor(throwableWithFrames("xyz.mdhv.clackpad.HorizKeebService", "android.view.View"), "com.example.x", "f"))
    }
}
