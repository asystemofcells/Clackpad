package xyz.mdhv.clackpad

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Canvas geometry, the `.canvas.json` sidecar and how NoteStore persists/migrates it. Plain JVM. */
class NoteCanvasTest {

    private lateinit var dir: File
    private var now = 1_790_000_000_000L

    @Before fun setUp() { dir = Files.createTempDirectory("canvas").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun store() = NoteStore(dir) { now++ }
    private fun card(id: String, x: Float, y: Float, z: Int = 0, style: CardStyle = CardStyle.POSTIT) =
        CanvasCard(id, x, y, style.w, style.h, style, 0, z)
    private fun note(id: String, body: String, created: Long = NoteFormat.createdFromId(id) ?: 0L) = Note(id, body, created, created)

    // ── math ──

    @Test fun `hit test returns the topmost card and nothing on empty board`() {
        val cards = listOf(card("a", 0f, 0f, z = 1), card("b", 100f, 100f, z = 2), card("c", 400f, 0f, z = 0))
        assertEquals("b", CanvasMath.hitTest(cards, 120f, 120f)?.id)   // overlap of a and b: b is in front
        assertEquals("a", CanvasMath.hitTest(cards, 10f, 10f)?.id)
        assertNull(CanvasMath.hitTest(cards, 300f, 300f))
        assertNull(CanvasMath.hitTest(listOf(card("h", 0f, 0f).copy(hidden = true)), 10f, 10f))
    }

    @Test fun `hit test ties on z fall back to id so it is deterministic`() {
        val cards = listOf(card("a", 0f, 0f, z = 3), card("z", 0f, 0f, z = 3))
        assertEquals("z", CanvasMath.hitTest(cards, 5f, 5f)?.id)
    }

    @Test fun `zoom about a point keeps the world point under the finger`() {
        val cam = CanvasCamera(30f, 50f, 1f)
        val wx = CanvasMath.toWorldX(cam, 2f, 300f); val wy = CanvasMath.toWorldY(cam, 2f, 400f)
        val z = CanvasMath.zoomAbout(cam, 2f, 300f, 400f, 2.5f)
        assertEquals(2.5f, z.zoom, 0f)
        assertEquals(300f, CanvasMath.toScreenX(z, 2f, wx), 0.01f)
        assertEquals(400f, CanvasMath.toScreenY(z, 2f, wy), 0.01f)
    }

    @Test fun `zoom is clamped to 0_25x - 3x`() {
        val cam = CanvasCamera()
        assertEquals(3f, CanvasMath.zoomAbout(cam, 1f, 0f, 0f, 99f).zoom, 0f)
        assertEquals(0.25f, CanvasMath.zoomAbout(cam, 1f, 0f, 0f, 0.001f).zoom, 0f)
    }

    @Test fun `fit all centres the cards and fits them in the view`() {
        val cards = listOf(card("a", 0f, 0f), card("b", 1000f, 600f))
        val cam = CanvasMath.fitAll(cards, 1f, 400f, 800f)
        for (c in cards) {
            assertTrue(CanvasMath.toScreenX(cam, 1f, c.x) >= 0f && CanvasMath.toScreenX(cam, 1f, c.right) <= 400f)
            assertTrue(CanvasMath.toScreenY(cam, 1f, c.y) >= 0f && CanvasMath.toScreenY(cam, 1f, c.bottom) <= 800f)
        }
        val midX = (CanvasMath.toScreenX(cam, 1f, 0f) + CanvasMath.toScreenX(cam, 1f, 1150f)) / 2
        assertEquals(200f, midX, 0.5f)
        assertTrue(cam.zoom in 0.25f..1.25f)
    }

    @Test fun `fit all of one small card does not zoom past 1_25x and an empty board centres the origin`() {
        assertEquals(1.25f, CanvasMath.fitAll(listOf(card("a", 0f, 0f)), 1f, 1000f, 1000f).zoom, 0f)
        val e = CanvasMath.fitAll(emptyList(), 1f, 400f, 800f)
        assertEquals(200f, e.tx, 0f); assertEquals(400f, e.ty, 0f)
    }

    @Test fun `auto place fills a four wide grid row by row, skips occupied cells and is deterministic`() {
        val placed = CanvasMath.autoPlace(emptyList(), listOf("a", "b", "c", "d", "e"))
        assertEquals(listOf(0f, 190f, 380f, 570f, 0f), placed.map { it.x })
        assertEquals(listOf(0f, 0f, 0f, 0f, 190f), placed.map { it.y })
        assertEquals(placed, CanvasMath.autoPlace(emptyList(), listOf("a", "b", "c", "d", "e")))
        val around = CanvasMath.autoPlace(listOf(card("x", 0f, 0f)), listOf("n"))
        assertEquals(190f, around[0].x, 0f)
        assertTrue(placed.map { it.z } == listOf(0, 1, 2, 3, 4))
    }

    @Test fun `visibility test with margin`() {
        val vis = floatArrayOf(0f, 0f, 400f, 800f)
        assertTrue(CanvasMath.isVisible(card("a", 380f, 100f), vis))
        assertFalse(CanvasMath.isVisible(card("b", 500f, 100f), vis))
        assertFalse(CanvasMath.isVisible(card("c", 0f, 900f), vis))
    }

    @Test fun `post-it tilt is stable per id and small`() {
        assertEquals(CanvasMath.tilt("abc"), CanvasMath.tilt("abc"), 0f)
        for (id in listOf("a", "bb", "ccc", "20261001-090000-x")) assertTrue(Math.abs(CanvasMath.tilt(id)) <= 1.8f + 1e-4f)
    }

    // ── palette ──

    @Test fun `hex parsing and auto ink`() {
        assertEquals(0xFFFFE680.toInt(), CanvasPalette.parseHex("#ffe680"))
        assertEquals(0xFFAABBCC.toInt(), CanvasPalette.parseHex("abc"))
        assertNull(CanvasPalette.parseHex("#12345")); assertNull(CanvasPalette.parseHex("zzzzzz"))
        assertEquals("#FFE680", CanvasPalette.hex(0xFFFFE680.toInt()))
        assertEquals(0xFF1E1B16.toInt(), CanvasPalette.autoInk(CanvasPalette.CREAM))
        assertEquals(0xFFF2F2F2.toInt(), CanvasPalette.autoInk(0xFF202020.toInt()))
    }

    // ── sidecar JSON ──

    @Test fun `json round trip keeps every field`() {
        val st = CanvasState(
            mapOf("a" to card("a", 12.5f, -40f, 3).copy(color = 0xFFFFB3C7.toInt()), "b" to card("b", 1f, 2f, 1, CardStyle.PAGE).copy(hidden = true)),
            CanvasConfig(BoardBg.DOTS, 0xFFFFFFFF.toInt(), 0xFF1F3A8A.toInt()),
            CanvasCamera(-33f, 71f, 1.75f),
        )
        assertEquals(st, CanvasJson.parse(CanvasJson.write(st)))
    }

    @Test fun `json parse is tolerant - unknown keys, bad cards and wild numbers`() {
        val txt = """{"version":9,"future":true,"bg":"nonsense","zoom":99,"cards":[{"id":"ok","x":1,"y":2,"style":"zzz"},{"x":1,"y":2},{"id":"nan","x":"q","y":2},{"id":"far","x":1e12,"y":0}]}"""
        val st = CanvasJson.parse(txt)!!
        assertEquals(setOf("ok"), st.cards.keys)
        assertEquals(CardStyle.POSTIT, st.cards.getValue("ok").style)
        assertEquals(BoardBg.DARK, st.config.bg)
        assertEquals(3f, st.camera.zoom, 0f)
        assertNull(CanvasJson.parse("not json at all"))
    }

    // ── NoteStore persistence and migration ──

    @Test fun `a store with no sidecar has an empty board and the notes are untouched`() {
        val s = store()
        val n = s.create("# One\nbody")!!
        assertEquals(CanvasState(), s.loadCanvas())
        assertEquals(listOf(n.id), s.list().map { it.id })
        assertEquals("# One\nbody", s.get(n.id)!!.body)
    }

    @Test fun `canvas state persists and the sidecar is invisible to the note list and recover`() {
        val s = store()
        val n = s.create("# One")!!
        val st = CanvasState(mapOf(n.id to card(n.id, 5f, 6f)), CanvasConfig(BoardBg.GRID), CanvasCamera(1f, 2f, 0.5f))
        s.saveCanvas(st)
        assertTrue(File(dir, ".canvas.json").isFile)
        val again = NoteStore(dir)
        assertEquals(st, again.loadCanvas())
        assertEquals(1, again.list().size)
        assertEquals(0, again.recover())
        assertEquals(listOf(n.id + ".md"), dir.listFiles()!!.filter { it.isFile && it.name.endsWith(".md") }.map { it.name })
    }

    @Test fun `a damaged sidecar is parked as bad and reads as an empty board`() {
        val s = store()
        File(dir, ".canvas.json").writeText("{ this is not json")
        assertEquals(CanvasState(), s.loadCanvas())
        assertFalse(File(dir, ".canvas.json").exists())
        assertTrue(File(dir, ".canvas.json.bad").exists())
        s.saveCanvas(CanvasState(mapOf("a" to card("a", 1f, 1f))))
        assertEquals(1, s.loadCanvas().cards.size)
    }

    @Test fun `a version 0 style file with only cards still loads (forward and backward tolerant)`() {
        File(dir, ".canvas.json").writeText("""{"cards":[{"id":"x","x":3,"y":4}]}""")
        val st = store().loadCanvas()
        assertEquals(3f, st.cards.getValue("x").x, 0f)
        assertEquals(CardStyle.POSTIT.w, st.cards.getValue("x").w, 0f)
        assertEquals(BoardBg.DARK, st.config.bg)
    }

    @Test fun `create can keep imported dates`() {
        val s = store()
        val n = s.create("# Old", createdAt = 1_600_000_000_000L, modifiedAt = 1_600_000_500_000L)!!
        assertEquals(1_600_000_000_000L, n.created)
        assertEquals(1_600_000_500_000L, n.modified)
        assertTrue(n.id.startsWith("20200913-"))
    }

    // ── reconcile ──

    @Test fun `reconcile places new notes oldest first and leaves placed ones where they are`() {
        val a = note("20261001-090000-a", "# A"); val b = note("20261001-100000-b", "# B"); val c = note("20261001-110000-c", "# C")
        val placed = CanvasState(mapOf(b.id to card(b.id, 500f, 500f, 5)))
        val (st, changed) = CanvasReconcile.apply(placed, listOf(c, b, a))
        assertTrue(changed)
        assertEquals(500f, st.cards.getValue(b.id).x, 0f)
        assertEquals(0f, st.cards.getValue(a.id).x, 0f)
        assertEquals(190f, st.cards.getValue(c.id).x, 0f)
        assertTrue(st.cards.getValue(a.id).z > 5)
        assertFalse(CanvasReconcile.apply(st, listOf(a, b, c)).second)
    }

    @Test fun `reconcile puts the newest unplaced note on the double-tapped spot`() {
        val a = note("20261001-090000-a", "# A"); val b = note("20261001-100000-b", "# B")
        val (st, _) = CanvasReconcile.apply(CanvasState(mapOf(a.id to card(a.id, 0f, 0f))), listOf(a, b), 700f to 300f)
        val cb = st.cards.getValue(b.id)
        assertEquals(700f, cb.centerX, 0.01f); assertEquals(300f, cb.centerY, 0.01f)
    }

    @Test fun `a card for a deleted note stays on file so Undo restores its place, and hidden notes are not re-placed`() {
        val a = note("20261001-090000-a", "# A")
        val hidden = CanvasState(mapOf(a.id to card(a.id, 7f, 7f).copy(hidden = true), "gone" to card("gone", 9f, 9f)))
        val (st, changed) = CanvasReconcile.apply(hidden, listOf(a))
        assertFalse(changed)
        assertTrue(st.cards.getValue(a.id).hidden)
        assertNotNull(st.cards["gone"])
    }

    // ── links ──

    @Test fun `links between cards come from wikilinks and shared tags`() {
        val a = note("20261001-090000-a", "# A\nsee [[B]] #x")
        val b = note("20261001-100000-b", "# B\n#x")
        val c = note("20261001-110000-c", "# C\n#x")
        val links = CanvasLinks.compute(listOf(a, b, c))
        assertTrue(links.any { it.kind == CanvasLink.Kind.LINK && it.a == a.id && it.b == b.id })
        assertTrue(links.any { it.kind == CanvasLink.Kind.TAG && it.a == b.id && it.b == c.id })
        assertFalse(links.any { it.kind == CanvasLink.Kind.TAG && it.a == a.id && it.b == b.id })   // already linked
    }
}
