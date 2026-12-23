#include "ContractionPolicy.h"

#include "Text.h"

namespace ckp {

namespace {

using Set = std::unordered_set<std::string>;

const char *const APOSTROPHE = "’";

// The tables are the Android/iOS ones (ContractionPolicy.kt, ContractionPolicy.swift); tests/core.test.js
// fails when they drift apart.
const std::vector<std::pair<std::string, std::string>> &alwaysPairs()
{
    static const std::vector<std::pair<std::string, std::string>> pairs = {
        {"dont", "don’t"}, {"doesnt", "doesn’t"}, {"didnt", "didn’t"}, {"isnt", "isn’t"}, {"wasnt", "wasn’t"},
        {"arent", "aren’t"}, {"werent", "weren’t"}, {"hasnt", "hasn’t"}, {"havent", "haven’t"},
        {"hadnt", "hadn’t"}, {"couldnt", "couldn’t"}, {"wouldnt", "wouldn’t"}, {"shouldnt", "shouldn’t"},
        {"mustnt", "mustn’t"}, {"neednt", "needn’t"}, {"cant", "can’t"}, {"aint", "ain’t"}, {"im", "I’m"},
        {"ive", "I’ve"}, {"youre", "you’re"}, {"youll", "you’ll"}, {"youve", "you’ve"}, {"youd", "you’d"},
        {"theyre", "they’re"}, {"theyll", "they’ll"}, {"theyve", "they’ve"}, {"theyd", "they’d"},
        {"weve", "we’ve"}, {"hes", "he’s"}, {"shes", "she’s"}, {"thats", "that’s"}, {"whats", "what’s"},
        {"theres", "there’s"}, {"heres", "here’s"}, {"wheres", "where’s"}, {"whos", "who’s"},
        {"hows", "how’s"}, {"itll", "it’ll"}, {"thatll", "that’ll"}, {"wholl", "who’ll"},
        {"whatll", "what’ll"}, {"therell", "there’ll"}, {"couldve", "could’ve"}, {"shouldve", "should’ve"},
        {"wouldve", "would’ve"}, {"mightve", "might’ve"}, {"mustve", "must’ve"}, {"whove", "who’ve"},
        {"howve", "how’ve"}, {"oclock", "o’clock"}, {"yall", "y’all"}, {"cmon", "c’mon"},
    };
    return pairs;
}

const Set &wontNotAfter()
{
    static const Set s = {
        "his", "her", "their", "my", "your", "our", "its", "the", "a", "an", "as", "is", "was", "of",
    };
    return s;
}

struct Contextual {
    std::string fix;
    Set after;
};

const std::unordered_map<std::string, Contextual> &contextual()
{
    static const std::unordered_map<std::string, Contextual> m = {
        {"lets", {"let’s", {
            "^", "so", "now", "but", "ok", "on"}}},
        {"its", {"it’s", {
            "maybe", "say", "no", "sometimes", "today", "course", "fact", "yeah", "case", "guess", "afraid",
            "oh", "actually", "hey"}}},
        {"id", {"I’d", {
            "^", "that", "hi", "thought", "if", "think", "but", "wish", "so", "you", "what", "yes",
            "something", "guess", "well", "time", "me", "knew", "said", "sure", "way", "hoping", "where",
            "yeah", "because"}}},
        {"shed", {"she’d", {
            "that", "said", "me", "if", "thought", "where", "what", "admitted"}}},
        {"wed", {"we’d", {
            "that", "thought", "think"}}},
    };
    return m;
}

const Set &beWithoutApostrophe()
{
    static const Set s = {
        "im", "youre", "theyre", "hes", "shes", "thats", "whats", "theres", "heres", "whos", "isnt", "wasnt",
        "arent", "werent", "aint",
    };
    return s;
}

const Set &illAdjectiveAfter()
{
    static const Set s = {
        "was", "were", "is", "are", "am", "be", "been", "being", "become", "became", "becomes", "get", "gets",
        "got", "getting", "fell", "fall", "falls", "fallen", "falling", "felt", "feel", "feels", "feeling",
        "look", "looks", "looked", "looking", "seem", "seems", "seemed", "very", "too", "quite", "rather",
        "fairly", "somewhat", "a", "an", "the", "no", "any", "his", "her", "their", "my", "our", "your",
        "these", "those", "of", "to", "with", "for", "from", "by", "at", "in", "into", "out", "make", "makes",
        "made", "keep", "speak", "or", "not", "really", "still", "pretty", "bit", "mostly", "taken", "take",
        "took", "taking", "stay", "stays", "stayed", "staying", "remain", "remains", "remained", "remaining",
        "report", "reported",
    };
    return s;
}

bool isBeContraction(const std::string &prev)
{
    if (beWithoutApostrophe().count(prev)) return true;
    std::string p = prev;
    const size_t at = p.find(APOSTROPHE);
    if (at != std::string::npos) p.replace(at, 3, "'");
    return endsWith(p, std::string("'m")) || endsWith(p, std::string("'s")) || endsWith(p, std::string("'re")) ||
           p == "isn't" || p == "wasn't" || p == "aren't" || p == "weren't" || p == "ain't";
}

bool illIsTheAdjectiveAfter(const std::string &prev, const std::string &prev2)
{
    return illAdjectiveAfter().count(prev) || (prev.size() > 4 && endsWith(prev, std::string("ly"))) || isBeContraction(prev) ||
           (prev == "so" && !prev2.empty() && (illAdjectiveAfter().count(prev2) || isBeContraction(prev2)));
}

} // namespace

const std::unordered_map<std::string, std::string> &ContractionPolicy::always()
{
    static const std::unordered_map<std::string, std::string> m(alwaysPairs().begin(), alwaysPairs().end());
    return m;
}

const std::vector<std::string> &ContractionPolicy::stems()
{
    static const std::vector<std::string> v = [] {
        std::vector<std::string> out;
        for (const auto &p : alwaysPairs()) out.push_back(p.first);
        return out;
    }();
    return v;
}

std::string ContractionPolicy::fixFor(const std::string &word, const std::string &prev, bool sentenceStart, const std::string &prev2)
{
    const auto it = always().find(word);
    if (it != always().end()) return word == "cant" && wontNotAfter().count(prev) ? std::string() : it->second;
    if (word == "wont") return wontNotAfter().count(prev) ? std::string() : std::string("won’t");
    const std::string key = sentenceStart ? "^" : prev;
    if (key.empty()) return std::string();
    if (word == "ill") return illIsTheAdjectiveAfter(key, prev2) ? std::string() : std::string("I’ll");
    const auto c = contextual().find(word);
    return c != contextual().end() && c->second.after.count(key) ? c->second.fix : std::string();
}

std::string ContractionPolicy::fixForAllCaps(const std::string &word)
{
    if (word == "im" || word == "ive") return std::string(); // instant messaging, an acronym
    const auto it = always().find(word);
    return it == always().end() ? std::string() : it->second;
}

std::string ContractionPolicy::capitaliseI(const std::string &token)
{
    size_t rest = 0;
    if (startsWith(token, "i'")) rest = 2;
    else if (startsWith(token, std::string("i") + APOSTROPHE)) rest = 4;
    else return std::string();
    const std::string suffix = token.substr(rest);
    if (suffix != "m" && suffix != "ll" && suffix != "ve" && suffix != "d") return std::string();
    return "I" + token.substr(1);
}

} // namespace ckp
