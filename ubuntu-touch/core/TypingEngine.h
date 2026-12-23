#pragma once

#include "LearnedWords.h"
#include "Lexicon.h"
#include "Snippets.h"
#include "Text.h"

#include <functional>
#include <memory>
#include <string>
#include <unordered_set>
#include <vector>

namespace ckp {

/// Where the engine's edits go. Both the Maliit plugin and the Clackpad app implement this.
class TextTarget {
public:
    virtual ~TextTarget() = default;
    /// Remove `deleteBefore` characters before the caret, then insert `text`.
    virtual void edit(int deleteBefore, const U16 &text) = 0;
    /// Move the caret `steps` characters to the left; a snippet with a {cursor} in it asks for this.
    virtual void stepBack(int steps) = 0;
};

/// What the focused field asked for.
struct FieldTraits {
    bool hidden = false;      // a password: no suggestions, no corrections, nothing remembered
    bool literal = false;     // a URL or an address: text goes in exactly as typed, and none of it is learned
    bool autoCapitals = true;
    bool corrections = true;
    bool predictions = true;
};

/// The typing engine: corrections at a word boundary and their undo, casing, contractions, double-space
/// full stop, suggestions and next words, glide typing. Port of the core of NativeTypingEngine.kt.
///
/// It keeps its own copy of the text before the caret, updated with every edit it makes, so a slow host
/// can never make it correct the wrong characters. syncContext() replaces the copy when the caret moved.
class TypingEngine {
public:
    explicit TypingEngine(TextTarget *target) : m_target(target) {}

    void setLexicon(std::shared_ptr<Lexicon> lexicon);
    bool hasLexicon() const { return m_lex != nullptr; }

    /// Words the user has told Clackpad not to correct (undone fixes), for the host to store.
    void setNeverCorrect(const std::unordered_set<std::string> &words);
    const std::unordered_set<std::string> &neverCorrect() const { return m_never; }

    /// What the user chose in the settings; a field can ask for less, never for more.
    void setHelp(bool corrections, bool suggestions) { m_corrections = corrections; m_suggestions = suggestions; }
    void setLearning(bool on);
    void setSnippets(std::vector<Snippet> snippets) { m_snippets = std::move(snippets); }
    /// Fills in {date}, {time} and {clipboard}, which the core knows nothing about.
    std::function<U16(const U16 &)> fillIn;
    const LearnedWords &learned() const { return m_learned; }
    void restoreLearned(const std::vector<WordCounts::Entry> &words, const std::vector<WordCounts::Entry> &pairs);
    /// Forgets a word, its phrases, and that it is not to be corrected.
    void forgetWord(const std::string &word);
    void forgetAllWords();

    void startField(const FieldTraits &traits);
    /// The text before the caret as the host knows it. No-op when it matches what was typed.
    void syncContext(const U16 &before);
    /// The caret moved and the host cannot say where to.
    void forgetContext();

    /// One key: a letter (already in the wanted case), digit or symbol.
    void typeText(const U16 &text);
    /// Text that is not a key press: an emoji, a clip. Ends the word before it without correcting it.
    void insert(const U16 &text);
    /// A snippet picked from the list; {cursor} in it says where the caret goes.
    void insertSnippet(const U16 &text) { expand(0, text, U16()); }
    void space();
    /// Finishes the word before the host sends its Return key.
    void beforeReturn();
    void backspace();
    /// Takes a suggestion, or swaps the last glided word for another candidate.
    void pick(const U16 &word);
    /// Puts back what was typed before the last correction, and stops correcting that word.
    bool undoCorrection();
    /// Returns false when the stroke matches no word.
    bool glide(const std::vector<Point> &path, const KeyCenters &centers, double keyWidth, bool capital, bool allCaps);

    std::vector<U16> suggestions(int max, bool allCaps = false);
    /// What undoCorrection() would restore; empty when there is nothing to undo.
    U16 undoWord() const { return m_fix.active ? m_fix.from : U16(); }
    /// Whether the next letter starts a sentence and the field wants capitals.
    bool wantsCapital() const;
    const U16 &context() const { return m_text; }

private:
    struct Fix {
        bool active = false;
        U16 from, to, tail;
    };

    void edit(size_t deleteBefore, const U16 &text);
    void closeWord(const U16 &breaker, bool insertBreaker);
    U16 fixFor(const U16 &typed, const U16 &breaker);
    void expand(size_t deleteBefore, const U16 &text, const U16 &tail);
    void observe(const U16 &typed, bool trackPair = true);
    void useLearned();
    bool learnsHere() const { return !m_field.hidden && !m_field.literal && m_field.predictions; }
    void clearTransient();
    bool wordIsWhole(size_t length) const;
    std::vector<std::string> modelWords(const std::vector<int> &ctx, const std::string &prefix, int max) const;

    TextTarget *m_target;
    std::shared_ptr<Lexicon> m_lex;
    std::unordered_set<std::string> m_never;
    LearnedWords m_learned;
    std::vector<Snippet> m_snippets;
    bool m_corrections = true, m_suggestions = true;
    FieldTraits m_field;
    U16 m_text;                 // the text before the caret, as far back as it is known
    bool m_fromStart = true;    // m_text reaches the start of the field
    U16 m_word;                 // the word being typed, as typed
    bool m_plainSpace = false;  // the last key was a space that ended something
    bool m_casingSignal = false;
    Fix m_fix;
    U16 m_glided;               // the last glided word, while it can still be swapped
    U16 m_glideLead;
    std::vector<U16> m_glideChoices;
};

} // namespace ckp
