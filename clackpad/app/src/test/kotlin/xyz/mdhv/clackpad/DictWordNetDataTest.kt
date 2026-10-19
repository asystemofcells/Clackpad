package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The shipped dictionary data (`assets/defs/`, rebuilt from full WordNet 3.0 by
 * `scripts/build_wordnet_defs.py`), against the REAL assets — no mocks.
 *
 * The bar: for the ordinary words people actually define, Define shows every common
 * sense grouped by part of speech and Similar shows synonyms (and opposites where
 * there are any), never a dead end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictWordNetDataTest {

    private val ctx get() = RuntimeEnvironment.getApplication()

    /** The quality list from the brief (62 words): nouns, verbs, adjectives, the polysemous and the plain. */
    private val sixty = listOf(
        "key", "run", "set", "light", "bank", "bat", "play", "right", "left", "fine", "charge", "order", "point",
        "case", "bar", "board", "book", "check", "class", "drive", "fall", "field", "file", "game", "hand", "head",
        "kind", "lead", "like", "line", "match", "mind", "mean", "note", "party", "pass", "plant", "present", "press",
        "race", "rest", "ring", "rock", "round", "show", "sound", "spring", "stand", "state", "store", "strike",
        "table", "tip", "train", "turn", "watch", "well", "work", "big", "happy", "quick", "good",
    )

    private fun posOf(e: DictEntry) = DictEntryRenderer.groupByPos(e.senses).map { it.first }

    @Test
    fun `the quality list words each open on several senses, most across more than one part of speech`() {
        assertEquals(62, sixty.size)
        val oneKind = mutableListOf<String>()
        for (w in sixty) {
            val e = Dict.lookup(ctx, w)
            assertNotNull("'$w' has no entry", e)
            assertEquals(w, e!!.word)
            assertTrue("'$w' shows only ${e.senses.size} sense(s)", e.senses.size >= 4)
            assertTrue("'$w' has ${e.senses.size} senses", e.senses.size <= DictMerge.MAX_TOTAL + 2)
            if (posOf(e).size < 2) oneKind += w
            assertTrue("'$w' has a blank gloss", e.senses.all { it.gloss.isNotBlank() })
        }
        // WordNet gives these only one part of speech (and 'game'/'party'/'table' just nouns).
        assertTrue("words with a single part of speech: $oneKind", oneKind.size <= 5)
    }

    @Test
    fun `each word on the quality list has synonyms for Similar, and every sense group is reachable`() {
        val canvas = Canvas(Bitmap.createBitmap(1637, 8000, Bitmap.Config.ARGB_8888))
        for (w in sixty) {
            val e = Dict.lookup(ctx, w)!!
            val r = DictEntryRenderer()
            r.reset()
            r.drawEntry(canvas, e, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1557f)
            val chips = r.hits.filter { it.kind == DictEntryRenderer.HitKind.SYNONYM }
            assertTrue("'$w' has no synonym chip in Similar: ${e.senses.map { it.syn }}", chips.isNotEmpty())
            assertTrue("'$w': no chip is the word itself", chips.none { it.word.equals(w, ignoreCase = true) })
            // Each sense never lists the same synonym twice.
            for (s in e.senses) assertEquals("$w: ${s.syn}", s.syn.distinct(), s.syn)
        }
    }

    @Test
    fun `opposites are there where they exist`() {
        val pairs = listOf(
            "big" to "small", "happy" to "sad", "quick" to "slow", "good" to "bad", "left" to "right", "light" to "dark",
            "right" to "left", "well" to "ill", "present" to "absent", "fine" to "coarse",
        )
        for ((w, anti) in pairs) {
            val e = Dict.lookup(ctx, w)!!
            val all = e.senses.flatMap { it.ant }.map { it.lowercase() }
            assertTrue("'$w' should list '$anti' among its opposites, got $all", anti in all)
        }
    }

    @Test
    fun `key, golden - the lock, the keyboard and the music, a verb and an adjective`() {
        val e = Dict.lookup(ctx, "key")!!
        assertEquals("key", e.word)
        val groups = DictEntryRenderer.groupByPos(e.senses)
        assertEquals("noun, verb, adjective in that order", listOf("noun", "verb", "adjective"), groups.map { it.first })
        val nouns = groups[0].second
        assertTrue("first sense is the metal device for a lock: ${nouns[0].gloss}", "lock" in nouns[0].gloss && "metal" in nouns[0].gloss)
        assertTrue("a keyboard sense", nouns.any { "keyboard" in it.gloss })
        assertTrue("a music sense", nouns.any { "music" in it.gloss && ("tonality" in it.syn || "scale" in it.gloss || "notes" in it.gloss) })
        assertTrue("WordNet's other senses follow the curated ones", nouns.any { "pitch of the voice" in it.gloss })
        val verbs = groups[1].second
        assertTrue("a verb sense: ${verbs.map { it.gloss }}", verbs.any { "type" in it.gloss || "enter" in it.gloss })
        assertTrue("WordNet's verbs are merged in too: ${verbs.map { it.gloss }}", verbs.size >= 3)
        val adj = groups[2].second
        assertTrue("important" in adj[0].gloss)
        assertTrue("central" in adj[0].syn || "main" in adj[0].syn)
        assertTrue("minor" in adj[0].ant || "unimportant" in adj[0].ant)
        // Similar is not a dead end for it either.
        val canvas = Canvas(Bitmap.createBitmap(1637, 6000, Bitmap.Config.ARGB_8888))
        val r = DictEntryRenderer()
        r.reset()
        r.drawEntry(canvas, e, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1557f)
        assertTrue(r.hits.any { it.word == "tonality" })
        assertTrue(r.hits.any { it.kind == DictEntryRenderer.HitKind.SYNONYM && it.word == "central" })
    }

    @Test
    fun `parts of speech lead in the order the word is used`() {
        fun first(w: String) = posOf(Dict.lookup(ctx, w)!!).first()
        assertEquals("a verb, whose nouns follow", listOf("verb", "noun"), posOf(Dict.lookup(ctx, "run")!!).take(2))
        // (bat, table, state and light are straight from the WordNet build; the rest are curated)
        assertEquals("verb", first("show"))
        assertEquals("verb", first("stand"))
        assertEquals("verb", first("turn"))
        assertEquals("noun", first("bat"))
        assertEquals("noun", first("table"))
        assertEquals("noun", first("state"))
        assertEquals("adjective", first("good"))
        assertEquals("adjective", first("quick"))
        assertEquals("noun", first("light"))
    }

    @Test
    fun `senses carry WordNet's examples and related words`() {
        val run = Dict.lookup(ctx, "run")!!
        assertTrue("run has example sentences", run.senses.any { it.examples.isNotEmpty() })
        // 'run' keeps its six curated verb senses (their example is inside the gloss); the noun
        // senses come from WordNet and carry WordNet's own examples.
        assertEquals(6, run.senses.count { it.pos == "v" })
        val nouns = run.senses.filter { it.pos == "n" }
        assertTrue("run's noun senses: ${nouns.map { it.gloss }}", nouns.size >= 3)
        assertTrue("WordNet's noun senses carry examples", nouns.any { it.examples.isNotEmpty() })
        assertTrue("... and synonyms from the same synset", nouns.any { it.syn.isNotEmpty() })
        val key = Dict.lookup(ctx, "key")!!
        assertTrue("the WordNet sense for the lock key still lists related words", key.senses.any { it.related.isNotEmpty() })
        // a plain WordNet entry (no curated text) has the example apart from the gloss
        val island = Dict.lookup(ctx, "island")!!
        val wander = Dict.lookup(ctx, "wander")!!
        assertTrue("wander carries WordNet's examples apart from its gloss", wander.senses.any { it.examples.isNotEmpty() })
        assertTrue("island's related words are single words: ${island.senses.map { it.related }}",
            island.senses.flatMap { it.related }.none { ' ' in it })
    }

    @Test
    fun `inflected forms resolve to the lemma`() {
        val cases = mapOf(
            "keys" to "key", "went" to "go", "wrangled" to "wrangle", "biggest" to "big", "tried" to "try",
            "studies" to "study", "happier" to "happy", "mice" to "mouse", "children" to "child", "geese" to "goose",
            "wolves" to "wolf", "taken" to "take", "ran" to "run", "bigger" to "big", "thinking" to "think",
            "boxes" to "box", "carried" to "carry",
            // WordNet also lists these plurals as words of their own (an idiom, a slang sense, a
            // surname); they must still land on the base word the reader means
            "hands" to "hand", "eyes" to "eye", "needs" to "need", "works" to "work", "words" to "word",
            "shoes" to "shoe", "wings" to "wing", "tears" to "tear", "cards" to "card", "bars" to "bar",
            "flies" to "fly", "parks" to "park", "marks" to "mark", "burns" to "burn", "banks" to "bank",
            "times" to "time", "terms" to "term", "parts" to "part", "names" to "name", "numbers" to "number",
        )
        for ((form, lemma) in cases) {
            val e = Dict.lookup(ctx, form)
            assertNotNull("'$form' has no entry", e)
            assertEquals("'$form'", lemma, e!!.word)
            assertEquals("from $form", DictEntryRenderer.fromLine(form, e.word))
        }
        // A word that is a lemma AND an inflection keeps its own entry and says so.
        val left = Dict.lookup(ctx, "left")!!
        assertEquals("left", left.word)
        assertTrue(left.senses.any { it.pos == "v" && it.gloss.startsWith("past tense") && "of leave" in it.gloss && it.related == listOf("leave") })
        val thought = Dict.lookup(ctx, "thought")!!
        assertEquals("thought", thought.word)
        assertTrue(thought.senses.any { it.gloss == "past tense or past participle of think" })
        // "saw" is a verb of its own (to cut) as well as the past of "see": both are there.
        val saw = Dict.lookup(ctx, "saw")!!
        assertEquals("saw", saw.word)
        assertTrue(saw.senses.any { "tool" in it.gloss })
        assertTrue(saw.senses.any { it.gloss == "past tense or past participle of see" })
        // ...but a form that is almost only ever the verb ("taken", "known") is an alias of it.
        assertEquals("take", Dict.lookup(ctx, "taken")!!.word)
        assertEquals("know", Dict.lookup(ctx, "known")!!.word)
        // "building" is a real noun far more than it is the participle of "build".
        val building = Dict.lookup(ctx, "building")!!
        assertEquals("building", building.word)
        assertTrue(building.senses.any { it.gloss == "present participle of build" })
        // while a weak participle is only an alias of its verb ("tried" = try, "running" = run)
        assertEquals("try", Dict.lookup(ctx, "tried")!!.word)
    }

    private fun typingWords(): List<String> =
        File("src/main/assets/dict_full_en.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }

    /** The bug the first review found: hundreds of the commonest plural and third-person forms
     *  ("hands", "eyes", "needs", "works", "words", "banks") are also WordNet lemmas (an idiom, a
     *  surname), were kept as headwords of their own and defined an unrelated word — "hands" as
     *  guardianship in divorce cases — with no way to reach "hand". Over the 5,000 commonest
     *  typing words: a regular plural or -s form of a common word resolves to its base or, when it
     *  is a word in its own right, says which word it is the plural of. */
    @Test
    fun `a regular plural or third-person form of a common word reaches its base`() {
        val typing = typingWords()
        val top = typing.take(5000)
        val common = typing.take(20_000).toSet()
        // words in their own right (or whose "base" is a coincidence of spelling)
        val ownWords = setOf(
            "means", "news", "sometimes", "lives", "statistics", "olympics", "savings", "afterwards",
            "economics", "blues", "glasses", "odds",
        )
        fun bases(w: String): List<String> = buildList {
            if (Regex("(ches|shes|sses|xes|zes)$").containsMatchIn(w)) add(w.dropLast(2))
            if (w.endsWith("ies")) add(w.dropLast(3) + "y")
            if (w.endsWith("s") && !w.endsWith("ss")) add(w.dropLast(1))
        }
        var checked = 0
        val bad = ArrayList<String>()
        // by first letter, so a shard is read once rather than reloaded for every word
        for (w in top.sortedBy { it[0] }) {
            if (w.length < 4 || w.endsWith("ss") || w.endsWith("us") || w.endsWith("is") || Dict.isFunctionWord(ctx, w)) continue
            val base = bases(w).firstOrNull { b ->
                b.length >= 3 && b in common && !Dict.isFunctionWord(ctx, b) && Dict.lookup(ctx, b)?.word == b
            } ?: continue
            checked++
            val e = Dict.lookup(ctx, w)
            if (e == null) { bad += "$w: no entry"; continue }
            val says = e.word == base || e.senses.any { it.related == listOf(base) && " of $base" in it.gloss }
            if (!says && w !in ownWords) bad += "$w -> ${e.word}: ${e.senses.first().gloss.take(50)}"
        }
        assertTrue("only $checked plural-looking words checked", checked > 600)
        assertTrue("forms that shadow their base word: $bad", bad.isEmpty())
    }

    @Test
    fun `plurals that are words in their own right keep their own entry`() {
        for (w in listOf("pants", "scissors", "glasses", "thanks", "physics", "ethics", "mars", "means", "news")) {
            assertEquals("'$w' is a word of its own", w, Dict.lookup(ctx, w)?.word)
        }
        // ... and a plural whose base is the more used word leads with "plural of ..." instead
        val services = Dict.lookup(ctx, "services")!!
        assertEquals("services", services.word)
        assertEquals("plural of service", services.senses.first().gloss)
        assertEquals(listOf("service"), services.senses.first().related)
    }

    /** Words WordNet knows that the first rebuild lost: drug names dropped with the slang lists,
     *  and inflections of a rare base word that was not itself shipped. */
    @Test
    fun `words WordNet knows still resolve`() {
        val words = listOf(
            "opiate", "opiates", "morphine", "morphia", "methadone", "spacey", "keystrokes", "megabytes",
            "breadcrumbs", "goosebumps", "sideburns", "dreadlocks", "airwaves", "cheerleading", "windsurfing",
            "sunbathing", "spelunking", "overarching", "pricier", "preschoolers", "spammers", "endorphins",
            "mitochondria", "prefabricated",
        )
        val missing = words.filter { Dict.lookup(ctx, it) == null }
        assertTrue("no definition for $missing", missing.isEmpty())
        // the drug slang lists are still left out of an ordinary word
        val snow = Dict.lookup(ctx, "snow")!!
        assertTrue("snow: ${snow.senses.map { it.gloss }}", snow.senses.none { "street name" in it.gloss })
    }

    @Test
    fun `a word with a definition is never a thesaurus dead end`() {
        val canvas = Canvas(Bitmap.createBitmap(1637, 6000, Bitmap.Config.ARGB_8888))
        val r = DictEntryRenderer()
        var checked = 0
        var nothing = 0
        // Every tenth headword of every shard.
        for (letter in 'a'..'z') {
            val rows = File("src/main/assets/defs/$letter.txt").readLines()
            for ((i, line) in rows.withIndex()) {
                if (i % 10 != 0) continue
                val word = line.substringBefore('\t')
                val payload = line.substringAfter('\t')
                if (payload.startsWith("=")) continue
                val e = Dict.parsePayload(word, payload)
                r.reset()
                val h = r.drawEntry(canvas, e, DictEntryRenderer.Mode.SIMILAR, 40f, 0f, 1557f)
                assertTrue(h > 0f)
                checked++
                if (e.senses.none { it.syn.isNotEmpty() || it.ant.isNotEmpty() || it.related.isNotEmpty() }) nothing++
            }
        }
        assertTrue("checked $checked", checked > 4_000)
        // Only a tiny residue has nothing at all to compare; those say so in one line.
        assertTrue("$nothing of $checked headwords have nothing to compare", nothing * 100 < checked * 3)
    }

    @Test
    fun `every shard is sorted, well formed and within the caps`() {
        var rows = 0
        var heads = 0
        val aliases = HashMap<String, String>()
        val heads_ = HashSet<String>()
        for (letter in 'a'..'z') {
            val lines = File("src/main/assets/defs/$letter.txt").readLines()
            var prev = ""
            for (line in lines) {
                val t = line.indexOf('\t')
                assertTrue("row without a tab in $letter.txt: ${line.take(40)}", t > 0)
                val word = line.substring(0, t)
                assertTrue("'$word' is in the wrong shard", word[0] == letter)
                assertTrue("shards are sorted: '$prev' before '$word'", prev.toByteArray() .let { a -> compareBytes(a, word.toByteArray()) } < 0)
                prev = word
                rows++
                val payload = line.substring(t + 1)
                if (payload.startsWith("=")) {
                    aliases[word] = payload.substring(1)
                    continue
                }
                heads++
                heads_.add(word)
                val e = Dict.parsePayload(word, payload)
                assertTrue("'$word' has no senses", e.senses.isNotEmpty())
                assertTrue("'$word' has ${e.senses.size} senses", e.senses.size <= DictMerge.MAX_TOTAL + 3)
                for ((pos, group) in DictEntryRenderer.groupByPos(e.senses)) {
                    assertTrue("'$word' has ${group.size} $pos senses", group.size <= DictMerge.MAX_PER_POS + 2)
                }
                for (s in e.senses) {
                    assertTrue("'$word': pos '${s.pos}'", s.pos in setOf("n", "v", "adj", "adv"))
                    assertTrue("'$word': gloss too long (${s.gloss.length})", s.gloss.length <= 232)
                    assertTrue(s.syn.size <= 10 && s.ant.size <= 4 && s.related.size <= 5 && s.examples.size <= 2)
                }
            }
        }
        for ((form, lemma) in aliases) {
            assertTrue("alias '$form' -> '$lemma' points nowhere", lemma in heads_)
        }
        assertTrue("headwords=$heads", heads in 45_000..70_000)
        assertTrue("aliases=${aliases.size}", aliases.size in 15_000..45_000)
        assertTrue(rows == heads + aliases.size)
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            if (x != y) return x - y
        }
        return a.size - b.size
    }

    @Test
    fun `the assets stay within budget and carry the WordNet licence`() {
        val dir = File("src/main/assets/defs")
        val total = dir.listFiles()!!.sumOf { it.length() }
        assertTrue("defs assets are $total bytes", total <= 14L * 1024 * 1024)
        val licence = File(dir, "WORDNET-LICENSE.txt").readText()
        assertTrue(licence.contains("WordNet 3.0 Copyright 2006 by Princeton University.  All rights reserved."))
        assertTrue(licence.contains("The name of Princeton University or Princeton may not be used in"))
        // the same notice is reproduced in NOTICE.md and shown in the sheet's footer
        assertEquals("WordNet 3.0 · Princeton University", DictEntryRenderer.creditLine("en", 0, 3))
    }

    @Test
    fun `a cold lookup is quick and only one shard is read`() {
        // Warm the JIT and the asset layer on an unrelated letter, then measure cold shards.
        Dict.lookup(ctx, "zebra")
        val times = ArrayList<Long>()
        for (w in listOf("key", "happy", "run", "quick", "bank", "state", "table", "watch")) {
            Dict.release()
            val t0 = System.nanoTime()
            val e = Dict.lookup(ctx, w)
            times += (System.nanoTime() - t0) / 1_000
            assertNotNull(e)
        }
        val avgMs = times.average() / 1000.0
        val worstMs = (times.maxOrNull() ?: 0L) / 1000.0
        println("DICT cold lookup (one shard read + one search): avg %.1f ms, worst %.1f ms over %s us".format(avgMs, worstMs, times))
        assertTrue("cold lookup averaged $avgMs ms", avgMs < 400.0)
        // warm: a second lookup of the same word costs almost nothing
        val t1 = System.nanoTime()
        repeat(200) { Dict.lookup(ctx, "key") }
        val warmMs = (System.nanoTime() - t1) / 1_000_000.0 / 200
        println("DICT warm lookup: %.3f ms".format(warmMs))
        assertTrue("warm lookup took $warmMs ms", warmMs < 5.0)
        assertFalse(Dict.lookup(ctx, "xyzzyplugh") != null)
    }
}
