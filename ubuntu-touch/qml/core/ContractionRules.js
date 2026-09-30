.pragma library

// High-confidence, exact-match contraction corrections, ported from
// Android's ContractionRules object / iOS's ContractionRules.swift.
// Deliberately skipped (would clobber a common non-contracted word):
// its/it's, your/you're, were/we're, whos/whose, id/I'd.

var MAP = {
    cant: "can’t", dont: "don’t", wont: "won’t",
    im: "I’m", ive: "I’ve",
    youre: "you’re", theyre: "they’re",
    isnt: "isn’t", arent: "aren’t",
    wasnt: "wasn’t", werent: "weren’t",
    hasnt: "hasn’t", havent: "haven’t", hadnt: "hadn’t",
    couldnt: "couldn’t", wouldnt: "wouldn’t", shouldnt: "shouldn’t",
    lets: "let’s", thats: "that’s", whats: "what’s",
    hes: "he’s", shes: "she’s", wheres: "where’s",
    howve: "how’ve",
};

function fixFor(lowerWord) {
    return MAP[lowerWord] || null;
}
