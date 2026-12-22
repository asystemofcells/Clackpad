#include "Dictionary.h"

#include <fstream>
#include <iterator>

namespace ckp {

namespace {

bool isBlank(char c) { return c == ' ' || c == '\t' || c == '\r' || c == '\n'; }

std::string trim(const std::string &s)
{
    size_t a = 0, b = s.size();
    while (a < b && isBlank(s[a])) ++a;
    while (b > a && isBlank(s[b - 1])) --b;
    return s.substr(a, b - a);
}

template <typename F> void eachLine(const std::string &text, F f)
{
    size_t i = 0;
    while (i <= text.size()) {
        size_t e = text.find('\n', i);
        if (e == std::string::npos) e = text.size();
        const std::string line = trim(text.substr(i, e - i));
        if (!line.empty() && line[0] != '#') f(line);
        i = e + 1;
    }
}

} // namespace

uint32_t crc32(const std::string &bytes)
{
    static uint32_t table[256];
    static const bool ready = [] {
        for (uint32_t n = 0; n < 256; ++n) {
            uint32_t c = n;
            for (int k = 0; k < 8; ++k) c = (c & 1) ? 0xEDB88320u ^ (c >> 1) : c >> 1;
            table[n] = c;
        }
        return true;
    }();
    (void)ready;
    uint32_t c = 0xFFFFFFFFu;
    for (const char b : bytes) c = table[(c ^ static_cast<unsigned char>(b)) & 0xFF] ^ (c >> 8);
    return c ^ 0xFFFFFFFFu;
}

bool readFile(const std::string &path, std::string &out)
{
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
    return true;
}

std::unordered_set<std::string> parseWordList(const std::string &text)
{
    std::unordered_set<std::string> out;
    eachLine(text, [&](std::string w) {
        for (auto &c : w)
            if (c >= 'A' && c <= 'Z') c = char(c + 32);
        out.insert(w);
    });
    return out;
}

std::unordered_map<std::string, std::string> parseTypoMap(const std::string &text)
{
    std::unordered_map<std::string, std::string> out;
    eachLine(text, [&](const std::string &line) {
        const size_t tab = line.find('\t');
        if (tab == std::string::npos || tab == 0) return;
        const std::string typo = trim(line.substr(0, tab)), fix = trim(line.substr(tab + 1));
        if (!typo.empty() && !fix.empty() && typo != fix) out[typo] = fix;
    });
    return out;
}

Dictionary::Dictionary(const std::string &bytes) : m_crc(crc32(bytes))
{
    size_t i = 0;
    while (i < bytes.size()) {
        size_t e = bytes.find('\n', i);
        if (e == std::string::npos) e = bytes.size();
        size_t b = e;
        if (b > i && bytes[b - 1] == '\r') --b;
        if (b > i) m_words.emplace_back(bytes, i, b - i);
        i = e + 1;
    }
    index();
}

Dictionary::Dictionary(std::vector<std::string> words) : m_words(std::move(words)) { index(); }

void Dictionary::index()
{
    m_rank.reserve(m_words.size() * 2);
    for (size_t i = 0; i < m_words.size(); ++i) m_rank.emplace(m_words[i], int(i)); // the first occurrence wins
}

int Dictionary::rank(const std::string &w) const
{
    const auto it = m_rank.find(w);
    return it == m_rank.end() ? MISSING_RANK : it->second;
}

} // namespace ckp
