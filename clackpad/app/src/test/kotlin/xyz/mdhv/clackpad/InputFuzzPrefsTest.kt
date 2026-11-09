package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Round 30 lane B: a restored backup, a settings import or a downgrade can leave ANY value in `clackpad_prefs`, of ANY
 * type. SharedPreferences.getInt on a String throws ClassCastException, so one wrong-typed key used to be able to
 * keep the keyboard, Settings or the engine from starting at all.
 *
 * The key list is read from the sources (every literal passed to getString/getInt/getBoolean/getStringSet/getFloat/
 * getLong, plus PREF_/KEY_ constants), so a newly added pref is covered the day it is added. Each junk "flavour" writes
 * that junk to EVERY key at once; a failure is then bisected down to the keys that cause it, so the report names them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InputFuzzPrefsTest {

    private val keys: List<String> by lazy {
        val read = Regex("""\.(?:getString|getInt|getBoolean|getStringSet|getFloat|getLong|contains)\(\s*"([A-Za-z0-9_.]{2,60})"""")
        val consts = Regex("""const val (?:PREF|KEY)_[A-Z0-9_]+\s*=\s*"([A-Za-z0-9_.]{2,60})"""")
        val out = sortedSetOf<String>()
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val t = f.readText()
            read.findAll(t).forEach { out += it.groupValues[1] }
            consts.findAll(t).forEach { out += it.groupValues[1] }
        }
        out.toList()
    }

    private class Flavour(val name: String, val put: (SharedPreferences.Editor, String) -> Unit)

    private val flavours = listOf(
        Flavour("string-garbage") { e, k -> e.putString(k, "zzz-not-a-value") },
        Flavour("string-empty") { e, k -> e.putString(k, "") },
        Flavour("string-nasty") { e, k -> e.putString(k, "\u0000\uD800{{\u202E[]\"\\,;|:\n\n" + "9".repeat(500)) },
        Flavour("string-json-ish") { e, k -> e.putString(k, "[{\"a\":[[[[[[[[[[1]]]]]]]]]]}]") },
        Flavour("string-numeric-huge") { e, k -> e.putString(k, "99999999999999999999999999") },
        Flavour("string-huge") { e, k -> e.putString(k, "x,".repeat(3_000)) },
        Flavour("int-max") { e, k -> e.putInt(k, Int.MAX_VALUE) },
        Flavour("int-min") { e, k -> e.putInt(k, Int.MIN_VALUE) },
        Flavour("int-zero") { e, k -> e.putInt(k, 0) },
        Flavour("long") { e, k -> e.putLong(k, Long.MIN_VALUE) },
        Flavour("float-nan") { e, k -> e.putFloat(k, Float.NaN) },
        Flavour("float-inf") { e, k -> e.putFloat(k, Float.POSITIVE_INFINITY) },
        Flavour("boolean-true") { e, k -> e.putBoolean(k, true) },
        Flavour("boolean-false") { e, k -> e.putBoolean(k, false) },
        Flavour("stringset") { e, k -> e.putStringSet(k, setOf("a", "", "\u0000", "zzz")) },
    )

    private fun seed(ks: List<String>, f: Flavour): (SharedPreferences.Editor) -> Unit = { e -> ks.forEach { f.put(e, it) } }

    /** Builds everything that reads prefs at start-up and draws it; returns the failure, or null. */
    private fun attempt(ks: List<String>, f: Flavour): Throwable? = runCatching {
        DeviceParityHarness.afterSeed = { PrefSanitizer.sanitize(it) }
        val fx = try { DeviceParityHarness.build(seed(ks, f)) } finally { DeviceParityHarness.afterSeed = null }
        check(fx.container.height in 1..6000) { "keyboard laid out ${fx.container.height}px tall" }
        val bmp = Bitmap.createBitmap(fx.container.width.coerceAtLeast(1), fx.container.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        fx.container.draw(Canvas(bmp))
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        for (a in listOf(SettingsActivity::class.java)) {
            val act = Robolectric.buildActivity(a).setup().get()
            ShadowLooper.idleMainLooper()
            val d = act.window.decorView
            d.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(2000, android.view.View.MeasureSpec.EXACTLY))
            d.layout(0, 0, 1080, 2000)
            d.draw(Canvas(Bitmap.createBitmap(1080, 2000, Bitmap.Config.ARGB_8888)))
        }
        // The pure readers the engine and the landscape board go through.
        KbConfig.nativeKeyboardWanted(p); KbConfig.longPressMs(p); KbConfig.keyStyle(p); KbConfig.boardGeometry(p); KbConfig.customGridJson(p)
        KbConfig.dictPacks(p); KbConfig.padShape(p); KbConfig.legendStyle(p); KbConfig.chinMode(p); KbConfig.defaultCustomGrid(p)
    }.exceptionOrNull()

    /** The pref key a failure came from: the app-code frame nearest the throw, whose source line names the key literal. */
    private fun culpritKey(t: Throwable): String? {
        if (generateSequence(t) { it.cause }.none { it is ClassCastException }) return null   // only a type error names its key on the stack line
        val known = keys.toHashSet()
        for (e in generateSequence(t) { it.cause }) for (fr in e.stackTrace) {
            if (!fr.className.startsWith("xyz.mdhv.clackpad") || fr.className.contains("InputFuzz") || fr.fileName == null) continue
            val src = File("src/main/kotlin/xyz/mdhv/clackpad/" + fr.fileName).takeIf { it.isFile } ?: continue
            val line = src.readLines().getOrNull(fr.lineNumber - 1) ?: continue
            Regex("\"([A-Za-z0-9_.]{2,60})\"").findAll(line).map { it.groupValues[1] }.firstOrNull { it in known }?.let { return it }
            // a constant: PREF_X / KEY_X on that line, resolved through the same const scan
            Regex("\\b((?:PREF|KEY)_[A-Z0-9_]+)\\b").find(line)?.let { m -> consts[m.groupValues[1]]?.let { return it } }
        }
        return null
    }

    private val consts: Map<String, String> by lazy {
        val c = Regex("""const val ((?:PREF|KEY)_[A-Z0-9_]+)\s*=\s*"([A-Za-z0-9_.]{2,60})"""")
        val out = HashMap<String, String>()
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.forEach { f -> c.findAll(f.readText()).forEach { out[it.groupValues[1]] = it.groupValues[2] } }
        out
    }

    /** One key that fails on its own, found by halving (for failures whose stack names no pref key, e.g. a huge size). */
    private fun bisect(ks: List<String>, f: Flavour): String? {
        var cur = ks
        while (cur.size > 1) {
            val mid = cur.size / 2
            val a = cur.subList(0, mid); val b = cur.subList(mid, cur.size)
            cur = if (attempt(a, f) != null) a else b
        }
        return cur.singleOrNull()?.takeIf { attempt(listOf(it), f) != null }
    }

    /** Writes [f] junk to every key, builds the app; each failure names a key, which is then left out and the build retried. */
    private fun run(f: Flavour) {
        assertTrue("source scan found only ${keys.size} keys", keys.size > 150)
        var remaining = keys
        val failures = ArrayList<String>()
        for (round in 0 until 40) {
            val t = attempt(remaining, f) ?: break
            val k = culpritKey(t) ?: bisect(remaining, f)
            failures += "${t.javaClass.simpleName}: ${t.message?.take(100)} <- key $k at ${generateSequence(t) { it.cause }.flatMap { it.stackTrace.asSequence() }.firstOrNull { it.className.startsWith("xyz.mdhv") && !it.className.contains("InputFuzz") }}"
            if (k == null) { assertTrue(failures.joinToString("\n"), false) }
            remaining = remaining - k!!
        }
        assertTrue("[${f.name}] prefs that crash start-up:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test(timeout = 900_000) fun `string garbage in every pref`() = run(flavours[0])
    @Test(timeout = 900_000) fun `string nasty in every pref`() = run(flavours[2])
    @Test(timeout = 900_000) fun `int max in every pref`() = run(flavours[6])
    @Test(timeout = 900_000) fun `int min in every pref`() = run(flavours[7])
    @Test(timeout = 900_000) fun `long in every pref`() = run(flavours[9])
    @Test(timeout = 900_000) fun `float nan in every pref`() = run(flavours[10])
    @Test(timeout = 900_000) fun `boolean in every pref`() = run(flavours[12])
    @Test(timeout = 900_000) fun `string set in every pref`() = run(flavours[14])
    @Test(timeout = 900_000) fun `huge csv-like string in every pref`() = run(flavours[5])

    @Test fun `the type table covers every key the code reads`() {
        val read = Regex("""\.(getString|getInt|getBoolean|getStringSet|getFloat|getLong)\(\s*"([A-Za-z0-9_.]{2,60})"""")
        val code = mapOf("getString" to 'S', "getInt" to 'I', "getBoolean" to 'B', "getStringSet" to 'T', "getFloat" to 'F', "getLong" to 'L')
        val stale = ArrayList<String>()
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" && it.name != "PrefTypes.kt" }.forEach { f ->
            read.findAll(f.readText()).forEach { m ->
                val k = m.groupValues[2]
                if (PrefTypes.TABLE[k]?.contains(code.getValue(m.groupValues[1])) != true) stale += "${f.name}: ${m.groupValues[1]}(\"$k\")"
            }
        }
        assertTrue("PrefTypes.kt is stale, run: python3 scripts/gen_pref_types.py\n" + stale.distinct().take(20).joinToString("\n"), stale.isEmpty())
    }

    @Test fun `sanitize drops values of the wrong type and keeps the rest`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().putString("longpress_ms", "oops").putBoolean("ac_strength", true).putInt("popup_on", 3)
            .putString("user_words", "a,b").putBoolean("native_keyboard", false).putString("not_in_the_table", "x").commit()
        val n = PrefSanitizer.sanitize(p)
        assertTrue("removed $n", n == 3)
        assertTrue(p.contains("user_words") && p.contains("native_keyboard") && p.contains("not_in_the_table"))
        assertTrue(!p.contains("longpress_ms") && !p.contains("ac_strength") && !p.contains("popup_on"))
        assertTrue(PrefSanitizer.sanitize(p) == 0)
        KbConfig.longPressMs(p)
    }
}
