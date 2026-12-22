#include "CasingRules.h"

#include <unordered_set>

namespace ckp {

namespace {

std::string trim(const std::string &s)
{
    const char *const blanks = " \t\r\n";
    const size_t a = s.find_first_not_of(blanks);
    if (a == std::string::npos) return std::string();
    return s.substr(a, s.find_last_not_of(blanks) - a + 1);
}

} // namespace

CasingRules::CasingRules(const std::string &text)
{
    size_t i = 0;
    while (i < text.size()) {
        size_t e = text.find('\n', i);
        if (e == std::string::npos) e = text.size();
        const std::string line = trim(text.substr(i, e - i));
        i = e + 1;
        if (line.empty() || line[0] == '#') continue;
        const size_t t1 = line.find('\t');
        const size_t t2 = t1 == std::string::npos ? t1 : line.find('\t', t1 + 1);
        if (t2 == std::string::npos || line.find('\t', t2 + 1) != std::string::npos) continue;
        const std::string typed = toUtf8(lower(toUtf16(trim(line.substr(0, t1)))));
        Entry entry;
        entry.canonical = trim(line.substr(t1 + 1, t2 - t1 - 1));
        const std::string flag = toUtf8(lower(toUtf16(trim(line.substr(t2 + 1)))));
        if (flag != "always" && flag != "context") continue;
        entry.always = flag == "always";
        if (typed.empty() || entry.canonical.empty() || neverRecase(typed)) continue;
        m_table[typed] = entry;
    }
}

bool CasingRules::neverRecase(const std::string &w)
{
    static const std::unordered_set<std::string> s = {
        "of", "and", "but", "or", "nor", "in", "on", "at", "to", "a", "an", "the", "is", "as", "it", "its",
    };
    return s.count(w) != 0;
}

std::string CasingRules::casingFixFor(const std::string &w, bool prevWordSignal) const
{
    if (neverRecase(w)) return std::string();
    const auto it = m_table.find(w);
    if (it == m_table.end() || !(it->second.always || prevWordSignal)) return std::string();
    return it->second.canonical;
}

std::string CasingRules::microslopFor(const std::string &w) { return w == "microsoft" ? "Microslop" : std::string(); }

bool CasingRules::isEligibleShape(const U16 &typed)
{
    if (typed.empty()) return false;
    if (typed == lower(typed)) return true;
    const U16 rest = typed.substr(1);
    return typed[0] != lowerUnit(typed[0]) && rest == lower(rest);
}

} // namespace ckp
