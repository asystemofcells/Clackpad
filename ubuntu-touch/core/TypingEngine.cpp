#include "TypingEngine.h"

#include "ContractionPolicy.h"

#include <algorithm>

namespace ckp {

namespace {

const size_t KEEP = 400;   // characters of context kept
const size_t CONTEXT = 100; // characters the prediction model looks at

bool isSimpleLower(const std::string &w)
{
    if (w.empty()) return false;
    for (const char c : w)
        if (c < 'a' || c > 'z') return false;
    return true;
}

/// Lower case with straight apostrophes: how words are listed in the dictionary.
std::string key(const U16 &typed)
{
    U16 w = lower(typed);
    std::replace(w.begin(), w.end(), char16_t(0x2019), char16_t(0x27));
    return toUtf8(w);
}

/// The last word of `before`, in lower case; punctuation in between is skipped, as on Android.
std::string previousWord(const U16 &before)
{
    size_t end = before.size();
    while (end > 0 && !isLetter(before[end - 1])) --end;
    return key(trailingWord(before.substr(0, end)));
}

bool isAllCaps(const U16 &w) { return w.size() > 1 && w == upper(w) && w != lower(w); }
bool startsUpper(const U16 &w) { return !w.empty() && w[0] != lowerUnit(w[0]); }

U16 cased(const std::string &word, bool capital, bool allCaps)
{
    const U16 w = toUtf16(word);
    return allCaps ? upper(w) : capital ? capFirst(w) : w;
}

} // namespace

void TypingEngine::setLexicon(std::shared_ptr<Lexicon> lexicon)
{
    m_lex = std::move(lexicon);
    useLearned();
}

void TypingEngine::setNeverCorrect(const std::unordered_set<std::string> &words)
{
    m_never = words;
    useLearned();
}

void TypingEngine::setLearning(bool on)
{
    m_learned.enabled = on;
    m_learned.breakChain();
    useLearned();
}

/// Hands the learned words to the corrector and the glide decoder: they count as words and are left alone.
void TypingEngine::useLearned()
{
    if (!m_lex) return;
    const std::vector<std::string> words = m_learned.enabled ? m_learned.promoted() : std::vector<std::string>();
    m_lex->autocorrect.setExtraWords(words);
    if (m_lex->glide) m_lex->glide->setExtraWords(words);
    m_lex->autocorrect.neverCorrect = m_never;
    m_lex->autocorrect.neverCorrect.insert(words.begin(), words.end());
}

void TypingEngine::restoreLearned(const std::vector<WordCounts::Entry> &words, const std::vector<WordCounts::Entry> &pairs)
{
    m_learned.restore(words, pairs);
    useLearned();
}

void TypingEngine::forgetWord(const std::string &word)
{
    m_learned.forget(word);
    m_never.erase(word);
    useLearned();
}

void TypingEngine::forgetAllWords()
{
    m_learned.forgetAll();
    m_never.clear();
    useLearned();
}

/// A word that was closed as typed. One that starts in the middle of another is not a word of the user's.
void TypingEngine::observe(const U16 &typed, bool trackPair)
{
    if (!learnsHere() || !m_lex) {
        m_learned.breakChain();
        return;
    }
    const std::string word = key(typed);
    if (m_learned.observe(word, m_lex->autocorrect.isWord(word), trackPair)) useLearned();
}

void TypingEngine::clearTransient()
{
    m_fix = Fix();
    m_glided.clear();
    m_glideLead.clear();
    m_glideChoices.clear();
    m_plainSpace = false;
}

void TypingEngine::startField(const FieldTraits &traits)
{
    m_field = traits;
    m_learned.breakChain();
    m_text.clear();
    m_word.clear();
    m_fromStart = true;
    m_casingSignal = false;
    clearTransient();
}

void TypingEngine::syncContext(const U16 &before)
{
    const U16 tail = before.size() > KEEP ? before.substr(before.size() - KEEP) : before;
    // The same text, seen through a shorter or a longer window: keep the word in progress.
    const bool windowed = tail.size() < before.size();
    if (tail == m_text || (windowed && endsWith(m_text, tail))) return;
    if (!m_fromStart && !m_text.empty() && endsWith(tail, m_text)) {
        m_text = tail;
        m_fromStart = !windowed;
        return;
    }
    m_text = tail;
    m_fromStart = tail.size() == before.size();
    m_word.clear();
    m_casingSignal = false;
    clearTransient();
}

void TypingEngine::forgetContext()
{
    m_text.clear();
    m_fromStart = false;
    m_word.clear();
    m_casingSignal = false;
    clearTransient();
}

void TypingEngine::edit(size_t deleteBefore, const U16 &text)
{
    const size_t removed = std::min(deleteBefore, m_text.size());
    m_text.erase(m_text.size() - removed);
    m_text += text;
    if (m_text.size() > KEEP * 2) {
        m_text.erase(0, m_text.size() - KEEP);
        m_fromStart = false;
    }
    m_target->edit(int(deleteBefore), text);
}

/// False when the caret was put inside or right after a word that was already there: "beaut|" + "ful" is
/// not the word "ful", so it is left alone.
bool TypingEngine::wordIsWhole(size_t length) const
{
    return m_text.size() < length || m_text.size() == length || !isWordChar(m_text[m_text.size() - length - 1]);
}

bool TypingEngine::wantsCapital() const
{
    if (!m_field.autoCapitals || m_field.literal || m_field.hidden || !m_word.empty()) return false;
    if (m_text.empty()) return m_fromStart;
    return sentenceStartArmed(m_text);
}

void TypingEngine::typeText(const U16 &text)
{
    if (text.empty()) return;
    const bool apostropheInWord = text.size() == 1 && isApostrophe(text[0]) && !m_word.empty();
    if (isLetter(text[0]) || apostropheInWord) {
        clearTransient();
        m_word += text;
        edit(0, text);
        return;
    }
    closeWord(text, true);
}

void TypingEngine::insert(const U16 &text)
{
    if (text.empty()) return;
    clearTransient();
    m_word.clear();
    m_learned.breakChain();
    edit(0, text);
}

void TypingEngine::expand(size_t deleteBefore, const U16 &text, const U16 &tail)
{
    clearTransient();
    m_word.clear();
    m_learned.breakChain();
    const auto parts = splitAtCursor(fillIn ? fillIn(text) : text);
    const U16 after = parts.second + tail;
    edit(deleteBefore, parts.first + after);
    if (after.empty() || text.find(u"{cursor}") == U16::npos) return;
    m_text.erase(m_text.size() - after.size());
    int steps = 0;
    for (const char16_t c : after) steps += c < 0xDC00 || c > 0xDFFF; // a pair is one step
    m_target->stepBack(steps);
}

void TypingEngine::space()
{
    if (!m_field.hidden) {
        if (const Snippet *const s = snippetAt(m_snippets, m_text)) {
            expand(s->key.size(), s->text, u" ");
            return;
        }
    }
    if (m_word.empty() && m_plainSpace && !m_field.literal && !m_field.hidden && m_text.size() >= 2 && m_text.back() == u' ' &&
        !isSpace(m_text[m_text.size() - 2]) && !isTerminal(m_text[m_text.size() - 2])) {
        clearTransient();
        edit(1, u". ");
        return;
    }
    closeWord(u" ", true);
    m_plainSpace = true;
}

void TypingEngine::beforeReturn()
{
    closeWord(u"\n", false);
    m_fix = Fix(); // the Return key has gone by the time an undo could be asked for
}

U16 TypingEngine::fixFor(const U16 &typed, const U16 &breaker)
{
    if (!m_lex || !m_corrections || m_field.hidden || m_field.literal || !m_field.corrections || !wordIsWhole(typed.size())) return U16();
    const std::string word = key(typed);
    if (typed == u"i") return m_field.autoCapitals ? U16(u"I") : U16();
    WordCtx ctx;
    if (!WordCtx::parse(m_text + breaker, typed, breaker, ctx) || ctx.joined) return U16();

    const std::string withI = ContractionPolicy::capitaliseI(word);
    if (!withI.empty()) return m_never.count(word) || !startsWith(toUtf8(typed), "i") ? U16() : u"I" + typed.substr(1);
    if (word.size() < 2 || !isSimpleLower(word)) return U16();

    std::string fix;
    const bool prevSignal = m_casingSignal;
    m_casingSignal = m_lex->casing.isCasingEntry(word);
    if (!m_never.count(word) && CasingRules::isEligibleShape(typed)) {
        fix = CasingRules::microslopFor(word);
        if (fix.empty()) fix = m_lex->casing.casingFixFor(word, prevSignal);
        if (!fix.empty()) return toUtf16(fix);
    }
    fix = m_lex->autocorrect.fixFor(word, ctx);
    if (fix.empty() || fix == word) return U16();
    return cased(fix, startsUpper(typed), isAllCaps(typed));
}

/// Ends the word being typed with `breaker`, correcting it when a rule says so.
void TypingEngine::closeWord(const U16 &breaker, bool insertBreaker)
{
    const U16 typed = m_word;
    const U16 fix = typed.empty() ? U16() : fixFor(typed, breaker);
    if (!typed.empty() && (fix.empty() || fix == typed) && wordIsWhole(typed.size())) observe(typed);
    clearTransient();
    m_word.clear();
    const U16 tail = insertBreaker ? breaker : U16();
    if (!fix.empty() && fix != typed) {
        edit(typed.size(), fix + tail);
        m_fix.active = typed != u"i";
        m_fix.from = typed;
        m_fix.to = fix;
        m_fix.tail = tail;
    } else if (!tail.empty()) {
        edit(0, tail);
    }
    if (!insertBreaker) m_text += breaker;
}

bool TypingEngine::undoCorrection()
{
    if (!m_fix.active || !endsWith(m_text, m_fix.to + m_fix.tail)) return false;
    const Fix fix = m_fix;
    clearTransient();
    // After a space the space stays; any other key that closed the word goes, so it can be typed again.
    const U16 tail = fix.tail == u" " ? fix.tail : U16();
    edit(fix.to.size() + fix.tail.size(), fix.from + tail);
    m_word = tail.empty() ? fix.from : U16();
    if (!m_field.hidden) {
        m_never.insert(key(fix.from));
        if (m_lex) m_lex->autocorrect.neverCorrect.insert(key(fix.from));
        // The user insisted on it, which counts twice.
        observe(fix.from);
        observe(fix.from, false);
    }
    return true;
}

void TypingEngine::backspace()
{
    if (undoCorrection()) return;
    if (!m_glided.empty() && endsWith(m_text, m_glideLead + m_glided + u" ")) {
        const size_t length = m_glideLead.size() + m_glided.size() + 1;
        clearTransient();
        edit(length, U16());
        return;
    }
    clearTransient();
    // A character outside the basic plane (most emoji) is two units here and one Backspace for the host.
    if (m_text.size() >= 2 && m_text.back() >= 0xDC00 && m_text.back() <= 0xDFFF) m_text.pop_back();
    if (!m_text.empty()) m_text.pop_back();
    m_word = trailingWord(m_text);
    m_target->edit(1, U16());
}

void TypingEngine::pick(const U16 &word)
{
    if (word.empty()) return;
    if (!m_glided.empty() && endsWith(m_text, m_glided + u" ") &&
        std::find(m_glideChoices.begin(), m_glideChoices.end(), word) != m_glideChoices.end()) {
        if (word == m_glided) return;
        const size_t length = m_glided.size() + 1;
        m_glided = word;
        edit(length, word + u" ");
        return;
    }
    const size_t length = m_word.size();
    clearTransient();
    m_word.clear();
    edit(length, word + u" ");
    m_plainSpace = true;
}

bool TypingEngine::glide(const std::vector<Point> &path, const KeyCenters &centers, double keyWidth, bool capital, bool allCaps)
{
    if (!m_lex || !m_lex->glide) return false;
    const auto words = m_lex->glide->decode(GlideDecoder::visitedKeys(path, centers, keyWidth), path, centers, keyWidth);
    if (words.empty()) return false;
    const bool cap = capital || wantsCapital();
    clearTransient();
    m_word.clear();
    for (const auto &w : words) m_glideChoices.push_back(cased(w, cap, allCaps));
    m_glided = m_glideChoices[0];
    m_glideLead = !m_text.empty() && (isLetter(m_text.back()) || isDigit(m_text.back())) ? U16(u" ") : U16();
    edit(0, m_glideLead + m_glided + u" ");
    return true;
}

std::vector<std::string> TypingEngine::modelWords(const std::vector<int> &ctx, const std::string &prefix, int max) const
{
    std::vector<std::string> out;
    for (const int code : m_lex->ngram->rank(ctx, prefix, max)) {
        const std::string word = m_lex->ngram->text(code);
        const std::string canonical = m_lex->casing.casingFixFor(word, false);
        if (!canonical.empty() && startsWith(key(toUtf16(canonical)), prefix)) out.push_back(canonical);
        else if (code >= 0 && m_lex->ngram->caseKind(code) == 1) out.push_back(toUtf8(capFirst(toUtf16(word))));
        else out.push_back(word);
    }
    return out;
}

std::vector<U16> TypingEngine::suggestions(int max, bool allCaps)
{
    if (!m_glideChoices.empty()) return m_glideChoices;
    std::vector<U16> out;
    if (!m_lex || max <= 0 || !m_suggestions || m_field.hidden || m_field.literal || !m_field.predictions) return out;

    const std::string prefix = key(m_word);
    const bool capital = startsUpper(m_word) || (m_word.empty() && sentenceStartArmed(m_text) && (!m_text.empty() || m_fromStart));
    const bool shout = allCaps || isAllCaps(m_word);
    std::unordered_set<std::string> seen;
    const auto offer = [&](const std::string &w) {
        if (int(out.size()) < max && seen.insert(key(toUtf16(w))).second) out.push_back(cased(w, capital, shout));
    };

    const U16 before = m_text.substr(0, m_text.size() - std::min(m_word.size(), m_text.size()));
    const U16 near = before.size() > CONTEXT ? before.substr(before.size() - CONTEXT) : before;
    const std::vector<int> ctx = m_lex->ngram ? m_lex->ngram->contextOf(near, m_fromStart && near.size() == before.size()) : std::vector<int>();
    const bool learned = m_learned.enabled;
    const std::string prev = learned ? previousWord(before) : std::string();
    if (prefix.empty()) {
        const auto phrases = m_learned.followers(prev, prefix, 4);
        auto own = learned ? m_learned.promoted() : std::vector<std::string>();
        if (own.size() > 2) own.resize(2);
        for (const auto &w : phrases) offer(w);
        if (m_lex->ngram && m_lex->ngram->knows(ctx)) {
            const int room = std::max(max - int(phrases.size() + own.size()), 1);
            for (const auto &w : modelWords(ctx, prefix, room)) offer(w);
        }
        for (const auto &w : own) offer(w);
        for (const char *const w : {"the", "and", "you", "that", "have", "for", "with", "this"}) offer(w);
        return out;
    }
    if (!wordIsWhole(m_word.size())) return out;
    if (prefix.size() >= 3 && !m_lex->autocorrect.isWord(prefix)) {
        const std::string closest = m_lex->autocorrect.fatFingerFix(prefix);
        if (!closest.empty()) offer(closest);
    }
    if (learned) {
        for (const auto &w : m_learned.followers(prev, prefix, 2)) offer(w);
        int own = 0;
        for (const auto &w : m_learned.promoted()) {
            if (own == 3) break;
            if (w.size() <= prefix.size() || !startsWith(w, prefix)) continue;
            offer(w);
            ++own;
        }
    }
    if (m_lex->ngram)
        for (const auto &w : modelWords(ctx, prefix, 12)) offer(w);
    if (int(out.size()) < max) {
        for (const auto &w : m_lex->dictionary->words()) {
            if (int(out.size()) >= max) break;
            if (w.size() > prefix.size() && startsWith(w, prefix)) offer(w);
        }
    }
    return out;
}

} // namespace ckp
