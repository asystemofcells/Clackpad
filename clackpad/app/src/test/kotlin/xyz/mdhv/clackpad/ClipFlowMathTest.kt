package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for [ClipFlowMath] — the Android-free logic behind
 * [ToolsTabClip]'s native port of `renderClipTab()`. Several values below
 * are pinned against a REAL run of `scripts/tools_panel_ref.mjs --tab clip`
 * (five sample clips — one pinned, one sensitive/masked — at the reference
 * renderer's fixed 1637-wide, scale=1 viewport; see that script's own
 * `CLIP_SAMPLES` const, which matches [ToolsTabClipRenderTest]'s fixture),
 * not just re-derived from reading the JS — e.g. the exact card
 * width/height/opacity sequence in `at rest, five clips` below is the
 * literal `tab_clip.json` dump from that run.
 */
class ClipFlowMathTest {

    private val flowWidth = 1637f // KBW, the reference renderer's viewport width
    private val bodyHeight = 527f // measured .cpclip-body / .cpclip-flow height at the reference's default portrait geometry

    // ── centerPad / PITCH ───────────────────────────────────────────────

    @Test
    fun `PITCH is 503_05 design units — no-overlap formula, round-12 item4`() {
        // CARD_W/2 + (CARD_W*FLOW_FALLOFF)/2 + CARD_GAP
        // = 286.5 + 200.55 + 16 = 503.05 — see PITCH's own doc for why this
        // specific pair (the centred card's full half-width + its immediate
        // neighbour's shrunk half-width) is the one that sizes PITCH for
        // every pair at once.
        assertEquals(503.05f, ClipFlowMath.PITCH, 0.01f)
    }

    @Test
    fun `the centred card and its immediate neighbour never overlap, by exactly CARD_GAP`() {
        // The worst case (largest combined half-width of any adjacent
        // pair) is the centred card (scale 1) against its immediate
        // neighbour (scale FLOW_FALLOFF) — PITCH is sized so this exact
        // pair clears by CARD_GAP, which then guarantees at least that
        // much clearance for every pair farther out too (PITCH's own doc).
        val neighbourW = ClipFlowMath.CARD_W * ClipFlowMath.FLOW_FALLOFF
        val halfWidthSum = ClipFlowMath.CARD_W / 2f + neighbourW / 2f
        val gap = ClipFlowMath.PITCH - halfWidthSum
        assertEquals(ClipFlowMath.CARD_GAP, gap, 0.01f)
    }

    @Test
    fun `centerPad at the reference 1637-wide viewport is 567`() {
        // Math.max(24, Math.round((1637-503.05)/2)) = Math.round(566.975) = 567
        // — matches tab_clip.json's pinned-card centre landing at exactly
        // flowWidth/2 (see the "at rest" tests below).
        assertEquals(567f, ClipFlowMath.centerPad(flowWidth), 0.001f)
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

    // ── coverflow magnitudes — pinned against the real browser render ──

    @Test
    fun `at rest, five clips reproduces the reference render's card sequence exactly`() {
        // scripts/tools_panel_ref.mjs --tab clip, tab_clip.json: 15 flat
        // cards (3 copies of 5), centred (isCenter/opacity 1/scale 1) on
        // flat index 5 — the middle copy's first item. Measured cx/w/h for
        // flat indices 0..10 (centred ± up to 5 pitches):
        val setLen = 5
        val total = ClipFlowMath.renderCount(setLen) // 15
        val start = ClipFlowMath.startIndex(setLen) // 5
        val frames = ClipFlowMath.cardFramesAtRest(total, flowWidth, bodyHeight, start)

        assertEquals(15, frames.size)
        val center = frames[5]
        assertTrue(center.isCenter)
        assertEquals(818.5f, center.centerX, 0.5f) // flowWidth/2
        assertEquals(573f, center.width, 0.5f)
        assertEquals(464f, center.height, 1f) // round(0.88*527)
        assertEquals(1f, center.opacity, 0.001f)

        // Immediate neighbour (flat index 4 / 6): 0.70x scale, 0.905 opacity.
        for (i in intArrayOf(4, 6)) {
            assertEquals(401f, frames[i].width, 1f)
            assertEquals(325f, frames[i].height, 1f)
            assertEquals(0.905f, frames[i].opacity, 0.001f)
            assertFalse(frames[i].isCenter)
        }
        // Two pitches out (flat index 3 / 7): 0.49x scale, 0.81 opacity.
        for (i in intArrayOf(3, 7)) {
            assertEquals(281f, frames[i].width, 1f)
            assertEquals(0.81f, frames[i].opacity, 0.001f)
        }
        // Three pitches out (flat index 2 / 8): 0.343x scale, 0.715 opacity.
        for (i in intArrayOf(2, 8)) {
            assertEquals(197f, frames[i].width, 1f)
            assertEquals(0.715f, frames[i].opacity, 0.001f)
        }
        // Four+ pitches out: both scale and opacity hit their floors
        // (FLOW_MINSCALE=0.34, opacity 0.62) — flat indices 0,1,9,10.
        for (i in intArrayOf(0, 1, 9, 10)) {
            assertEquals(195f, frames[i].width, 1f) // 573*0.34, rounded
            assertEquals(0.62f, frames[i].opacity, 0.001f)
        }

        // Consecutive card centres are exactly one PITCH (445) apart.
        assertEquals(ClipFlowMath.PITCH, frames[6].centerX - frames[5].centerX, 0.5f)
        assertEquals(ClipFlowMath.PITCH, frames[5].centerX - frames[4].centerX, 0.5f)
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
