package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests for [Autocorrect]. Until round 19 this file was a parity suite against the JavaScript the class was ported
 * from (every expected value produced by running keyboard.html's autocorrect core). Round 19 replaced the candidate
 * generation, the ranking and the confidence gate (a noisy-channel model: keyboard-weighted edit costs + a frequency
 * prior + a "the user meant it" term, see the class doc), moved the apostrophe forms to [ContractionPolicy] (they need
 * context) and dropped `thnx -> thanks` (text-speak is the user's register). The tests that pinned the old behaviour
 * were changed deliberately; each carries the reason. What did NOT change and is still pinned here: the strength
 * settings (gentle = maps only, balanced, aggressive), the typo map winning over everything but the shields, the
 * dictionary-membership guard (come/cone, leaving/waving, talk/tall), the never-correct list, the session list of
 * reverted fixes, the second-language shield, applyDict's ordering, [Autocorrect.editDistCap], [Autocorrect.isAdjSub],
 * [Autocorrect.wordRank], [Autocorrect.fatFingerFix] and the CSV helpers.
 *
 * Removed with their code: `bestCorrection` (edit distance then frequency, a one-edit budget) and `multiAdjFix`
 * (same-length multi-slip pattern): the weighted search subsumes both, and a three-slip word such as `qttqched` now
 * costs more than any budget on purpose (it is not a fat-finger slip, it is a different word).
 *
 * The dictionary here is a 26-word fixture in frequency order, so ranks are tiny and every number below is exact.
 */
class AutocorrectTest {

    private val fixture = listOf(
        "the", "and", "that", "you", "not", "with", "have", "this", "from", "people",
        "come", "word", "help", "weather", "attached", "situation", "leaving", "talk",
        "tall", "cone", "waving", "saving", "would", "things", "hot", "attend",
    )

    /** The same list with the four "protected" words removed. */
    private val thinFixture = fixture.filterNot { it in setOf("come", "cone", "leaving", "waving") }

    private val packs = mapOf("tech" to listOf("api", "app", "async", "await", "backend"))

    private lateinit var ac: Autocorrect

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

    private val mid = WordCtx(WordCtx.LOWER, sentenceStart = false, prev = "so")

    // ──────────────────────────────────────────────────────────────────────
    // The strength settings (unchanged in meaning).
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

    // Round 19: a clear-cut slip (one cheap key-level edit, no rival within 0.9 nats of edit cost) clears the lower bar
    // AcParams.thetaUnique. Isolated by setting the ordinary bar above 1, so only the lower bar can let a fix through.
    @Test
    fun aClearCutSlipClearsALowerBarThanAnAmbiguousOne() {
        fun build(thetaUnique: Float) = Autocorrect(params = AcParams(thetaBalanced = 1.1f, thetaUnique = thetaUnique)).also {
            it.baseWords = listOf("tall", "talk", "the")
            it.acStrength = "balanced"
            it.applyDict()
        }
        val off = build(0f)
        val on = build(0.5f)
        assertNull("nothing clears 1.1 without the rule", off.fixFor("talj", mid))
        assertEquals("one neighbouring-key slip (j for k) and no rival", "talk", on.fixFor("talj", mid))
        assertNull("tall and talk are both one neighbouring-key slip from 'tali'", on.fixFor("tali", mid))
        assertNull("a key that is not a neighbour is not a clear-cut slip", on.fixFor("tajk", mid))
        assertNull("the first letter is never part of a clear-cut slip", on.fixFor("ralk", mid))
    }

    // Changed in round 19: `pxozle -> people` (two non-adjacent substitutions) no longer exists as a case: it costs
    // 10 nats, more than the aggressive budget (7), because two wrong keys that are not even neighbours is a
    // different word, not a slip. The same strength contrast is pinned with a typo that sits between the two
    // budgets: `wethar` (a swapped-vowel substitution plus a missing letter, 6.7 nats).
    @Test
    fun balancedWideEditDoesNotApplyAggressiveDoes() {
        ac.acStrength = "balanced"
        assertNull(ac.correctionFor("wethar"))
        ac.acStrength = "aggressive"
        assertEquals("weather", ac.correctionFor("wethar"))
        assertNull(ac.correctionFor("pxozle"))
    }

    @Test
    fun acStrengthDifferentiatesBalancedVsAggressiveOnTheSameInput() {
        ac.acStrength = "balanced"
        val balanced = ac.correctionFor("wethar")
        ac.acStrength = "aggressive"
        val aggressive = ac.correctionFor("wethar")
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
    fun twoLetterWordsAreNeverEditCorrected() {
        ac.acStrength = "aggressive"
        for (w in listOf("", "a", "th", "tg", "nd")) assertNull("'$w'", ac.correctionFor(w))
        // three letters ARE considered since round 19 (9 % of the benchmark's non-word typos are three-letter words), but
        // a three-letter non-word nowhere near a dictionary word stays as typed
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

    // Changed in round 19: `leaving` (waving with two more edits) used to become `saving` at the aggressive setting; the
    // weighted search prices that at more than the aggressive budget. A wrong FIRST letter is an expensive edit (it is
    // the letter people get right) but one neighbouring-key slip on it is still inside the balanced budget.
    @Test
    fun dictionaryMembershipIsTheGuardAgainstOverEagerCorrection() {
        for (strength in listOf("gentle", "balanced", "aggressive")) {
            val a = withDict(fixture, strength)
            for (w in listOf("come", "cone", "leaving", "waving", "talk", "tall")) {
                assertNull("$strength must not correct the real word '$w'", a.correctionFor(w))
            }
        }
        // Removed from the dictionary → the neighbour wins, but only as far as the strength allows.
        val balanced = withDict(thinFixture, "balanced")
        assertEquals("saving", balanced.correctionFor("waving"))
        assertNull(balanced.correctionFor("leaving"))
        assertNull(balanced.correctionFor("come"))
        assertNull(balanced.correctionFor("cone"))
        assertNull(balanced.correctionFor("talk"))
        assertNull(balanced.correctionFor("tall"))

        val aggressive = withDict(thinFixture, "aggressive")
        assertEquals("saving", aggressive.correctionFor("waving"))
        assertNull(aggressive.correctionFor("leaving"))
        assertNull(aggressive.correctionFor("come"))
        // Changed in round 19: `cone` (absent from this thin fixture) is now 6.5 nats from the contraction stem `cmon`
        // (one missing letter + one extra key), inside the aggressive budget of 7, and nothing competes with it, so aggressive
        // mode offers c'mon. Balanced does not. With the real dictionary `cone` is a word and never gets here.
        assertEquals("c\u2019mon", aggressive.correctionFor("cone"))
        assertNull(aggressive.correctionFor("talk"))
        assertNull(aggressive.correctionFor("tall"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Full correctionFor sweep across the three strengths.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun gentleCorrectsOnlyExactTypoKeysAndTheApostropheRules() {
        val a = withDict(fixture, "gentle")
        assertEquals("the", a.correctionFor("teh"))
        assertEquals("don’t", a.correctionFor("dont"))
        assertEquals("you’re", a.correctionFor("youre"))
        for (w in listOf(
            "andd", "pxozle", "nda", "the", "wprd", "situqtiok",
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
        assertEquals("help", a.correctionFor("helpp"))         // doubled key
        assertEquals("weather", a.correctionFor("weathee"))
        assertEquals("weather", a.correctionFor("westher"))
        assertEquals("weather", a.correctionFor("wexther"))
        assertEquals("people", a.correctionFor("pople"))       // a dropped letter
        assertEquals("would", a.correctionFor("wuold"))        // swapped keys
        assertEquals("things", a.correctionFor("thingz"))
        assertEquals("situation", a.correctionFor("situqtiok")) // two slips, both on neighbouring keys
        assertNull(a.correctionFor("qttqched"))                // three slips: a different word
        assertNull(a.correctionFor("wethar"))                  // wide: aggressive only
        assertNull(a.correctionFor("pxozle"))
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
        assertEquals("situation", a.correctionFor("situqtiok"))
        assertEquals("weather", a.correctionFor("wethar"))     // the one that differs from balanced
        assertNull(a.correctionFor("pxozle"))
        assertNull(a.correctionFor("nda"))
        assertNull(a.correctionFor("the"))
    }

    @Test
    fun emptyAcStrengthFallsBackToBalanced() {
        val a = withDict(fixture, "")
        assertEquals("and", a.correctionFor("andd"))
        assertNull(a.correctionFor("wethar"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Misspelt contractions: the apostrophe forms are candidates too.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun misspeltContractionStemsResolveToTheApostropheForm() {
        val balanced = withDict(fixture, "balanced")
        assertEquals("doesn’t", balanced.correctionFor("doednt"))
        assertEquals("haven’t", balanced.correctionFor("havemt"))
        assertEquals("wasn’t", balanced.correctionFor("wasbt"))
        // a swapped pair used to be out of reach ("transposition, not an adjacent slip"); the weighted search takes it
        assertEquals("couldn’t", balanced.correctionFor("coudlnt"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // The noisy channel itself.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun candidatesAreRankedByEditCostPlusFrequencyPrior() {
        val c = ac.candidatesFor("andd", 7.0, 3)
        assertEquals("and", c[0].word)
        // a neighbour-key substitution is cheaper than any other substitution
        val adj = ac.candidatesFor("wprd", 7.0, 1)[0]
        assertEquals("word", adj.word)
        assertEquals(2.0, adj.edit, 1e-6)
        // a swapped pair is cheaper than a one-letter-away non-neighbour
        assertEquals(2.2, ac.candidatesFor("wuold", 7.0, 1)[0].edit, 1e-6)
        // the frequency prior breaks a tie between equally cheap edits: "the" (rank 0) beats "tall"
        assertEquals("the", ac.candidatesFor("thw", 7.0, 2)[0].word)
    }

    @Test
    fun anEditOnTheFirstLetterIsDearerThanTheSameEditLaterInTheWord() {
        val first = ac.candidatesFor("wprd", 7.0, 1)[0].edit       // p for o, second letter
        val firstLetter = ac.candidatesFor("eord", 7.0, 1).firstOrNull { it.word == "word" }
        assertEquals(2.0, first, 1e-6)
        assertNotNull(firstLetter)
        assertTrue("first-letter slip must cost more", firstLetter!!.edit > first + 1.0)
    }

    @Test
    fun theBigramHookBreaksATieInFavourOfTheCandidateThatFollowsThePreviousWord() {
        val a = withDict(listOf("the", "tall", "tell", "ball", "bell"), "balanced")
        // "tsll" is one neighbouring-key slip from both "tall" and "tell" (s is next to a and to e)
        val plain = a.candidatesFor("tsll", 7.0, 2)
        assertEquals(2, plain.size)
        a.followersOf = { prev -> if (prev == "so") listOf("tell") else emptyList() }
        val withContext = a.candidatesFor("tsll", 7.0, 2, prev = "so")
        assertEquals("tell", withContext[0].word)
    }

    @Test
    fun theSearchFindsWordsAppendedAfterTheBaseDictionary() {
        ac.userWords = "zorbify"
        ac.applyDict()
        assertEquals("zorbify", ac.correctionFor("zorbigy"))
    }

    @Test
    fun theSortedIndexIsRebuiltWhenTheBaseListChanges() {
        assertEquals("people", ac.correctionFor("peoplr"))
        ac.baseWords = listOf("table", "chair")
        ac.applyDict()
        assertEquals("table", ac.correctionFor("tablr"))
        assertNull(ac.correctionFor("peoplr"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Who may be corrected: shape, position, tokens, shields (round 19).
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun aCapitalisedWordInTheMiddleOfASentenceIsAName() {
        val name = WordCtx(WordCtx.CAPITALISED, sentenceStart = false, prev = "met")
        assertNull(ac.fixFor("peoplr", name))
        assertEquals("people", ac.fixFor("peoplr", mid))
    }

    @Test
    fun aCapitalisedWordAtTheStartOfASentenceIsStillCorrected() {
        val start = WordCtx(WordCtx.CAPITALISED, sentenceStart = true)
        assertEquals("people", ac.fixFor("peoplr", start))
    }

    @Test
    fun anAllCapsWordIsAnAcronymAndMixedCaseIsABrand() {
        assertNull(ac.fixFor("peoplr", WordCtx(WordCtx.ALL_CAPS)))
        assertNull(ac.fixFor("peoplr", WordCtx(WordCtx.MIXED)))
        // …but the explicit typo map still fixes a shouted known typo of four letters or more
        assertEquals("receive", ac.fixFor("recieve", WordCtx(WordCtx.ALL_CAPS)))
    }

    // Review fix-up: the exact maps used to run before the shape veto, so "CNA said" became "CAN said" and "Nad said hi" "And said hi".
    @Test
    fun aShortKeyInTheMapIsAnAcronymOrANameWhenShoutedOrCapitalisedMidSentence() {
        for (k in listOf("cna", "nad", "teh", "adn", "nto", "yuo")) {
            assertNull(k, ac.fixFor(k, WordCtx(WordCtx.ALL_CAPS)))
            assertNull(k, ac.fixFor(k, WordCtx(WordCtx.CAPITALISED, sentenceStart = false, prev = "so")))
        }
        // at a sentence start, or in lower case, they are the slips they always were
        assertEquals("and", ac.fixFor("nad", WordCtx(WordCtx.CAPITALISED, sentenceStart = true)))
        assertEquals("and", ac.fixFor("nad", WordCtx(WordCtx.LOWER, prev = "so")))
        assertEquals("can", ac.fixFor("cna", WordCtx.NONE))
        // longer keys are not names or acronyms; a shouted or capitalised mid-sentence one is fixed
        assertEquals("receive", ac.fixFor("recieve", WordCtx(WordCtx.CAPITALISED, sentenceStart = false, prev = "to")))
        assertEquals("definitely", ac.fixFor("definately", WordCtx(WordCtx.ALL_CAPS)))
    }

    @Test
    fun aWordGluedToAUrlHandleOrNumberIsLeftAlone() {
        assertNull(ac.fixFor("peoplr", WordCtx(joined = true)))
        assertNull(ac.fixFor("teh", WordCtx(joined = true)))
    }

    @Test
    fun elongationIsEmphasisNotATypo() {
        ac.userWords = ""
        assertNull(ac.correctionFor("peopleee"))
        assertNull(ac.correctionFor("helppp"))
        assertEquals("help", ac.correctionFor("helpp"))
    }

    @Test
    fun protectedChatWordsAreNeverEditCorrected() {
        assertEquals("and", ac.correctionFor("andd"))
        ac.protectedWords = setOf("andd")
        assertNull(ac.correctionFor("andd"))
    }

    @Test
    fun extraTyposAreExactMatchesAtEveryStrengthAndLoseToTheShields() {
        ac.extraTypos = mapOf("anythign" to "anything")
        ac.acStrength = "gentle"
        assertEquals("anything", ac.correctionFor("anythign"))
        ac.noCorrect = "anythign"
        ac.applyDict()
        assertNull(ac.correctionFor("anythign"))
    }

    @Test
    fun contractionRulesRunBeforeTheTypoMapAndHonourContext() {
        ac.baseWords = fixture + "ill"          // the real dictionary has the adjective
        ac.applyDict()
        // "ill" is a real word: only after a word that makes the contraction the likely reading
        assertEquals("I’ll", ac.fixFor("ill", WordCtx(sentenceStart = true)))
        assertEquals("I’ll", ac.fixFor("ill", WordCtx(prev = "and")))
        assertNull(ac.fixFor("ill", WordCtx(prev = "feel")))
        assertNull(ac.fixFor("ill", WordCtx()))
        // an ALL-CAPS token gets the unambiguous forms only: never the context rules, never IM / IVE
        assertNull(ac.fixFor("ill", WordCtx(WordCtx.ALL_CAPS, sentenceStart = true)))
        assertNull(ac.fixFor("im", WordCtx(WordCtx.ALL_CAPS, sentenceStart = true)))
        assertEquals("don’t", ac.fixFor("dont", WordCtx(WordCtx.ALL_CAPS)))
    }

    @Test
    fun theNeverCorrectListBlocksApostropheFixesToo() {
        ac.noCorrect = "dont"
        ac.applyDict()
        assertNull(ac.correctionFor("dont"))
        ac.sessionNoCorrect.add("cant")
        assertNull(ac.correctionFor("cant"))
        assertEquals("won’t", ac.correctionFor("wont"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // WordCtx.parse: what the engine reads at a word boundary.
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun parseReadsShapeSentenceStartPreviousWordAndGluedTokens() {
        val a = WordCtx.parse("hello there ill ", "ill", " ")!!
        assertEquals(WordCtx.LOWER, a.shape)
        assertEquals("there", a.prev)
        assertFalse(a.sentenceStart)
        assertFalse(a.joined)

        val b = WordCtx.parse("See you. Ill ", "ill", " ")!!
        assertEquals(WordCtx.CAPITALISED, b.shape)
        assertTrue(b.sentenceStart)
        assertEquals("", b.prev)

        assertEquals(WordCtx.ALL_CAPS, WordCtx.parse("it is NASA ", "nasa", " ")!!.shape)
        assertEquals(WordCtx.MIXED, WordCtx.parse("an iPhone ", "iphone", " ")!!.shape)
        assertTrue(WordCtx.parse("ill ", "ill", " ")!!.sentenceStart)
        assertTrue(WordCtx.parse("line one\nill ", "ill", " ")!!.sentenceStart)
        assertTrue(WordCtx.parse("\"Stop.\" ill ", "ill", " ")!!.sentenceStart)
    }

    @Test
    fun parseMarksTokensThatAreNotWords() {
        assertTrue(WordCtx.parse("mail me at john@example ", "example", " ")!!.joined)
        assertTrue(WordCtx.parse("see www.example.", "example", ".")!!.joined)
        assertTrue(WordCtx.parse("#peoplr ", "peoplr", " ")!!.joined)
        assertTrue(WordCtx.parse("model x2peoplr ", "peoplr", " ")!!.joined)
        assertTrue(WordCtx.parse("peoplr2", "peoplr", "2")!!.joined)
        assertTrue(WordCtx.parse("well-peoplr ", "peoplr", " ")!!.joined)
        assertTrue(WordCtx.parse("a/peoplr ", "peoplr", " ")!!.joined)
        // `*` marks bold in markdown / chat apps: the words inside are prose (it flipped one DEV item, "*i'm sorry*")
        assertFalse(WordCtx.parse("it is *peoplr ", "peoplr", " ")!!.joined)
        assertFalse(WordCtx.parse("it is *peoplr*", "peoplr", "*")!!.joined)
        assertFalse(WordCtx.parse("hello peoplr,", "peoplr", ",")!!.joined)
    }

    // Review fix-up: the board puts a space after the comma BEFORE it reports the word, so the engine hands parse ", " as the breaker
    // (the earlier tests used a field that ends "," and never exercised that).
    @Test
    fun parseReadsTheTwoWordsBeforeInTheSameSentence() {
        val a = WordCtx.parse("she was so ill ", "ill", " ")!!
        assertEquals("so", a.prev)
        assertEquals("was", a.prev2)
        val b = WordCtx.parse("Ok. So ill ", "ill", " ")!!
        assertEquals("so", b.prev)
        assertEquals("a sentence end stands between", "", b.prev2)
        val c = WordCtx.parse("im so, ill ", "ill", " ")!!
        assertEquals("so", c.prev)
        assertEquals("im", c.prev2)
        assertEquals("", WordCtx.parse("2 so ill ", "ill", " ")!!.prev2)
        assertEquals("", WordCtx.parse("so ill ", "ill", " ")!!.prev2)
    }

    @Test
    fun parseSeesThroughTheBoardsAutoSpaceAfterAComma() {
        val a = WordCtx.parse("hello there ill, ", "ill", ", ")!!
        assertEquals("there", a.prev)
        assertFalse(a.joined)
        assertFalse(a.sentenceStart)
        val b = WordCtx.parse("See you. Ill, ", "ill", ", ")!!
        assertTrue(b.sentenceStart)
        assertEquals(WordCtx.CAPITALISED, b.shape)
        assertTrue(WordCtx.parse("#peoplr, ", "peoplr", ", ")!!.joined)
        assertNull("the field does not end with the comma pair", WordCtx.parse("hello peoplr ", "peoplr", ", "))
    }

    @Test
    fun parseReturnsNullWhenTheFieldDoesNotEndWithTheWord() {
        assertNull(WordCtx.parse("something else ", "ill", " "))
        assertNull(WordCtx.parse("ill", "ill", " "))
        assertNull(WordCtx.parse("", "ill", " "))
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
        // A layout where nothing neighbours anything: every fat-finger path dies, and a neighbouring-key slip is
        // priced as any other substitution (5 nats, not 2).
        val flat = Autocorrect(keyAdj = emptyMap())
        flat.baseWords = fixture
        flat.acStrength = "balanced"
        flat.applyDict()
        assertFalse(flat.isAdjSub("wprd", "word"))
        assertNull(flat.fatFingerFix("wprd"))
        assertEquals(5.0, flat.candidatesFor("wprd", 7.0, 1)[0].edit, 1e-6)
        assertEquals(2.0, ac.candidatesFor("wprd", 7.0, 1)[0].edit, 1e-6)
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
        ac.secondLanguageWords = setOf("teh", "pxozle", "peoplr")
        assertNull(ac.correctionFor("teh"))       // beats even the TYPO map
        assertNull(ac.correctionFor("peoplr"))
        assertTrue(ac.isProtected("teh"))
    }

    @Test
    fun csvParsingMatchesJsTrimAndFilterBoolean() {
        assertEquals(listOf("a", "b"), Autocorrect.splitCsv(" a , , b ,"))
        assertEquals(emptyList<String>(), Autocorrect.splitCsv(""))
        assertEquals(emptyList<String>(), Autocorrect.splitCsv("  , ,"))
        // JS String.prototype.trim also strips NBSP and the BOM, which
        // Character.isWhitespace() does not.
        assertEquals("x", Autocorrect.jsTrim("  ﻿ x   "))
        assertEquals(listOf("a", "b"), Autocorrect.splitCsv(" a ,﻿b　"))
        assertEquals(listOf("x"), Autocorrect.splitCsv(" x "))
    }

    // ──────────────────────────────────────────────────────────────────────
    // The tables themselves.
    // ──────────────────────────────────────────────────────────────────────

    // Changed in round 19: this used to compare the whole map, in order, against a dump of the JS object (81 entries).
    // The 54 apostrophe entries moved to ContractionPolicy (context-aware) and `thnx -> thanks` was dropped: it
    // expands text-speak, and there is no setting that asks for that.
    @Test
    fun typoMapHoldsOnlyRealTyposNoApostropheFormsAndNoTextSpeak() {
        assertEquals(31, Autocorrect.TYPO.size)
        assertEquals("the", Autocorrect.TYPO["teh"])
        assertEquals("a lot", Autocorrect.TYPO["alot"])
        assertEquals("you", Autocorrect.TYPO["yuo"])
        assertTrue(Autocorrect.TYPO.values.none { '’' in it })
        assertFalse(Autocorrect.TYPO.containsKey("thnx"))
        assertFalse(Autocorrect.TYPO.containsKey("dont"))
        assertTrue(ContractionPolicy.ALWAYS.containsKey("dont"))
        assertEquals("don’t", ContractionPolicy.ALWAYS["dont"])
    }

    // ── Round 22 fix-up: contractionFor, the contraction half of fixFor, for a field that asked for no suggestions ──

    @Test
    fun contractionForRestoresTheApostropheAndNothingElse() {
        assertEquals("I’m", ac.contractionFor("im"))
        assertEquals("don’t", ac.contractionFor("dont"))
        assertEquals("I’ll", ac.contractionFor("ill", WordCtx(prev = "and")))
        assertNull("ill after a linking verb is the adjective", ac.contractionFor("ill", WordCtx(prev = "feel")))
        assertNull("a look-alike word with no trigger before it", ac.contractionFor("lets", WordCtx(prev = "she")))
        // the typo map, the dictionary and the noisy channel are not part of it
        assertNull(ac.contractionFor("teh"))
        assertNull(ac.contractionFor("peoplr"))
        assertEquals("the typo map still answers fixFor", "the", ac.fixFor("teh"))
        assertEquals("people", ac.fixFor("peoplr", mid))
    }

    @Test
    fun contractionForKeepsTheShieldsOfFixFor() {
        assertNull("glued to a handle", ac.contractionFor("im", WordCtx(joined = true)))
        assertNull("a brand-cased token", ac.contractionFor("im", WordCtx(WordCtx.MIXED)))
        assertNull("shouted IM is an instant message", ac.contractionFor("im", WordCtx(WordCtx.ALL_CAPS)))
        assertEquals("DONT is not an acronym", "don’t", ac.contractionFor("dont", WordCtx(WordCtx.ALL_CAPS)))
        val a = withDict(fixture, "balanced")
        a.noCorrect = "dont"
        a.applyDict()
        assertNull("the never-correct list", a.contractionFor("dont"))
        a.sessionNoCorrect.add("im")
        assertNull("a fix the user reverted", a.contractionFor("im"))
        // and it answers exactly what fixFor does for every contraction stem
        for (stem in ContractionPolicy.STEMS) assertEquals(stem, ContractionPolicy.fixFor(stem), ac.contractionFor(stem))
    }

    @Test
    fun defaultKeyAdjacencyMatchesTheDerivedQwertyTable() {
        assertEquals(
            JS_KEY_ADJ,
            Autocorrect.DEFAULT_KEY_ADJ.entries.joinToString("|") { "${it.key}=${it.value}" },
        )
    }

    private companion object {
        /** The same dump of the JS KEY_ADJ the logic tests run against. */
        const val JS_KEY_ADJ =
            "q=was|w=qeasd|e=wrsdf|r=etdfg|t=ryfgh|y=tughj|u=yihjk|i=uojkl|o=ipkl|" +
            "p=ol|a=qwszx|s=qweadzxc|d=wersfxcv|f=ertdgcv|g=rtyfhv|h=tyugjb|" +
            "j=yuihkbn|k=uiojlbnm|l=iopknm|z=asx|x=asdzc|c=sdfxv|v=dfgc|b=hjkn|" +
            "n=jklbm|m=kln"
    }

    // ── My corrections: userRules is consulted right after the shields ────────────────────────────────

    @Test fun `a user rule beats the typo map and the noisy channel at every strength`() {
        ac.userRules = mapOf("teh" to "tha", "wethar" to "storm")
        assertEquals("tha", ac.fixFor("teh", mid))
        assertEquals("storm", ac.fixFor("wethar", mid))
        assertEquals("the", withDict(fixture, "balanced").also { it.userRules = emptyMap() }.fixFor("teh", mid))
        for (strength in listOf("gentle", "balanced", "aggressive")) {
            val a = withDict(fixture, strength).also { it.userRules = mapOf("wethar" to "storm") }
            assertEquals(strength, "storm", a.fixFor("wethar", mid))
        }
    }

    @Test fun `a user rule is held back by the shields`() {
        ac.userRules = mapOf("teh" to "tha")
        ac.noCorrect = "teh"; ac.applyDict()
        assertNull(ac.fixFor("teh", mid))
        ac.noCorrect = ""; ac.applyDict()
        assertEquals("tha", ac.fixFor("teh", mid))
        ac.sessionNoCorrect.add("teh")
        assertNull(ac.fixFor("teh", mid))
        ac.sessionNoCorrect.clear()
        assertNull(ac.fixFor("teh", WordCtx(WordCtx.LOWER, joined = true)))
        assertNull(ac.fixFor("teh", WordCtx(WordCtx.MIXED)))
        assertNull("no contraction-only path", ac.contractionFor("teh", mid))
    }

    @Test fun `a user rule also fires on a capitalised or shouted form the maps would call a name`() {
        ac.userRules = mapOf("teh" to "tha")
        assertEquals("tha", ac.fixFor("teh", WordCtx(WordCtx.CAPITALISED, sentenceStart = false, prev = "met")))
        assertEquals("tha", ac.fixFor("teh", WordCtx(WordCtx.ALL_CAPS)))
    }
}
