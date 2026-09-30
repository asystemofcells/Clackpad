.pragma library

// A deliberately simple glide/swipe-typing decoder — see
// ios/Sources/ClackpadCore/GlideDecoder.swift's doc comment for the full
// rationale (nearest-key path -> collapsed key sequence -> dictionary
// subsequence match; not a port of Android's own glide tables).

/**
 * @param {object} keyCenters map of character -> {x, y}
 * @param {string[]} words frequency-ordered dictionary
 * @constructor
 */
function GlideDecoder(keyCenters, words) {
    this.keyCenters = keyCenters || {};
    this.words = words || [];
}

GlideDecoder.prototype._nearestKey = function (point) {
    var best = null, bestDist = Infinity;
    for (var ch in this.keyCenters) {
        if (!this.keyCenters.hasOwnProperty(ch)) continue;
        var c = this.keyCenters[ch];
        var dx = point.x - c.x, dy = point.y - c.y;
        var d = Math.sqrt(dx * dx + dy * dy);
        if (d < bestDist) { bestDist = d; best = ch; }
    }
    return best;
};

GlideDecoder.prototype.keySequence = function (path) {
    var out = "";
    var last = null;
    for (var i = 0; i < path.length; i++) {
        var nearest = this._nearestKey(path[i]);
        if (nearest === null) continue;
        if (nearest !== last) { out += nearest; last = nearest; }
    }
    return out;
};

function isSubsequence(needle, haystack) {
    var i = 0;
    for (var j = 0; j < haystack.length && i < needle.length; j++) {
        if (needle[i] === haystack[j]) i++;
    }
    return i === needle.length;
}

GlideDecoder.prototype.decode = function (path, max) {
    max = max || 5;
    if (!path || path.length < 2) return [];
    var seq = this.keySequence(path);
    if (seq.length < 2) return [];
    var seqFirst = seq.charAt(0), seqLast = seq.charAt(seq.length - 1);

    var scored = [];
    for (var i = 0; i < this.words.length; i++) {
        var w = this.words[i];
        if (w.length < 2 || w.length > seq.length) continue;
        if (w.charAt(0) !== seqFirst || w.charAt(w.length - 1) !== seqLast) continue;
        if (isSubsequence(w, seq)) {
            scored.push({ word: w, lenDiff: Math.abs(w.length - seq.length), rank: i });
        }
        if (scored.length >= max * 40) break; // frequency list is huge; cap the scan
    }
    scored.sort(function (a, b) {
        if (a.lenDiff !== b.lenDiff) return a.lenDiff - b.lenDiff;
        return a.rank - b.rank;
    });
    var seen = {};
    var out = [];
    for (var k = 0; k < scored.length && out.length < max; k++) {
        var word = scored[k].word;
        if (!seen[word]) { seen[word] = true; out.push(word); }
    }
    return out;
};
