package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LandportKeymapPlan.plan]: how a keymap layer becomes landscape keys around the trackpad (docs/KEYMAP.md). Plain JVM. */
class LandportKeymapPlanTest {

    private val console = LandportLayout.compute(LandportInput())
    private val linear = LandportLayout.compute(LandportInput(landLayout = "linear"))

    private fun km(layers: String): KeymapModel.Keymap {
        val r = KeymapModel.parse("""{"schema":"clackpad-keymap/1","layers":$layers}""")
        assertTrue("keymap should validate: ${r.error}", r.ok)
        return r.keymap!!
    }

    private fun plan(k: KeymapModel.Keymap, layer: Int, g: LandportGeometry = console) = LandportKeymapPlan.plan(g, k, layer)

    private val qwerty = """[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L","bksp"],["Z","X","C","V","B","N","M","shift","space","enter"]]"""

    // ── limits and fallback ──────────────────────────────────────────────────

    @Test fun `the home layer that is the live board falls back to the live landscape board`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","to:base"]]}]""")
        assertNull(plan(k, 0))
    }

    @Test fun `a layer with more than four rows falls back`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1"],["2"],["3"],["4"],["to:base"]]}]""")
        assertNull(plan(k, 1))
    }

    @Test fun `four rows and twelve columns are the largest grid that is laid out`() {
        val twelve = (1..12).joinToString(",") { "\"${it % 10}\"" }
        val k = km("""[{"id":"base"},{"id":"fn","rows":[[$twelve],[$twelve],[$twelve],[$twelve]]}]""")
        val s = plan(k, 1)
        assertNotNull(s)
        assertEquals(48, s!!.size)
    }

    @Test fun `more than twelve columns falls back`() {
        // KeymapModel itself allows 12; a hand-built keymap past the limit must still not be laid out.
        val l = KeymapModel.LayerDef("fn", "", List(1) { List(13) { KeymapModel.Action.Literal("1") } })
        val base = KeymapModel.LayerDef("base", "", null)
        assertNull(plan(KeymapModel.Keymap("", listOf(base, l)), 1))
    }

    // ── left / right split ───────────────────────────────────────────────────

    @Test fun `an even grid splits at the column midpoint around the trackpad`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","2","3","4","5","6","7","8","9","0"]]}]""")
        val s = plan(k, 1)!!
        assertEquals(10, s.size)
        val left = s.filter { !it.right }.sortedBy { it.x }
        val right = s.filter { it.right }.sortedBy { it.x }
        assertEquals(listOf("1", "2", "3", "4", "5"), left.map { it.label })
        assertEquals(listOf("6", "7", "8", "9", "0"), right.map { it.label })
        val live = console.keys
        val liveLeftMax = live.filter { !it.right }.maxOf { it.x + it.w }
        val liveRightMin = live.filter { it.right }.minOf { it.x }
        assertTrue("left keys stay in the left cluster", left.all { it.x + it.w <= liveLeftMax + 0.01f })
        assertTrue("right keys stay in the right cluster", right.all { it.x >= liveRightMin - 0.01f })
        // a five-column half is exactly the live board's own column width
        val liveW = live.first { it.kind == LandportKey.Kind.LETTER }.w
        assertEquals(liveW, left[0].w, 0.01f)
    }

    @Test fun `three rows are the live board's own three rows`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","2"],["3","4"],["5","to:base"]]}]""")
        val s = plan(k, 1)!!
        val rows = listOf(1, 2, 3).map { r -> console.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == r } }
        for ((i, live) in rows.withIndex()) {
            val key = s.first { it.label == listOf("1", "3", "5")[i] }
            assertEquals(live.y, key.y, 0.01f)
            assertEquals(live.h, key.h, 0.01f)
        }
    }

    @Test fun `four rows share the same vertical band`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1"],["2"],["3"],["to:base"]]}]""")
        val s = plan(k, 1)!!
        val top = console.keys.minOf { it.y }
        val bottom = console.keys.maxOf { it.y + it.h }
        assertEquals(top, s.minOf { it.y }, 0.01f)
        assertEquals(bottom, s.maxOf { it.y + it.h }, 0.01f)
        assertEquals(4, s.map { it.y }.distinct().size)
    }

    @Test fun `an odd grid keeps the extra column on the left`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","2","3","4","5","6","7"]]}]""")
        val s = plan(k, 1)!!
        assertEquals(listOf("1", "2", "3", "4"), s.filter { !it.right }.sortedBy { it.x }.map { it.label })
        assertEquals(listOf("5", "6", "7"), s.filter { it.right }.sortedBy { it.x }.map { it.label })
    }

    @Test fun `the linear layout splits the same way`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","2","3","4","5","6","7","8","9","0"]]}]""")
        val s = plan(k, 1, linear)!!
        val liveRightMin = linear.keys.filter { it.right }.minOf { it.x }
        assertEquals(5, s.count { !it.right })
        assertTrue(s.filter { it.right }.all { it.x >= liveRightMin - 0.01f })
    }

    @Test fun `a run of space cells is one bar and never crosses the trackpad`() {
        val k = km("""[{"id":"base"},{"id":"x","rows":[["space","space","space","space","space","space","to:base","1"]]}]""")
        val s = plan(k, 1)!!
        val bars = s.filter { it.kind == LandportKey.Kind.SPACE }
        assertEquals("a run that crosses the midpoint is cut into one bar per cluster", 2, bars.size)
        assertEquals(1, bars.count { it.right })
    }

    // ── cell kinds ───────────────────────────────────────────────────────────

    @Test fun `cells become the existing kinds, punctuation keys, or action keys`() {
        val k = km("""[{"id":"base"},{"id":"fn","name":"Function","rows":[["A","1","comma","space","bksp","enter"],["to:base","mo:base","tg:base","osl:base","none","tools"],["shift","ctrl","alt","sym","é","trans"]]}]""")
        val s = plan(k, 1)!!
        assertEquals(LandportKey.Kind.LETTER, s.single { it.label == "A" }.kind)
        assertEquals(LandportKey.Kind.PUNC, s.single { it.label == "1" }.kind)
        assertEquals(LandportKey.Kind.PUNC, s.single { it.label == "," }.kind)
        assertEquals(1, s.count { it.kind == LandportKey.Kind.SPACE })
        assertEquals(1, s.count { it.kind == LandportKey.Kind.BKSP })
        assertEquals(1, s.count { it.kind == LandportKey.Kind.ENTER })
        for (op in listOf("to", "mo", "tg", "osl")) {
            val a = s.single { it.action == "$op:base" }
            assertEquals(LandportKey.Kind.ACTION, a.kind)
            assertEquals("base", a.label)
        }
        for (t in listOf("shift", "ctrl", "alt")) assertEquals(LandportKey.Kind.ACTION, s.single { it.action == t }.kind)
        assertEquals("⌘", s.single { it.action == "tools" }.label)
        assertEquals(LandportKey.Kind.PUNC, s.single { it.label == "é" }.kind)
        assertTrue("sym has no landscape equivalent: an inert key", s.none { it.action == "sym" })
    }

    @Test fun `a switch key is labelled with the target layer's name`() {
        val k = km("""[{"id":"base"},{"id":"fn","name":"Numbers","rows":[["to:base"]]},{"id":"nav","rows":[["tg:fn"]]}]""")
        assertEquals("Numbers", plan(k, 2)!!.single().label)
    }

    @Test fun `trans shows the home layer's key at the same position`() {
        val k = km("""[{"id":"base","rows":$qwerty},{"id":"fn","rows":[["trans","1","trans"],["to:base"]]}]""")
        val s = plan(k, 1)!!
        val topY = s.minOf { it.y }
        val top = s.filter { it.y == topY }.sortedBy { it.x }
        assertEquals(listOf("Q", "1", "E"), top.map { it.label })
    }

    @Test fun `none and a future cell kind are inert keys that type nothing`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["none","chord:ab","to:base"]]}]""")
        val s = plan(k, 1)!!
        assertEquals(3, s.size)
        assertEquals(2, s.count { it.kind == LandportKey.Kind.ACTION && it.action.isEmpty() })
    }

    @Test fun `a blank cell leaves a gap`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","","3","to:base"]]}]""")
        assertEquals(3, plan(k, 1)!!.size)
    }

    @Test fun `keymap keys carry no alt hint and no live-board row`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["A","B","to:base"]]}]""")
        assertTrue(plan(k, 1)!!.all { it.alt == null && it.row == -1 })
    }

    // ── the home layer's fixed keys ──────────────────────────────────────────

    @Test fun `a home layer with explicit rows but no bksp, space or enter gets the board's own three`() {
        val k = km("""[{"id":"base","rows":[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L"],["Z","X","C","V","B","N","M"]]},{"id":"fn","rows":[["to:base"]]}]""")
        val s = plan(k, 0)!!
        assertEquals(1, s.count { it.kind == LandportKey.Kind.BKSP })
        assertEquals(1, s.count { it.kind == LandportKey.Kind.ENTER })
        assertTrue(s.count { it.kind == LandportKey.Kind.SPACE } >= 1)
    }

    @Test fun `a home layer that places its own bksp, space and enter gets no extras`() {
        val k = km("""[{"id":"base","rows":$qwerty},{"id":"fn","rows":[["to:base"]]}]""")
        val s = plan(k, 0)!!
        assertEquals(1, s.count { it.kind == LandportKey.Kind.BKSP })
        assertEquals(1, s.count { it.kind == LandportKey.Kind.ENTER })
        assertEquals(1, s.count { it.kind == LandportKey.Kind.SPACE })
    }

    @Test fun `other layers get no fixed keys`() {
        val k = km("""[{"id":"base"},{"id":"fn","rows":[["1","to:base"]]}]""")
        val s = plan(k, 1)!!
        assertFalse(s.any { it.kind == LandportKey.Kind.BKSP || it.kind == LandportKey.Kind.SPACE || it.kind == LandportKey.Kind.ENTER })
    }
}
