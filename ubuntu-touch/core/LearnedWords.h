#pragma once

#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace ckp {

/// A word -> count map that keeps the order words were first seen in.
class WordCounts {
public:
    using Entry = std::pair<std::string, int>;

    int count(const std::string &w) const;
    void set(const std::string &w, int n);
    void remove(const std::string &w);
    /// Over `cap`: keep the `keep` strongest; among equals the oldest go first.
    void evict(size_t cap, size_t keep);
    void clear() { m_entries.clear(); m_at.clear(); }
    const std::vector<Entry> &entries() const { return m_entries; }
    bool empty() const { return m_entries.empty(); }

private:
    void index();

    std::vector<Entry> m_entries;
    std::unordered_map<std::string, size_t> m_at;
};

/// The words and two-word phrases the user types: port of NativeVernacular.kt, without its per-app counts
/// (Maliit does not say which app is typed into). A word outside the dictionary that was seen PROMOTE
/// times is offered in the strip and never corrected.
class LearnedWords {
public:
    static const int PROMOTE = 3, PAIR_PROMOTE = 3, MOST = 999;
    static const size_t MAX_WORDS = 1200, KEEP_WORDS = 1000, MAX_PAIRS = 600, KEEP_PAIRS = 500;

    bool enabled = true;

    /// A finished word, in lower case. `known`: it is in the dictionary, so only the phrase counts.
    /// True when the word has just been learned.
    bool observe(const std::string &word, bool known, bool trackPair = true);
    /// The next word does not follow the last one: another field, or one where nothing is learned.
    void breakChain() { m_last.clear(); }

    /// Learned words, the most used first.
    std::vector<std::string> promoted() const;
    /// What usually follows `prev`, longer than and starting with `prefix`.
    std::vector<std::string> followers(const std::string &prev, const std::string &prefix, size_t max) const;

    void forget(const std::string &word);
    void forgetAll();

    /// 2 to 24 of a-z and ', starting with a letter.
    static bool isLearnable(const std::string &w);
    static bool isPair(const std::string &pair);

    const WordCounts &words() const { return m_words; }
    const WordCounts &pairs() const { return m_pairs; }
    /// Takes over stored counts; entries that could not have been learned are dropped.
    void restore(const std::vector<WordCounts::Entry> &words, const std::vector<WordCounts::Entry> &pairs);
    /// Grows with every change, so a host knows when to store the counts.
    unsigned long version() const { return m_version; }

private:
    WordCounts m_words, m_pairs;
    std::string m_last;
    unsigned long m_version = 0;
};

} // namespace ckp
