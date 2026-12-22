#pragma once

#include "Dictionary.h"
#include "Text.h"

#include <functional>
#include <memory>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace ckp {

/// What is known about the word being closed beyond its lower-case letters (WordCtx, Autocorrect.kt).
struct WordCtx {
    enum Shape { Lower, Capitalised, AllCaps, Mixed };
    Shape shape = Lower;
    bool sentenceStart = false;
    bool joined = false; // glued to a URL, address, handle, number or hyphenated compound
    std::string prev;    // lower-case previous word of the same sentence
    std::string prev2;   // the one before it

    /// `before` ends with `word` (any case) and then `breaker`. False when it does not.
    static bool parse(const U16 &before, const U16 &word, const U16 &breaker, WordCtx &out);
    static Shape shapeOf(const U16 &typed);
};

/// The tunable numbers of the noisy channel (AcParams, Autocorrect.kt). Costs in nats.
struct AcParams {
    float cAdj = 2.0f, cAdjDiag = 0.3f, cVowel = 3.5f, cSub = 5.0f, cTr = 2.2f;
    float cOm = 2.5f, cOmDup = 2.0f, cIns = 4.0f, cInsDup = 2.2f, cInsAdj = 3.0f;
    float pen0 = 1.5f, gamma = 1.0f, r0 = 20, budget = 5.5f, budgetAggressive = 7.0f;
    int maxLenDiff = 2;
    float kOov = 15.5f, kShort = 1.0f;
    int minLen = 3;
    float kLen3 = 2.0f, thetaBalanced = 0.9f, thetaAggressive = 0.65f, thetaUnique = 0.70f;
    float uniqueEdit = 2.35f, uniqueGap = 0.9f, bigramBonus = 1.5f;
    int stemRank = 150;
};

/// The corrector: port of Autocorrect.kt. Shields, apostrophes, exact typo maps, then a noisy channel
/// searched over the dictionary as a trie. Every fix function returns an empty string for "leave it".
class Autocorrect {
public:
    enum Strength { Gentle, Balanced, Aggressive };

    struct Scored {
        std::string word;
        std::string out;
        double edit;
        double total;
    };

    explicit Autocorrect(const AcParams &params = AcParams());

    void setDictionary(std::shared_ptr<const Dictionary> base);
    void setExtraWords(const std::vector<std::string> &words); // the user's own words, after the base list

    Strength strength = Balanced;
    std::unordered_map<std::string, std::string> extraTypos; // typo_map_en.txt
    std::unordered_set<std::string> protectedWords;          // chat register and loan words
    std::unordered_set<std::string> neverCorrect;            // the user undid a fix of this word
    std::function<std::vector<std::string>(const std::string &)> followersOf;

    std::string fixFor(const std::string &word, const WordCtx &ctx = WordCtx()) const;
    std::vector<Scored> candidatesFor(const std::string &word, double budget, int keep = 4,
                                      const std::string &prev = std::string()) const;
    /// The commonest word one neighbouring-key slip away.
    std::string fatFingerFix(const std::string &word) const;
    bool isAdjacentSlip(const std::string &a, const std::string &b) const;
    bool isWord(const std::string &word) const;

    static const std::unordered_map<std::string, std::string> &typos();

private:
    struct Query;

    void buildCosts();
    double insertCost(const std::string &a, size_t k) const;
    double step(const Query &q, const double *r2, const double *r1, double *out, char c, char cPrev, int j) const;
    void row0(const Query &q, double *r) const;
    void offer(Query &q, const std::string &word, const std::string &out, double d, int rank) const;
    double linear(const Query &q, const std::string &x) const;
    void search(Query &q, int lo, int hi, int depth) const;
    bool firstLetterPlausible(const std::string &a, const std::string &x) const;
    std::string channel(const std::string &word, const WordCtx &ctx) const;

    AcParams m_params;
    std::shared_ptr<const Dictionary> m_base;
    std::vector<int> m_sorted; // base words by spelling
    std::vector<std::string> m_extra;
    std::unordered_set<std::string> m_extraSet;
    bool m_adjacent[27][27];
    float m_sub[27][27];
};

} // namespace ckp
