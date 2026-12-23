#pragma once

#include "Dictionary.h"
#include "Text.h"

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace ckp {

/// The word n-gram model: port of NgramModel.kt, a reader of ngram_en.bin (format "CKNG" v1) that ranks
/// next words and completions with a Katz-style backoff. Ids are unigram ranks; bos, comma, num and unk
/// are pseudo ids after the last word. Not thread-safe (scratch arrays are instance state).
class NgramModel {
public:
    /// Null when the bytes are malformed or were built for another dictionary.
    static std::unique_ptr<NgramModel> parse(const std::string &bytes, std::shared_ptr<const Dictionary> dict);

    int wordCount() const { return m_count; }
    int bos() const { return m_count; }
    int comma() const { return m_count + 1; }
    int num() const { return m_count + 2; }
    int unk() const { return m_count + 3; }

    /// The last (up to) three context events of `before`.
    std::vector<int> contextOf(const U16 &before, bool atFieldStart) const;
    /// Up to `maxOut` codes for what follows `ctx`, limited to words longer than and starting with `prefix`
    /// ("" = the next word). Codes >= 0 are model ids, negative ones dictionary words outside the model.
    std::vector<int> rank(const std::vector<int> &ctx, const std::string &prefix, int maxOut);
    bool knows(const std::vector<int> &ctx) const;
    /// The id of a lower-case word, or -1.
    int idOf(const std::string &word) const;
    std::string text(int code) const;
    /// 1 when the word is written with a capital (names, I).
    int caseKind(int id) const { return m_caseKinds[size_t(id)]; }

private:
    struct Order {
        std::vector<int64_t> keys;
        std::vector<int> off;
        size_t bow = 0, ws = 0, q = 0;
    };

    NgramModel() = default;
    bool read(const std::string &bytes);
    void buildIndexes();
    int find(int order, const std::vector<int> &ctx) const;
    int u8(size_t o) const { return static_cast<unsigned char>(m_buf[o]); }
    int u16(size_t o) const { return u8(o) | (u8(o + 1) << 8); }
    uint32_t u32(size_t o) const { return uint32_t(u16(o)) | (uint32_t(u16(o + 2)) << 16); }
    const std::string &wordAt(int dictIndex) const;
    int lookup(const std::string &token) const;

    std::string m_buf;
    std::shared_ptr<const Dictionary> m_dict;
    int m_count = 0;
    size_t m_q1 = 0;
    std::vector<int> m_dictIdx;
    std::vector<std::string> m_extras;
    std::vector<signed char> m_caseKinds;
    Order m_orders[5];
    std::unordered_map<std::string, int> m_ids;
    std::vector<int> m_buckets[27]; // model ids by first letter, best first
    std::vector<int> m_tails[27];   // dictionary words outside the model, by first letter
    std::vector<int> m_stamp, m_slot[5];
    int m_gen = 0;
};

} // namespace ckp
