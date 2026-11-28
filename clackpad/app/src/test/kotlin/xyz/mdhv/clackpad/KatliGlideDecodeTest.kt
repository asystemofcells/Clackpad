package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * R8-10 (katli/diamond lattice) — the [GlideRealWordDecodeTest] pattern
 * (real production dictionary, real on-screen key geometry, the real
 * [GlideDecoder]), run once against the diamond lattice's own centres
 * instead of the ordinary staggered QWERTY's. [NativeKeyboardView.
 * nearestGlideLetter] already resolves a touch point to the nearest
 * LETTER key's CENTRE regardless of geometry shape (see that method's own
 * doc) — this is the "verify with a test" the design brief asked for: the
 * lattice's letters live on THREE different rows (0/2/4, not 0/1/2 — see
 * [PortraitKeyPlan.planDiamond]'s own doc), so "show"'s four letters span
 * two of them (S/H on row 2, O/W on row 0) and a glide across all four
 * still has to decode correctly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KatliGlideDecodeTest {

    private class Board(val centers: Map<Char, GlidePoint>, val keyWidth: Double)

    private fun katliBoard(): Board {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("key_style", "katli").apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val centers = LinkedHashMap<Char, GlidePoint>()
        var keyWidth = 100.0
        for (c in 'a'..'z') {
            val r = view.letterKeyRectForTest(c) ?: continue
            centers[c] = GlidePoint(r.centerX().toDouble(), r.centerY().toDouble())
            keyWidth = r.width().toDouble() // every diamond's bounding box is the same pitch-sized square.
        }
        return Board(centers, keyWidth)
    }

    /** Straight segments through each letter's own diamond centre, 12
     *  samples per segment — same synthesis [GlideRealWordDecodeTest.
     *  cleanPath] uses. */
    private fun cleanPath(centers: Map<Char, GlidePoint>, word: String): List<GlidePoint> {
        val pts = ArrayList<GlidePoint>()
        val letters = word.map { centers.getValue(it) }
        for (i in 0 until letters.size - 1) {
            val a = letters[i]; val b = letters[i + 1]
            for (s in 0 until 12) {
                val f = s.toDouble() / 12
                pts.add(GlidePoint(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f))
            }
        }
        pts.add(letters.last())
        return pts
    }

    @Test
    fun `show decodes on the diamond lattice's own key centres`() {
        val board = katliBoard()
        // "show" spans two different lattice rows: S,H on row 2, O,W on row 0.
        assertTrue(
            "expected s/h/o/w all present in the diamond lattice",
            listOf('s', 'h', 'o', 'w').all { board.centers.containsKey(it) },
        )

        val dict = NativeSuggest.words(RuntimeEnvironment.getApplication())
        assertTrue("the bundled dictionary failed to load", dict.size > 100_000)
        val decoder = GlideDecoder(GlideKeyCenters { board.centers })
        decoder.keyWidth = board.keyWidth
        decoder.activeWords = dict
        decoder.baseWords = dict
        decoder.wordIndex = GlideGeometry.buildEndFirstLastIndex(dict)
        decoder.wordRank = GlideGeometry.buildWordRank(dict)

        val visited = listOf("s", "h", "o", "w")
        val path = cleanPath(board.centers, "show")
        val candidates = decoder.decode(visited, path)
        assertEquals("show", candidates.firstOrNull())
    }
}
