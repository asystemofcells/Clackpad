import xyz.mdhv.clackpad.*
import java.io.File
import kotlin.math.exp

// What the corrector does with a few typed words, and why: the candidates (edit cost, total cost), the posterior of the best one and
// the threshold it faces. Run it with lab/run_lab.sh probe -Dwords="hwllo,sorty,afe" [-Dprev=so] [-Dstrength=balanced] [-Dgrid=...].
fun main(args: Array<String>) {
    val assets = args[0]
    val words = File(assets, "dict_full_en.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
    val strength = System.getProperty("strength") ?: "balanced"
    val prev = System.getProperty("prev") ?: "so"
    val over = (System.getProperty("grid") ?: "").split(';').filter { it.isNotBlank() }.associate { val (k, v) = it.split('='); k to v.toFloat() }
    val d = AcParams()
    fun f(n: String, def: Float) = over[n] ?: def
    val p = AcParams(
        cAdj = f("cAdj", d.cAdj), cAdjDiag = f("cAdjDiag", d.cAdjDiag), cVowel = f("cVowel", d.cVowel), cSub = f("cSub", d.cSub),
        cTr = f("cTr", d.cTr), cOm = f("cOm", d.cOm), cOmDup = f("cOmDup", d.cOmDup), cIns = f("cIns", d.cIns),
        cInsDup = f("cInsDup", d.cInsDup), cInsAdj = f("cInsAdj", d.cInsAdj), pen0 = f("pen0", d.pen0), gamma = f("gamma", d.gamma),
        r0 = f("r0", d.r0), budget = f("budget", d.budget), budgetAggressive = f("budgetAggressive", d.budgetAggressive),
        kOov = f("kOov", d.kOov), kShort = f("kShort", d.kShort), kLen3 = f("kLen3", d.kLen3), thetaBalanced = f("thetaBalanced", d.thetaBalanced),
        thetaAggressive = f("thetaAggressive", d.thetaAggressive), thetaUnique = f("thetaUnique", d.thetaUnique),
        uniqueEdit = f("uniqueEdit", d.uniqueEdit), uniqueGap = f("uniqueGap", d.uniqueGap), bigramBonus = f("bigramBonus", d.bigramBonus),
    )
    val ac = Autocorrect(Autocorrect.DEFAULT_KEY_ADJ, p)
    ac.baseWords = words
    ac.acStrength = strength
    ac.applyDict()
    for (w in (System.getProperty("words") ?: "hwllo").split(',')) {
        val ctx = WordCtx(WordCtx.LOWER, false, prev, false)
        val fix = ac.fixFor(w, ctx)
        val c = ac.candidatesFor(w, p.budget.toDouble(), 4, prev)
        var kk = p.kOov.toDouble()
        if (w.length <= 4) kk += p.kShort
        if (w.length == 3) kk += p.kLen3
        var den = 1.0 + (if (c.isEmpty()) 0.0 else exp(c[0].total - kk))
        for (i in 1 until minOf(3, c.size)) den += exp(c[0].total - c[i].total)
        val post = if (c.isEmpty()) 0.0 else 1.0 / den
        println("%-14s fix=%-12s inDict=%-5s p=%.3f  %s".format(w, fix ?: "-", ac.wordSet().contains(w), post,
            c.joinToString("  ") { "${it.out}(edit %.1f, total %.1f)".format(it.edit, it.total) }))
    }
}
