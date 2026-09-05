package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Parity tests for [Autocorrect] against the JavaScript it was ported from.
 *
 * Every expected value in here was produced by RUNNING the real JS — the
 * `autocorrect core (TYPO..correctionFor)` block that
 * `scripts/extract_logic.mjs` carves out of keyboard.html into
 * `tests/generated/logic.generated.cjs` — with the same inputs, and recorded
 * verbatim. Nothing below is a guess about what the JS "should" do.
 *
 * The first nine tests mirror `tests/autocorrect.test.js` case for case, in
 * its order, with its names. Those JS cases run against the 9,536-word
 * BASE_WORDS list; here they run against the small injected [fixture] below,
 * which was chosen so the JS produces the *same* answer for every one of them
 * (verified by re-running the JS with the fixture swapped in for the
 * dictionary). Injecting a fixture rather than baking a copy of the word list
 * into the port is the point: [Autocorrect.baseWords] is the seam a later wave
 * hands the real dict_full_en.txt to.
 *
 * The tests after those go further than the JS file does, because the reported
 * bugs in this area were all over-eager corrections of REAL words
 * (leaving->waving, come->cone, talk->tall).
 * [dictionaryMembershipIsTheGuardAgainstOverEagerCorrection] is the tripwire
 * for that class: the same six words, checked once with them in
 * the dictionary (nothing is corrected) and once with them removed (the
 * tempting neighbour immediately wins) — so a regression that weakens the
 * membership check cannot pass silently.
 */
class AutocorrectTest {

    /**
     * A small dictionary in frequency order (most common first) — order IS the
     * rank, so it is chosen, not alphabetical. Contains, deliberately: the
     * words the mirrored JS cases need ("the"/"and"/"people"), the reported
     * over-eager-correction pairs (come/cone, leaving/waving, talk/tall) and
     * targets for the fat-finger and multi-slip paths (word, weather,
     * attached, situation).
     */
    private val fixture = listOf(
        "the", "and", "that", "you", "not", "with", "have", "this", "from", "people",
        "come", "word", "help", "weather", "attached", "situation", "leaving", "talk",
        "tall", "cone", "waving", "saving", "would", "things", "hot", "attend",
    )

    /** The same list with the four "protected" words removed. */
    private val thinFixture = fixture.filterNot { it in setOf("come", "cone", "leaving", "waving") }

    private val packs = mapOf("tech" to listOf("api", "app", "async", "await", "backend"))

    private lateinit var ac: Autocorrect

    /** Mirrors the JS file's beforeEach: balanced, no packs/userWords/noCorrect. */
    @Before
    fun setUp() {
        ac = Autocorrect()
        ac.baseWords = fixture
        ac.packSource = packs
        ac.acStrength = "balanced"
        ac.dictPacks = ""
        ac.userWords = ""
        ac.noCorrect = ""
        ac.applyDict()
    }

    private fun withDict(words: List<String>, strength: String): Autocorrect {
        val a = Autocorrect()
        a.baseWords = words
        a.packSource = packs
        a.acStrength = strength
        a.applyDict()
        return a
    }

    // ──────────────────────────────────────────────────────────────────────
    // tests/autocorrect.test.js, case for case, in order.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun typoMapAlwaysWinsRegardlessOfStrength() {
        ac.acStrength = "gentle"
        assertEquals("the", ac.correctionFor("teh"))
        ac.acStrength = "aggressive"
        assertEquals("the", ac.correctionFor("teh"))
    }

    @Test
    fun gentleNoEditDistanceCorrectionBeyondTheTypoMap() {
        ac.acStrength = "gentle"
        // "andd" is one deletion from the common word "and" but isn't a known typo.
        assertNull(ac.correctionFor("andd"))
    }

    @Test
    fun balancedConfidentSingleEditFixApplies() {
        ac.acStrength = "balanced"
        assertEquals("and", ac.correctionFor("andd"))
    }

    @Test
    fun balancedTwoEditFixDoesNotApply() {
        ac.acStrength = "balanced"
        // "pxozle" is a 2-substitution corruption of "people".
        assertNull(ac.correctionFor("pxozle"))
    }

    @Test
    fun aggressiveTwoEditFixAppliesForACommonTarget() {
        ac.acStrength = "aggressive"
        assertEquals("people", ac.correctionFor("pxozle"))
    }

    @Test
    fun acStrengthDifferentiatesBalancedVsAggressiveOnTheSameInput() {
        ac.acStrength = "balanced"
        val balanced = ac.correctionFor("pxozle")
        ac.acStrength = "aggressive"
        val aggressive = ac.correctionFor("pxozle")
        assertFalse(balanced == aggressive)
    }

    @Test
    fun noCorrectExclusionListOverridesEvenTheTypoMap() {
        ac.acStrength = "gentle"
        ac.noCorrect = "teh"
        ac.applyDict()
        assertNull(ac.correctionFor("teh"))
    }

    @Test
    fun shortWordsAreNeverEditDistanceCorrected() {
        ac.acStrength = "aggressive"
        // "hot"/"not" etc. are deliberately left alone — too ambiguous at 3
        // letters. "nda" is a 3-letter non-word one edit from a common word,
        // so this proves the length guard rather than the dictionary.
        assertNull(ac.correctionFor("nda"))
    }

    @Test
    fun aWordAlreadyInTheDictionaryIsNeverCorrected() {
        ac.acStrength = "aggressive"
        assertNull(ac.correctionFor("the"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // The reported-bug class: over-eager correction of real words.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun dictionaryMembershipIsTheGuardAgainstOverEagerCorrection() {
        // In the dictionary → untouched at every strength, even though each has
        // a one-edit neighbour sitting right there in the same dictionary.
        for (strength in listOf("gentle", "balanced", "aggressive")) {
            val a = withDict(fixture, strength)
            for (w in listOf("come", "cone", "leaving", "waving", "talk", "tall")) {
                assertNull("$strength must not correct the real word '$w'", a.correctionFor(w))
            }
        }
        // Removed from the dictionary → the neighbour wins immediately. This is
        // what the membership check above is holding back, and it is why a
        // regression there is a corruption bug and not a cosmetic one.
        val balanced = withDict(thinFixture, "balanced")
        assertEquals("saving", balanced.correctionFor("waving"))
        assertNull(balanced.correctionFor("leaving"))   // 2 edits — balanced won't
        assertNull(balanced.correctionFor("come"))      // 4 letters, no 1-edit target left
        assertNull(balanced.correctionFor("cone"))
        assertNull(balanced.correctionFor("talk"))
        assertNull(balanced.correctionFor("tall"))

        val aggressive = withDict(thinFixture, "aggressive")
        assertEquals("saving", aggressive.correctionFor("waving"))
        assertEquals("saving", aggressive.correctionFor("leaving"))
        assertNull(aggressive.correctionFor("come"))
        assertNull(aggressive.correctionFor("cone"))
        assertNull(aggressive.correctionFor("talk"))
        assertNull(aggressive.correctionFor("tall"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Full correctionFor sweep across the three strengths.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun gentleCorrectsOnlyExactTypoKeys() {
        val a = withDict(fixture, "gentle")
        assertEquals("the", a.correctionFor("teh"))
        assertEquals("don’t", a.correctionFor("dont"))
        assertEquals("you’re", a.correctionFor("youre"))
        for (w in listOf(
            "andd", "pxozle", "nda", "the", "wprd", "qttqched", "situqtiok",
            "leaving", "come", "talk", "tall", "cone", "waving",
            "peoplr", "helpp", "weathee", "doednt", "havemt", "wasbt", "coudlnt",
        )) {
            assertNull("gentle must not correct '$w'", a.correctionFor(w))
        }
    }

    @Test
    fun balancedSweep() {
        val a = withDict(fixture, "balanced")
        assertEquals("the", a.correctionFor("teh"))
        assertEquals("and", a.correctionFor("andd"))
        assertEquals("word", a.correctionFor("wprd"))          // adjacent-key slip
        assertEquals("people", a.correctionFor("peoplr"))      // adjacent-key slip
        assertEquals("help", a.correctionFor("helpp"))         // 1 edit, rank < 280
        assertEquals("weather", a.correctionFor("weathee"))
        assertEquals("attached", a.correctionFor("qttqched"))  // multi-slip
        assertEquals("situation", a.correctionFor("situqtiok")) // multi-slip
        assertNull(a.correctionFor("pxozle"))                  // 2 edits — aggressive only
        assertNull(a.correctionFor("nda"))
        assertNull(a.correctionFor("the"))
    }

    @Test
    fun aggressiveSweep() {
        val a = withDict(fixture, "aggressive")
        assertEquals("the", a.correctionFor("teh"))
        assertEquals("and", a.correctionFor("andd"))
        assertEquals("word", a.correctionFor("wprd"))
        assertEquals("people", a.correctionFor("peoplr"))
        assertEquals("help", a.correctionFor("helpp"))
        assertEquals("weather", a.correctionFor("weathee"))
        assertEquals("attached", a.correctionFor("qttqched"))
        assertEquals("situation", a.correctionFor("situqtiok"))
        assertEquals("people", a.correctionFor("pxozle"))      // the one that differs
        assertNull(a.correctionFor("nda"))
        assertNull(a.correctionFor("the"))
    }

    @Test
    fun emptyAcStrengthFallsBackToBalanced() {
        val a = withDict(fixture, "")
        assertEquals("and", a.correctionFor("andd"))
    }

    @Test
    fun shortAndEmptyInputs() {
        val a = withDict(fixture, "aggressive")
        for (w in listOf("", "a", "th", "tha", "nda")) assertNull(a.correctionFor(w))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Contraction stems: bestCorrection also scans TYPO's KEYS, so a one-edit
    // adjacent slip of a misspelt contraction resolves to the apostrophe form.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun contractionStemsResolveToTheApostropheForm() {
        val balanced = withDict(fixture, "balanced")
        assertEquals("doesn’t", balanced.correctionFor("doednt"))
        assertEquals("haven’t", balanced.correctionFor("havemt"))
        assertEquals("wasn’t", balanced.correctionFor("wasbt"))
        assertNull(balanced.correctionFor("coudlnt"))   // transposition, not an adjacent slip

        val aggressive = withDict(fixture, "aggressive")
        assertEquals("doesn’t", aggressive.correctionFor("doednt"))
        assertEquals("wasn’t", aggressive.correctionFor("wasbt"))
        assertNull(aggressive.correctionFor("coudlnt"))
        // Not a typo: at aggressive the 2-edit budget lets the ordinary word
        // "have" (rank 6) outscore the 1e9-ranked stem, so "havemt" resolves
        // differently from balanced. Faithful to the JS, which does the same.
        assertEquals("have", aggressive.correctionFor("havemt"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // multiAdjFix — the physical-slip path, which runs even at 'balanced'.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun multiAdjFixTakesWordsWhereEverySlipIsANeighbouringKey() {
        val a = withDict(fixture, "balanced")
        assertEquals("attached", a.multiAdjFix("qttqched"))
        assertEquals("situation", a.multiAdjFix("situqtiok"))
        assertEquals("situation", a.multiAdjFix("situqtiol"))
    }

    @Test
    fun multiAdjFixTakesOneNonAdjacentSlipOnLongCommonWords() {
        val a = withDict(fixture, "balanced")
        // 'b' is not adjacent to 'a', but the word is >= 7 chars, the other
        // slip IS adjacent and the target's rank is < 3000 → the loose branch.
        assertEquals("situation", a.multiAdjFix("situbtiok"))
        assertEquals("situation", a.multiAdjFix("situbtiob"))
        assertEquals("attached", a.multiAdjFix("attbcjed"))
    }

    @Test
    fun multiAdjFixRejectsShortWordsAndSingleSlips() {
        val a = withDict(fixture, "balanced")
        assertNull(a.multiAdjFix("wprd"))       // < 5 chars
        assertNull(a.multiAdjFix("wprds"))      // 5 chars, but no 2-slip target
        assertNull(a.multiAdjFix("westher"))    // only one slip → diffs < 2
        assertNull(a.multiAdjFix("wexther"))
        // …which correctionFor then picks up through bestCorrection instead.
        assertEquals("weather", a.correctionFor("westher"))
        assertEquals("weather", a.correctionFor("wexther"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // The pieces correctionFor is built out of.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun editDistCapMatchesTheJsBandedDp() {
        assertEquals(3, Autocorrect.editDistCap("kitten", "sitting", 3))
        assertEquals(3, Autocorrect.editDistCap("kitten", "sitting", 2))   // over budget → maxd+1
        assertEquals(0, Autocorrect.editDistCap("abc", "abc", 0))
        assertEquals(1, Autocorrect.editDistCap("abc", "abd", 1))
        assertEquals(1, Autocorrect.editDistCap("abc", "abcd", 1))
        assertEquals(1, Autocorrect.editDistCap("abcd", "abc", 1))
        assertEquals(1, Autocorrect.editDistCap("a", "", 1))
        assertEquals(0, Autocorrect.editDistCap("", "", 0))
        assertEquals(2, Autocorrect.editDistCap("flaw", "lawn", 2))
        assertEquals(2, Autocorrect.editDistCap("flaw", "lawn", 1))        // capped at maxd+1
        assertEquals(2, Autocorrect.editDistCap("teh", "the", 2))
        assertEquals(3, Autocorrect.editDistCap("aaaa", "bbbb", 2))
    }

    @Test
    fun isAdjSubIsOneDifferingCharacterOnANeighbouringKey() {
        assertTrue(ac.isAdjSub("wprd", "word"))
        assertTrue(ac.isAdjSub("qord", "word"))
        assertTrue(ac.isAdjSub("worx", "word"))
        assertTrue(ac.isAdjSub("wodd", "word"))
        assertTrue(ac.isAdjSub("come", "cone"))
        assertFalse(ac.isAdjSub("word", "word"))      // zero differences is not a sub
        assertFalse(ac.isAdjSub("zord", "word"))      // z is not adjacent to w
        assertFalse(ac.isAdjSub("abc", "abcd"))       // different lengths
        assertFalse(ac.isAdjSub("leaving", "waving")) // different lengths
    }

    @Test
    fun isAdjSubUsesTheInjectedAdjacencyTable() {
        // A layout where nothing neighbours anything: every fat-finger path dies.
        val flat = Autocorrect(keyAdj = emptyMap())
        flat.baseWords = fixture
        flat.acStrength = "balanced"
        flat.applyDict()
        assertFalse(flat.isAdjSub("wprd", "word"))
        assertNull(flat.fatFingerFix("wprd"))
        assertNull(flat.multiAdjFix("qttqched"))
    }

    @Test
    fun wordRankIsTheIndexInTheActiveDictionary() {
        assertEquals(0, ac.wordRank("the"))
        assertEquals(9, ac.wordRank("people"))
        assertEquals(25, ac.wordRank("attend"))
        assertEquals(Autocorrect.MISSING_RANK, ac.wordRank("nope"))
    }

    @Test
    fun fatFingerFixReturnsTheFirstFrequencyOrderedAdjacentSlip() {
        assertEquals("word", ac.fatFingerFix("wprd"))
        assertEquals("people", ac.fatFingerFix("peoplr"))
        assertNull(ac.fatFingerFix("helpp"))    // a doubled letter is not a substitution
    }

    @Test
    fun bestCorrectionScoresEditsThenFrequency() {
        assertEquals(Autocorrect.Correction("and", 1, false, 1), ac.bestCorrection("andd", 1))
        assertNull(ac.bestCorrection("pxozle", 1))
        assertEquals(Autocorrect.Correction("people", 2, false, 9), ac.bestCorrection("pxozle", 2))
        // A contraction stem hit carries the 1e9 sentinel rank, and the value
        // returned is the TYPO *replacement*, not the stem.
        assertEquals(
            Autocorrect.Correction("doesn’t", 1, true, Autocorrect.MISSING_RANK),
            ac.bestCorrection("doednt", 1),
        )
    }

    // ──────────────────────────────────────────────────────────────────────
    // applyDict: the injected inputs.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun applyDictAppendsPersonalWordsThenVernacularThenPacks() {
        ac.userWords = "Zorb , flurb"
        ac.noCorrect = "Andd"
        ac.dictPacks = "tech"
        ac.applyDict()
        assertEquals(
            listOf("zorb", "flurb", "api", "app", "async", "await", "backend"),
            ac.activeWords().drop(fixture.size),
        )
        assertEquals(setOf("andd"), ac.noCorrectWords())   // lower-cased, trimmed
        assertEquals(26, ac.wordRank("zorb"))
        assertEquals(32, ac.wordRank("backend"))
        assertNull(ac.correctionFor("andd"))               // the exclusion list bites
        assertNull(ac.correctionFor("zorb"))               // now a real word
        assertEquals("async", ac.correctionFor("asyng"))   // pack word is a correction target
    }

    @Test
    fun packWordsAreOnlyAvailableWhenTheirPackIsEnabled() {
        ac.dictPacks = ""
        ac.applyDict()
        assertNull(ac.correctionFor("asyng"))
        ac.acStrength = "aggressive"
        assertNull(ac.correctionFor("asyng"))
    }

    @Test
    fun personalWordsAreLowerCasedAndNeverDuplicateTheBase() {
        ac.userWords = "the, ZORB"
        ac.applyDict()
        assertEquals(listOf("zorb"), ac.activeWords().drop(fixture.size))
        assertEquals(0, ac.wordRank("the"))   // still the most common word, not re-ranked
    }

    @Test
    fun promotedVernacularJoinsTheDictionaryAndTheNeverCorrectList() {
        ac.vernacularWords = listOf("finna")
        ac.vernacularActive = true
        ac.applyDict()
        assertEquals(listOf("finna"), ac.activeWords().drop(fixture.size))
        assertTrue(ac.noCorrectWords().contains("finna"))
        assertNull(ac.correctionFor("finna"))
    }

    @Test
    fun pausedVernacularLayerIsTreatedAsAbsent() {
        ac.vernacularWords = listOf("finna")
        ac.vernacularActive = false
        ac.applyDict()
        assertEquals(emptyList<String>(), ac.activeWords().drop(fixture.size))
        assertFalse(ac.noCorrectWords().contains("finna"))
    }

    @Test
    fun sessionNoCorrectSuppressesAFixTheUserAlreadyReverted() {
        assertEquals("and", ac.correctionFor("andd"))
        ac.sessionNoCorrect.add("andd")
        assertNull(ac.correctionFor("andd"))
        ac.sessionNoCorrect.remove("andd")
        assertEquals("and", ac.correctionFor("andd"))
        // …and it survives a dictionary rebuild, unlike NO_CORRECT.
        ac.sessionNoCorrect.add("andd")
        ac.applyDict()
        assertNull(ac.correctionFor("andd"))
    }

    @Test
    fun secondLanguageWordsAreRealWordsAndAreNeverTouched() {
        ac.acStrength = "aggressive"
        assertEquals("the", ac.correctionFor("teh"))
        ac.secondLanguageWords = setOf("teh", "pxozle")
        assertNull(ac.correctionFor("teh"))       // beats even the TYPO map
        assertNull(ac.correctionFor("pxozle"))
    }

    @Test
    fun csvParsingMatchesJsTrimAndFilterBoolean() {
        assertEquals(listOf("a", "b"), Autocorrect.splitCsv(" a , , b ,"))
        assertEquals(emptyList<String>(), Autocorrect.splitCsv(""))
        assertEquals(emptyList<String>(), Autocorrect.splitCsv("  , ,"))
        // JS String.prototype.trim also strips NBSP and the BOM, which
        // Character.isWhitespace() does not.
        assertEquals("x", Autocorrect.jsTrim("  ﻿ x   "))
        assertEquals(listOf("a", "b"), Autocorrect.splitCsv(" a ,﻿b　"))
        assertEquals(listOf("x"), Autocorrect.splitCsv(" x "))
    }

    // ──────────────────────────────────────────────────────────────────────
    // The tables themselves, compared against a dump of the JS objects.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun typoMapMatchesTheJavaScriptObjectEntryForEntryAndInOrder() {
        assertEquals(81, Autocorrect.TYPO.size)
        assertEquals(JS_TYPO, Autocorrect.TYPO.entries.joinToString("|") { "${it.key}=${it.value}" })
        // Key order is what bestCorrection() scans the contraction stems in,
        // so it is behaviour, not cosmetics.
        assertEquals(Autocorrect.TYPO.keys.toList(), Autocorrect.TYPO_KEYS)
        assertEquals("teh", Autocorrect.TYPO_KEYS.first())
        assertEquals("yuo", Autocorrect.TYPO_KEYS.last())
        // The apostrophe is U+2019, not ASCII.
        assertEquals("don’t", Autocorrect.TYPO["dont"])
    }

    @Test
    fun defaultKeyAdjacencyMatchesTheDerivedQwertyTable() {
        assertEquals(
            JS_KEY_ADJ,
            Autocorrect.DEFAULT_KEY_ADJ.entries.joinToString("|") { "${it.key}=${it.value}" },
        )
    }

    private companion object {
        /** `Object.keys(TYPO).map(k => k+'='+TYPO[k]).join('|')`, from the real JS. */
        const val JS_TYPO =
            "teh=the|adn=and|hte=the|taht=that|wnat=want|wiht=with|recieve=receive|" +
            "seperate=separate|definately=definitely|occured=occurred|untill=until|" +
            "becuase=because|freind=friend|thier=their|alot=a lot|tommorow=tomorrow|" +
            "wich=which|youre=you’re|dont=don’t|cant=can’t|" +
            "wont=won’t|im=I’m|ive=I’ve|ill=I’ll|" +
            "doesnt=doesn’t|didnt=didn’t|isnt=isn’t|wasnt=wasn’t|" +
            "couldnt=couldn’t|shouldnt=shouldn’t|wouldnt=wouldn’t|" +
            "thats=that’s|whats=what’s|lets=let’s|gonna=gonna|" +
            "realy=really|becasue=because|beleive=believe|wierd=weird|agian=again|" +
            "thnx=thanks|youll=you’ll|youve=you’ve|youd=you’d|" +
            "theyre=they’re|theyll=they’ll|theyve=they’ve|" +
            "theyd=they’d|weve=we’ve|hes=he’s|shes=she’s|" +
            "havent=haven’t|hasnt=hasn’t|hadnt=hadn’t|" +
            "arent=aren’t|werent=weren’t|mustnt=mustn’t|" +
            "theres=there’s|heres=here’s|wheres=where’s|" +
            "couldve=could’ve|shouldve=should’ve|wouldve=would’ve|" +
            "mightve=might’ve|mustve=must’ve|aint=ain’t|" +
            "oclock=o’clock|yall=y’all|cmon=c’mon|whove=who’ve|" +
            "whos=who’s|hows=how’s|ans=and|nad=and|tge=the|thw=the|" +
            "jsut=just|waht=what|cna=can|nto=not|yuo=you"

        /** The same dump of the JS KEY_ADJ the logic tests run against. */
        const val JS_KEY_ADJ =
            "q=was|w=qeasd|e=wrsdf|r=etdfg|t=ryfgh|y=tughj|u=yihjk|i=uojkl|o=ipkl|" +
            "p=ol|a=qwszx|s=qweadzxc|d=wersfxcv|f=ertdgcv|g=rtyfhv|h=tyugjb|" +
            "j=yuihkbn|k=uiojlbnm|l=iopknm|z=asx|x=asdzc|c=sdfxv|v=dfgc|b=hjkn|" +
            "n=jklbm|m=kln"
    }
}
