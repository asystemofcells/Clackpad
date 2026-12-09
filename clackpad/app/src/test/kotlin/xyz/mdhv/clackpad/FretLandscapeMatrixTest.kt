package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The landscape frets must show for every key style and both landscape layouts, not only the default board. The katli diamond board has no frets in either orientation, by design, so it is the one exception. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FretLandscapeMatrixTest {
    private lateinit var root: File
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    @Before fun setUp() { root = ExtTestKit.tmp(); prefs.edit().clear().commit(); ExtensionRegistry.resetForTest() }
    @After fun tearDown() { ExtensionRegistry.resetForTest(); root.deleteRecursively() }

    private fun shown(seed: (SharedPreferences.Editor) -> Unit): Boolean {
        FretFixture.enable(root)
        prefs.edit().clear().also(seed).commit()
        val v = NativeLandscapeKeyboardView(ctx)
        v.applyPrefs(prefs)
        v.listener = FretSurfaceViewTest.Rec()
        val w = ctx.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        v.setWordState("th", "th")
        v.setSuggestions(listOf("that", "the", "this"))
        return v.fretShownForTest()
    }

    @Test fun `frets show in landscape for every key style but the fretless katli board, in both layouts`() {
        val bad = ArrayList<String>()
        for (layout in listOf("console", "linear")) for (style in listOf("soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "chalk", "slate", "")) {
            val ok = shown { e -> e.putString("land_layout", layout); if (style.isNotEmpty()) e.putString("key_style", style) }
            if (!ok) bad += "$layout/$style"
        }
        assertTrue("no frets in landscape for: $bad", bad.isEmpty())
    }
}
