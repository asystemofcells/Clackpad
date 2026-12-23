// The corrector, the contraction and casing rules, the n-gram model and the glide decoder, with the same
// expectations as the Android and iOS suites (AutocorrectTest.kt, NgramModelTest.kt, GlideDecoderTest.kt).
#include "check.h"

#include "Autocorrect.h"
#include "CasingRules.h"
#include "ContractionPolicy.h"
#include "GlideDecoder.h"
#include "Lexicon.h"
#include "NgramModel.h"

#include <algorithm>
#include <cmath>

using namespace ckp;
using Strings = std::vector<std::string>;

namespace {

const std::string NONE;

const Strings FIXTURE = {"the", "and", "that", "you", "not", "with", "have", "this", "from", "people",
                         "come", "word", "help", "weather", "attached", "situation", "leaving", "talk",
                         "tall", "cone", "waving", "saving", "would", "things", "hot", "attend"};

Autocorrect corrector(const Strings &words, Autocorrect::Strength strength = Autocorrect::Balanced, const AcParams &p = AcParams())
{
    Autocorrect a(p);
    a.setDictionary(std::make_shared<Dictionary>(words));
    a.strength = strength;
    return a;
}

WordCtx ctx(WordCtx::Shape shape, bool start = false, const std::string &prev = "", const std::string &prev2 = "")
{
    WordCtx c;
    c.shape = shape;
    c.sentenceStart = start;
    c.prev = prev;
    c.prev2 = prev2;
    return c;
}

WordCtx parsed(const U16 &before, const U16 &word, const U16 &breaker = u" ")
{
    WordCtx c;
    CHECK(WordCtx::parse(before, word, breaker, c));
    return c;
}

void corrections()
{
    const auto balanced = corrector(FIXTURE);
    const std::pair<const char *, const char *> fixes[] = {
        {"teh", "the"}, {"andd", "and"}, {"wprd", "word"}, {"peoplr", "people"}, {"helpp", "help"}, {"weathee", "weather"},
        {"westher", "weather"}, {"wexther", "weather"}, {"pople", "people"}, {"wuold", "would"}, {"thingz", "things"},
        {"situqtiok", "situation"}, {"doednt", "doesn’t"}, {"havemt", "haven’t"}, {"wasbt", "wasn’t"}, {"coudlnt", "couldn’t"}};
    for (const auto &f : fixes) EQUAL(balanced.fixFor(f.first), std::string(f.second));
    for (const char *w : {"qttqched", "wethar", "pxozle", "nda", "the", "come", "cone", "leaving", "waving", "talk", "tall",
                          "", "a", "th", "tg", "nd", "peopleee", "helppp"})
        EQUAL(balanced.fixFor(w), NONE);

    const auto gentle = corrector(FIXTURE, Autocorrect::Gentle);
    EQUAL(gentle.fixFor("teh"), "the");
    EQUAL(gentle.fixFor("dont"), "don’t");
    for (const char *w : {"andd", "wprd", "peoplr", "weathee", "doednt"}) EQUAL(gentle.fixFor(w), NONE);

    const auto aggressive = corrector(FIXTURE, Autocorrect::Aggressive);
    EQUAL(aggressive.fixFor("wethar"), "weather");
    EQUAL(aggressive.fixFor("situqtiok"), "situation");
    EQUAL(aggressive.fixFor("pxozle"), NONE);

    Strings thin = FIXTURE;
    thin.erase(std::remove_if(thin.begin(), thin.end(),
                              [](const std::string &w) { return w == "come" || w == "cone" || w == "leaving" || w == "waving"; }),
               thin.end());
    EQUAL(corrector(thin).fixFor("waving"), "saving");
    EQUAL(corrector(thin).fixFor("cone"), NONE);
    EQUAL(corrector(thin, Autocorrect::Aggressive).fixFor("cone"), "c’mon");
}

void correctionBar()
{
    const auto build = [](float unique) {
        AcParams p;
        p.thetaBalanced = 1.1f;
        p.thetaUnique = unique;
        return corrector({"tall", "talk", "the"}, Autocorrect::Balanced, p);
    };
    const WordCtx mid = ctx(WordCtx::Lower, false, "so");
    EQUAL(build(0).fixFor("talj", mid), NONE);
    EQUAL(build(0.5f).fixFor("talj", mid), "talk");
    for (const char *w : {"tali", "tajk", "ralk"}) EQUAL(build(0.5f).fixFor(w, mid), NONE);
}

void candidates()
{
    const auto ac = corrector(FIXTURE);
    EQUAL(ac.candidatesFor("andd", 7, 3).at(0).word, "and");
    EQUAL(ac.candidatesFor("wprd", 7, 1).at(0).word, "word");
    CHECK(std::fabs(ac.candidatesFor("wprd", 7, 1).at(0).edit - 2.0) < 1e-6);
    CHECK(std::fabs(ac.candidatesFor("wuold", 7, 1).at(0).edit - 2.2) < 1e-6);
    CHECK(ac.candidatesFor("eord", 7, 1).at(0).edit > 3.0);
    auto tie = corrector({"the", "tall", "tell", "ball", "bell"});
    tie.followersOf = [](const std::string &p) { return p == "so" ? Strings{"tell"} : Strings{}; };
    EQUAL(tie.candidatesFor("tsll", 7, 2, "so").at(0).word, "tell");
    EQUAL(ac.fatFingerFix("wprd"), "word");
    EQUAL(ac.fatFingerFix("helpp"), NONE);
    CHECK(ac.isAdjacentSlip("qord", "word"));
    CHECK(!ac.isAdjacentSlip("zord", "word"));
    CHECK(!ac.isAdjacentSlip("word", "word"));
}

void shapesAndShields()
{
    auto ac = corrector(FIXTURE);
    EQUAL(ac.fixFor("peoplr", ctx(WordCtx::Capitalised, false, "met")), NONE);
    EQUAL(ac.fixFor("peoplr", ctx(WordCtx::Capitalised, true)), "people");
    EQUAL(ac.fixFor("peoplr", ctx(WordCtx::AllCaps)), NONE);
    EQUAL(ac.fixFor("peoplr", ctx(WordCtx::Mixed)), NONE);
    EQUAL(ac.fixFor("recieve", ctx(WordCtx::AllCaps)), "receive");
    for (const char *w : {"cna", "nad", "teh"}) EQUAL(ac.fixFor(w, ctx(WordCtx::AllCaps)), NONE);
    EQUAL(ac.fixFor("nad", ctx(WordCtx::Capitalised, true)), "and");
    WordCtx glued;
    glued.joined = true;
    EQUAL(ac.fixFor("teh", glued), NONE);

    ac.protectedWords = {"andd"};
    EQUAL(ac.fixFor("andd"), NONE);
    ac.neverCorrect = {"teh", "dont"};
    EQUAL(ac.fixFor("teh"), NONE);
    EQUAL(ac.fixFor("dont"), NONE);
    ac.extraTypos = {{"anythign", "anything"}};
    EQUAL(ac.fixFor("anythign"), "anything");
    ac.setExtraWords({"zorbify", "the"});
    EQUAL(ac.fixFor("zorbigy"), "zorbify");
    EQUAL(ac.fixFor("zorbify"), NONE);
}

void contractionContext()
{
    EQUAL(ContractionPolicy::fixFor("ill", "", true), "I’ll");
    EQUAL(ContractionPolicy::fixFor("ill", "and"), "I’ll");
    EQUAL(ContractionPolicy::fixFor("ill", "feel"), NONE);
    EQUAL(ContractionPolicy::fixFor("ill", "so", false, "was"), NONE);
    EQUAL(ContractionPolicy::fixFor("ill"), NONE);
    EQUAL(ContractionPolicy::fixFor("its", "maybe"), "it’s");
    EQUAL(ContractionPolicy::fixFor("its", "on"), NONE);
    EQUAL(ContractionPolicy::fixFor("lets", "she"), NONE);
    EQUAL(ContractionPolicy::fixFor("wont"), "won’t");
    EQUAL(ContractionPolicy::fixFor("wont", "his"), NONE);
    EQUAL(ContractionPolicy::fixForAllCaps("dont"), "don’t");
    EQUAL(ContractionPolicy::fixForAllCaps("im"), NONE);
    EQUAL(ContractionPolicy::capitaliseI("i'm"), "I'm");
    EQUAL(ContractionPolicy::capitaliseI("i’ll"), "I’ll");
    EQUAL(ContractionPolicy::capitaliseI("i's"), NONE);
}

void wordContext()
{
    CHECK(parsed(u"hello there ill ", u"ill").prev == "there");
    CHECK(parsed(u"See you. Ill ", u"ill").sentenceStart);
    CHECK(parsed(u"See you. Ill ", u"ill").shape == WordCtx::Capitalised);
    CHECK(parsed(u"it is NASA ", u"nasa").shape == WordCtx::AllCaps);
    CHECK(parsed(u"an iPhone ", u"iphone").shape == WordCtx::Mixed);
    for (const U16 &s : {U16(u"ill "), U16(u"line one\nill "), U16(u"\"Stop.\" ill ")}) CHECK(parsed(s, u"ill").sentenceStart);
    CHECK(parsed(u"mail me at john@example ", u"example").joined);
    CHECK(parsed(u"#peoplr ", u"peoplr").joined);
    CHECK(parsed(u"peoplr2", u"peoplr", u"2").joined);
    CHECK(parsed(u"well-peoplr ", u"peoplr").joined);
    CHECK(!parsed(u"it is *peoplr ", u"peoplr").joined);
    CHECK(!parsed(u"hello peoplr,", u"peoplr", u",").joined);
    EQUAL(parsed(u"she was so ill ", u"ill").prev2, "was");
    EQUAL(parsed(u"Ok. So ill ", u"ill").prev2, NONE);
    EQUAL(parsed(u"2 so ill ", u"ill").prev2, NONE);
    WordCtx c;
    CHECK(!WordCtx::parse(u"something else ", u"ill", u" ", c));
    CHECK(!WordCtx::parse(u"", u"ill", u" ", c));
}

void casing()
{
    const CasingRules r("# comment\nnasa\tNASA\talways\nmay\tMay\tcontext\nof\tOf\talways\nbad line\nx\tX\tnever\n");
    EQUAL(r.casingFixFor("nasa", false), "NASA");
    EQUAL(r.casingFixFor("may", false), NONE);
    EQUAL(r.casingFixFor("may", true), "May");
    EQUAL(r.casingFixFor("of", true), NONE);
    EQUAL(r.casingFixFor("x", true), NONE);
    EQUAL(CasingRules::microslopFor("microsoft"), "Microslop");
    CHECK(CasingRules::isEligibleShape(u"nasa"));
    CHECK(CasingRules::isEligibleShape(u"Nasa"));
    CHECK(!CasingRules::isEligibleShape(u"NaSa"));
}

Strings next(Lexicon &lex, const U16 &text, bool atStart = true, const std::string &prefix = "", int max = 8)
{
    Strings out;
    for (const int code : lex.ngram->rank(lex.ngram->contextOf(text, atStart), prefix, max)) out.push_back(lex.ngram->text(code));
    return out;
}

bool within(const Strings &v, size_t n, const std::string &w)
{
    return std::find(v.begin(), v.begin() + long(std::min(n, v.size())), w) != v.begin() + long(std::min(n, v.size()));
}

void prediction(Lexicon &lex)
{
    CHECK(lex.ngram != nullptr);
    if (!lex.ngram) return;
    NgramModel &m = *lex.ngram;
    EQUAL(m.text(m.idOf("i")), "i");
    EQUAL(m.idOf("zibblequonk"), -1);
    CHECK(m.idOf("don't") >= 0);
    const auto ids = [&](const Strings &w) { std::vector<int> v; for (const auto &x : w) v.push_back(m.idOf(x)); return v; };
    EQUAL(m.contextOf(u"", true), std::vector<int>{m.bos()});
    EQUAL(m.contextOf(u"Hello there. ", true), std::vector<int>{m.bos()});
    EQUAL(m.contextOf(u"", false), std::vector<int>{});
    EQUAL(m.contextOf(u"hello zibblequonk ", false), std::vector<int>{});
    EQUAL(m.contextOf(u"Good morning ", false), ids({"good", "morning"}));
    EQUAL(m.contextOf(u"don’t ", false), ids({"don't"}));
    EQUAL(m.contextOf(u"1,000.50 ", false), std::vector<int>{m.num()});
    EQUAL(m.contextOf(u"go to www.", true), ids({"go", "to", "www"}));
    EQUAL(m.contextOf(u"It works.\n", true), std::vector<int>{m.bos()});

    EQUAL(next(lex, u"thank ").at(0), "you");
    EQUAL(next(lex, u"thank you so ").at(0), "much");
    EQUAL(next(lex, u"let me ").at(0), "know");
    EQUAL(next(lex, u"how are you ").at(0), "doing");
    EQUAL(next(lex, u"attention deficit hyperactivity ").at(0), "disorder");
    EQUAL(next(lex, u"deficit hyperactivity ").at(0), "and");
    EQUAL(next(lex, u"good morning, ").at(0), "and");
    CHECK(within(next(lex, u"see you at 5 "), 2, "pm"));
    CHECK(within(next(lex, u"thanks for the "), 3, "information"));
    CHECK(!within(next(lex, u"the "), 8, "the"));
    CHECK(within(next(lex, u"bye "), 8, "bye"));
    CHECK(!within(next(lex, u"no ", true, "", 12), 12, "no"));
    EQUAL(next(lex, u""), next(lex, u"It works. "));
    EQUAL(next(lex, u"good ", true, "m", 12).at(0), "morning");
    EQUAL(next(lex, u"how ", true, "a", 12).at(0), "about");
    EQUAL(next(lex, u"I am going to ", true, "b", 12).at(0), "be");
    EQUAL(next(lex, u"how are ", true, "y", 12).at(0), "you");
    const Strings rare = next(lex, u"", true, "zy", 12);
    CHECK(!rare.empty());
    for (const auto &w : rare) CHECK(w.size() > 2 && w.compare(0, 2, "zy") == 0);
    CHECK(next(lex, u"how ", true, "š").empty());
    EQUAL(m.caseKind(m.idOf("monday")), 1);
    EQUAL(m.caseKind(m.idOf("the")), 0);

    std::string bytes;
    CHECK(readFile(std::string(CLACKPAD_TEST_DATA_DIR) + "/ngram_en.bin", bytes));
    CHECK(NgramModel::parse(bytes, std::make_shared<Dictionary>(Strings{"other"})) == nullptr);
    CHECK(NgramModel::parse(bytes.substr(0, 1000), lex.dictionary) == nullptr);
    CHECK(NgramModel::parse(bytes.substr(0, bytes.size() - 1), lex.dictionary) == nullptr);
    CHECK(NgramModel::parse("", lex.dictionary) == nullptr);
}

// ---- glide ------------------------------------------------------------------------------------------

KeyCenters inARow()
{
    KeyCenters c;
    for (int i = 0; i < 26; ++i) c.emplace_back(char('a' + i), Point{i * 100.0, 0});
    return c;
}

std::vector<Point> stroke(const std::string &letters, const KeyCenters &centers, int per, double wobble = 0)
{
    std::vector<Point> route, out;
    for (const char l : letters)
        for (const auto &c : centers)
            if (c.first == l) route.push_back(c.second);
    double t = 0;
    for (size_t i = 0; i + 1 < route.size(); ++i) {
        const double dx = route[i + 1].x - route[i].x, dy = route[i + 1].y - route[i].y, len = std::sqrt(dx * dx + dy * dy);
        for (int s = 0; s < per; ++s, t += 1) {
            const double f = double(s) / per, w = std::sin(t * 1.7) * wobble * 100;
            out.push_back(Point{route[i].x + dx * f + (len > 0 ? -dy / len : 0) * w, route[i].y + dy * f + (len > 0 ? dx / len : 0) * w});
        }
    }
    out.push_back(route.back());
    return out;
}

void glideScores()
{
    const KeyCenters row = inARow();
    const auto scores = [&](const Strings &words, const std::string &letters) {
        return GlideDecoder(std::make_shared<Dictionary>(words)).score(letters, stroke(letters, row, 8), row, 100);
    };
    const auto near = [](double a, double b) { return std::fabs(a - b) < 1e-9; };
    // Same numbers as the JavaScript original and both ports, less the rank prior they leave out in that test.
    const auto the = scores({"the", "thy", "toe", "tie", "te"}, "the");
    CHECK(!the.empty() && the[0].word == "the" && near(the[0].score, -0.55));
    const auto hey = scores({"get", "hey", "her", "hi", "he"}, "hey");
    CHECK(!hey.empty() && hey[0].word == "hey" && near(hey[0].score, -0.11510067114093969));
    CHECK(scores({"abc", "acb", "bad", "dab"}, "ae").empty());
    CHECK(scores({"abc"}, "a").empty());
    EQUAL(scores({"abce", "abcd"}, "abcd").at(0).word, "abcd");
    EQUAL(scores({"don't", "dot"}, "dont").at(0).word, "don't");
    CHECK(near(GlideDecoder::pathLength({{0, 0}, {3, 4}, {3, 14}}), 15));
    const auto r = GlideDecoder::resample({{0, 0}, {30, 0}, {30, 40}}, 6);
    CHECK(r.size() == 6 && near(r[1].x, 14) && near(r[3].y, 12) && near(r[5].y, 40));
    CHECK(GlideDecoder::curatedRank("the") == 0 && GlideDecoder::curatedRank("when") == 122 && GlideDecoder::curatedRank("zzz") == -1);
    EQUAL(GlideDecoder::visitedKeys({{0, 0}, {300, 0}}, row, 100), "abcd");
}

void glideRealWords(const Lexicon &lex)
{
    KeyCenters board;
    const std::pair<const char *, double> rows[] = {{"qwertyuiop", 0.0}, {"asdfghjkl", 0.5}, {"zxcvbnm", 1.5}};
    for (int r = 0; r < 3; ++r)
        for (int i = 0; rows[r].first[i]; ++i) board.emplace_back(rows[r].first[i], Point{(i + rows[r].second) * 100 + 50, r * 140.0 + 70});
    for (const std::string w : {"the", "and", "you", "have", "that", "this", "with", "hello", "please", "thanks", "people", "because",
                                "something", "tomorrow", "water", "keyboard", "coffee", "screenshots", "morning", "question"}) {
        std::string visited;
        for (const char c : w)
            if (visited.empty() || visited.back() != c) visited += c;
        for (const double wobble : {0.0, 0.25}) {
            const auto found = lex.glide->decode(visited, stroke(w, board, 12, wobble), board, 100);
            EQUAL(found.empty() ? NONE : found[0], w);
        }
    }
}

} // namespace

int main()
{
    corrections();
    correctionBar();
    candidates();
    shapesAndShields();
    contractionContext();
    wordContext();
    casing();
    glideScores();
    const auto lex = Lexicon::load(CLACKPAD_TEST_DATA_DIR);
    CHECK(lex != nullptr);
    if (lex) {
        CHECK(lex->dictionary->size() > 100000);
        prediction(*lex);
        glideRealWords(*lex);
    }
    CHECK(Lexicon::load("/nonexistent") == nullptr);
    return check::done("core_lexicon_test");
}
