package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round 19 review fix-up — what the suggestion strip SHOWS for a few contexts a reviewer found wrong ("the " ->
 * and / to / of, "i love you " -> amp, "to" -> Tom, a bare sentence start), through the real engine
 * ([PredictionBenchKeyboard]) and the real board at a phone density ([DeviceParityHarness]). Output:
 * `app/build/device-parity/r19_<name>.png` (xxhdpi) and `lowdpi_r19_<name>.png` (same width, 288 dpi).
 * Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PredictionStripRenderTest {

    /** (name, text before the caret, letters typed of the word being typed) */
    private val scenarios = listOf(
        Triple("the", "I saw the ", ""),
        Triple("loveyou", "i love you ", ""),
        Triple("start", "", ""),
        Triple("needto", "I need ", "to"),
        Triple("how_a", "how ", "a"),
        Triple("da", "", "da"),
        Triple("thankyou", "thank you ", ""),
        Triple("sawthe_t", "I saw the ", "t"),
    )

    private fun listFor(start: String, typedPrefix: String): List<String> {
        val k = PredictionBenchKeyboard(RuntimeEnvironment.getApplication())
        k.reset(start)
        for ((i, c) in typedPrefix.withIndex()) k.typeLazy(c, i)
        return k.engineList
    }

    private fun render(prefix: String) {
        val dump = StringBuilder()
        for ((name, start, pre) in scenarios) {
            val list = listFor(start, pre)
            dump.append("$name: '$start' + '$pre' -> $list\n")
            val f = DeviceParityHarness.build()
            // The typed word is set by reflection, NOT through setWordState: that calls the service's own listener,
            // which asks ITS engine (an empty field here) and would replace this list with the frequency order.
            if (pre.isNotEmpty()) {
                NativeKeyboardView::class.java.getDeclaredField("prefix").apply { isAccessible = true }.set(f.view, pre)
            }
            f.view.setSuggestions(list)
            DeviceParityHarness.snap(f, "${prefix}r19_$name.png")
        }
        java.io.File(DeviceParityHarness.outDir, "${prefix}r19_lists.txt").writeText(dump.toString())
    }

    @Test
    fun `render the strip for contexts the review found wrong`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("")
    }

    /** Same width at a lower density: the strip is sized in design units, so it must look the same. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the strip at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi_")
    }
}
