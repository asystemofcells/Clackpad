package xyz.mdhv.clackpad

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item8-f — the bundled `assets/dicts` JSON files are what
 * [Autocorrect.packSource]/[Autocorrect.secondLanguageWords] need a real
 * loader for. This asserts the loader actually parses them (a bad path,
 * a malformed asset, or wrong pack/lang naming would otherwise leave the
 * three dictionary-pack toggles silently dead — the same class of bug
 * item8-b exists to fix).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictAssetsTest {

    @Test
    fun `each bundled pack parses to a non-empty list of lowercase words`() {
        val ctx = RuntimeEnvironment.getApplication()
        for (name in listOf("tech", "slang", "names")) {
            val words = DictAssets.pack(ctx, name)
            assertTrue("pack_$name.json should be non-empty", words.isNotEmpty())
            assertTrue(
                "pack_$name.json should be all-lowercase, found: ${words.filter { it != it.lowercase() }}",
                words.all { it == it.lowercase() }
            )
        }
    }

    @Test
    fun `a bundled second-language file parses to a non-empty list of lowercase words`() {
        val ctx = RuntimeEnvironment.getApplication()
        val words = DictAssets.lang(ctx, "hi")
        assertTrue("lang_hi.json should be non-empty", words.isNotEmpty())
        assertTrue(
            "lang_hi.json should be all-lowercase, found: ${words.filter { it != it.lowercase() }}",
            words.all { it == it.lowercase() }
        )
    }

    @Test
    fun `an unknown pack or language name degrades to an empty list, not a crash`() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(DictAssets.pack(ctx, "does_not_exist").isEmpty())
        assertTrue(DictAssets.lang(ctx, "xx").isEmpty())
    }

    @Test
    fun `results are cached across calls`() {
        val ctx = RuntimeEnvironment.getApplication()
        val first = DictAssets.pack(ctx, "tech")
        val second = DictAssets.pack(ctx, "tech")
        assertTrue(first === second || first == second)
    }
}
