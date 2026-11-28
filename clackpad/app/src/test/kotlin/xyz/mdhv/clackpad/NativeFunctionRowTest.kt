package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coverage for the Android-free half of [NativeFunctionRow]: parsing the
 * "row_items"-shaped CSV, and keyboard.html's placeZone math (buildPortrait,
 * ~line 10698-10710) that decides which tokens survive around the trackpad
 * slot and which zone they land in.
 */
class NativeFunctionRowTest {

    // ── parseTokens ─────────────────────────────────────────────────────

    @Test
    fun `parses a plain csv`() {
        assertEquals(
            listOf("shift", "sym", "emoji", "tools", "pad", "clip", "punct", "ctrl", "alt"),
            NativeFunctionRow.parseTokens("shift,sym,emoji,tools,pad,clip,punct,ctrl,alt")
        )
    }

    @Test
    fun `trims whitespace and drops blank entries`() {
        assertEquals(
            listOf("shift", "pad", "alt"),
            NativeFunctionRow.parseTokens(" shift , , pad,alt ,")
        )
    }

    @Test
    fun `falls back to ROW_DEFAULT when null`() {
        assertEquals(NativeFunctionRow.ROW_DEFAULT.split(","), NativeFunctionRow.parseTokens(null))
    }

    @Test
    fun `falls back to ROW_DEFAULT when blank`() {
        assertEquals(NativeFunctionRow.ROW_DEFAULT.split(","), NativeFunctionRow.parseTokens(""))
    }

    @Test
    fun `falls back to ROW_DEFAULT when only blanks and commas`() {
        assertEquals(NativeFunctionRow.ROW_DEFAULT.split(","), NativeFunctionRow.parseTokens(" , , "))
    }

    // ── placeZones ──────────────────────────────────────────────────────

    @Test
    fun `no pad token puts everything in one zone, capped at 10`() {
        val items = listOf("shift", "sym", "emoji", "tools", "clip", "punct", "ctrl", "alt")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertFalse(hasPad)
        assertEquals(items, left)
        assertTrue(right.isEmpty())
    }

    @Test
    fun `more than 10 tokens with no pad are capped at 10`() {
        val items = (1..14).map { "t$it" }
        val (left, _, hasPad) = NativeFunctionRow.placeZones(items)
        assertFalse(hasPad)
        assertEquals(10, left.size)
        assertEquals(items.take(10), left)
    }

    @Test
    fun `ROW_DEFAULT splits four-and-two around the pad`() {
        val items = NativeFunctionRow.ROW_DEFAULT.split(",")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertTrue(hasPad)
        assertEquals(listOf("shift", "sym", "emoji", "tools"), left)
        assertEquals(listOf("clip", "punct", "ctrl", "alt"), right)
    }

    @Test
    fun `only the last 4 tokens before pad survive`() {
        val items = listOf("a", "b", "c", "d", "e", "f", "pad", "x")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertTrue(hasPad)
        assertEquals(listOf("c", "d", "e", "f"), left)
        assertEquals(listOf("x"), right)
    }

    @Test
    fun `only the first 4 tokens after pad survive`() {
        val items = listOf("a", "pad", "b", "c", "d", "e", "f")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertTrue(hasPad)
        assertEquals(listOf("a"), left)
        assertEquals(listOf("b", "c", "d", "e"), right)
    }

    @Test
    fun `pad as the very first token leaves the left zone empty`() {
        val items = listOf("pad", "a", "b")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertTrue(hasPad)
        assertTrue(left.isEmpty())
        assertEquals(listOf("a", "b"), right)
    }

    @Test
    fun `pad as the very last token leaves the right zone empty`() {
        val items = listOf("a", "b", "pad")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertTrue(hasPad)
        assertEquals(listOf("a", "b"), left)
        assertTrue(right.isEmpty())
    }

    @Test
    fun `pad alone leaves both zones empty`() {
        val (left, right, hasPad) = NativeFunctionRow.placeZones(listOf("pad"))
        assertTrue(hasPad)
        assertTrue(left.isEmpty())
        assertTrue(right.isEmpty())
    }

    @Test
    fun `blank tokens count toward the 4-per-side cap like any other token`() {
        val items = listOf("shift", "blank", "sym", "emoji", "tools", "pad")
        val (left, right, hasPad) = NativeFunctionRow.placeZones(items)
        assertTrue(hasPad)
        assertEquals(listOf("blank", "sym", "emoji", "tools"), left)
        assertTrue(right.isEmpty())
    }
}
