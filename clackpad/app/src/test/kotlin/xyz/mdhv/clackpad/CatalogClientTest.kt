package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogClientTest {
    private val pkgBytes = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.min", "1.0.0", listOf("clipboard")))
    private val sha = sha256Hex(pkgBytes)

    private fun entry(id: String = "com.example.min", version: String = "1.0.0", sha: String = this.sha, status: String = "fan-made",
                      perms: List<String> = listOf("clipboard"), url: String = "https://example.com/min.cpx"): JSONObject =
        JSONObject().put("id", id).put("name", "Min").put("version", version).put("author", "A").put("description", "d")
            .put("permissions", JSONArray(perms)).put("package", url).put("sha256", sha).put("status", status).put("noncommercial", true)

    private fun catalog(vararg e: JSONObject) = JSONObject().put("schema", "clackpad-catalog/1").put("extensions", JSONArray(e.toList())).toString()

    private class FakeTransport(val routes: Map<String, TransportResult>) : ExtTransport {
        val requested = ArrayList<String>()
        override fun get(url: String, maxBytes: Int, onProgress: (Long) -> Unit): TransportResult {
            requested += url
            val r = routes[url] ?: TransportResult.Failure(TransportResult.Kind.HTTP, 404)
            if (r is TransportResult.Ok && r.bytes.size > maxBytes) return TransportResult.Failure(TransportResult.Kind.TOO_LARGE)
            return r
        }
    }

    @Test fun `parses a catalog and skips what it cannot use`() {
        val r = CatalogClient.parse(catalog(entry(), entry(id = "com.example.two", status = "official"),
            entry(id = "bad id"), entry(id = "com.example.three", perms = listOf("root")), entry(id = "com.example.four", url = "http://insecure.example/x.cpx"),
            entry(id = "com.example.five", sha = "abc"), entry(id = "com.example.six", status = "verified"), entry()), hostVersion = 100) as CatalogResult.Ok
        assertEquals(listOf("com.example.min", "com.example.two"), r.entries.map { it.id })
        assertEquals(6, r.skipped)                               // 5 bad + 1 duplicate id
        assertTrue(r.entries[0].noncommercial); assertEquals("official", r.entries[1].status)
    }

    @Test fun `entries that need a newer clackpad are skipped`() {
        val e = entry().put("minClackpad", 999)
        assertEquals(0, (CatalogClient.parse(catalog(e), 100) as CatalogResult.Ok).entries.size)
    }

    @Test fun `fetch skips entries that need a newer clackpad when hostVersion is supplied`() {
        val url = ExtensionStore.DEFAULT_CATALOG_URL
        val body = catalog(entry(), entry(id = "com.example.new").put("minClackpad", 999)).toByteArray()
        val c = CatalogClient(FakeTransport(mapOf(url to TransportResult.Ok(body))), hostVersion = 100)
        val r = c.fetch(url) as CatalogResult.Ok
        assertEquals(listOf("com.example.min"), r.entries.map { it.id })
    }

    @Test fun `not a catalog is unavailable not a crash`() {
        assertTrue(CatalogClient.parse("<html>404</html>") is CatalogResult.Unavailable)
        assertTrue(CatalogClient.parse("""{"schema":"clackpad-catalog/9","extensions":[]}""") is CatalogResult.Unavailable)
        assertTrue(CatalogClient.parse("""{"schema":"clackpad-catalog/1"}""") is CatalogResult.Unavailable)
        assertTrue(CatalogClient.parse("""{"schema":"clackpad-catalog/1","extensions":[]}""") is CatalogResult.Ok)
    }

    @Test fun `caps the number of entries`() {
        val many = (0 until 520).map { entry(id = "com.example.e$it") }.toTypedArray()
        val r = CatalogClient.parse(catalog(*many)) as CatalogResult.Ok
        assertEquals(500, r.entries.size); assertEquals(20, r.skipped)
    }

    @Test fun `fetch states`() {
        val url = ExtensionStore.DEFAULT_CATALOG_URL
        val ok = CatalogClient(FakeTransport(mapOf(url to TransportResult.Ok(catalog(entry()).toByteArray()))))
        assertTrue(ok.fetch(url) is CatalogResult.Ok)
        assertTrue(CatalogClient(FakeTransport(emptyMap())).fetch(url) is CatalogResult.Unavailable)           // 404
        assertTrue(CatalogClient(FakeTransport(mapOf(url to TransportResult.Ok("garbage".toByteArray())))).fetch(url) is CatalogResult.Unavailable)
        assertTrue(CatalogClient(FakeTransport(emptyMap()), isOnline = { false }).fetch(url) is CatalogResult.Offline)
        assertTrue(CatalogClient(FakeTransport(mapOf(url to TransportResult.Failure(TransportResult.Kind.NO_NETWORK))), isOnline = { true }).fetch(url) is CatalogResult.Unavailable)
        val t = FakeTransport(emptyMap())
        assertTrue(CatalogClient(t).fetch("http://insecure.example/index.json") is CatalogResult.Unavailable)
        assertTrue("an http source is never even requested", t.requested.isEmpty())
    }

    @Test fun `offline never touches the transport`() {
        val t = FakeTransport(emptyMap())
        CatalogClient(t, isOnline = { false }).fetch(ExtensionStore.DEFAULT_CATALOG_URL)
        assertTrue(t.requested.isEmpty())
    }

    @Test fun `download verifies sha256 before unpacking`() {
        val e = CatalogClient.parse(catalog(entry())).let { (it as CatalogResult.Ok).entries[0] }
        val good = CatalogClient(FakeTransport(mapOf(e.packageUrl to TransportResult.Ok(pkgBytes))))
        val ok = good.download(e) as DownloadResult.Ok
        assertEquals("com.example.min", ok.pkg.manifest.id); assertEquals(sha, ok.pkg.sha256)

        val tampered = pkgBytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertTrue(CatalogClient(FakeTransport(mapOf(e.packageUrl to TransportResult.Ok(tampered)))).download(e) is DownloadResult.HashMismatch)
        assertTrue(CatalogClient(FakeTransport(emptyMap())).download(e) is DownloadResult.Failed)
    }

    @Test fun `download refuses a package that is not its catalog entry`() {
        val other = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.other", "1.0.0", listOf("clipboard")))
        val e = (CatalogClient.parse(catalog(entry(sha = sha256Hex(other)))) as CatalogResult.Ok).entries[0]
        assertTrue(CatalogClient(FakeTransport(mapOf(e.packageUrl to TransportResult.Ok(other)))).download(e) is DownloadResult.EntryMismatch)
        // more permissions than the catalog advertised
        val greedy = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.min", "1.0.0", listOf("clipboard", "typed:read")))
        val g = (CatalogClient.parse(catalog(entry(sha = sha256Hex(greedy)))) as CatalogResult.Ok).entries[0]
        assertTrue(CatalogClient(FakeTransport(mapOf(g.packageUrl to TransportResult.Ok(greedy)))).download(g) is DownloadResult.EntryMismatch)
        // a different version
        val v2 = ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.min", "2.0.0", listOf("clipboard")))
        val d = (CatalogClient.parse(catalog(entry(sha = sha256Hex(v2)))) as CatalogResult.Ok).entries[0]
        assertTrue(CatalogClient(FakeTransport(mapOf(d.packageUrl to TransportResult.Ok(v2)))).download(d) is DownloadResult.EntryMismatch)
    }

    @Test fun `download rejects a hostile package even with a matching hash`() {
        val evil = ExtTestKit.packageBytes(extra = mapOf("classes.dex" to ByteArray(4)))
        val e = (CatalogClient.parse(catalog(entry(id = "com.example.full", sha = sha256Hex(evil)))) as CatalogResult.Ok).entries[0]
        assertTrue(CatalogClient(FakeTransport(mapOf(e.packageUrl to TransportResult.Ok(evil)))).download(e) is DownloadResult.Rejected)
    }

    @Test fun `package size cap is passed to the transport`() {
        var cap = 0
        val t = ExtTransport { _, max, _ -> cap = max; TransportResult.Failure(TransportResult.Kind.TOO_LARGE) }
        CatalogClient(t).downloadLink("https://example.com/x.cpx")
        assertEquals(5 * 1024 * 1024, cap)
    }

    @Test fun `link install is https only and shows no catalog`() {
        val c = CatalogClient(FakeTransport(mapOf("https://example.com/min.cpx" to TransportResult.Ok(pkgBytes))))
        assertTrue(c.downloadLink("https://example.com/min.cpx") is DownloadResult.Ok)
        assertTrue(c.downloadLink("http://example.com/min.cpx") is DownloadResult.Failed)
        assertTrue(c.downloadLink("ftp://example.com/min.cpx") is DownloadResult.Failed)
        assertTrue(c.downloadLink("https://user:pw@example.com/min.cpx") is DownloadResult.Failed)
        assertTrue(CatalogClient(FakeTransport(emptyMap()), isOnline = { false }).downloadLink("https://example.com/min.cpx") is DownloadResult.Failed)
    }

    @Test fun `official is only believed from the default source`() {
        assertEquals("official", CatalogClient.effectiveStatus(ExtensionStore.DEFAULT_CATALOG_URL, "official"))
        assertEquals("community", CatalogClient.effectiveStatus("https://elsewhere.example/index.json", "official"))
        assertEquals("fan-made", CatalogClient.effectiveStatus("https://elsewhere.example/index.json", "fan-made"))
    }

    @Test fun `version ordering`() {
        assertTrue(CatalogClient.isNewer("1.0.1", "1.0.0")); assertTrue(CatalogClient.isNewer("2.0.0", "1.9.9")); assertTrue(CatalogClient.isNewer("1.10.0", "1.9.0"))
        assertFalse(CatalogClient.isNewer("1.0.0", "1.0.0")); assertFalse(CatalogClient.isNewer("0.9.9", "1.0.0"))
        assertTrue(CatalogClient.isNewer("1.0.0", "1.0.0-beta.1")); assertFalse(CatalogClient.isNewer("1.0.0-beta.1", "1.0.0"))
    }

    @Test fun `http client rules`() {
        assertTrue(ExtensionHttp.parseHttps("https://example.com/a.cpx") != null)
        for (bad in listOf("http://example.com", "https://", "https://u:p@example.com", "file:///x", "https://a b.com", "javascript:1", "https://example.com/" + "x".repeat(2100)))
            assertTrue(bad, ExtensionHttp.parseHttps(bad) == null)
    }

    private fun parseOne(vararg extra: Pair<String, Any?>): CatalogEntry {
        val e = entry(); for ((k, v) in extra) e.put(k, v)
        return (CatalogClient.parse(catalog(e)) as CatalogResult.Ok).entries.single()
    }

    @Test fun `optional listing fields are parsed`() {
        val c = parseOne("category" to "typing", "tags" to JSONArray(listOf("suggestions", "frets")), "size" to 6893)
        assertEquals("typing", c.category); assertEquals(listOf("suggestions", "frets"), c.tags); assertEquals(6893, c.sizeBytes)
        for (cat in CatalogBrowse.CATEGORIES) assertEquals(cat, parseOne("category" to cat).category)
    }

    @Test fun `an old catalog without the new fields still works`() {
        val c = parseOne()
        assertEquals(null, c.category); assertEquals(emptyList<String>(), c.tags); assertEquals(null, c.sizeBytes); assertEquals(null, c.iconUrl)
    }

    @Test fun `bad optional fields are dropped, never a reason to skip the entry`() {
        assertEquals(null, parseOne("category" to "games").category)
        assertEquals(null, parseOne("category" to "Typing").category)
        assertEquals(null, parseOne("category" to 5).category)
        assertEquals(null, parseOne("size" to -1).sizeBytes)
        assertEquals(null, parseOne("size" to "6893").sizeBytes)
        assertEquals(null, parseOne("size" to 1.5).sizeBytes)
        assertEquals(null, parseOne("size" to 5_000_000_000L).sizeBytes)
        assertEquals(0, parseOne("size" to 0).sizeBytes)
        assertEquals(emptyList<String>(), parseOne("tags" to "notanarray").tags)
    }

    @Test fun `tags are capped at five, 24 characters, no control characters, duplicates dropped`() {
        val t = JSONArray(listOf("ok", "", "   ", "x".repeat(25), "bad\ntag", "tab\there", "Ok", 7, "a", "b", "c", "d", "e", "f"))
        assertEquals(listOf("ok", "a", "b", "c", "d"), parseOne("tags" to t).tags)
        assertEquals(listOf("x".repeat(24)), parseOne("tags" to JSONArray(listOf("x".repeat(24), "x".repeat(25)))).tags)
    }

    @Test fun `an icon url that is not https is dropped and the entry stays`() {
        assertEquals(null, parseOne("icon" to "http://example.com/i.png").iconUrl)
        assertEquals("https://example.com/i.png", parseOne("icon" to "https://example.com/i.png").iconUrl)
    }
}
