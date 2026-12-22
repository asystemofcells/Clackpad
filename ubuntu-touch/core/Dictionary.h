#pragma once

#include <cstdint>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace ckp {

/// CRC-32 (IEEE), the checksum the n-gram model stores for the dictionary it was built against.
uint32_t crc32(const std::string &bytes);

/// Reads a whole file; false when it cannot be opened.
bool readFile(const std::string &path, std::string &out);

/// A one-word-per-line list with `#` comments, lower-cased.
std::unordered_set<std::string> parseWordList(const std::string &text);

/// `typo<TAB>fix` lines with `#` comments.
std::unordered_map<std::string, std::string> parseTypoMap(const std::string &text);

/// Words in frequency order; the position is the rank (0 = most common).
class Dictionary {
public:
    static const int MISSING_RANK = 1000000000;

    Dictionary() = default;
    /// The bytes of dict_full_en.txt: LF separated, a trailing CR is dropped, empty lines are skipped.
    explicit Dictionary(const std::string &bytes);
    explicit Dictionary(std::vector<std::string> words);

    const std::vector<std::string> &words() const { return m_words; }
    int size() const { return int(m_words.size()); }
    bool contains(const std::string &w) const { return m_rank.count(w) != 0; }
    int rank(const std::string &w) const;
    uint32_t checksum() const { return m_crc; }

private:
    void index();

    std::vector<std::string> m_words;
    std::unordered_map<std::string, int> m_rank;
    uint32_t m_crc = 0;
};

} // namespace ckp
