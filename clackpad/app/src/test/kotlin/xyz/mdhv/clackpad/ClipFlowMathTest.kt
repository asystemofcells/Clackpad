package xyz.mdhv.clackpad

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for [ClipFlowMath] — the Android-free logic behind
 * [ToolsTabClip]'s native port of `renderClipTab()`. The data-shaping
 * values are pinned against a REAL run of `scripts/tools_panel_ref.mjs
 * --tab clip`; the coverflow geometry is pinned against the user's edited
 * reference (refs/ref_clip.png, 1216 px wide: 1 du = 0.7428 px), which
 * supersedes that run's card sizes and spacing.
 */
class ClipFlowMathTest {

    private val flowWidth = 1637f // KBW, the reference renderer's viewport width
    private val bodyHeight = 527f // measured .cpclip-body / .cpclip-flow height at the reference's default portrait geometry

    // ── centerPad / PITCH ───────────────────────────────────────────────

    @Test
    fun `PITCH and SIDE_PITCH match the edited reference's card spacing`() {
        // refs/ref_clip.png (1 du = 0.7428 px): the immediate neighbours'
        // centres sit ~250 px from the centred card's, the next ones ~396 px.
        assertEquals(337f, ClipFlowMath.PITCH, 0.01f)
        assertEquals(196f, ClipFlowMath.SIDE_PITCH, 0.01f)
        assertEquals(250f, ClipFlowMath.PITCH * 0.7428f, 1f)
        assertEquals(396f, (ClipFlowMath.PITCH + ClipFlowMath.SIDE_PITCH) * 0.7428f, 1f)
    }

    @Test
    fun `the centred card overlaps its immediate neighbour, as in the reference`() {
        // Replaces round-12/item4's no-overlap CARD_GAP spacing: the newest
        // reference tucks each neighbour under the centred card.
        val neighbourW = ClipFlowMath.CARD_W * ClipFlowMath.FLOW_FALLOFF
        val overlap = ClipFlowMath.CARD_W / 2f + neighbourW / 2f - ClipFlowMath.PITCH
        assertEquals(268.4f, overlap, 0.5f) // ~199 px in the reference
    }

    @Test
    fun `cardOffset is linear out to the neighbours, then steps by SIDE_PITCH, and is continuous`() {
        assertEquals(0f, ClipFlowMath.cardOffset(0f), 0.001f)
        assertEquals(168.5f, ClipFlowMath.cardOffset(0.5f), 0.001f)
        assertEquals(ClipFlowMath.PITCH, ClipFlowMath.cardOffset(1f), 0.001f)
        assertEquals(-ClipFlowMath.PITCH, ClipFlowMath.cardOffset(-1f), 0.001f)
        assertEquals(533f, ClipFlowMath.cardOffset(2f), 0.001f)
        assertEquals(-729f, ClipFlowMath.cardOffset(-3f), 0.001f)
        // No jump either side of the knee, so a drag never makes a card hop.
        assertEquals(ClipFlowMath.PITCH, ClipFlowMath.cardOffset(0.999f), 0.5f)
        assertEquals(ClipFlowMath.PITCH, ClipFlowMath.cardOffset(1.001f), 0.5f)
    }

    @Test
    fun `centerPad at the reference 1637-wide viewport is 650`() {
        // Math.max(24, Math.round((1637-337)/2)) = 650.
        assertEquals(650f, ClipFlowMath.centerPad(flowWidth), 0.001f)
    }

    @Test
    fun `centerPad never drops below its 24-unit floor on a narrow flow`() {
        assertEquals(24f, ClipFlowMath.centerPad(100f), 0.001f)
    }

    // ── classifyClip — same regex order as the JS ──────────────────────

    @Test
    fun `classifyClip matches the JS category order`() {
        assertEquals("link", ClipFlowMath.classifyClip("https://example.com/reset-password?token=abc123"))
        assertEquals("link", ClipFlowMath.classifyClip("www.example.com/foo"))
        assertEquals("number", ClipFlowMath.classifyClip("4111 1111 1111 1111")) // digits+spaces, no @ or scheme
        assertEquals("email", ClipFlowMath.classifyClip("jane.doe@example.com"))
        assertEquals(
            "text",
            ClipFlowMath.classifyClip("Remember to pick up milk on the way home from work today."),
        )
        assertEquals("number", ClipFlowMath.classifyClip("555-123-4567"))
        assertEquals("text", ClipFlowMath.classifyClip(""))
        assertEquals("text", ClipFlowMath.classifyClip("   "))
    }

    // ── parseClipHistory — tolerant of malformed entries ───────────────

    @Test
    fun `parseClipHistory reads the exact ToolsHost clipHistory shape`() {
        val json = """[{"id":"c1","text":"hi","at":123,"sensitive":true,"pinned":false}]"""
        val clips = ClipFlowMath.parseClipHistory(json)
        assertEquals(1, clips.size)
        val c = clips[0]
        assertEquals("c1", c.id)
        assertEquals("hi", c.text)
        assertEquals(123L, c.at)
        assertTrue(c.sensitive)
        assertFalse(c.pinned)
    }

    @Test
    fun `parseClipHistory skips malformed entries instead of crashing`() {
        val json = """["a string entry",{"id":"c1"},{"id":"c2","text":42},{"id":"c3","text":"ok"}]"""
        val clips = ClipFlowMath.parseClipHistory(json)
        assertEquals(1, clips.size)
        assertEquals("c3", clips[0].id)
    }

    @Test
    fun `parseClipHistory on unparseable JSON returns empty, not a crash`() {
        assertTrue(ClipFlowMath.parseClipHistory("not json").isEmpty())
        assertTrue(ClipFlowMath.parseClipHistory("").isEmpty())
    }

    // ── sortPinnedFirst — stable, pinned to the top ────────────────────

    @Test
    fun `sortPinnedFirst floats pinned items up without reordering the rest`() {
        val a = ClipFlowMath.ClipItem("a", "aaa", 3, false, false)
        val b = ClipFlowMath.ClipItem("b", "bbb", 2, false, true)
        val c = ClipFlowMath.ClipItem("c", "ccc", 1, false, false)
        val sorted = ClipFlowMath.sortPinnedFirst(listOf(a, b, c))
        assertEquals(listOf("b", "a", "c"), sorted.map { it.id })
    }

    // ── filterByCategory / filterBySearch ──────────────────────────────

    private val fiveSamples = listOf(
        ClipFlowMath.ClipItem("c1", "https://example.com/reset-password?token=abc123", 5000, false, true),
        ClipFlowMath.ClipItem("c2", "4111 1111 1111 1111", 4000, true, false),
        ClipFlowMath.ClipItem("c3", "jane.doe@example.com", 3000, false, false),
        ClipFlowMath.ClipItem("c4", "Remember to pick up milk on the way home from work today.", 2000, false, false),
        ClipFlowMath.ClipItem("c5", "555-123-4567", 1000, false, false),
    )

    @Test
    fun `filterByCategory all is a no-op`() {
        assertEquals(fiveSamples, ClipFlowMath.filterByCategory(fiveSamples, "all"))
    }

    @Test
    fun `filterByCategory narrows to the matching category`() {
        assertEquals(listOf("c1"), ClipFlowMath.filterByCategory(fiveSamples, "link").map { it.id })
        assertEquals(listOf("c2", "c5"), ClipFlowMath.filterByCategory(fiveSamples, "number").map { it.id })
        assertEquals(listOf("c3"), ClipFlowMath.filterByCategory(fiveSamples, "email").map { it.id })
        assertEquals(listOf("c4"), ClipFlowMath.filterByCategory(fiveSamples, "text").map { it.id })
    }

    @Test
    fun `filterBySearch is a case-insensitive substring match`() {
        assertEquals(listOf("c3"), ClipFlowMath.filterBySearch(fiveSamples, "JANE").map { it.id })
        assertEquals(listOf("c1", "c4"), ClipFlowMath.filterBySearch(fiveSamples, "e").map { it.id }.filter { it == "c1" || it == "c4" })
        assertTrue(ClipFlowMath.filterBySearch(fiveSamples, "nomatch").isEmpty())
        assertEquals(fiveSamples, ClipFlowMath.filterBySearch(fiveSamples, ""))
    }

    // ── SAMPLES / search keys — content parity ─────────────────────────

    @Test
    fun `SAMPLES has the five fixed onboarding cards`() {
        assertEquals(5, ClipFlowMath.SAMPLES.size)
        assertEquals("How it works", ClipFlowMath.SAMPLES[0].first)
        assertEquals("Find fast", ClipFlowMath.SAMPLES.last().first)
    }

    @Test
    fun `every help card has a short tip for a body too short to hold it whole`() {
        assertEquals(ClipFlowMath.SAMPLES.map { it.first }.toSet(), ClipFlowMath.SAMPLES_COMPACT.keys)
        for ((header, tip) in ClipFlowMath.SAMPLES) {
            val compact = ClipFlowMath.SAMPLES_COMPACT.getValue(header)
            assertTrue("$header: the short tip (${compact.length} chars) is not shorter than the full one (${tip.length})", compact.length < tip.length)
            assertTrue("$header: the short tip must be short enough for three lines (${compact.length} chars)", compact.length <= 56)
        }
    }

    // round-7/item4 — `CLIP_SEARCH_KEYS is a-z then 0-9, 36 keys` deleted
    // along with `ClipFlowMath.CLIP_SEARCH_KEYS` itself: every mini keyboard
    // that vocabulary served now hands off to the real keyboard instead
    // (see [KeyboardSearchKind]'s own doc).

    // ── looping / render-count / start index ───────────────────────────

    @Test
    fun `a single item never loops`() {
        assertFalse(ClipFlowMath.shouldLoop(1))
        assertEquals(1, ClipFlowMath.renderCount(1))
        assertEquals(0, ClipFlowMath.startIndex(1))
    }

    @Test
    fun `five items loop as three copies, starting on the middle copy`() {
        assertTrue(ClipFlowMath.shouldLoop(5))
        assertEquals(15, ClipFlowMath.renderCount(5))
        assertEquals(5, ClipFlowMath.startIndex(5))
    }

    // ── coverflow magnitudes ────────────────────────────────────────────

    @Test
    fun `at rest, five clips gives the reference's card sequence`() {
        // 15 flat cards (3 copies of 5), centred on flat index 5 — the middle
        // copy's first item. Sizes step by FLOW_FALLOFF per slot (the
        // reference's 433 -> 382 -> 340 px card heights) and every card is
        // opaque, since they overlap.
        val setLen = 5
        val total = ClipFlowMath.renderCount(setLen) // 15
        val start = ClipFlowMath.startIndex(setLen) // 5
        val frames = ClipFlowMath.cardFramesAtRest(total, flowWidth, bodyHeight, start)

        assertEquals(15, frames.size)
        val center = frames[5]
        assertTrue(center.isCenter)
        assertEquals(818.5f, center.centerX, 0.5f) // flowWidth/2
        assertEquals(642f, center.width, 0.5f)
        assertEquals(464f, center.height, 1f) // round(0.88*527)

        for (i in intArrayOf(4, 6)) {
            assertEquals(569f, frames[i].width, 1f)
            assertEquals(411f, frames[i].height, 1f)
            assertFalse(frames[i].isCenter)
        }
        for (i in intArrayOf(3, 7)) assertEquals(504f, frames[i].width, 1f)
        for (i in intArrayOf(2, 8)) assertEquals(446.5f, frames[i].width, 1f)
        // Nine slots out (flat index 14) the scale hits FLOW_MINSCALE.
        assertEquals(218f, frames[14].width, 1f) // 642*0.34
        // Five cards show: the centred one and two each side; the rest are
        // faded right out.
        for (i in 0 until 15) {
            assertEquals("opacity of flat card $i", if (i in 3..7) 1f else 0f, frames[i].opacity, 0.001f)
        }

        // Centres: PITCH to each neighbour, then SIDE_PITCH per card beyond.
        assertEquals(ClipFlowMath.PITCH, frames[6].centerX - frames[5].centerX, 0.5f)
        assertEquals(ClipFlowMath.PITCH, frames[5].centerX - frames[4].centerX, 0.5f)
        assertEquals(ClipFlowMath.SIDE_PITCH, frames[7].centerX - frames[6].centerX, 0.5f)
        assertEquals(ClipFlowMath.SIDE_PITCH, frames[4].centerX - frames[3].centerX, 0.5f)
    }

    @Test
    fun `the backmost card fades in over one slot instead of popping in`() {
        // Half a slot into a drag, the card 2.5 slots out is half faded.
        val rest = ClipFlowMath.scrollLeftForCenteredIndex(5, flowWidth)
        val frames = ClipFlowMath.computeCardFrames(15, flowWidth, bodyHeight, rest + ClipFlowMath.PITCH / 2f)
        assertEquals(2.5f, frames[3].distance, 0.001f)
        assertEquals(0.5f, frames[3].opacity, 0.001f)
        assertEquals(2.5f, frames[8].distance, 0.001f)
        assertEquals(0.5f, frames[8].opacity, 0.001f)
    }

    @Test
    fun `mid-drag the cards move continuously and the centred one tracks the finger 1 to 1`() {
        val rest = ClipFlowMath.scrollLeftForCenteredIndex(5, flowWidth)
        val a = ClipFlowMath.computeCardFrames(15, flowWidth, bodyHeight, rest + 100f)
        val b = ClipFlowMath.computeCardFrames(15, flowWidth, bodyHeight, rest + 101f)
        assertEquals(flowWidth / 2f - 100f, a[5].centerX, 0.01f)
        for (i in 0 until 15) {
            assertTrue("card $i jumped", abs(a[i].centerX - b[i].centerX) < 1.5f)
        }
    }

    @Test
    fun `scrollLeftForCenteredIndex round-trips through computeCardFrames`() {
        val idx = 7
        val scrollLeft = ClipFlowMath.scrollLeftForCenteredIndex(idx, flowWidth)
        val frames = ClipFlowMath.computeCardFrames(15, flowWidth, bodyHeight, scrollLeft)
        assertTrue(frames[idx].isCenter)
        assertEquals(flowWidth / 2f, frames[idx].centerX, 0.01f)
    }

    // ── looping wrap ─────────────────────────────────────────────────────

    @Test
    fun `wrappedScrollLeft is a no-op while centred inside the middle copy`() {
        val setLen = 5
        val scrollLeft = ClipFlowMath.scrollLeftForCenteredIndex(ClipFlowMath.startIndex(setLen), flowWidth)
        assertEquals(scrollLeft, ClipFlowMath.wrappedScrollLeft(scrollLeft, flowWidth, setLen), 0.01f)
    }

    @Test
    fun `wrappedScrollLeft jumps back exactly one copy once centred past the middle copy`() {
        val setLen = 5
        // Centre on flat index 12 (within the THIRD copy, well past midEnd).
        val scrollLeft = ClipFlowMath.scrollLeftForCenteredIndex(12, flowWidth)
        val wrapped = ClipFlowMath.wrappedScrollLeft(scrollLeft, flowWidth, setLen)
        val oneSet = setLen * ClipFlowMath.PITCH
        assertEquals(scrollLeft - oneSet, wrapped, 0.01f)
        // The wrapped position is centred on flat index 7 — the same visual
        // card (index 12 mod 5 == index 7 mod 5 == 2, the same underlying item).
        assertEquals(ClipFlowMath.scrollLeftForCenteredIndex(7, flowWidth), wrapped, 0.01f)
    }

    @Test
    fun `wrappedScrollLeft never wraps a non-looping single-item flow`() {
        val scrollLeft = 12345f
        assertEquals(scrollLeft, ClipFlowMath.wrappedScrollLeft(scrollLeft, flowWidth, 1), 0.01f)
    }
}
