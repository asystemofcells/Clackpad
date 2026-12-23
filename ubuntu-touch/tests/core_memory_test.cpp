// What the keyboard remembers: learned words (NativeVernacularTest) and copied texts (ToolsClipTests).
#include "check.h"

#include "ClipHistory.h"
#include "LearnedWords.h"

using namespace ckp;

namespace {

using Words = std::vector<std::string>;

void words()
{
    LearnedWords w;
    CHECK(!w.observe("zibblequonk", false));
    CHECK(!w.observe("zibblequonk", false));
    CHECK(w.promoted().empty());
    CHECK(w.observe("zibblequonk", false)); // the third time
    CHECK(!w.observe("zibblequonk", false));
    EQUAL(w.promoted(), Words{"zibblequonk"});
    for (int i = 0; i < 1005; ++i) w.observe("clackpad", false);
    EQUAL(w.promoted(), (Words{"clackpad", "zibblequonk"}));
    EQUAL(w.words().count("clackpad"), 999);

    for (const char *bad : {"", "a", "x1", "Bad", "'tis", "way-too", "waytoolongawordtobearealoneandmore"}) CHECK(!LearnedWords::isLearnable(bad));
    CHECK(LearnedWords::isLearnable("don't"));

    LearnedWords known;
    for (int i = 0; i < 4; ++i) known.observe("different", true);
    CHECK(known.promoted().empty() && known.words().empty());
    EQUAL(known.pairs().count("different different"), 3);
}

void phrases()
{
    LearnedWords w;
    const auto pair = [&w](int times) {
        for (int i = 0; i < times; ++i) { w.breakChain(); w.observe("good", true); w.observe("morning", true); }
    };
    pair(2);
    CHECK(w.followers("good", "", 4).empty());
    pair(1);
    EQUAL(w.followers("good", "", 4), Words{"morning"});
    EQUAL(w.followers("good", "mor", 4), Words{"morning"});
    CHECK(w.followers("good", "morning", 4).empty());
    CHECK(w.followers("", "", 4).empty());

    // A word that is not tracked as a pair leaves the chain alone; one that is no word ends it.
    LearnedWords chain;
    chain.observe("hello", true);
    chain.observe("teh", false, false);
    chain.observe("teh", false, false);
    CHECK(chain.pairs().empty());
    chain.observe("there", true);
    EQUAL(chain.pairs().count("hello there"), 1);
    chain.observe("x1", false);
    chain.observe("again", true);
    EQUAL(chain.pairs().entries().size(), size_t(1));

    chain.enabled = false;
    chain.observe("one", false);
    chain.enabled = true;
    chain.observe("two", false);
    EQUAL(chain.pairs().entries().size(), size_t(1));
}

void forgetting()
{
    LearnedWords w;
    for (int i = 0; i < 3; ++i) { w.observe("my", true); w.observe("exx", false); w.observe("other", true); }
    const unsigned long before = w.version();
    w.forget("exx");
    CHECK(w.version() != before);
    CHECK(w.promoted().empty());
    EQUAL(w.pairs().count("my exx"), 0);
    EQUAL(w.pairs().count("exx other"), 0);
    EQUAL(w.pairs().count("other my"), 2);

    // Too many: the strongest stay.
    for (int i = 0; i < 5; ++i) w.observe("keeper", false);
    std::string name = "aaa";
    for (int i = 0; i < 1500; ++i) {
        w.observe(name, false);
        for (size_t k = 3; k-- > 0;) { if (name[k] != 'z') { ++name[k]; break; } name[k] = 'a'; }
    }
    CHECK(w.words().entries().size() <= LearnedWords::MAX_WORDS);
    CHECK(w.pairs().entries().size() <= LearnedWords::MAX_PAIRS);
    EQUAL(w.words().count("keeper"), 5);
    EQUAL(w.words().count("aaa"), 0);

    w.restore({{"different", 5}, {"BAD", 2}, {"x1", 3}, {"a", 1}, {"huge", 5000}, {"zero", 0}}, {{"a b", 3}, {"good day", 4}, {"one two three", 9}, {"x", 1}});
    EQUAL(w.words().entries().size(), size_t(2));
    EQUAL(w.words().count("huge"), 999);
    EQUAL(w.pairs().entries().size(), size_t(1));
    w.forgetAll();
    CHECK(w.words().empty() && w.pairs().empty());
}

void clips()
{
    for (const char16_t *secret : {u"4111 1111 1111 1111", u"4111-1111-1111-1111", u"123456", u"sk_live_AbCdEf0123456789xyz"}) CHECK(looksSensitive(secret));
    for (const char16_t *plain : {u"4111 1111 1111 1112", u"123", u"123456789", u"https://example.com/AbCdEf0123456789xyz", u"averyveryverylonglowercaseword",
                                  u"hello world this is long text", u""}) CHECK(!looksSensitive(plain));

    ClipHistory h;
    const int64_t hour = 60 * 60 * 1000;
    CHECK(!h.record(u"  \n ", 0));
    CHECK(h.record(u" one ", 0));
    CHECK(!h.record(u"one", 1));
    CHECK(h.record(u"two", hour));
    CHECK(h.pin(u"one", true));
    CHECK(h.record(u"one", 2 * hour)); // again: to the front, and still pinned
    EQUAL(h.clips().size(), size_t(2));
    CHECK(h.clips()[0].text == u"one" && h.clips()[0].pinned);
    CHECK(!h.purge(20 * hour));
    CHECK(h.purge(26 * hour));
    EQUAL(h.clips().size(), size_t(1)); // only the pinned one outlives the day
    for (int i = 0; i < 30; ++i) h.record(u"clip " + toUtf16(std::to_string(i)), 27 * hour);
    EQUAL(h.clips().size(), size_t(20));
    CHECK(h.clips().back().text == u"one");
    CHECK(h.remove(u"one"));
    CHECK(!h.remove(u"one"));
    CHECK(!h.record(U16(ClipHistory::MAX_LENGTH + 1, u'x'), 28 * hour));
    h.clear();
    CHECK(h.clips().empty());
}

} // namespace

int main()
{
    words();
    phrases();
    forgetting();
    clips();
    return check::done("core_memory_test");
}
