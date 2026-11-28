.pragma library

// Word-completion suggestions over the bundled frequency-ordered dictionary.
// See ios/Sources/ClackpadCore/Suggest.swift's doc for the full rationale —
// this is the same simplified (no bigram/vernacular/pair-lead layers) v1 scan.

var REST = ["the", "and", "you", "that", "have", "for", "with", "this"];

/** @constructor */
function Suggest(words) {
    this.words = words || [];
}

Suggest.prototype.suggest = function (prefix, max, includeRest, closest) {
    max = max || 12;
    if (max <= 0) return [];
    if (!prefix) {
        if (!includeRest) return [];
        return REST.slice(0, max);
    }
    var lower = prefix.toLowerCase();
    var out = [];
    for (var i = 0; i < this.words.length && out.length < max; i++) {
        var w = this.words[i];
        if (w.length <= lower.length || w.toLowerCase().indexOf(lower) !== 0) continue;
        var dup = false;
        for (var j = 0; j < out.length; j++) {
            if (out[j].toLowerCase() === w.toLowerCase()) { dup = true; break; }
        }
        if (dup) continue;
        out.push(matchCase(prefix, w));
    }
    if (closest) {
        var already = out.some(function (o) { return o.toLowerCase() === closest.toLowerCase(); });
        if (!already) out.unshift(closest);
    }
    return out.slice(0, max);
};

function matchCase(typed, word) {
    if (!typed || typed.length === 0) return word;
    var first = typed[0];
    if (first !== first.toUpperCase() || first === first.toLowerCase()) return word;
    return word.charAt(0).toUpperCase() + word.slice(1);
}
