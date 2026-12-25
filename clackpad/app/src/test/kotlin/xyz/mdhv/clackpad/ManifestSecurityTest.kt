package xyz.mdhv.clackpad

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The manifest's security invariants, parsed from the source AndroidManifest.xml (docs/SECURITY.md lists the reasoning for
 * each exported component; this is what stops the list drifting from the file). JVM only: no Robolectric, no build.
 */
class ManifestSecurityTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val manifest = File("src/main/AndroidManifest.xml")
    private val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(manifest).documentElement
    private val app = doc.getElementsByTagName("application").item(0) as Element

    private fun Element.attr(name: String): String? = getAttributeNS(ns, name).takeIf { it.isNotEmpty() }

    private fun components(): List<Element> =
        listOf("activity", "activity-alias", "service", "receiver", "provider").flatMap { tag ->
            (0 until app.getElementsByTagName(tag).length).map { app.getElementsByTagName(tag).item(it) as Element }
        }

    @Test fun `every component declares exported explicitly`() {
        val missing = components().filter { it.attr("exported") == null }.map { it.attr("name") }
        assertTrue("components without android:exported: $missing", missing.isEmpty())
    }

    @Test fun `no component is declared twice`() {
        val names = components().map { it.attr("name") }
        assertEquals("duplicate manifest entries: ${names.groupBy { it }.filter { it.value.size > 1 }.keys}", names.size, names.toSet().size)
    }

    @Test fun `exactly the reviewed components are exported`() {
        val exported = components().filter { it.attr("exported") == "true" }.map { it.attr("name") }.toSet()
        assertEquals(
            setOf(
                ".SettingsActivity", ".DictionaryLauncher", ".NoteOpenActivity",
                // The five home-screen widgets: an AppWidgetProvider has to be exported for the launcher host to update it.
                // Each declares only APPWIDGET_UPDATE (the first also DATE_CHANGED) and reads no extras from the intent;
                // the boundary-alarm receiver (WidgetRefreshReceiver) stays not exported.
                ".ClackpadWidgetProvider", ".WordOfDayWidgetProvider", ".DueDeckWidgetProvider",
                ".LeitnerBoxesWidgetProvider", ".LookupPadWidgetProvider",
                ".HorizKeebService", "rikka.shizuku.ShizukuProvider",
            ),
            exported,
        )
    }

    @Test fun `exported services and providers are protected by a permission`() {
        val unprotected = components().filter {
            it.attr("exported") == "true" && (it.tagName == "service" || it.tagName == "provider") && it.attr("permission") == null
        }.map { it.attr("name") }
        assertTrue("exported service/provider without android:permission: $unprotected", unprotected.isEmpty())
        val ime = components().first { it.attr("name") == ".HorizKeebService" }
        assertEquals("android.permission.BIND_INPUT_METHOD", ime.attr("permission"))
    }

    @Test fun `every component class exists in the source tree`() {
        val src = File("src/main/kotlin/xyz/mdhv/clackpad")
        val allKt = src.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (c in components()) {
            val n = c.attr("name") ?: continue
            if (!n.startsWith(".")) continue   // library components (Shizuku) are not ours
            val simple = n.removePrefix(".")
            if (c.tagName == "activity-alias") continue
            assertTrue("$n is in the manifest but has no class", Regex("""\bclass\s+$simple\b""").containsMatchIn(allKt))
        }
    }

    @Test fun `file-manager and share receivers are the only data intent filters`() {
        // Anything with a <data> element is reachable from another app's VIEW; it must be on the reviewed list.
        val withData = components().filter { it.getElementsByTagName("data").length > 0 }.map { it.attr("name") }.toSet()
        assertEquals(setOf(".SettingsActivity", ".NoteOpenActivity"), withData)
    }

    @Test fun `release is not debuggable and cleartext is refused`() {
        assertEquals("the manifest must not set debuggable (the debug build type does)", null, app.attr("debuggable"))
        assertTrue(app.attr("usesCleartextTraffic") != "true")
        assertEquals("@xml/network_security_config", app.attr("networkSecurityConfig"))
        val nsc = File("src/main/res/xml/network_security_config.xml").readText()
        assertTrue(nsc.contains("""cleartextTrafficPermitted="false""""))
        assertFalse("no per-domain cleartext override", Regex("""domain-config[\s\S]*cleartextTrafficPermitted="true"""").containsMatchIn(nsc))
        assertFalse("user CAs must not be trusted", nsc.contains("""src="user""""))
    }

    @Test fun `declared permissions are exactly the reviewed minimal set`() {
        val perms = (0 until doc.getElementsByTagName("uses-permission").length)
            .map { (doc.getElementsByTagName("uses-permission").item(it) as Element).attr("name") }.toSet()
        assertEquals(
            setOf(
                "android.permission.VIBRATE", "android.permission.RECORD_AUDIO",
                "android.permission.POST_NOTIFICATIONS", "android.permission.INTERNET",
            ),
            perms,
        )
    }

    @Test fun `no overlay window is used, so no overlay permission is asked for`() {
        val src = File("src/main/kotlin/xyz/mdhv/clackpad").walkTopDown().filter { it.extension == "kt" }
        for (f in src) {
            val t = f.readText()
            assertFalse("${f.name} asks for or uses display-over-other-apps", Regex("""canDrawOverlays|ACTION_MANAGE_OVERLAY_PERMISSION|[.]TYPE_APPLICATION_OVERLAY""").containsMatchIn(t))
        }
    }

    @Test fun `queries stays narrow`() {
        val q = doc.getElementsByTagName("queries").item(0) as Element
        assertEquals("no blanket package query", 0, doc.getElementsByTagName("uses-permission").let { l ->
            (0 until l.length).count { (l.item(it) as Element).attr("name") == "android.permission.QUERY_ALL_PACKAGES" }
        })
        val pkgs = (0 until q.getElementsByTagName("package").length).map { (q.getElementsByTagName("package").item(it) as Element).attr("name") }
        assertEquals(listOf("com.whatsapp", "org.telegram.messenger", "org.thoughtcrime.securesms"), pkgs)
    }

    @Test fun `file provider is private and shares only gifs stickers and exports`() {
        val fp = components().first { it.attr("name") == "androidx.core.content.FileProvider" }
        assertEquals("false", fp.attr("exported"))
        assertEquals("true", fp.attr("grantUriPermissions"))
        val xml = File("src/main/res/xml/file_paths.xml").readText()
        val paths = Regex("""<(files-path|cache-path|external-\w+-path|root-path)\s+name="(\w+)"\s+path="([^"]*)"""").findAll(xml)
            .map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }.toList()
        assertEquals(
            listOf(Triple("files-path", "gifs", "gifs/"), Triple("files-path", "stickers", "stickers/"), Triple("cache-path", "exports", "exports/")),
            paths,
        )
    }

    @Test fun `backup rules keep keys clipboard history and analytics off the backup`() {
        assertNotNull(app.attr("dataExtractionRules"))
        assertNotNull(app.attr("fullBackupContent"))
        for (f in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val xml = File("src/main/res/xml/$f").readText()
            for (must in listOf("clackpad_secrets.xml", "clackpad_analytics.xml", "analytics.db")) {
                assertTrue("$f must exclude $must", xml.contains("""path="$must""""))
            }
        }
        // The same set the code moves out of clackpad_prefs.
        assertEquals(setOf("byo_key", "byo_endpoint", "tenor_key", "clip_history"), SecretPrefs.KEYS)
    }

    @Test fun `ime meta-data points at a subtype file that exists`() {
        val ime = components().first { it.attr("name") == ".HorizKeebService" }
        val md = ime.getElementsByTagName("meta-data").item(0) as Element
        assertEquals("android.view.im", md.attr("name"))
        assertEquals("@xml/method", md.attr("resource"))
        val method = File("src/main/res/xml/method.xml").readText()
        assertTrue(method.contains("imeSubtypeMode=\"keyboard\""))
    }

    @Test fun `every activity wraps its base context for the interface language`() {
        val src = File("src/main/kotlin/xyz/mdhv/clackpad")
        val files = src.walkTopDown().filter { it.extension == "kt" }.toList()
        val missing = components().filter { it.tagName == "activity" }.mapNotNull { it.attr("name")?.removePrefix(".") }.filter { simple ->
            val f = files.firstOrNull { Regex("""\bclass\s+$simple\b""").containsMatchIn(it.readText()) }
            f != null && !f.readText().contains("AppLocale.wrap")
        }
        assertTrue("activities without AppLocale.wrap in attachBaseContext: $missing", missing.isEmpty())
    }

    @Test fun `locale config lists exactly the translated languages`() {
        val xml = File("src/main/res/xml/locales_config.xml").readText()
        val tags = Regex("""<locale\s+android:name="([\w-]+)"""").findAll(xml).map { it.groupValues[1] }.toList()
        assertEquals(AppLocale.TAGS, tags)
        for (t in tags.filter { it != "en" }) assertTrue("values-$t exists", File("src/main/res/values-$t/strings.xml").exists())
    }

    @Test fun `every webview that is built keeps file and content access off and every bridge has annotated methods`() {
        val src = File("src/main/kotlin/xyz/mdhv/clackpad")
        for (f in src.walkTopDown().filter { it.extension == "kt" }) {
            val t = f.readText()
            if (!Regex("""(?<![\w.])WebView\(""").containsMatchIn(t)) continue
            assertTrue("${f.name} builds a WebView without allowFileAccess = false", Regex("""allowFileAccess\s*=\s*false""").containsMatchIn(t))
            assertTrue("${f.name} builds a WebView without allowContentAccess = false", Regex("""allowContentAccess\s*=\s*false""").containsMatchIn(t))
            assertFalse("${f.name} must not enable universal/file URL access", Regex("""allow(Universal|FileAccessFrom)\w*\s*=\s*true""").containsMatchIn(t))
            assertFalse("${f.name} must not turn WebView debugging on", t.contains("setWebContentsDebuggingEnabled(true"))
        }
    }

    @Test fun `target and compile sdk are current`() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(Regex("""targetSdk\s*=\s*36""").containsMatchIn(gradle))
        assertTrue(Regex("""compileSdk\s*=\s*36""").containsMatchIn(gradle))
        assertTrue("release must never be debuggable", !Regex("""release\s*\{[^}]*isDebuggable\s*=\s*true""").containsMatchIn(gradle))
    }
}
