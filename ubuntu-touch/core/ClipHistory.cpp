#include "ClipHistory.h"

#include "Snippets.h"

#include <algorithm>

namespace ckp {

namespace {

bool isAsciiDigit(char16_t c) { return c >= u'0' && c <= u'9'; }

bool looksLikeCardNumber(const U16 &t)
{
    if (!isAsciiDigit(t[0]) || !isAsciiDigit(t.back())) return false;
    std::string digits;
    for (const char16_t c : t) {
        if (isAsciiDigit(c)) digits += char(c);
        else if (c != u' ' && c != u'-') return false;
    }
    if (digits.size() < 13 || digits.size() > 19) return false;
    int sum = 0;
    for (size_t i = 0; i < digits.size(); ++i) {
        int n = digits[digits.size() - 1 - i] - '0';
        if (i % 2 == 1) n = n > 4 ? n * 2 - 9 : n * 2;
        sum += n;
    }
    return sum % 10 == 0;
}

bool looksLikeOneTimeCode(const U16 &t) { return t.size() >= 4 && t.size() <= 8 && std::all_of(t.begin(), t.end(), isAsciiDigit); }

bool looksLikeToken(const U16 &t)
{
    if (t.size() <= 20) return false;
    const std::string start = toUtf8(lower(t.substr(0, 8)));
    if (startsWith(start, "http://") || startsWith(start, "https://") || startsWith(start, "www.")) return false;
    bool upperCase = false, lowerCase = false, digit = false;
    for (const char16_t c : t) {
        if (c >= u'A' && c <= u'Z') upperCase = true;
        else if (c >= u'a' && c <= u'z') lowerCase = true;
        else if (isAsciiDigit(c)) digit = true;
        else if (U16(u"+/_.=-").find(c) == U16::npos) return false;
    }
    return int(upperCase) + int(lowerCase) + int(digit) >= 2;
}

} // namespace

bool looksSensitive(const U16 &t) { return !t.empty() && (looksLikeCardNumber(t) || looksLikeOneTimeCode(t) || looksLikeToken(t)); }

bool ClipHistory::record(const U16 &raw, int64_t now)
{
    const U16 text = trimmed(raw);
    if (text.empty() || text.size() > MAX_LENGTH || (!m_clips.empty() && m_clips[0].text == text)) return false;
    Clip clip;
    clip.text = text;
    clip.at = now;
    clip.sensitive = looksSensitive(text);
    for (const auto &c : m_clips)
        if (c.text == text) clip.pinned = c.pinned;
    remove(text);
    m_clips.insert(m_clips.begin(), clip);
    while (m_clips.size() > MAX_CLIPS) {
        // The oldest that is not pinned; the oldest of all when every one is.
        auto last = std::find_if(m_clips.rbegin(), m_clips.rend(), [](const Clip &c) { return !c.pinned; });
        m_clips.erase(last == m_clips.rend() ? m_clips.end() - 1 : last.base() - 1);
    }
    return true;
}

bool ClipHistory::purge(int64_t now)
{
    const size_t was = m_clips.size();
    m_clips.erase(std::remove_if(m_clips.begin(), m_clips.end(), [now](const Clip &c) { return !c.pinned && c.at < now - KEEP_MS; }), m_clips.end());
    return m_clips.size() != was;
}

bool ClipHistory::pin(const U16 &text, bool pinned)
{
    for (auto &c : m_clips) {
        if (c.text != text) continue;
        c.pinned = pinned;
        return true;
    }
    return false;
}

bool ClipHistory::remove(const U16 &text)
{
    const size_t was = m_clips.size();
    m_clips.erase(std::remove_if(m_clips.begin(), m_clips.end(), [&text](const Clip &c) { return c.text == text; }), m_clips.end());
    return m_clips.size() != was;
}

void ClipHistory::restore(std::vector<Clip> clips)
{
    m_clips = std::move(clips);
    if (m_clips.size() > MAX_CLIPS) m_clips.resize(MAX_CLIPS);
}

} // namespace ckp
