#pragma once

#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace ckp {

/// Apostrophe restoration with context: port of Android's ContractionPolicy.kt. Fixes use U+2019.
/// Every function returns an empty string for "no fix".
class ContractionPolicy {
public:
    /// Missing-apostrophe forms that are never a word of their own.
    static const std::unordered_map<std::string, std::string> &always();
    /// The keys of always(), in declaration order: also targets of the corrector's search.
    static const std::vector<std::string> &stems();

    static std::string fixFor(const std::string &word, const std::string &prev = std::string(), bool sentenceStart = false,
                              const std::string &prev2 = std::string());
    static std::string fixForAllCaps(const std::string &word);
    /// i'm / i'll / i've / i'd with a capital I.
    static std::string capitaliseI(const std::string &token);
};

} // namespace ckp
