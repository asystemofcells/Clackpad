package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Jotpad's text grammar ([NoteText]) and on-disk shape ([NoteFormat]): plain JVM. */
class NoteTextTest {

    // ── title ──────────────────────────────────────────────────────────────
    @Test fun `title is the first line with real text`() {
        assertEquals("Buy milk", NoteText.title("Buy milk\nand eggs"))
        assertEquals("Buy milk", NoteText.title("\n\n  Buy milk  \nlater"))
    }

    @Test fun `title drops a markdown heading marker`() {
        assertEquals("Plan", NoteText.title("# Plan\nbody"))
        assertEquals("Plan", NoteText.title("### Plan"))
    }

    @Test fun `a hash glued to a word is a tag not a heading so it stays in the title`() {
        assertEquals("#idea buy milk", NoteText.title("#idea buy milk"))
    }

    @Test fun `blank and hash-only notes have no title`() {
        assertEquals("", NoteText.title(""))
        assertEquals("", NoteText.title("   \n\n"))
        assertEquals("", NoteText.title("###\n"))
    }

    @Test fun `a long title is capped`() {
        val t = NoteText.title("x".repeat(500))
        assertEquals(NoteText.TITLE_MAX, t.length)
    }

    @Test fun `titleKey ignores case and whitespace runs`() {
        assertEquals(NoteText.titleKey("My   Idea "), NoteText.titleKey("my idea"))
    }

    // ── links ──────────────────────────────────────────────────────────────
    @Test fun `wiki links are found in order and de-duplicated by key`() {
        val l = NoteText.links("see [[Alpha]] and [[beta]] and again [[ALPHA ]]")
        assertEquals(listOf("Alpha", "beta"), l)
    }

    @Test fun `an alias is ignored and the target kept`() {
        assertEquals(listOf("Alpha"), NoteText.links("[[Alpha|the first one]]"))
    }

    @Test fun `empty or malformed links are not links`() {
        assertTrue(NoteText.links("[[]] [[ ]] [single] [[unclosed").isEmpty())
        assertTrue(NoteText.links("[[a\nb]]").isEmpty())
    }

    @Test fun `unicode link targets`() {
        assertEquals(listOf("日本語のノート", "Café Münster"), NoteText.links("[[日本語のノート]] x [[Café Münster]]"))
    }

    @Test fun `links inside code are ignored`() {
        val body = "real [[A]]\n```\n[[Fenced]]\n```\nand `[[Inline]]` done"
        assertEquals(listOf("A"), NoteText.links(body))
    }

    // ── tags ───────────────────────────────────────────────────────────────
    @Test fun `tags are lower-cased and de-duplicated`() {
        assertEquals(listOf("idea", "to-do"), NoteText.tags("#Idea and #to-do and #IDEA"))
    }

    @Test fun `unicode tags`() {
        assertEquals(listOf("café", "日本語", "naïve_tag"), NoteText.tags("#café #日本語 (#naïve_tag)"))
    }

    @Test fun `things that look like a tag but are not`() {
        assertTrue(NoteText.tags("C# and F# are languages").isEmpty())
        assertTrue(NoteText.tags("see https://example.com/page#anchor ok").isEmpty())
        assertTrue(NoteText.tags("issue #123 and #2024").isEmpty())      // numbers only
        assertTrue(NoteText.tags("# Heading with a space").isEmpty())
        assertTrue(NoteText.tags("price: 5#").isEmpty())
    }

    @Test fun `a tag after an opening bracket or quote counts`() {
        assertEquals(listOf("a", "b", "c"), NoteText.tags("(#a) \"#b\" [#c]"))
    }

    @Test fun `tags inside a link or in code are not tags`() {
        assertTrue(NoteText.tags("[[Title #notatag]]").isEmpty())
        assertEquals(listOf("real"), NoteText.tags("#real\n```\n#fenced\n```\n`#inline`"))
    }

    @Test fun `an overlong tag is ignored`() {
        assertTrue(NoteText.tags("#" + "a".repeat(NoteText.TAG_MAX + 1)).isEmpty())
    }

    // ── snippet ────────────────────────────────────────────────────────────
    @Test fun `snippet is the text after the title flattened`() {
        assertEquals("line two line three", NoteText.snippet("Title\nline two\n\nline three"))
        assertEquals("", NoteText.snippet("Title only"))
    }

    @Test fun `snippet is capped with an ellipsis`() {
        val s = NoteText.snippet("T\n" + "word ".repeat(100), 40)
        assertTrue(s.endsWith("…"))
        assertTrue(s.length <= 41)
    }

    // ── marks (editor highlighting) ────────────────────────────────────────
    @Test fun `marks locate links and tags`() {
        val text = "go [[Alpha]] and #beta"
        val m = NoteText.marks(text)
        assertEquals(2, m.size)
        assertEquals("[[Alpha]]", text.substring(m[0].start, m[0].end)); assertTrue(m[0].isLink)
        assertEquals("#beta", text.substring(m[1].start, m[1].end)); assertTrue(!m[1].isLink)
    }

    // ── file format ────────────────────────────────────────────────────────
    @Test fun `a bare note has no front matter`() {
        assertEquals("hello", NoteFormat.serialize("hello", emptyMap()))
        val (meta, body) = NoteFormat.parse("hello")
        assertTrue(meta.isEmpty()); assertEquals("hello", body)
    }

    @Test fun `meta round-trips and the body is returned untouched`() {
        val meta = mapOf("title" to "ideas.md", "source" to "content://x/y%20z", "from" to "20260101-000000-a")
        val text = NoteFormat.serialize("# Body\n\ntext", meta)
        assertTrue(text.startsWith("---\n"))
        val (m2, b2) = NoteFormat.parse(text)
        assertEquals(meta, m2); assertEquals("# Body\n\ntext", b2)
    }

    @Test fun `unknown yaml keys mean the file is not ours so nothing is stripped`() {
        val jekyll = "---\nlayout: post\ntitle: Hi\n---\n\nbody"
        val (meta, body) = NoteFormat.parse(jekyll)
        assertTrue(meta.isEmpty()); assertEquals(jekyll, body)
    }

    @Test fun `a body that itself starts with a fence survives a round trip`() {
        val body = "---\ntitle: mine\n---\n\ntext"
        val (meta, back) = NoteFormat.parse(NoteFormat.serialize(body, emptyMap()))
        assertTrue(meta.isEmpty()); assertEquals(body, back)
    }

    @Test fun `parse tolerates a BOM and CRLF`() {
        val (meta, body) = NoteFormat.parse("﻿---\r\ntitle: a.md\r\n---\r\n\r\nx")
        assertEquals("a.md", meta["title"]); assertEquals("x", body)
    }

    @Test fun `meta values cannot smuggle a newline`() {
        val text = NoteFormat.serialize("b", mapOf("source" to "a\nb: c"))
        val (meta, _) = NoteFormat.parse(text)
        assertEquals("a b: c", meta["source"])
    }

    @Test fun `ids are utc timestamp plus slug and parse back`() {
        val ms = 1_792_000_000_000L
        val id = NoteFormat.idFor(ms, "# Hello, World!\nx")
        assertTrue(id, Regex("\\d{8}-\\d{6}-hello-world").matches(id))
        assertEquals(ms / 1000, NoteFormat.createdFromId(id)!! / 1000)
        assertNull(NoteFormat.createdFromId("not-a-note"))
    }

    @Test fun `slug keeps unicode letters and falls back to note`() {
        assertEquals("café-münster", NoteFormat.slug("Café Münster"))
        assertEquals("note", NoteFormat.slug("!!!"))
        assertTrue(NoteFormat.slug("x".repeat(200)).length <= 40)
    }

    // ── scale ──────────────────────────────────────────────────────────────
    @Test fun `a two megabyte note is parsed quickly in every shape`() {
        val shapes = listOf(
            "x".repeat(2_000_000),                                             // one endless line
            "word #tag [[Link]] and `code` text\n".repeat(60_000),            // many tags and links
            "\n".repeat(2_000_000),                                           // only newlines
            "[[".repeat(500_000),                                              // unclosed link openers
            "#".repeat(1_000_000),                                             // hash soup
        )
        for (body in shapes) {
            val t0 = System.nanoTime()
            NoteText.title(body); NoteText.tags(body); NoteText.links(body); NoteText.snippet(body)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("a ${body.length}-char note took $ms ms", ms < 5_000)
        }
    }
}
