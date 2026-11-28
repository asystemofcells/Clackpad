package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONArray

/**
 * item8-f — loader for the small bundled dictionary-pack/second-language
 * assets under `assets/dicts/` (`pack_tech.json`, `pack_slang.json`,
 * `pack_names.json`, `lang_{hi,es,fr,de,it,pt,nl,pl,tr,id,ro}.json`), each a
 * plain JSON array of lowercase words — the same files keyboard.html reads
 * through `fetchDictJson`/`loadDictPacks` (assets/keyboard.html ~3811-3873).
 *
 * These are tiny (tens to low hundreds of words each) compared to
 * [NativeSuggest]'s ~119k-word corpus, so unlike that class this keeps every
 * pack it has ever loaded cached in memory rather than a single slot — the
 * worst case (all three packs + one language) is a few hundred short
 * strings, not worth re-parsing JSON on every keystroke or every prefs
 * change.
 *
 * Exists so [Autocorrect.packSource]/[Autocorrect.secondLanguageWords] have
 * a real data source to be wired to: without it, the three dictionary-pack
 * Settings toggles ("Tech & coding terms"/"Internet slang"/"Common names")
 * stay dead UI on the native engine, and `correctionFor` has no way to
 * recognise a code-mixed second-language word as "not a typo" (see
 * [Autocorrect.secondLanguageWords]'s own kdoc on why an empty set there is
 * an active regression for Hinglish/Spanglish typists, not just a missing
 * feature). Wiring this into an actual `Autocorrect` instance in
 * `HorizKeebService` is item8-b's job, not this file's — see item8-f's own
 * report for why that wiring isn't done here.
 */
object DictAssets {

    private val cache = HashMap<String, List<String>>()
    private val lock = Any()

    /** `assets/dicts/pack_<name>.json` — pass the bare pack name, e.g.
     *  `pack("tech")`, matching `dict_tech`/`dict_slang`/`dict_names` prefs
     *  with the `pack_` prefix already applied here (callers don't repeat
     *  it, same as the JS `loadDictPacks` does with `pack_${key}.json`). */
    fun pack(ctx: Context, name: String): List<String> = load(ctx, "pack_$name")

    /** `assets/dicts/lang_<code>.json` — [code] is one of the `lang2` pref's
     *  own values (validated at HorizKeebService's lang2 setter), e.g.
     *  `lang("hi")`. */
    fun lang(ctx: Context, code: String): List<String> = load(ctx, "lang_$code")

    private fun load(ctx: Context, stem: String): List<String> {
        synchronized(lock) {
            cache[stem]?.let { return it }
        }
        val words = runCatching {
            val text = ctx.applicationContext.assets.open("dicts/$stem.json").use { stream ->
                stream.readBytes().toString(Charsets.UTF_8)
            }
            val arr = JSONArray(text)
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val w = arr.optString(i, "").trim()
                if (w.isNotEmpty()) out.add(w)
            }
            out
        }.getOrDefault(emptyList())
        synchronized(lock) {
            // A concurrent loader may have already populated this stem —
            // keep whichever result got here first rather than doubling
            // the (cheap, but non-zero) parse.
            cache.putIfAbsent(stem, words)
            return cache[stem] ?: words
        }
    }

    /** Drop everything cached — call alongside [NativeSuggest.release] from
     *  the IME's onDestroy. These are tiny (unlike the ~2MB corpus), so this
     *  is about lifecycle hygiene, not memory pressure. */
    fun release() {
        synchronized(lock) { cache.clear() }
    }
}
