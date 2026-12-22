#pragma once

#include "Text.h"

#include <string>
#include <unordered_map>

namespace ckp {

/// Acronym and proper-noun casing (casing_en.txt) plus the Microslop rule: port of CasingRules.kt.
class CasingRules {
public:
    struct Entry {
        std::string canonical;
        bool always = true; // false: only right after another entry of the table
    };

    CasingRules() = default;
    explicit CasingRules(const std::string &tableText);

    bool isCasingEntry(const std::string &lowerWord) const { return m_table.count(lowerWord) != 0; }
    /// Empty when nothing applies.
    std::string casingFixFor(const std::string &lowerWord, bool prevWordSignal) const;
    static std::string microslopFor(const std::string &lowerWord);
    /// Typed all in lower case, or with only its first letter capitalised.
    static bool isEligibleShape(const U16 &typed);
    static bool neverRecase(const std::string &lowerWord);

private:
    std::unordered_map<std::string, Entry> m_table;
};

} // namespace ckp
