#include "LearnedWords.h"

#include "Text.h"

#include <algorithm>

namespace ckp {

namespace {

std::vector<std::string> strongestFirst(std::vector<WordCounts::Entry> v)
{
    std::stable_sort(v.begin(), v.end(), [](const WordCounts::Entry &a, const WordCounts::Entry &b) { return a.second > b.second; });
    std::vector<std::string> out;
    for (auto &e : v) out.push_back(std::move(e.first));
    return out;
}

} // namespace

int WordCounts::count(const std::string &w) const
{
    const auto it = m_at.find(w);
    return it == m_at.end() ? 0 : m_entries[it->second].second;
}

void WordCounts::set(const std::string &w, int n)
{
    const auto it = m_at.find(w);
    if (it != m_at.end()) {
        m_entries[it->second].second = n;
        return;
    }
    m_at[w] = m_entries.size();
    m_entries.emplace_back(w, n);
}

void WordCounts::remove(const std::string &w)
{
    const auto it = m_at.find(w);
    if (it == m_at.end()) return;
    m_entries.erase(m_entries.begin() + std::ptrdiff_t(it->second));
    index();
}

void WordCounts::evict(size_t cap, size_t keep)
{
    if (m_entries.size() <= cap) return;
    std::vector<size_t> weakest(m_entries.size());
    for (size_t i = 0; i < weakest.size(); ++i) weakest[i] = i;
    std::stable_sort(weakest.begin(), weakest.end(), [this](size_t a, size_t b) { return m_entries[a].second < m_entries[b].second; });
    std::vector<bool> drop(m_entries.size(), false);
    for (size_t i = 0; i + keep < weakest.size(); ++i) drop[weakest[i]] = true;
    std::vector<Entry> kept;
    for (size_t i = 0; i < m_entries.size(); ++i)
        if (!drop[i]) kept.push_back(std::move(m_entries[i]));
    m_entries = std::move(kept);
    index();
}

void WordCounts::index()
{
    m_at.clear();
    for (size_t i = 0; i < m_entries.size(); ++i) m_at[m_entries[i].first] = i;
}

bool LearnedWords::isLearnable(const std::string &w)
{
    if (w.size() < 2 || w.size() > 24 || w[0] < 'a' || w[0] > 'z') return false;
    for (const char c : w)
        if ((c < 'a' || c > 'z') && c != '\'') return false;
    return true;
}

bool LearnedWords::isPair(const std::string &pair)
{
    const size_t sp = pair.find(' ');
    return sp != std::string::npos && isLearnable(pair.substr(0, sp)) && isLearnable(pair.substr(sp + 1));
}

bool LearnedWords::observe(const std::string &w, bool known, bool trackPair)
{
    if (!enabled || !isLearnable(w)) {
        if (trackPair) breakChain();
        return false;
    }
    if (trackPair) {
        if (!m_last.empty()) {
            const std::string pair = m_last + " " + w;
            m_pairs.set(pair, std::min(m_pairs.count(pair) + 1, int(MOST)));
            m_pairs.evict(MAX_PAIRS, KEEP_PAIRS);
            ++m_version;
        }
        m_last = w;
    }
    const int seen = m_words.count(w);
    if (known && seen == 0) return false;
    m_words.set(w, std::min(seen + 1, int(MOST)));
    m_words.evict(MAX_WORDS, KEEP_WORDS);
    ++m_version;
    return seen + 1 == PROMOTE;
}

std::vector<std::string> LearnedWords::promoted() const
{
    std::vector<WordCounts::Entry> out;
    for (const auto &e : m_words.entries())
        if (e.second >= PROMOTE) out.push_back(e);
    return strongestFirst(std::move(out));
}

std::vector<std::string> LearnedWords::followers(const std::string &prev, const std::string &prefix, size_t max) const
{
    if (prev.empty() || !enabled) return {};
    const std::string head = prev + " ";
    std::vector<WordCounts::Entry> found;
    for (const auto &e : m_pairs.entries()) {
        if (e.second < PAIR_PROMOTE || !startsWith(e.first, head)) continue;
        const std::string next = e.first.substr(head.size());
        if (next.size() > prefix.size() && startsWith(next, prefix)) found.emplace_back(next, e.second);
    }
    auto out = strongestFirst(std::move(found));
    if (out.size() > max) out.resize(max);
    return out;
}

void LearnedWords::forget(const std::string &w)
{
    m_words.remove(w);
    std::vector<std::string> gone;
    for (const auto &e : m_pairs.entries()) {
        const size_t sp = e.first.find(' ');
        if (e.first.substr(0, sp) == w || e.first.substr(sp + 1) == w) gone.push_back(e.first);
    }
    for (const auto &p : gone) m_pairs.remove(p);
    if (m_last == w) breakChain();
    ++m_version;
}

void LearnedWords::forgetAll()
{
    m_words.clear();
    m_pairs.clear();
    breakChain();
    ++m_version;
}

void LearnedWords::restore(const std::vector<WordCounts::Entry> &words, const std::vector<WordCounts::Entry> &pairs)
{
    m_words.clear();
    m_pairs.clear();
    breakChain();
    for (const auto &e : words)
        if (e.second > 0 && isLearnable(e.first)) m_words.set(e.first, std::min(e.second, int(MOST)));
    for (const auto &e : pairs)
        if (e.second > 0 && isPair(e.first)) m_pairs.set(e.first, std::min(e.second, int(MOST)));
}

} // namespace ckp
