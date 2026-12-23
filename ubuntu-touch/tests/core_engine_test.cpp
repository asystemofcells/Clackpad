// The typing engine against a pretend text field: what a person types in, what ends up in the field.
#include "check.h"

#include "TypingEngine.h"

#include <algorithm>
#include <chrono>
#include <cmath>

using namespace ckp;

namespace {

struct Field : TextTarget {
    U16 text;
    void edit(int deleteBefore, const U16 &insert) override
    {
        for (int i = 0; i < deleteBefore && !text.empty(); ++i) { // one Backspace removes one character
            const bool pair = text.size() >= 2 && text.back() >= 0xDC00 && text.back() <= 0xDFFF;
            text.erase(text.size() - (pair ? 2 : 1));
        }
        text += insert;
    }
    void stepBack(int steps) override { stepped += steps; }
    int stepped = 0;
};

struct Session {
    Field field;
    TypingEngine engine{&field};

    explicit Session(const std::shared_ptr<Lexicon> &lex, const FieldTraits &traits = FieldTraits())
    {
        engine.setLexicon(lex);
        engine.forgetAllWords(); // the lexicon is shared between the sessions
        engine.startField(traits);
    }
    /// Types like the board does: a one-shot capital where the engine asks for one.
    Session &type(const U16 &s)
    {
        for (const char16_t c : s) {
            if (c == u' ') engine.space();
            else if (c == u'\n') { engine.beforeReturn(); field.text += u"\n"; }
            else engine.typeText(U16(1, engine.wantsCapital() ? upperUnit(c) : c));
        }
        return *this;
    }
    std::string text() const { return toUtf8(field.text); }
    std::vector<std::string> strip(int max = 3)
    {
        std::vector<std::string> out;
        for (const auto &s : engine.suggestions(max)) out.push_back(toUtf8(s));
        return out;
    }
};

std::string typed(const std::shared_ptr<Lexicon> &lex, const U16 &s, const FieldTraits &t = FieldTraits()) { return Session(lex, t).type(s).text(); }

void corrections(const std::shared_ptr<Lexicon> &lex)
{
    EQUAL(typed(lex, u"cant "), "Can’t ");
    EQUAL(typed(lex, u"so teh cat"), "So the cat");
    EQUAL(typed(lex, u"i actaully think i'm ok."), "I actually think I'm ok.");
    EQUAL(typed(lex, u"we use nasa data"), "We use NASA data");
    EQUAL(typed(lex, u"he felt ill today and ill go "), "He felt ill today and I’ll go ");
    EQUAL(typed(lex, u"lol ok "), "Lol ok ");
    EQUAL(typed(lex, u"mail me at bob@teh.com "), "Mail me at bob@teh.com ");
    EQUAL(typed(lex, u"the end\nteh "), "The end\nThe ");
    EQUAL(typed(lex, u"a wrod, then"), "A word, then");
    EQUAL(typed(lex, u"dont\n"), "Don’t\n");
}

void spacesAndCapitals(const std::shared_ptr<Lexicon> &lex)
{
    EQUAL(typed(lex, u"hello  there"), "Hello. There");
    EQUAL(typed(lex, u"hello.  there"), "Hello.  There");
    EQUAL(typed(lex, u"really? yes"), "Really? Yes");
    FieldTraits plain;
    plain.autoCapitals = false;
    EQUAL(typed(lex, u"hello there. so i go ", plain), "hello there. so i go ");
}

void undo(const std::shared_ptr<Lexicon> &lex)
{
    Session s(lex);
    s.type(u"so teh ");
    EQUAL(s.text(), "So the ");
    EQUAL(toUtf8(s.engine.undoWord()), "teh");
    s.engine.backspace();
    EQUAL(s.text(), "So teh ");
    CHECK(s.engine.neverCorrect().count("teh") == 1);
    s.type(u"and teh ");
    EQUAL(s.text(), "So teh and teh ");
    s.engine.backspace();
    EQUAL(s.text(), "So teh and teh");

    Session t(lex);
    t.type(u"so teh.");
    EQUAL(t.text(), "So the.");
    t.engine.backspace();
    EQUAL(t.text(), "So teh");
    Session u(lex);
    u.type(u"so teh x");
    CHECK(u.engine.undoWord().empty()); // only straight after the correction
}

void caretMoves(const std::shared_ptr<Lexicon> &lex)
{
    // "wI'll": half a word typed, the caret goes elsewhere, and the old half must not leak into the new word.
    Session s(lex);
    s.type(u"hello wi");
    s.field.text = u"hello ";
    s.engine.syncContext(s.field.text);
    s.type(u"will ");
    EQUAL(s.text(), "hello will ");

    // The host reports the text we typed ourselves: nothing is lost.
    Session own(lex);
    own.type(u"so te");
    own.engine.syncContext(own.field.text);
    own.type(u"h ");
    EQUAL(own.text(), "So the ");

    // Letters added to a word that was already there are not a word of their own.
    Session mid(lex);
    mid.field.text = u"beaut";
    mid.engine.syncContext(mid.field.text);
    mid.type(u"teh ");
    EQUAL(mid.text(), "beautteh ");

    // Nothing is known about the text any more: no capital is forced.
    Session lost(lex);
    lost.engine.forgetContext();
    CHECK(!lost.engine.wantsCapital());
    lost.type(u"teh ");
    EQUAL(lost.text(), "the ");
}

void backspacing(const std::shared_ptr<Lexicon> &lex)
{
    Session s(lex);
    s.type(u"help");
    s.engine.backspace();
    EQUAL(s.text(), "Hel");
    s.type(u"lo ");
    s.engine.backspace();
    CHECK(!s.strip().empty());
    EQUAL(s.text(), "Hello");

    Session emoji(lex);
    emoji.field.text = u"ok 😀";
    emoji.engine.syncContext(emoji.field.text);
    emoji.engine.backspace();
    EQUAL(emoji.text(), "ok ");
    EQUAL(toUtf8(emoji.engine.context()), "ok ");

    Session empty(lex);
    empty.engine.backspace();
    EQUAL(empty.text(), "");
}

void strip(const std::shared_ptr<Lexicon> &lex)
{
    Session s(lex);
    s.type(u"thank ");
    EQUAL(s.strip().at(0), "you");
    s.engine.pick(u"you");
    EQUAL(s.text(), "Thank you ");
    s.type(u"so mu");
    EQUAL(s.strip().at(0), "much");
    s.engine.pick(u"much");
    EQUAL(s.text(), "Thank you so much ");
    s.type(u"  ");
    EQUAL(s.text(), "Thank you so much.  ");

    Session caps(lex);
    caps.type(u"hel");
    for (const auto &w : caps.strip()) CHECK(w[0] == 'H');
    Session slip(lex);
    slip.type(u"so peoplr");
    EQUAL(slip.strip().at(0), "people");
    EQUAL(int(slip.strip(3).size()) <= 3, true);
}

void fields(const std::shared_ptr<Lexicon> &lex)
{
    FieldTraits hidden;
    hidden.hidden = true;
    Session secret(lex, hidden);
    secret.type(u"teh cant  ");
    EQUAL(secret.text(), "teh cant  ");
    CHECK(secret.strip().empty());
    CHECK(secret.engine.neverCorrect().empty());

    FieldTraits literal;
    literal.literal = true;
    EQUAL(typed(lex, u"teh.example  ", literal), "teh.example  ");
    FieldTraits off;
    off.corrections = false;
    EQUAL(typed(lex, u"teh ", off), "Teh ");
    CHECK(!Session(lex, off).type(u"thank ").strip().empty());
    FieldTraits quiet;
    quiet.predictions = false;
    CHECK(Session(lex, quiet).type(u"thank ").strip().empty());
}

void gliding(const std::shared_ptr<Lexicon> &lex)
{
    KeyCenters board;
    const std::pair<const char *, double> rows[] = {{"qwertyuiop", 0.0}, {"asdfghjkl", 0.5}, {"zxcvbnm", 1.5}};
    for (int r = 0; r < 3; ++r)
        for (int i = 0; rows[r].first[i]; ++i) board.emplace_back(rows[r].first[i], Point{(i + rows[r].second) * 40 + 20, r * 56.0 + 28});
    const auto draw = [&](const std::string &w) {
        std::vector<Point> p;
        for (const char c : w)
            for (const auto &k : board)
                if (k.first == c) p.push_back(k.second);
        return p;
    };
    Session s(lex);
    CHECK(s.engine.glide(draw("hello"), board, 40, false, false));
    EQUAL(s.text(), "Hello ");
    CHECK(s.engine.glide(draw("people"), board, 40, false, false));
    EQUAL(s.text(), "Hello people ");
    const auto choices = s.engine.suggestions(3);
    CHECK(!choices.empty() && toUtf8(choices[0]) == "people");
    if (choices.size() > 1) {
        s.engine.pick(choices[1]);
        EQUAL(s.text(), "Hello " + toUtf8(choices[1]) + " ");
    }
    s.engine.backspace(); // takes the whole glided word back
    EQUAL(s.text(), "Hello ");
    s.type(u"wi");
    CHECK(s.engine.glide(draw("the"), board, 40, false, true));
    EQUAL(s.text(), "Hello wi THE ");
    CHECK(!s.engine.glide({{20, 28}}, board, 40, false, false));
    EQUAL(s.text(), "Hello wi THE ");
}

void withoutData()
{
    // Before the word list has loaded (or if it cannot be), every key still types.
    EQUAL(Session(nullptr).type(u"teh cat  ok").text(), "Teh cat. Ok");
    Session s(nullptr);
    CHECK(s.strip().empty());
    CHECK(!s.engine.glide({{0, 0}, {100, 0}}, {{'a', {0, 0}}}, 40, false, false));
}

void longText(const std::shared_ptr<Lexicon> &lex)
{
    Session s(lex);
    for (int i = 0; i < 400; ++i) s.type(u"some ");
    s.engine.syncContext(s.field.text);
    s.type(u"te");
    s.engine.syncContext(s.field.text);
    s.type(u"h ");
    EQUAL(toUtf8(s.field.text.substr(s.field.text.size() - 9)), "some the ");
    CHECK(s.engine.context().size() <= 1000);
}

/// Not a benchmark, a tripwire: a keystroke that takes this long on a desktop would be felt on a phone.
void speed(const std::shared_ptr<Lexicon> &lex)
{
    using Clock = std::chrono::steady_clock;
    Session s(lex);
    const auto start = Clock::now();
    int keys = 0;
    for (int i = 0; i < 10; ++i) {
        for (const char16_t c : U16(u"i will definately recieve the qucik parcle tomorow mornign ")) {
            s.type(U16(1, c));
            s.strip();
            ++keys;
        }
    }
    const double ms = std::chrono::duration<double, std::milli>(Clock::now() - start).count() / keys;
    std::cout << "average per key: " << ms << " ms\n";
    CHECK(ms < 20);
}

bool has(const std::vector<std::string> &v, const std::string &w) { return std::find(v.begin(), v.end(), w) != v.end(); }

// NativeTypingEngineTest / EngineParityCorrectionTests: "vernacular wiring".
void learning(const std::shared_ptr<Lexicon> &lex)
{
    Session s(lex);
    s.type(u"zibblequonk zibblequonk ");
    CHECK(s.engine.learned().promoted().empty());
    s.type(u"zibblequonk ");
    EQUAL(s.engine.learned().promoted(), std::vector<std::string>{"zibblequonk"});
    CHECK(has(s.type(u"ok zib").strip(), "zibblequonk"));
    EQUAL(s.engine.neverCorrect().size(), size_t(0));

    // Learned words are left alone, and their near misses are corrected to them.
    Session wrong(lex);
    EQUAL(wrong.type(u"a wnat ").text(), std::string("A want "));
    CHECK(wrong.engine.undoCorrection());
    CHECK(wrong.engine.learned().promoted().empty()); // twice so far
    EQUAL(wrong.type(u"wnat ").text(), std::string("A wnat wnat "));
    EQUAL(wrong.engine.learned().promoted(), std::vector<std::string>{"wnat"});
    wrong.engine.forgetWord("wnat");
    EQUAL(wrong.type(u"wnat ").text(), std::string("A wnat wnat want "));

    // With correction switched off, words are still learned and nothing is changed.
    Session off(lex);
    off.engine.setHelp(false, true);
    EQUAL(off.type(u"so teh wnat wnat wnat ").text(), std::string("So teh wnat wnat wnat "));
    CHECK(has(off.engine.learned().promoted(), "wnat"));

    Session silent(lex);
    silent.engine.setHelp(true, false);
    EQUAL(silent.type(u"so teh").strip().size(), size_t(0));

    // A dictionary word is never listed, but the phrase it is part of leads the strip.
    Session phrase(lex);
    phrase.type(u"thank zucchini thank zucchini thank zucchini ");
    CHECK(phrase.engine.learned().promoted().empty());
    EQUAL(phrase.type(u"thank ").strip(8)[0], std::string("zucchini"));
    CHECK(has(phrase.strip(8), "you"));
    EQUAL(phrase.type(u"z").strip()[0], std::string("zucchini"));

    // The user's own words come after what the model expects next.
    Session rest(lex);
    rest.type(u"zibblequonk zibblequonk zibblequonk so thank ");
    EQUAL(rest.strip(8)[0], std::string("you"));
    CHECK(has(rest.strip(8), "zibblequonk"));

    Session paused(lex);
    paused.engine.setLearning(false);
    paused.type(u"zibblequonk zibblequonk zibblequonk zibblequonk ");
    CHECK(paused.engine.learned().words().empty() && paused.engine.learned().pairs().empty());

    // A password, a field that asked for no suggestions, and an address teach nothing.
    FieldTraits hidden, silentField, literal;
    hidden.hidden = true;
    silentField.predictions = false;
    literal.literal = true;
    for (const FieldTraits &t : {hidden, silentField, literal}) {
        Session quiet(lex, t);
        quiet.type(u"zibblequonk zibblequonk zibblequonk zibblequonk hunter hunter ");
        CHECK(quiet.engine.learned().words().empty() && quiet.engine.learned().pairs().empty());
        CHECK(quiet.engine.neverCorrect().empty());
    }

    // The end of a word that was already there is not a word.
    Session tail(lex);
    for (int i = 0; i < 4; ++i) {
        tail.engine.syncContext(u"beaut" + U16(size_t(i), u'q'));
        tail.engine.typeText(u"xqz");
        tail.engine.space();
    }
    CHECK(tail.engine.learned().words().empty());

    // A learned word can be glided.
    KeyCenters keys;
    const std::string rows[] = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    for (int r = 0; r < 3; ++r)
        for (size_t c = 0; c < rows[r].size(); ++c) keys.emplace_back(rows[r][c], Point{double(c) * 40 + r * 20, r * 60.0});
    const auto stroke = [&keys](const std::string &word) {
        std::vector<Point> path;
        for (const char ch : word)
            for (const auto &k : keys)
                if (k.first == ch) path.push_back(k.second);
        return path;
    };
    Session glided(lex);
    glided.type(u"quophalz quophalz quophalz ");
    glided.engine.startField(FieldTraits());
    CHECK(glided.engine.glide(stroke("quophalz"), keys, 40, false, false));
    EQUAL(glided.strip(4)[0], std::string("Quophalz"));
    glided.engine.forgetAllWords();
}

void snippets(const std::shared_ptr<Lexicon> &lex)
{
    const auto lines = parseSnippets(u"/addr=221B Baker Street\nbad line\n=x\n /sig = Sent {date} \r\nbrb=be right back\nempty=\n");
    EQUAL(lines.size(), size_t(3));
    EQUAL(toUtf8(formatSnippets(lines)), std::string("/addr=221B Baker Street\n/sig=Sent {date}\nbrb=be right back\n"));
    EQUAL(toUtf8(cleanSnippet(u" /a ", u" one\ntwo ").text), std::string("one two"));
    CHECK(cleanSnippet(u"a=b", u"x").key.empty() && cleanSnippet(u"a b", u"x").key.empty() && cleanSnippet(u"a", u" ").key.empty());

    Session s(lex);
    s.engine.setSnippets(parseSnippets(u"/addr=123 Main St\nbrb=be right back\n/sig=Best,{cursor} Jane\n/d=on {date}\n/end=x{cursor}"));
    s.engine.fillIn = [](const U16 &t) { return replaced(t, u"{date}", u"1 May"); };
    EQUAL(s.type(u"/addr ").text(), std::string("123 Main St "));
    EQUAL(s.type(u"brb ").text(), std::string("123 Main St be right back "));
    EQUAL(s.type(u"xbrb ").text(), std::string("123 Main St be right back xbrb "));
    EQUAL(s.type(u"/d ").text(), std::string("123 Main St be right back xbrb on 1 May "));
    CHECK(!s.engine.undoCorrection());

    Session cursor(lex);
    cursor.engine.setSnippets(parseSnippets(u"/sig=Best,{cursor} Jane\n/end=x{cursor}"));
    EQUAL(cursor.type(u"/sig ").text(), std::string("Best, Jane "));
    EQUAL(cursor.field.stepped, 6);
    EQUAL(toUtf8(cursor.engine.context()), std::string("Best,"));
    cursor.field.stepped = 0;
    cursor.engine.startField(FieldTraits());
    cursor.type(u"/end ");
    EQUAL(cursor.field.stepped, 1);
    cursor.field.stepped = 0;
    cursor.engine.insertSnippet(u"a{cursor}b\U0001F600");
    EQUAL(cursor.field.stepped, 2);

    FieldTraits hidden;
    hidden.hidden = true;
    Session password(lex, hidden);
    password.engine.setSnippets(parseSnippets(u"brb=be right back"));
    EQUAL(password.type(u"brb ").text(), std::string("brb "));

    // An emoji or a clip ends a word without correcting it, and what follows starts afresh.
    Session put(lex);
    put.type(u"so teh");
    put.engine.insert(u"\U0001F600");
    EQUAL(put.text(), std::string("So teh\U0001F600"));
    EQUAL(put.type(u" teh ").text(), std::string("So teh\U0001F600 the "));
    put.engine.insert(u"recie");
    EQUAL(put.type(u"ve ").text(), std::string("So teh\U0001F600 the recieve "));
}

} // namespace

int main()
{
    const auto lex = Lexicon::load(CLACKPAD_TEST_DATA_DIR);
    CHECK(lex != nullptr);
    if (lex) {
        corrections(lex);
        spacesAndCapitals(lex);
        undo(lex);
        caretMoves(lex);
        backspacing(lex);
        strip(lex);
        fields(lex);
        gliding(lex);
        learning(lex);
        snippets(lex);
        longText(lex);
        speed(lex);
    }
    withoutData();
    return check::done("core_engine_test");
}
