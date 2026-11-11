package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hi/es/de string resources stay in step with the English defaults: every translatable name in
 * res/values/strings.xml has a counterpart, nothing is translated that does not exist, and the format
 * placeholders (%1$s, %d ...) match. Names that never translate (brand, layout names, key codes) are marked
 * translatable="false" in values/strings.xml, which is the explicit "untranslatable" list.
 */
class TranslationGuardTest {
    private val res = File("src/main/res")
    private val langs = listOf("hi", "es", "de")

    private class Entry(val name: String, val text: String, val translatable: Boolean)

    private fun load(dir: String): Map<String, Entry> {
        val xml = File(res, "$dir/strings.xml").readText()
        val out = LinkedHashMap<String, Entry>()
        Regex("<string\\s+name=\"(\\w+)\"([^>]*)>([\\s\\S]*?)</string>").findAll(xml).forEach {
            out[it.groupValues[1]] = Entry(it.groupValues[1], it.groupValues[3], !it.groupValues[2].contains("translatable=\"false\""))
        }
        Regex("<plurals\\s+name=\"(\\w+)\">([\\s\\S]*?)</plurals>").findAll(xml).forEach {
            out["plurals:" + it.groupValues[1]] = Entry("plurals:" + it.groupValues[1], it.groupValues[2], true)
        }
        return out
    }

    private fun placeholders(s: String): List<String> =
        Regex("%(\\d+\\$)?[sd]").findAll(s).map { it.value }.toList().sorted()

    @Test fun `every translatable default string has a translation in hi es de`() {
        val en = load("values")
        for (lang in langs) {
            val tr = load("values-$lang")
            val missing = en.values.filter { it.translatable && it.name !in tr }.map { it.name }
            assertTrue("values-$lang is missing: $missing", missing.isEmpty())
        }
    }

    @Test fun `translations never invent or shadow untranslatable names`() {
        val en = load("values")
        for (lang in langs) {
            val tr = load("values-$lang")
            val stray = tr.keys.filter { it !in en || en[it]?.translatable == false }
            assertTrue("values-$lang has stray names: $stray", stray.isEmpty())
        }
    }

    @Test fun `format placeholders match the English string`() {
        val en = load("values")
        for (lang in langs) for ((name, t) in load("values-$lang")) {
            val e = en[name] ?: continue
            if (name.startsWith("plurals:")) continue   // plural items differ per quantity (one may omit the number)
            assertEquals("$lang/$name placeholders", placeholders(e.text), placeholders(t.text))
        }
    }

    @Test fun `no translation is empty and every picker language has resources and a locale config entry`() {
        for (lang in langs) load("values-$lang").values.forEach { assertTrue("$lang/${it.name} empty", it.text.isNotBlank()) }
        val cfg = File(res, "xml/locales_config.xml").readText()
        for (tag in AppLocale.TAGS) {
            assertTrue("locales_config lists $tag", cfg.contains("android:name=\"$tag\""))
            if (tag != "en") assertTrue("values-$tag exists", File(res, "values-$tag/strings.xml").isFile)
        }
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("android:localeConfig=\"@xml/locales_config\""))
    }
}
