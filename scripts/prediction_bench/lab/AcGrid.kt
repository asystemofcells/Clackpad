import xyz.mdhv.clackpad.*
import java.io.File
import kotlin.math.exp

// Grid / single-config evaluation of Autocorrect.fixFor with all data loaded once. Run it with lab/run_lab.sh.
//   -Dgrid="kOov=10,12;thetaBalanced=0.5,0.9"   cross product of overrides (names of AcParams fields)
//   -Dmatch=0.10    re-fit kOov per config so the false-positive rate is that many percent (FP-matched comparison)
//   -Dsplit=dev|train   (train reads the TRAIN-derived sets of make_tuning_sets.py via -Dsetsdir)
//   -Dverbose=1     list the most frequent false positives; -Dcalib=1  posterior calibration table (typo right / wrong / events per bin)
// Per config it prints the word-level fix / wrong-word rates per typo file and per typo type (non-word typos only), and the
// false-positive rate of the correct running text by word type. It scores the corrector itself (one word after "so"), not the
// engine around it: the Gradle benchmark is the reporting instrument.

fun jstr(line: String, key: String): String? {
    val m = Regex("\"$key\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(line) ?: return null
    return m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\")
}
fun jint(line: String, key: String): Int? = Regex("\"$key\":(-?\\d+)").find(line)?.groupValues?.get(1)?.toInt()
fun jbool(line: String, key: String): Boolean? = Regex("\"$key\":(true|false)").find(line)?.groupValues?.get(1)?.toBoolean()

class Typo(val typed: String, val gold: String, val ed: Int, val realword: Boolean, val src: String, val set: String, val ops: Int, val opc: String = "")
class Ev(val w: String, val orig: String, val ctx: WordCtx?, val cat: String, val slice: String, val eligible: Boolean, val unit: String)

val SPECIAL = Regex("[0-9@#/_=:\\\\]|\\w\\.\\w")

// -Dadj=union : the board's own neighbours plus the neighbours of the standard staggered phone layout (the landscape board, other layouts)
val EXTRA_ADJ = listOf("dz", "fx", "gb", "gc", "hn", "hv", "jm", "zd", "xf", "cg", "vb", "vh", "bg", "bv", "nh", "mj")
fun adjTable(): Map<Char, String> {
    if (System.getProperty("adj") != "union") return Autocorrect.DEFAULT_KEY_ADJ
    val m = LinkedHashMap<Char, String>(Autocorrect.DEFAULT_KEY_ADJ)
    for (p in EXTRA_ADJ) if (!(m[p[0]] ?: "").contains(p[1])) m[p[0]] = (m[p[0]] ?: "") + p[1]
    return m
}

fun paramsFrom(over: Map<String, Float>): AcParams {
    val d = AcParams()
    fun f(n: String, def: Float) = over[n] ?: def
    return AcParams(
        cAdj = f("cAdj", d.cAdj), cAdjDiag = f("cAdjDiag", d.cAdjDiag), cVowel = f("cVowel", d.cVowel), cSub = f("cSub", d.cSub),
        cTr = f("cTr", d.cTr), cOm = f("cOm", d.cOm), cOmDup = f("cOmDup", d.cOmDup), cIns = f("cIns", d.cIns),
        cInsDup = f("cInsDup", d.cInsDup), cInsAdj = f("cInsAdj", d.cInsAdj), pen0 = f("pen0", d.pen0),
        gamma = f("gamma", d.gamma), r0 = f("r0", d.r0), budget = f("budget", d.budget),
        budgetAggressive = f("budgetAggressive", d.budgetAggressive), maxLenDiff = f("maxLenDiff", d.maxLenDiff.toFloat()).toInt(),
        kOov = f("kOov", d.kOov), kShort = f("kShort", d.kShort), minLen = f("minLen", d.minLen.toFloat()).toInt(), kLen3 = f("kLen3", d.kLen3),
        thetaBalanced = f("thetaBalanced", d.thetaBalanced), thetaAggressive = f("thetaAggressive", d.thetaAggressive), thetaUnique = f("thetaUnique", d.thetaUnique), uniqueEdit = f("uniqueEdit", d.uniqueEdit), uniqueGap = f("uniqueGap", d.uniqueGap),
        bigramBonus = f("bigramBonus", d.bigramBonus), stemRank = f("stemRank", d.stemRank.toFloat()).toInt(),
    )
}

fun main(args: Array<String>) {
    val assets = args[0]
    val sets = File(System.getProperty("setsdir") ?: args[1], System.getProperty("split") ?: "dev")
    val strength = System.getProperty("strength") ?: "balanced"
    val words = File(assets, "dict_full_en.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
    val casing = File(assets, "casing_en.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        .filter { it.size == 3 && it[2] == "always" }.map { it[0] }.toSet()
    val wordSet = words.toHashSet()
    val rank = HashMap<String, Int>().also { m -> words.forEachIndexed { i, w -> m.putIfAbsent(w, i) } }

    // ---- data ---------------------------------------------------------------------------------
    val typos = ArrayList<Typo>()
    for ((file, label) in listOf("typos_r01.jsonl" to "r01", "typos_r03.jsonl" to "r03", "typos_r06.jsonl" to "r06", "misspell_real.jsonl" to "real", "curated_misspell_curated.jsonl" to "cur")) {
        val f = File(sets, file)
        if (!f.exists()) continue
        for (line in f.readLines()) {
            if (line.isBlank()) continue
            val typed = jstr(line, "typed") ?: continue
            val gold = jstr(line, "gold") ?: continue
            if (typed.length < 2) continue
            val opsN = Regex("\"ops\":\\[([^\\]]*)\\]").find(line)?.groupValues?.get(1)?.let { if (it.isBlank()) 0 else it.split(',').size } ?: 0
            val opNames = Regex("\"ops\":\\[([^\\]]*)\\]").find(line)?.groupValues?.get(1)?.split(',')?.map { it.trim().trim('"') }?.filter { it.isNotEmpty() } ?: emptyList()
            val opc = if (opNames.size == 1) opNames[0] else "multi"
            typos.add(Typo(typed, gold, jint(line, "ed") ?: 0, jbool(line, "typed_in_dict") ?: false, jstr(line, "src") ?: "", label, opsN, opc))
        }
    }
    val cap = (System.getProperty("fp.cap") ?: "300").toInt()
    val evs = ArrayList<Ev>()
    val unitFiles = (sets.listFiles { f -> f.name.endsWith(".units.jsonl") } ?: emptyArray()).sortedBy { it.name }
    for (uf in unitFiles) {
        var taken = 0
        for (line in uf.readLines()) {
            if (line.isBlank()) continue
            if (taken++ >= cap) break
            val text = jstr(line, "text") ?: continue
            val slice = jstr(line, "slice") ?: "?"
            val uid = jstr(line, "id") ?: ""
            val field = StringBuilder()
            var cur = StringBuilder()
            var i = 0
            fun fire(breaker: Char, endIdx: Int) {
                if (cur.isEmpty()) return
                val orig = cur.toString(); cur = StringBuilder()
                val w = orig.lowercase()
                val elig = w.length >= 2 && w.all { it in 'a'..'z' } && w !in casing
                val ctx = if (elig) (if (System.getProperty("noctx") != null) WordCtx.NONE else WordCtx.parse(field.toString().takeLast(64), orig, breaker.toString())) else null
                val end = endIdx.coerceIn(0, text.length)
                val lo = text.lastIndexOf(' ', (end - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
                val hi = text.indexOf(' ', end).let { if (it < 0) text.length else it }
                val chunk = text.substring(lo, hi.coerceAtLeast(lo))
                val cat: String = if (SPECIAL.containsMatchIn(chunk)) "url_number_handle" else {
                    if (wordSet.contains(w)) (if ((rank[w] ?: 0) < 5000) "dict_top5k" else "dict_rare") else {
                        val start = (end - w.length).coerceAtLeast(0)
                        val raw = text.substring(start, end)
                        val sentenceStart = start == 0 || Regex("[.!?]\\s*$").containsMatchIn(text.substring(0, start))
                        when {
                            raw.length > 1 && raw == raw.uppercase() -> "oov_acronym"
                            raw.isNotEmpty() && raw[0].isUpperCase() && !sentenceStart -> "oov_name"
                            else -> "oov_lower"
                        }
                    }
                }
                evs.add(Ev(w, orig, ctx, cat, slice, elig, uid))
            }
            val full = text + " "
            while (i < full.length) {
                val c = full[i]
                field.append(c)
                if (c.isLetter() || c == '\'') cur.append(c) else {
                    fire(c, i)
                    if (c == ',' && i + 1 < full.length && full[i + 1] == ' ') { field.append(' '); i++ }
                }
                i++
            }
        }
    }
    println("loaded ${typos.size} typo items, ${evs.size} word events (${evs.count { it.eligible }} eligible)")

    // ---- configs -----------------------------------------------------------------------------------
    val grid = (System.getProperty("grid") ?: "").split(';').filter { it.isNotBlank() }.map {
        val (k, v) = it.split('='); k to v.split(',').map { x -> x.toFloat() }
    }
    var configs: List<Map<String, Float>> = listOf(emptyMap())
    for ((k, vs) in grid) configs = configs.flatMap { c -> vs.map { v -> c + (k to v) } }
    val verbose = System.getProperty("verbose") != null
    val typomap = System.getProperty("typomap")?.let { f ->
        File(f).readLines().filter { it.isNotBlank() && !it.startsWith("#") && it.contains('\t') }.associate { val p = it.split('\t'); p[0] to p[1] }
    }

    fun fpRate(cfg: Map<String, Float>): Double {
        val ac = Autocorrect(adjTable(), paramsFrom(cfg))
        ac.baseWords = words
        ac.acStrength = strength
        if (typomap != null) ac.extraTypos = typomap
        ac.applyDict()
        var sp = 0
        for (e in evs) {
            if (!e.eligible || e.ctx == null) continue
            val fix = ac.fixFor(e.w, e.ctx) ?: continue
            if (fix == e.w) continue
            val allCap = e.orig.length > 1 && e.orig == e.orig.uppercase()
            val leadCap = e.orig[0].isUpperCase()
            val out = when { allCap -> fix.uppercase(); leadCap -> fix.replaceFirstChar { it.uppercase() }; else -> fix }
            if (out.lowercase() == e.orig.lowercase()) continue
            if (out.replace('’', '\'').lowercase().replace("'", "") == e.orig.lowercase()) continue
            sp++
        }
        return 100.0 * sp / evs.size
    }
    if (System.getProperty("calib") != null) {
        // calibration of the posterior: for every non-word typo and every non-dictionary word event that the channel would act on
        // at theta 0, bin the posterior p of the top candidate; count typo right / typo wrong / event (correct text) per bin
        val p0 = paramsFrom(mapOf("thetaBalanced" to 0f))
        val ac = Autocorrect(adjTable(), p0)
        ac.baseWords = words
        ac.acStrength = "balanced"
        ac.applyDict()
        val d = AcParams()
        fun post(w: String, prev: String): Double {
            val c = ac.candidatesFor(w, d.budget.toDouble(), 3, prev)
            if (c.isEmpty()) return -1.0
            var k = d.kOov.toDouble()
            if (w.length <= 4) k += d.kShort
            if (w.length == 3) k += d.kLen3
            var den = 1.0 + exp(c[0].total - k)
            for (i in 1 until c.size) den += exp(c[0].total - c[i].total)
            return 1.0 / den
        }
        val bins = 20
        val right = IntArray(bins + 1); val wrongB = IntArray(bins + 1); val ev = IntArray(bins + 1)
        val ctxSo = WordCtx(WordCtx.LOWER, false, "so", false)
        for (t in typos) {
            if (t.realword || t.set == "cur" || t.set == "real") continue
            val fix = ac.fixFor(t.typed, ctxSo) ?: continue
            val p = post(t.typed, "so"); if (p < 0) continue
            val b = (p * bins).toInt().coerceIn(0, bins)
            if (fix.replace('\u2019', '\'') == t.gold) right[b]++ else wrongB[b]++
        }
        for (e in evs) {
            if (!e.eligible || e.ctx == null) continue
            val fix = ac.fixFor(e.w, e.ctx) ?: continue
            if (fix == e.w || fix.replace('\u2019', '\'').replace("'", "") == e.w) continue
            val p = post(e.w, e.ctx.prev); if (p < 0) continue
            val b = (p * bins).toInt().coerceIn(0, bins)
            ev[b]++
        }
        println("p-bin     typo_right typo_wrong  fp_events   (typos: %d items, events: %d)".format(typos.count { !it.realword && it.set != "cur" && it.set != "real" }, evs.size))
        for (b in 0..bins) println("%.2f-%.2f  %8d %9d %10d".format(b.toDouble() / bins, (b + 1).toDouble() / bins, right[b], wrongB[b], ev[b]))
        return
    }
    val matchTarget = System.getProperty("match")?.toDouble()
    if (matchTarget != null) {
        configs = configs.map { cfg ->
            var lo = 4f
            var hi = 24f
            for (it in 0 until 11) {
                val mid = (lo + hi) / 2
                if (fpRate(cfg + ("kOov" to mid)) <= matchTarget) lo = mid else hi = mid
            }
            cfg + ("kOov" to lo)
        }
    }

    for (cfg in configs) {
        val t0 = System.nanoTime()
        val ac = Autocorrect(adjTable(), paramsFrom(cfg))
        ac.baseWords = words
        ac.acStrength = strength
        if (typomap != null) ac.extraTypos = typomap
        ac.applyDict()
        val tBuild = (System.nanoTime() - t0) / 1e6
        val ctxSo = WordCtx(WordCtx.LOWER, false, "so", false)
        class Acc { var n = 0; var f = 0; var w = 0 }
        val acc = java.util.TreeMap<String, Acc>()
        fun add(k: String, fixed: Boolean, wrong: Boolean) { val a = acc.getOrPut(k) { Acc() }; a.n++; if (fixed) a.f++; if (wrong) a.w++ }
        val tq = System.nanoTime()
        var maxNs = 0L
        val lat = ArrayList<Long>()
        var nodesSum = 0L
        val wrongs = ArrayList<String>()
        val missOp = System.getProperty("misses")
        val missCap = (System.getProperty("misscap") ?: "80").toInt()
        val missed = ArrayList<String>()
        for (t in typos) {
            val q0 = System.nanoTime()
            val fix = ac.fixFor(t.typed, ctxSo)
            val dt = System.nanoTime() - q0
            lat.add(dt)
            nodesSum += ac.lastNodes
            val res = fix ?: t.typed
            val fixed = res.replace('’', '\'') == t.gold
            val wrong = !fixed && res != t.typed
            add(t.set, fixed, wrong)
            if (t.set != "real" && t.set != "cur") {
                if (!t.realword) add("op:" + t.opc, fixed, wrong)
                add(t.set + (if (t.realword) ":real" else ":non"), fixed, wrong)
                add(t.set + ":ed" + minOf(t.ed, 3), fixed, wrong)
            } else {
                add(t.set + ":ed" + minOf(t.ed, 3), fixed, wrong)
                if (t.set == "real") add("real:" + t.src, fixed, wrong)
            }
            if (verbose && wrong && t.set == "r03" && !t.realword) wrongs.add("${t.typed}>${t.gold} got $res")
            // -Dwrongreal=1 : every typo whose typed form is a real word and that the corrector changed to something else
            if (System.getProperty("wrongreal") != null && wrong && t.realword && t.set != "cur" && t.set != "real") wrongs.add("REALWORD ${t.typed}>${t.gold} got $res")
            // -Dmisses=sub_adj : the non-word typos of that class the corrector left alone, with the top candidates and the posterior
            if (missOp != null && !fixed && !t.realword && t.set != "cur" && t.set != "real" && t.opc == missOp && missed.size < missCap) {
                val c = ac.candidatesFor(t.typed, AcParams().budget.toDouble(), 3, "so")
                val kk = AcParams().kOov + (if (t.typed.length <= 4) AcParams().kShort else 0f) + (if (t.typed.length == 3) AcParams().kLen3 else 0f)
                var den = 1.0 + (if (c.isEmpty()) 0.0 else exp(c[0].total - kk))
                for (i in 1 until c.size) den += exp(c[0].total - c[i].total)
                val p = if (c.isEmpty()) 0.0 else 1.0 / den
                missed.add("${t.typed}>${t.gold} " + (if (res != t.typed) "GOT $res " else "") + "p=%.2f ".format(p) + c.joinToString(" ") { "${it.out}(e%.1f,t%.1f)".format(it.edit, it.total) })
            }
        }
        val tTypo = (System.nanoTime() - tq) / 1e6
        var fpN = 0; var fpSp = 0; var apo = 0
        val byCat = java.util.TreeMap<String, IntArray>()
        val offenders = HashMap<String, Int>()
        val apoOffenders = HashMap<String, Int>()
        val tf = System.nanoTime()
        for (e in evs) {
            var fix: String? = if (e.eligible && e.ctx != null) ac.fixFor(e.w, e.ctx) else null
            if (fix == e.w) fix = null
            var kind = "none"
            var out = ""
            if (fix != null) {
                val allCap = e.orig.length > 1 && e.orig == e.orig.uppercase()
                val leadCap = e.orig[0].isUpperCase()
                out = when { allCap -> fix.uppercase(); leadCap -> fix.replaceFirstChar { it.uppercase() }; else -> fix }
                kind = if (out.lowercase() == e.orig.lowercase()) "casing"
                else if (out.replace('’', '\'').lowercase().replace("'", "") == e.orig.lowercase()) "contraction" else "spelling"
            }
            fpN++
            val sp = kind == "spelling"
            if (sp) fpSp++
            if (kind == "contraction") { apo++; if (verbose) apoOffenders.merge("${e.orig}>$out after '${e.ctx?.prev ?: ""}'", 1, Int::plus) }
            val a = byCat.getOrPut(e.cat) { IntArray(2) }; a[0]++; if (sp) a[1]++
            if (sp && verbose) offenders.merge("${e.orig}>$out (${e.cat})", 1, Int::plus)
        }
        val tFp = (System.nanoTime() - tf) / 1e6
        fun p(k: String, fx: Boolean = true): String { val a = acc[k] ?: return "   -  "; return "%5.1f".format(100.0 * (if (fx) a.f else a.w) / a.n) }
        val sb = StringBuilder()
        sb.append(if (cfg.isEmpty()) "default" else cfg.entries.joinToString(" ") { "${it.key}=${it.value}" }).append('\n')
        sb.append("   r01 %s/%s  r03 %s/%s  r06 %s/%s | r03 nonword %s/%s ed1 %s ed2 %s | real %s/%s ed1 %s/%s wiki %s | cur %s/%s\n".format(
            p("r01"), p("r01", false), p("r03"), p("r03", false), p("r06"), p("r06", false), p("r03:non"), p("r03:non", false), p("r03:ed1"), p("r03:ed2"),
            p("real"), p("real", false), p("real:ed1"), p("real:ed1", false), p("real:wikipedia"), p("cur"), p("cur", false)))
        sb.append("   ops (non-word, pooled r01+r03+r06): " + listOf("sub_adj", "transpose", "omit", "insert_adj", "double", "multi").joinToString("  ") { "$it %s/%s".format(p("op:$it"), p("op:$it", false)) } + "\n")
        sb.append("   FP spelling %d/%d = %.3f%% | apostrophe %d | %s\n".format(fpSp, fpN, 100.0 * fpSp / fpN, apo,
            byCat.entries.joinToString(" ") { "${it.key}:${it.value[1]}/${it.value[0]}" }))
        lat.sort()
        sb.append("   time: build %.0fms typos %.0fms (p50 %.3fms p95 %.3fms p99 %.3fms max %.1fms) fp %.0fms\n".format(
            tBuild, tTypo, lat[lat.size / 2] / 1e6, lat[(lat.size * 0.95).toInt()] / 1e6, lat[(lat.size * 0.99).toInt()] / 1e6, lat.last() / 1e6, tFp))
        sb.append("   avg trie nodes per typo query: %.0f\n".format(nodesSum.toDouble() / typos.size))
        print(sb)
        if (verbose) {
            offenders.entries.sortedByDescending { it.value }.take(40).forEach { println("      FP ${it.key} x${it.value}") }
            apoOffenders.entries.sortedByDescending { it.value }.take(60).forEach { println("      APO ${it.key} x${it.value}") }
            wrongs.take(if (System.getProperty("wrongreal") != null) 400 else 40).forEach { println("      WRONG $it") }
        }
        missed.forEach { println("      MISS $it") }
    }
}
