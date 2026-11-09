package xyz.mdhv.clackpad

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExtensionRegistryTest {
    private class CountingSource(var text: String?, var stamp: Long) : SnapshotSource {
        var stamps = 0; var reads = 0
        override fun stamp(): Long { stamps++; return stamp }
        override fun read(): String? { reads++; return text }
    }

    @Before @After fun reset() = ExtensionRegistry.resetForTest()

    private fun snapshotWith(vararg ids: Pair<String, org.json.JSONObject>, safe: Boolean = false): String {
        val arr = org.json.JSONArray()
        for ((id, m) in ids) arr.put(org.json.JSONObject().put("id", id).put("status", "fan-made").put("manifest", m)
            .put("config", org.json.JSONObject().put("vault", "V")).put("themes", org.json.JSONArray(listOf("""{"schema":"clackpad-theme/1"}"""))))
        return org.json.JSONObject().put("v", 1).put("safe", safe).put("ext", arr).toString()
    }

    @Test fun `with nothing installed the queries are free and share one empty list`() {
        val src = CountingSource(null, 0L)
        ExtensionRegistry.setSource(src)
        ExtensionRegistry.refreshIfChanged()
        val a = ExtensionRegistry.toolsTabs(); val b = ExtensionRegistry.toolsTabs()
        assertSame(a, b); assertSame(ExtensionRegistry.actions(), ExtensionRegistry.suggestionSurfaces().let { ExtensionRegistry.actions() })
        assertTrue(ExtensionRegistry.isEmpty())
        val reads0 = src.reads; val stamps0 = src.stamps
        repeat(10_000) { ExtensionRegistry.toolsTabs(); ExtensionRegistry.actions(); ExtensionRegistry.suggestionSurfaces(); ExtensionRegistry.themes(); ExtensionRegistry.tab("ext:x:y") }
        assertEquals("queries do no IO", reads0, src.reads); assertEquals(stamps0, src.stamps)
        assertEquals(0, src.reads)
    }

    @Test fun `allocation free when empty`() {
        ExtensionRegistry.setSource(CountingSource(null, 0L)); ExtensionRegistry.refreshIfChanged()
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val m = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        fun allocated(): Long = m.invoke(bean, Thread.currentThread().id) as Long
        repeat(2000) { ExtensionRegistry.toolsTabs() }   // warm up
        val before = allocated()
        repeat(100_000) { ExtensionRegistry.toolsTabs(); ExtensionRegistry.generation }
        val used = allocated() - before
        assertTrue("allocated $used bytes", used < 16_384)
    }

    @Test fun `a refresh with an unchanged stamp does not read or parse`() {
        val src = CountingSource(snapshotWith("com.example.full" to ExtTestKit.fullManifest()), 5L)
        ExtensionRegistry.setSource(src)
        ExtensionRegistry.refreshIfChanged(); ExtensionRegistry.refreshIfChanged(); ExtensionRegistry.refreshIfChanged()
        assertEquals(1, src.reads); assertEquals(3, src.stamps)
        val gen = ExtensionRegistry.generation
        src.stamp = 6L; ExtensionRegistry.refreshIfChanged()
        assertEquals(2, src.reads); assertTrue(ExtensionRegistry.generation != gen)
    }

    @Test fun `enabled contributions are exposed by kind`() {
        val src = CountingSource(snapshotWith("com.example.full" to ExtTestKit.fullManifest(), "com.example.min" to ExtTestKit.minimalManifest()), 1L)
        ExtensionRegistry.setSource(src); ExtensionRegistry.refreshIfChanged()
        assertEquals(2, ExtensionRegistry.toolsTabs().size)
        assertEquals("ext:com.example.full:t", ExtensionRegistry.toolsTabs()[0].navId)
        assertEquals(7, ExtensionRegistry.actions().size)
        assertEquals(1, ExtensionRegistry.suggestionSurfaces().size)
        assertEquals("frets", ExtensionRegistry.surfaceFor("frets")!!.spec.surface)
        assertNull(ExtensionRegistry.surfaceFor("keys"))
        assertEquals(2, ExtensionRegistry.themes().size)
        assertNotNull(ExtensionRegistry.tab("ext:com.example.min:t"))
        assertNotNull(ExtensionRegistry.action("com.example.full", "obs")); assertNull(ExtensionRegistry.action("com.example.full", "zzz"))
        assertEquals("V", ExtensionRegistry.live("com.example.full")!!.config["vault"])
    }

    @Test fun `an extension with quick actions and no tab gets a generated tab`() {
        val m = ExtTestKit.minimalManifest()
        m.getJSONObject("contributes").remove("toolsTab")
        m.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("quick", true).put("label", "Say hi")
        ExtensionRegistry.setSource(CountingSource(snapshotWith("com.example.min" to m), 1L)); ExtensionRegistry.refreshIfChanged()
        val t = ExtensionRegistry.toolsTabs().single()
        assertEquals("quick", t.tab.id); assertEquals("Say hi", (t.tab.ui[0] as UiNode.Button).label)
    }

    @Test fun `safe mode hides everything`() {
        ExtensionRegistry.setSource(CountingSource(snapshotWith("com.example.full" to ExtTestKit.fullManifest(), safe = true), 1L)); ExtensionRegistry.refreshIfChanged()
        assertTrue(ExtensionRegistry.toolsTabs().isEmpty()); assertTrue(ExtensionRegistry.safeMode)
    }

    @Test fun `a tampered snapshot cannot smuggle in what a manifest could not`() {
        val bad = ExtTestKit.fullManifest(); bad.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("type", "runShell")
        ExtensionRegistry.setSource(CountingSource(snapshotWith("com.example.full" to bad, "com.example.min" to ExtTestKit.minimalManifest()), 1L)); ExtensionRegistry.refreshIfChanged()
        assertEquals(listOf("com.example.min"), ExtensionRegistry.enabled().map { it.extId })
        ExtensionRegistry.setSource(CountingSource("{ torn json", 2L)); ExtensionRegistry.refreshIfChanged()
        assertTrue(ExtensionRegistry.isEmpty())
        // id in the snapshot must match the manifest's own id
        ExtensionRegistry.setSource(CountingSource(snapshotWith("com.other.x" to ExtTestKit.minimalManifest()), 3L)); ExtensionRegistry.refreshIfChanged()
        assertTrue(ExtensionRegistry.isEmpty())
    }

    @Test fun `file source stamps change when the file does`() {
        val f = File(ExtTestKit.tmp(), "snapshot.json")
        val s = FileSnapshotSource(f)
        assertEquals(0L, s.stamp()); assertNull(s.read())
        f.writeText("{}"); val a = s.stamp(); assertTrue(a != 0L)
        f.writeText("{ \"v\": 1 }"); assertTrue(s.stamp() != a)
        assertFalse(s.read().isNullOrEmpty())
    }
}
