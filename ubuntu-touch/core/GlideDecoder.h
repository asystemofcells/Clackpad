#pragma once

#include "Dictionary.h"

#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace ckp {

struct Point {
    double x = 0, y = 0;
};

using KeyCenters = std::vector<std::pair<char, Point>>;

struct GlideWord {
    std::string word;
    double score = 0; // lower is better
};

/// Shape-matching glide decoder: port of GlideDecoder.kt. A word is a candidate when its ends sit on or
/// next to the first and last visited key and it covers most visited keys in order; it is scored by the
/// distance between the stroke and the word's own key-to-key line, plus frequency and length terms.
class GlideDecoder {
public:
    static const int MAX_RESULTS = 4;

    explicit GlideDecoder(std::shared_ptr<const Dictionary> dict);
    void setExtraWords(const std::vector<std::string> &words) { m_extra = words; }

    std::vector<std::string> decode(const std::string &visited, const std::vector<Point> &path, const KeyCenters &centers, double keyWidth) const;
    std::vector<GlideWord> score(const std::string &visited, const std::vector<Point> &path, const KeyCenters &centers, double keyWidth) const;

    /// The letters a stroke passes over, sampled finely enough that a fast one skips none.
    static std::string visitedKeys(const std::vector<Point> &path, const KeyCenters &centers, double keyWidth);
    static double pathLength(const std::vector<Point> &p);
    static std::vector<Point> resample(const std::vector<Point> &p, int n);
    /// Position in the hand-kept list of the commonest words, or -1.
    static int curatedRank(const std::string &word);

private:
    std::shared_ptr<const Dictionary> m_dict;
    std::vector<int> m_buckets[26 * 26]; // by first and last letter
    std::vector<std::string> m_extra;
};

} // namespace ckp
