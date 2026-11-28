import xyz.mdhv.clackpad.*
import java.io.File

// Missing-apostrophe task, sentence-level simulation: type units whose contractions lost their apostrophe and see what the
// correction path restores (noapos.jsonl of the split; -Dsplit=dev|test).

fun jstr(line: String, key: String): String? {
    val m = Regex("\"$key\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(line) ?: return null
    return m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", "\n").replace(Regex("\\\\u([0-9a-fA-F]{4})")) { it.groupValues[1].toInt(16).toChar().toString() }
}

fun main(args: Array<String>) {
    val assets = args[0]
    val sets = File(System.getProperty("setsdir") ?: args[1], System.getProperty("split") ?: "dev")
    val words = File(assets, "dict_full_en.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
    val casing = File(assets, "casing_en.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        .filter { it.size == 3 && it[2] == "always" }.map { it[0] }.toSet()
    val bigrams = HashMap<String, List<String>>()
    File(assets, "bigrams_en.txt").forEachLine { l -> val t = l.indexOf('\t'); if (t > 0) bigrams[l.substring(0, t)] = l.substring(t + 1).split(' ').filter { it.isNotEmpty() } }
    val protected = File(assets, "chat_words_en.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.toSet()
    val typomap = File(assets, "typo_map_en.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") && it.contains('\t') }.associate { val p = it.split('\t'); p[0] to p[1] }
    val units = File(sets, "noapos.jsonl").readLines().filter { it.isNotBlank() }
    val ac = Autocorrect()
    ac.baseWords = words
    ac.extraTypos = typomap
    ac.protectedWords = protected
    ac.followersOf = { p -> bigrams[p] ?: emptyList() }
    ac.applyDict()
    class Acc { var n = 0; var ok = 0; var bad = 0 }
    val acc = java.util.TreeMap<String, Acc>()
    fun add(k: String, ok: Boolean, bad: Boolean) { val a = acc.getOrPut(k) { Acc() }; a.n++; if (ok) a.ok++; if (bad) a.bad++ }
    val misses = HashMap<String, Int>()
    val tokRe = Regex("[A-Za-z']+")
    for (line in units) {
        val typed = jstr(line, "typed") ?: continue
        val edits = HashMap<Int, List<String>>()
        for (m in Regex("\\[(\\d+),(\\d+),\"((?:[^\"\\\\]|\\\\.)*)\",\"((?:[^\"\\\\]|\\\\.)*)\",\"(\\w+)\",(\\d)\\]").findAll(line.substringAfter("\"edits\":"))) {
            edits[m.groupValues[1].toInt()] = listOf(m.groupValues[3], m.groupValues[4], m.groupValues[5], m.groupValues[6])
        }
        val field = StringBuilder()
        var pos = 0
        val full = typed + " "
        for (m in tokRe.findAll(full)) {
            val s = m.range.first
            val e = m.range.last + 1
            val orig = m.value
            field.append(full, pos, e)
            val br = full[e]
            field.append(br)
            pos = e + 1
            val w = orig.lowercase()
            var out: String? = null
            if (w.length >= 2 && w.all { it in 'a'..'z' } && w !in casing) {
                val ctx = WordCtx.parse(field.toString().takeLast(64), orig, br.toString())
                val fix = if (ctx == null) null else ac.fixFor(w, ctx)
                if (fix != null && fix != w) {
                    val allCap = orig.length > 1 && orig == orig.uppercase()
                    val leadCap = orig[0].isUpperCase()
                    out = when { allCap -> fix.uppercase(); leadCap -> fix.replaceFirstChar { it.uppercase() }; else -> fix }
                    field.setLength(field.length - orig.length - 1)
                    field.append(out).append(br)
                }
            }
            val ed = edits[s] ?: continue
            val gold = ed[0].lowercase()
            val restored = out != null && out.lowercase().replace('’', '\'') == gold
            val harmful = out != null && !restored
            add("all", restored, harmful)
            add("family:" + ed[2], restored, harmful)
            add(if (ed[3] == "1") "stem:ordinary" else "stem:not-a-word", restored, harmful)
            if (!restored) misses.merge("${ed[1].lowercase()}>${gold} got ${out ?: "-"}", 1, Int::plus)
        }
    }
    for ((k, a) in acc) println("%-18s n=%4d restored %5.1f%%  harmful %4.1f%%".format(k, a.n, 100.0 * a.ok / a.n, 100.0 * a.bad / a.n))
    println("most frequent misses:")
    misses.entries.sortedByDescending { it.value }.take(Integer.getInteger("top", 25)).forEach { println("   %-34s x%d".format(it.key, it.value)) }
}
