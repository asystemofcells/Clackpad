#include "GlideDecoder.h"

#include <algorithm>
#include <cmath>
#include <sstream>
#include <unordered_map>
#include <unordered_set>

namespace ckp {

namespace {

const int N = 24;
const double MIN_COVERAGE = 0.6, MIN_LENGTH_RATIO = 0.6, MAX_SHAPE_COST = 2.2;
const double DICT_FREQ_FLOOR = 0.35, DICT_RANK_HORIZON = 60000.0, NEUTRAL_FREQ = 0.5;
const int SHORT3_MAX_RANK = 20000;
const double ENDS_PENALTY = 0.9, FREQ_WEIGHT = 0.6, COVER_WEIGHT = 0.55, LEN_MISMATCH_WEIGHT = 0.35, MARK_WORD_PENALTY = 0.06;
const double INTERP_STEP = 0.33, SNAP_RADIUS = 1.1;
const int MAX_INTERP = 64;

const char *const FREQ_WORDS =
        "the be to of and a in that have it for not on with he as you do at this but his by "
        "from they we say her she or an will my one all would there their what so up out "
        "if about who get which go me when make can like time no just him know take people "
        "into year your good some could them see other than then now look only come its "
        "over think also back after use two how our work first well way even new want "
        "because any these give day most us is are was were been has had did hi hey yeah "
        "yes yep ok okay hello thanks thank please sorry lol why where when going really "
        "thing things love need feel great right still much very too more said again "
        "something everything nothing someone tomorrow today tonight sure maybe never always";
const char *const SHORT_WORDS_2 =
    "ad ah ai am an as at aw ax ay be bi by de do eh el em en er es ex fa go ha he hi ho id "
    "if in is it la lo ma me mi mm mu my na ne no nu od of oh oi ok om on op or os ow ox "
    "oy pa pe pi re sh si so ta ti to uh um un up us ut we xi ya ye yo za "
    "mr dr ms mt st tv uk pm ie eg vs";

const std::unordered_map<std::string, int> &curated()
{
    static const std::unordered_map<std::string, int> m = [] {
        std::unordered_map<std::string, int> out;
        std::istringstream in(FREQ_WORDS);
        std::string w;
        for (int i = 0; in >> w; ++i) out[w] = i; // a repeated word keeps its last position, as on Android
        return out;
    }();
    return m;
}

bool isShortWord(const std::string &w)
{
    static const std::unordered_set<std::string> s = [] {
        std::unordered_set<std::string> out;
        std::istringstream in(SHORT_WORDS_2);
        std::string x;
        while (in >> x) out.insert(x);
        return out;
    }();
    return s.count(w) != 0;
}

bool isLower(char c) { return c >= 'a' && c <= 'z'; }

/// The letters a finger draws: "don't" is glided as "dont".
std::string stripMarks(const std::string &w)
{
    std::string out;
    for (const char c : w)
        if (c != '\'' && c != '-') out += c;
    return out;
}

double dist(const Point &a, const Point &b) { return std::hypot(a.x - b.x, a.y - b.y); }

} // namespace

int GlideDecoder::curatedRank(const std::string &w)
{
    const auto it = curated().find(w);
    return it == curated().end() ? -1 : it->second;
}

double GlideDecoder::pathLength(const std::vector<Point> &p)
{
    double d = 0;
    for (size_t i = 1; i < p.size(); ++i) d += dist(p[i], p[i - 1]);
    return d;
}

std::vector<Point> GlideDecoder::resample(const std::vector<Point> &p, int n)
{
    if (p.empty() || n < 2) return {};
    std::vector<double> d(p.size(), 0.0);
    for (size_t i = 1; i < p.size(); ++i) d[i] = d[i - 1] + dist(p[i], p[i - 1]);
    const double total = d.back();
    if (total == 0) return std::vector<Point>(size_t(n), p[0]);
    std::vector<Point> out;
    out.reserve(size_t(n));
    size_t j = 0;
    for (int i = 0; i < n; ++i) {
        const double t = total * i / (n - 1);
        while (j + 2 < p.size() && d[j + 1] < t) ++j;
        const double seg = d[j + 1] - d[j];
        const double f = (t - d[j]) / (seg == 0 ? 1.0 : seg);
        out.push_back(Point{p[j].x + (p[j + 1].x - p[j].x) * f, p[j].y + (p[j + 1].y - p[j].y) * f});
    }
    return out;
}

std::string GlideDecoder::visitedKeys(const std::vector<Point> &path, const KeyCenters &centers, double keyWidth)
{
    std::string out;
    const auto note = [&](const Point &p) {
        char best = 0;
        double bestD = keyWidth * SNAP_RADIUS;
        for (const auto &c : centers) {
            const double d = dist(p, c.second);
            if (d < bestD) { bestD = d; best = c.first; }
        }
        if (best && (out.empty() || out.back() != best)) out += best;
    };
    for (size_t i = 0; i < path.size(); ++i) {
        if (i == 0) { note(path[0]); continue; }
        const Point &a = path[i - 1], &b = path[i];
        const double step = std::max(keyWidth * INTERP_STEP, 1.0);
        const int steps = std::min(std::max(int(std::ceil(dist(a, b) / step)), 1), MAX_INTERP);
        for (int s = 1; s <= steps; ++s) {
            const double f = double(s) / steps;
            note(Point{a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f});
        }
    }
    return out;
}

GlideDecoder::GlideDecoder(std::shared_ptr<const Dictionary> dict) : m_dict(std::move(dict))
{
    const auto &words = m_dict->words();
    for (size_t i = 0; i < words.size(); ++i) {
        const std::string &w = words[i];
        if (w.size() >= 2 && isLower(w[0]) && isLower(w.back()))
            m_buckets[(w[0] - 'a') * 26 + (w.back() - 'a')].push_back(int(i));
    }
}

std::vector<GlideWord> GlideDecoder::score(const std::string &visited, const std::vector<Point> &path, const KeyCenters &centers, double kw) const
{
    if (visited.size() < 2 || path.size() < 2 || !(kw > 0)) return {};
    Point center[26];
    bool has[26] = {};
    for (const auto &c : centers) {
        if (!isLower(c.first)) continue;
        center[c.first - 'a'] = c.second;
        has[c.first - 'a'] = true;
    }
    const auto near = [&](char a, char b) {
        return isLower(a) && isLower(b) && has[a - 'a'] && has[b - 'a'] && dist(center[a - 'a'], center[b - 'a']) <= kw;
    };
    const char start = visited[0], end = visited.back();
    const std::vector<Point> stroke = resample(path, N);
    const double strokeLen = pathLength(path);

    std::vector<GlideWord> scored;
    const auto consider = [&](const std::string &w, int rank) {
        if (w.size() < 2 || w.size() > visited.size() + 4) return;
        const int curatedAt = curatedRank(w);
        if (w.size() <= 3 && curatedAt < 0) {
            if (w.size() == 2 ? !isShortWord(w) : rank >= SHORT3_MAX_RANK) return;
        }
        const std::string s = stripMarks(w);
        if (s.size() < 2) return;
        const char f = s[0], l = s.back();
        if ((f != start && !near(f, start)) || (l != end && !near(l, end))) return;

        int distinct = 0, met = 0;
        size_t vi = 0;
        for (size_t i = 0; i < s.size(); ++i) {
            if (i > 0 && s[i] == s[i - 1]) continue;
            ++distinct;
            const size_t at = visited.find(s[i], vi);
            // Like the Android decoder, a letter the stroke never meets uses up the rest of it.
            if (at == std::string::npos) { vi = visited.size(); continue; }
            ++met;
            vi = at + 1;
        }
        const double cover = double(met) / distinct;
        if (cover < MIN_COVERAGE) return;

        std::vector<Point> ideal;
        ideal.reserve(s.size());
        for (const char c : s) {
            if (!isLower(c) || !has[c - 'a']) return;
            ideal.push_back(center[c - 'a']);
        }
        const double idealLen = pathLength(ideal);
        if (idealLen > 0 && strokeLen < idealLen * MIN_LENGTH_RATIO) return;
        const std::vector<Point> line = resample(ideal, N);
        double cost = 0;
        for (int q = 0; q < N; ++q) cost += dist(stroke[size_t(q)], line[size_t(q)]);
        cost /= N * kw;
        if (cost > MAX_SHAPE_COST) return;

        double freq = NEUTRAL_FREQ;
        if (curatedAt >= 0) freq = double(curatedAt) / double(curated().size());
        else if (rank < Dictionary::MISSING_RANK)
            freq = DICT_FREQ_FLOOR + (1.0 - DICT_FREQ_FLOOR) * std::min(std::log(1.0 + rank) / std::log(1.0 + DICT_RANK_HORIZON), 1.0);
        const double ends = (f == start ? 0.0 : ENDS_PENALTY) + (l == end ? 0.0 : ENDS_PENALTY);
        const double mismatch = idealLen > 0 ? std::fabs(std::log((strokeLen + 1) / (idealLen + 1))) : 0.0;
        double total = cost + freq * FREQ_WEIGHT - cover * COVER_WEIGHT + ends + mismatch * LEN_MISMATCH_WEIGHT;
        if (s.size() != w.size()) total += MARK_WORD_PENALTY;
        scored.push_back(GlideWord{w, total});
    };

    for (char a = 'a'; a <= 'z'; ++a) {
        if (a != start && !near(a, start)) continue;
        for (char b = 'a'; b <= 'z'; ++b) {
            if (b != end && !near(b, end)) continue;
            for (const int i : m_buckets[(a - 'a') * 26 + (b - 'a')]) {
                const std::string &w = m_dict->words()[size_t(i)];
                if (m_dict->rank(w) == i) consider(w, i);
            }
        }
    }
    for (size_t k = 0; k < m_extra.size(); ++k)
        if (!m_dict->contains(m_extra[k])) consider(m_extra[k], m_dict->size() + int(k));
    std::stable_sort(scored.begin(), scored.end(), [](const GlideWord &x, const GlideWord &y) { return x.score < y.score; });
    return scored;
}

std::vector<std::string> GlideDecoder::decode(const std::string &visited, const std::vector<Point> &path, const KeyCenters &centers, double kw) const
{
    std::vector<std::string> out;
    for (const auto &w : score(visited, path, centers, kw)) {
        if (int(out.size()) >= MAX_RESULTS) break;
        out.push_back(w.word);
    }
    return out;
}

} // namespace ckp
