// The typing engine against a pretend text field: what a person types in, what ends up in the field.
#include "check.h"

#include "TypingEngine.h"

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
};

struct Session {
    Field field;
    TypingEngine engine{&field};

    explicit Session(const std::shared_ptr<Lexicon> &lex, const FieldTraits &traits = FieldTraits())
    {
        engine.setLexicon(lex);
        engine.setNeverCorrect({});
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
        longText(lex);
        speed(lex);
    }
    withoutData();
    return check::done("core_engine_test");
}
