package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideCommitTextTest {
    @Test fun `lead space after a letter or digit only`() {
        assertTrue(GlideCommitText.needsLeadSpace("he"))
        assertTrue(GlideCommitText.needsLeadSpace("a1"))
        assertFalse(GlideCommitText.needsLeadSpace("hi "))
        assertFalse(GlideCommitText.needsLeadSpace(""))
        assertFalse(GlideCommitText.needsLeadSpace("("))
    }

    @Test fun `trail space is skipped before whitespace or closing punctuation`() {
        assertTrue(GlideCommitText.needsTrailSpace(""))
        assertTrue(GlideCommitText.needsTrailSpace("x"))
        assertFalse(GlideCommitText.needsTrailSpace(" x"))
        assertFalse(GlideCommitText.needsTrailSpace("."))
        assertFalse(GlideCommitText.needsTrailSpace(")"))
        assertFalse(GlideCommitText.needsTrailSpace("\n"))
    }

    @Test fun `user rule goes first and the raw word stays as an alternative`() {
        val out = GlideCommitText.withUserRule(listOf("teh", "ten"), mapOf("teh" to "the")) { false }
        assertEquals(listOf("the", "teh", "ten"), out)
    }

    @Test fun `no rule, a shielded word or an identical fix leaves the list alone`() {
        val c = listOf("teh", "ten")
        assertEquals(c, GlideCommitText.withUserRule(c, emptyMap()) { false })
        assertEquals(c, GlideCommitText.withUserRule(c, mapOf("teh" to "the")) { it == "teh" })
        assertEquals(c, GlideCommitText.withUserRule(c, mapOf("teh" to "teh")) { false })
        assertEquals(emptyList<String>(), GlideCommitText.withUserRule(emptyList(), mapOf("a" to "b")) { false })
    }
}
