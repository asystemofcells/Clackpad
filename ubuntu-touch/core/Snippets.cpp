#include "Snippets.h"

#include <algorithm>

namespace ckp {

U16 trimmed(const U16 &s)
{
    size_t a = 0, b = s.size();
    while (a < b && isSpace(s[a])) ++a;
    while (b > a && isSpace(s[b - 1])) --b;
    return s.substr(a, b - a);
}

U16 replaced(U16 s, const U16 &what, const U16 &with)
{
    for (size_t i = s.find(what); i != U16::npos; i = s.find(what, i + with.size())) s.replace(i, what.size(), with);
    return s;
}

std::vector<Snippet> parseSnippets(const U16 &lines)
{
    std::vector<Snippet> out;
    size_t i = 0;
    while (i <= lines.size()) {
        const size_t e = std::min(lines.find_first_of(u"\r\n", i), lines.size());
        const U16 line = lines.substr(i, e - i);
        const size_t eq = line.find(u'=');
        if (eq != U16::npos) {
            const Snippet s{trimmed(line.substr(0, eq)), trimmed(line.substr(eq + 1))};
            if (!s.key.empty() && !s.text.empty()) out.push_back(s);
        }
        i = e + 1;
    }
    return out;
}

U16 formatSnippets(const std::vector<Snippet> &snippets)
{
    U16 out;
    for (const auto &s : snippets) out += s.key + u"=" + s.text + u"\n";
    return out;
}

Snippet cleanSnippet(const U16 &key, const U16 &text)
{
    const Snippet s{trimmed(key), trimmed(replaced(replaced(text, u"\r", u""), u"\n", u" "))};
    if (s.key.empty() || s.text.empty() || s.key.find_first_of(u"=\r\n \t") != U16::npos) return Snippet();
    return s;
}

const Snippet *snippetAt(const std::vector<Snippet> &snippets, const U16 &before)
{
    for (const auto &s : snippets) {
        if (!endsWith(before, s.key)) continue;
        if (before.size() == s.key.size() || s.key[0] == u'/' || s.key[0] == u'@') return &s;
        const char16_t c = before[before.size() - s.key.size() - 1];
        if (isSpace(c) || U16(u".,;:!?(").find(c) != U16::npos) return &s;
    }
    return nullptr;
}

std::pair<U16, U16> splitAtCursor(const U16 &text)
{
    const U16 mark = u"{cursor}";
    const size_t at = text.find(mark);
    if (at == U16::npos) return {text, U16()};
    return {text.substr(0, at), replaced(text.substr(at + mark.size()), mark, U16())};
}

} // namespace ckp
