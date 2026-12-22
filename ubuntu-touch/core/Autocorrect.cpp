#include "Autocorrect.h"

#include "ContractionPolicy.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace ckp {

namespace {

const int MAX_WORD = 40;
const int MIN_SHAPED = 4;
const double INF = 1e9;

const char *const NEIGHBOURS[26] = {
    "qwszx", "hjkn", "sdfxv", "wersfxcv", "wrsdf", "ertdgcv", "rtyfhv", "tyugjb", "uojkl",
    "yuihkbn", "uiojlbnm", "iopknm", "kln", "jklbm", "ipkl", "ol", "was", "etdfg",
    "qweadzxc", "ryfgh", "yihjk", "dfgc", "qeasd", "asdzc", "tughj", "asx",
};

int ix(char c) { return c >= 'a' && c <= 'z' ? c - 'a' : 26; }

bool hasElongation(const std::string &w)
{
    for (size_t i = 2; i < w.size(); ++i)
        if (w[i] == w[i - 1] && w[i] == w[i - 2]) return true;
    return false;
}

bool oneOf(char16_t c, const char16_t *set)
{
    for (; *set; ++set)
        if (*set == c) return true;
    return false;
}

std::string wordEndingBefore(const U16 &s, size_t end, size_t &start)
{
    size_t j = end;
    bool sawDigit = false;
    while (j > 0 && !isWordChar(s[j - 1])) {
        const char16_t c = s[j - 1];
        if (isDigit(c)) sawDigit = true;
        if (isTerminal(c) || c == u'\n') { start = j; return std::string(); }
        --j;
    }
    size_t i = j;
    while (i > 0 && isWordChar(s[i - 1])) --i;
    start = i;
    if (j <= i || sawDigit) return std::string();
    U16 w = lower(s.substr(i, j - i));
    std::replace(w.begin(), w.end(), char16_t(0x2019), char16_t(0x27));
    return toUtf8(w);
}

} // namespace

const std::unordered_map<std::string, std::string> &Autocorrect::typos()
{
    static const std::unordered_map<std::string, std::string> m = {
        {"teh", "the"}, {"adn", "and"}, {"hte", "the"}, {"taht", "that"}, {"wnat", "want"}, {"wiht", "with"},
        {"recieve", "receive"}, {"seperate", "separate"}, {"definately", "definitely"},
        {"occured", "occurred"}, {"untill", "until"}, {"becuase", "because"}, {"freind", "friend"},
        {"thier", "their"}, {"alot", "a lot"}, {"tommorow", "tomorrow"}, {"wich", "which"}, {"gonna", "gonna"},
        {"realy", "really"}, {"becasue", "because"}, {"beleive", "believe"}, {"wierd", "weird"},
        {"agian", "again"}, {"nad", "and"}, {"tge", "the"}, {"thw", "the"}, {"jsut", "just"}, {"waht", "what"},
        {"cna", "can"}, {"nto", "not"}, {"yuo", "you"},
    };
    return m;
}

WordCtx::Shape WordCtx::shapeOf(const U16 &typed)
{
    U16 letters;
    for (const char16_t c : typed)
        if (isLetter(c)) letters += c;
    if (letters.empty() || letters == lower(letters)) return Lower;
    if (letters.size() > 1 && letters == upper(letters)) return AllCaps;
    const U16 rest = letters.substr(1);
    return letters[0] != lowerUnit(letters[0]) && rest == lower(rest) ? Capitalised : Mixed;
}

bool WordCtx::parse(const U16 &before, const U16 &word, const U16 &breaker, WordCtx &out)
{
    if (before.size() < word.size() + breaker.size()) return false;
    const size_t end = before.size() - breaker.size();
    const size_t start = end - word.size();
    if (before.compare(end, breaker.size(), breaker) != 0) return false;
    const U16 typed = before.substr(start, word.size());
    if (lower(typed) != lower(word)) return false;
    const U16 pre = before.substr(0, start);

    out = WordCtx();
    out.shape = shapeOf(typed);
    out.joined = (!pre.empty() && (oneOf(pre.back(), u"@#/\\_-.:+=&%$~^|<>`") || isDigit(pre.back()))) ||
                 (!breaker.empty() && (oneOf(breaker[0], u"@#/\\_-+=&%$~^|<>`") || isDigit(breaker[0])));
    size_t t = pre.size();
    while (t > 0 && (pre[t - 1] == u' ' || pre[t - 1] == u'\t' || pre[t - 1] == 0xA0)) --t;
    out.sentenceStart = t == 0 || pre[t - 1] == u'\n' || isTerminal(pre[t - 1]) ||
                        (oneOf(pre[t - 1], u"\"')]}") && t >= 2 && isTerminal(pre[t - 2]));
    if (!out.sentenceStart) {
        size_t at = 0;
        out.prev = wordEndingBefore(pre, t, at);
        if (!out.prev.empty()) out.prev2 = wordEndingBefore(pre, at, at);
    }
    return true;
}

struct Autocorrect::Query {
    std::string a;
    int la;
    double budget;
    int keep;
    int maxDepth;
    std::vector<std::string> follow;
    std::vector<double> ins;
    std::vector<Scored> best;
    std::vector<std::vector<double>> rows;
    std::string path;
};

Autocorrect::Autocorrect(const AcParams &params) : m_params(params), m_base(std::make_shared<Dictionary>()) { buildCosts(); }

void Autocorrect::buildCosts()
{
    std::memset(m_adjacent, 0, sizeof m_adjacent);
    for (int a = 0; a < 26; ++a)
        for (const char *p = NEIGHBOURS[a]; *p; ++p) m_adjacent[a][ix(*p)] = true;
    const auto rowOf = [](int c) {
        const char ch = char('a' + c);
        return std::strchr("qwertyuiop", ch) ? 0 : std::strchr("asdfghjkl", ch) ? 1 : 2;
    };
    const auto vowel = [](int c) { return std::strchr("aeiouy", 'a' + c) != nullptr; };
    for (int a = 0; a < 27; ++a) {
        for (int b = 0; b < 27; ++b) {
            float v = m_params.cSub;
            if (a == b) v = 0;
            else if (a < 26 && b < 26 && m_adjacent[a][b]) v = m_params.cAdj + (rowOf(a) != rowOf(b) ? m_params.cAdjDiag : 0);
            else if (a < 26 && b < 26 && vowel(a) && vowel(b)) v = m_params.cVowel;
            m_sub[a][b] = v;
        }
    }
}

void Autocorrect::setDictionary(std::shared_ptr<const Dictionary> base)
{
    m_base = std::move(base);
    const auto &words = m_base->words();
    m_sorted.resize(words.size());
    for (size_t i = 0; i < words.size(); ++i) m_sorted[i] = int(i);
    std::sort(m_sorted.begin(), m_sorted.end(), [&](int x, int y) {
        const int c = words[size_t(x)].compare(words[size_t(y)]);
        return c != 0 ? c < 0 : x < y;
    });
}

void Autocorrect::setExtraWords(const std::vector<std::string> &words)
{
    m_extra.clear();
    m_extraSet.clear();
    for (const auto &w : words)
        if (!w.empty() && !m_base->contains(w) && m_extraSet.insert(w).second) m_extra.push_back(w);
}

bool Autocorrect::isWord(const std::string &w) const { return m_base->contains(w) || m_extraSet.count(w) != 0; }

bool Autocorrect::isAdjacentSlip(const std::string &a, const std::string &b) const
{
    if (a.size() != b.size()) return false;
    int diff = -1;
    for (size_t i = 0; i < a.size(); ++i) {
        if (a[i] == b[i]) continue;
        if (diff >= 0) return false;
        diff = int(i);
    }
    return diff >= 0 && m_adjacent[ix(a[size_t(diff)])][ix(b[size_t(diff)])];
}

std::string Autocorrect::fatFingerFix(const std::string &w) const
{
    for (const auto &x : m_base->words())
        if (isAdjacentSlip(w, x)) return x;
    for (const auto &x : m_extra)
        if (isAdjacentSlip(w, x)) return x;
    return std::string();
}

double Autocorrect::insertCost(const std::string &a, size_t k) const
{
    const char ch = a[k];
    const char prev = k > 0 ? a[k - 1] : 0;
    const char next = k + 1 < a.size() ? a[k + 1] : 0;
    if (ch == prev || ch == next) return double(m_params.cInsDup);
    const int i = ix(ch);
    if (i < 26 && ((prev && m_adjacent[i][ix(prev)]) || (next && m_adjacent[i][ix(next)]))) return double(m_params.cInsAdj);
    return double(m_params.cIns);
}

/// One row of the weighted Damerau-Levenshtein table; returns the row minimum.
double Autocorrect::step(const Query &q, const double *r2, const double *r1, double *out, char c, char cPrev, int j) const
{
    const double pen0 = double(m_params.pen0);
    const double om = double(j > 1 && cPrev == c ? m_params.cOmDup : m_params.cOm) + (j == 1 ? pen0 : 0.0);
    out[0] = r1[0] + om;
    double rowMin = out[0];
    const int ic = ix(c);
    for (int i = 1; i <= q.la; ++i) {
        const char ai = q.a[size_t(i - 1)];
        double v = ai == c ? r1[i - 1] : r1[i - 1] + double(m_sub[ix(ai)][ic]) + (i == 1 && j == 1 ? pen0 : 0.0);
        v = std::min(v, r1[i] + om);
        v = std::min(v, out[i - 1] + q.ins[size_t(i - 1)] + (i == 1 ? pen0 : 0.0));
        if (r2 && i > 1 && ai == cPrev && q.a[size_t(i - 2)] == c)
            v = std::min(v, r2[i - 2] + double(m_params.cTr) + (i == 2 && j == 2 ? pen0 : 0.0));
        out[i] = v;
        rowMin = std::min(rowMin, v);
    }
    return rowMin;
}

void Autocorrect::row0(const Query &q, double *r) const
{
    r[0] = 0;
    for (int i = 1; i <= q.la; ++i) r[i] = r[i - 1] + q.ins[size_t(i - 1)] + (i == 1 ? double(m_params.pen0) : 0.0);
}

void Autocorrect::offer(Query &q, const std::string &word, const std::string &out, double d, int rank) const
{
    double t = d + double(m_params.gamma) * std::log(double(float(rank) + m_params.r0));
    if (std::find(q.follow.begin(), q.follow.end(), word) != q.follow.end()) t -= double(m_params.bigramBonus);
    if (int(q.best.size()) == q.keep && t >= q.best.back().total) return;
    auto at = q.best.end();
    while (at != q.best.begin() && (at - 1)->total > t) --at;
    q.best.insert(at, Scored{word, out, d, t});
    if (int(q.best.size()) > q.keep) q.best.pop_back();
}

/// Edit cost of the whole of `x`, a word outside the sorted index; INF over budget.
double Autocorrect::linear(const Query &q, const std::string &x) const
{
    const int lb = int(x.size());
    if (lb > q.maxDepth || lb > MAX_WORD) return INF;
    std::vector<double> r2, r1(size_t(q.la + 1)), out(size_t(q.la + 1));
    row0(q, r1.data());
    for (int j = 1; j <= lb; ++j) {
        out.resize(size_t(q.la + 1));
        const double m = step(q, r2.empty() ? nullptr : r2.data(), r1.data(), out.data(), x[size_t(j - 1)], j > 1 ? x[size_t(j - 2)] : 0, j);
        if (m > q.budget) return INF;
        r2.swap(r1);
        r1.swap(out);
    }
    return r1[size_t(q.la)];
}

void Autocorrect::search(Query &q, int lo, int hi, int depth) const
{
    const auto &words = m_base->words();
    const auto at = [&](int i) -> const std::string & { return words[size_t(m_sorted[size_t(i)])]; };
    int i = lo;
    if (int(at(lo).size()) == depth) {
        const double d = q.rows[size_t(depth)][size_t(q.la)];
        if (depth >= 2 && d <= q.budget) {
            const int idx = m_sorted[size_t(lo)];
            offer(q, at(lo), at(lo), d, idx);
        }
        // A word listed twice sorts next to itself; the first (commonest) one stands for both.
        while (i < hi && int(at(i).size()) == depth) ++i;
    }
    if (depth >= q.maxDepth) return;
    while (i < hi) {
        const char ch = at(i)[size_t(depth)];
        int a = i + 1, b = hi;
        while (a < b) {
            const int mid = (a + b) >> 1;
            if (static_cast<unsigned char>(at(mid)[size_t(depth)]) > static_cast<unsigned char>(ch)) b = mid;
            else a = mid + 1;
        }
        q.path[size_t(depth)] = ch;
        const double m = step(q, depth >= 1 ? q.rows[size_t(depth - 1)].data() : nullptr, q.rows[size_t(depth)].data(),
                              q.rows[size_t(depth + 1)].data(), ch, depth >= 1 ? q.path[size_t(depth - 1)] : 0, depth + 1);
        if (m <= q.budget) search(q, i, a, depth + 1);
        i = a;
    }
}

bool Autocorrect::firstLetterPlausible(const std::string &w, const std::string &x) const
{
    return w[0] == x[0] || m_adjacent[ix(w[0])][ix(x[0])] || (w.size() > 1 && x[0] == w[1]) || (x.size() > 1 && w[0] == x[1]);
}

std::vector<Autocorrect::Scored> Autocorrect::candidatesFor(const std::string &w, double budget, int keep, const std::string &prev) const
{
    const int n = int(w.size());
    if (n < 2 || n > MAX_WORD) return {};
    Query q;
    q.a = w;
    q.la = n;
    q.budget = budget;
    q.keep = keep;
    q.maxDepth = n + m_params.maxLenDiff;
    if (!prev.empty() && followersOf) q.follow = followersOf(prev);
    for (int k = 0; k < n; ++k) q.ins.push_back(insertCost(w, size_t(k)));
    if (!m_sorted.empty()) {
        q.rows.assign(size_t(q.maxDepth + 2), std::vector<double>(size_t(n + 1)));
        q.path.assign(size_t(q.maxDepth + 1), 0);
        row0(q, q.rows[0].data());
        search(q, 0, int(m_sorted.size()), 0);
    }
    for (size_t k = 0; k < m_extra.size(); ++k) {
        const std::string &x = m_extra[k];
        if (x.size() < 2 || !firstLetterPlausible(w, x)) continue;
        const double d = linear(q, x);
        if (d <= budget) offer(q, x, x, d, m_base->size() + int(k));
    }
    for (const auto &stem : ContractionPolicy::stems()) {
        if (stem.size() < 3 || std::abs(int(stem.size()) - n) > m_params.maxLenDiff || !firstLetterPlausible(w, stem)) continue;
        const double d = linear(q, stem);
        if (d <= budget && d > 0) offer(q, stem, ContractionPolicy::always().at(stem), d, m_params.stemRank);
    }
    return q.best;
}

std::string Autocorrect::channel(const std::string &w, const WordCtx &ctx) const
{
    const bool aggressive = strength == Aggressive;
    const auto cands = candidatesFor(w, double(aggressive ? m_params.budgetAggressive : m_params.budget), 3, ctx.prev);
    if (cands.empty()) return std::string();
    double kOov = double(m_params.kOov);
    if (w.size() <= 4) kOov += double(m_params.kShort);
    if (w.size() == 3) kOov += double(m_params.kLen3);
    double denom = 1.0 + std::exp(cands[0].total - kOov);
    bool rival = false;
    for (size_t i = 1; i < cands.size(); ++i) {
        denom += std::exp(cands[0].total - cands[i].total);
        rival = rival || cands[i].edit <= double(m_params.uniqueEdit + m_params.uniqueGap);
    }
    float theta = aggressive ? m_params.thetaAggressive : m_params.thetaBalanced;
    if (m_params.thetaUnique > 0 && theta > m_params.thetaUnique && cands[0].edit <= double(m_params.uniqueEdit) && !rival)
        theta = m_params.thetaUnique;
    return 1.0 / denom >= double(theta) ? cands[0].out : std::string();
}

std::string Autocorrect::fixFor(const std::string &w, const WordCtx &ctx) const
{
    if (neverCorrect.count(w) || ctx.joined || ctx.shape == WordCtx::Mixed) return std::string();
    const std::string c = ctx.shape == WordCtx::AllCaps ? ContractionPolicy::fixForAllCaps(w)
                                                        : ContractionPolicy::fixFor(w, ctx.prev, ctx.sentenceStart, ctx.prev2);
    if (!c.empty()) return c;
    const bool nameOrAcronym = ctx.shape == WordCtx::AllCaps || (ctx.shape == WordCtx::Capitalised && !ctx.sentenceStart);
    if (nameOrAcronym && int(w.size()) < MIN_SHAPED) return std::string();
    const auto known = typos().find(w);
    if (known != typos().end()) return known->second;
    const auto extra = extraTypos.find(w);
    if (extra != extraTypos.end()) return extra->second;
    if (strength == Gentle || int(w.size()) < m_params.minLen || isWord(w) || protectedWords.count(w) || hasElongation(w) || nameOrAcronym)
        return std::string();
    return channel(w, ctx);
}

} // namespace ckp
